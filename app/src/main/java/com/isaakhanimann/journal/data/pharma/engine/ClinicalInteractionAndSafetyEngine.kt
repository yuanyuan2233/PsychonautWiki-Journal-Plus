package com.isaakhanimann.journal.data.pharma.engine

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.max

/**
 * L1 结构化 CYP450 酶图谱（对应 active_moiety.cyp450_profile_json）。
 */
@Serializable
data class Cyp450Profile(
    val substrates: List<String> = emptyList(),
    val strongInhibitors: List<String> = emptyList(),
    val moderateInhibitors: List<String> = emptyList(),
    val strongInducers: List<String> = emptyList(),
    val moderateInducers: List<String> = emptyList()
)

data class InteractionEvaluationFinding(
    val ruleId: String,
    val subjectMoietyId: String,
    val objectMoietyId: String,
    val mechanismType: InteractionMechanismType,
    val enzymeCode: String?,
    val severityLevel: InteractionSeverityLevel,
    val halfLifeMultiplier: Double,
    val activeMetaboliteMultiplier: Double,
    val isProdrugBlocked: Boolean,
    val summaryZh: String
)

data class InteractionEvaluationReport(
    val findings: List<InteractionEvaluationFinding>,
    /** 按目标 moietyId 聚合后的净 PK 动力学修正因子（可直接喂给 ClinicalPkSimulator） */
    val kineticModifiersByMoiety: Map<String, PkKineticModifier>
)

/**
 * 24h 内单次给药记录（供复方重复成分累加与最短间隔守卫核算）。
 */
data class HistoricalExposureRecord(
    val formulationDetail: ClinicalFormulationDetailDto,
    val timeHours: Double,
    /** 本次给药的制剂总份数或总剂量（与组分 strengthMgEquivalent 相乘；单方无组分表时直接视作 mg） */
    val doseMultiplier: Double = 1.0,
    val fallbackDoseMg: Double = 0.0
)

enum class SafetyGuardFlagType {
    MIN_INTERVAL_VIOLATION,
    SINGLE_DOSE_EXCEEDED,
    DAILY_CUMULATIVE_EXCEEDED,
    DUPLICATE_ACTIVE_MOIETY
}

data class SafetyGuardAlert(
    val flagType: SafetyGuardFlagType,
    val moietyId: String?,
    val messageZh: String,
    val actualValue: Double,
    val referenceLimit: Double
)

data class ClinicalSafetyGuardReport(
    val alerts: List<SafetyGuardAlert>,
    val cumulative24hMgByMoiety: Map<String, Double>,
    val minElapsedHoursSinceSameMoiety: Double?
) {
    val hasAnyAlert: Boolean get() = alerts.isNotEmpty()
}

/**
 * 临床相互作用推理（支持成分×成分、药理类×成分、药理类×CYP底物）+ 临床安全守卫引擎。
 * 所有输出均为非指令性药理信息参考，严禁阻断用户自主记录。
 */
object ClinicalInteractionAndSafetyEngine {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parsePharmaClasses(moiety: ActiveMoietyDto): Set<String> {
        return runCatching {
            json.decodeFromString<List<String>>(moiety.pharmaClassCodesJson)
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    fun parseCyp450Profile(moiety: ActiveMoietyDto): Cyp450Profile {
        return runCatching {
            json.decodeFromString<Cyp450Profile>(moiety.cyp450ProfileJson)
        }.getOrDefault(Cyp450Profile())
    }

    /**
     * 基于 L1 结构化 CYP 图谱与 L4 规则评估并发活性成分间的相互作用与 PK 动态修正因子。
     */
    fun evaluateInteractions(
        activeMoieties: List<ActiveMoietyDto>,
        rules: List<DrugInteractionRuleDto>
    ): InteractionEvaluationReport {
        val uniqueMoieties = activeMoieties.distinctBy { it.moietyId }
        if (uniqueMoieties.size < 2) {
            return InteractionEvaluationReport(emptyList(), emptyMap())
        }

        val classesByMoiety = uniqueMoieties.associate { it.moietyId to parsePharmaClasses(it) }
        val cypByMoiety = uniqueMoieties.associate { it.moietyId to parseCyp450Profile(it) }
        val findings = ArrayList<InteractionEvaluationFinding>()
        val seenKeys = HashSet<String>()

        // 1. 规则表匹配（支持 MOIETY / PHARMA_CLASS / CYP_SUBSTRATE）
        for (rule in rules) {
            for (subj in uniqueMoieties) {
                if (!matchesTarget(rule.subjectType, rule.subjectId, subj, classesByMoiety, cypByMoiety)) continue
                for (obj in uniqueMoieties) {
                    if (subj.moietyId == obj.moietyId) continue
                    if (!matchesTarget(rule.objectType, rule.objectId, obj, classesByMoiety, cypByMoiety)) continue

                    val key = "${rule.ruleId}:${subj.moietyId}:${obj.moietyId}"
                    if (seenKeys.add(key)) {
                        findings += InteractionEvaluationFinding(
                            ruleId = rule.ruleId,
                            subjectMoietyId = subj.moietyId,
                            objectMoietyId = obj.moietyId,
                            mechanismType = rule.mechanismType,
                            enzymeCode = rule.enzymeCode,
                            severityLevel = rule.severityLevel,
                            halfLifeMultiplier = rule.halfLifeMultiplier ?: 1.0,
                            activeMetaboliteMultiplier = rule.activeMetaboliteMultiplier ?: 1.0,
                            isProdrugBlocked = rule.isProdrugBlocked,
                            summaryZh = rule.summaryZh
                        )
                    }
                }
            }
        }

        // 2. 结构化 L1 CYP450 引擎自动推理（即使 L4 未手写该两药配对，也能从酶谱自动识别抑制/诱导）
        for (perpetrator in uniqueMoieties) {
            val perpCyp = cypByMoiety[perpetrator.moietyId] ?: continue
            for (victim in uniqueMoieties) {
                if (perpetrator.moietyId == victim.moietyId) continue
                val vicSubstrates = cypByMoiety[victim.moietyId]?.substrates
                    ?.map { it.uppercase() }?.toSet().orEmpty()
                if (vicSubstrates.isEmpty()) continue

                fun emitCyp(
                    enzyme: String,
                    mechanism: InteractionMechanismType,
                    severity: InteractionSeverityLevel,
                    hlMult: Double,
                    metMult: Double,
                    prodrugBlocked: Boolean,
                    desc: String
                ) {
                    val normEnz = enzyme.uppercase()
                    if (normEnz !in vicSubstrates) return
                    val key = "auto_cyp:$normEnz:${perpetrator.moietyId}:${victim.moietyId}:$mechanism"
                    if (seenKeys.add(key)) {
                        findings += InteractionEvaluationFinding(
                            ruleId = key,
                            subjectMoietyId = perpetrator.moietyId,
                            objectMoietyId = victim.moietyId,
                            mechanismType = mechanism,
                            enzymeCode = normEnz,
                            severityLevel = severity,
                            halfLifeMultiplier = hlMult,
                            activeMetaboliteMultiplier = metMult,
                            isProdrugBlocked = prodrugBlocked,
                            summaryZh = "${perpetrator.canonicalNameZh}$desc $normEnz，可能影响${victim.canonicalNameZh}代谢清除（非指令性参考）"
                        )
                    }
                }

                perpCyp.strongInhibitors.forEach {
                    emitCyp(it, InteractionMechanismType.PK_CYP_INHIBITION, InteractionSeverityLevel.UNSAFE, 2.5, 0.3, true, "强抑制")
                }
                perpCyp.moderateInhibitors.forEach {
                    emitCyp(it, InteractionMechanismType.PK_CYP_INHIBITION, InteractionSeverityLevel.CAUTION, 1.6, 0.5, false, "中度抑制")
                }
                perpCyp.strongInducers.forEach {
                    emitCyp(it, InteractionMechanismType.PK_CYP_INDUCTION, InteractionSeverityLevel.UNSAFE, 0.5, 1.3, false, "强诱导")
                }
                perpCyp.moderateInducers.forEach {
                    emitCyp(it, InteractionMechanismType.PK_CYP_INDUCTION, InteractionSeverityLevel.CAUTION, 0.65, 1.15, false, "中度诱导")
                }
            }
        }

        // 3. 聚合每个受害活性成分的净 PK 动力学修正因子（乘法合并，限制在安全物理区间）
        val modifiers = LinkedHashMap<String, PkKineticModifier>()
        for (finding in findings) {
            if (finding.mechanismType != InteractionMechanismType.PK_CYP_INHIBITION &&
                finding.mechanismType != InteractionMechanismType.PK_CYP_INDUCTION &&
                finding.mechanismType != InteractionMechanismType.PK_PRODRUG_BLOCK
            ) {
                continue
            }
            val prev = modifiers[finding.objectMoietyId] ?: PkKineticModifier()
            modifiers[finding.objectMoietyId] = PkKineticModifier(
                halfLifeMultiplier = (prev.halfLifeMultiplier * finding.halfLifeMultiplier).coerceIn(0.2, 6.0),
                activeMetaboliteMultiplier = (prev.activeMetaboliteMultiplier * finding.activeMetaboliteMultiplier).coerceIn(0.05, 3.0),
                isProdrugBlocked = prev.isProdrugBlocked || finding.isProdrugBlocked
            )
        }

        val sortedFindings = findings.sortedByDescending { it.severityLevel.ordinal }
        return InteractionEvaluationReport(
            findings = sortedFindings,
            kineticModifiersByMoiety = modifiers
        )
    }

    /**
     * 临床安全守卫：针对一次拟服药（如补服 LATE_TAKEN 或常规录入），检查：
     * 1. 同制剂/同成分最短给药间隔（minIntervalHours）；
     * 2. 单次最大剂量参考上限（maxSingleDoseMg）；
     * 3. 跨不同复方/不同药盒的同活性成分 24h 累计剂量参考上限（maxDailyDoseMg）与重复成分提醒。
     */
    fun evaluateSafetyGuard(
        candidate: HistoricalExposureRecord,
        recentHistory: List<HistoricalExposureRecord>
    ): ClinicalSafetyGuardReport {
        val alerts = ArrayList<SafetyGuardAlert>()
        val windowStart = candidate.timeHours - 24.0
        val inWindow = recentHistory.filter { it.timeHours in windowStart..candidate.timeHours }

        val candidateComponents = extractMoietyMgMap(candidate)
        val cumulative24h = LinkedHashMap<String, Double>()
        val historicalMoietySources = HashMap<String, MutableSet<String>>()
        var minElapsedSameMoiety: Double? = null

        for (hist in inWindow) {
            val histMap = extractMoietyMgMap(hist)
            for ((moietyId, mg) in histMap) {
                cumulative24h[moietyId] = (cumulative24h[moietyId] ?: 0.0) + mg
                historicalMoietySources.getOrPut(moietyId) { LinkedHashSet() } += hist.formulationDetail.formulation.formulationId
                if (moietyId in candidateComponents) {
                    val elapsed = candidate.timeHours - hist.timeHours
                    if (minElapsedSameMoiety == null || elapsed < minElapsedSameMoiety) {
                        minElapsedSameMoiety = elapsed
                    }
                }
            }
        }

        // 累加本次拟服剂量
        for ((moietyId, mg) in candidateComponents) {
            cumulative24h[moietyId] = (cumulative24h[moietyId] ?: 0.0) + mg
        }

        val candForm = candidate.formulationDetail.formulation

        // 检查 1：最短给药间隔
        candForm.minIntervalHours?.takeIf { it > 0.0 }?.let { minInterval ->
            if (minElapsedSameMoiety != null && minElapsedSameMoiety < minInterval) {
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.MIN_INTERVAL_VIOLATION,
                    moietyId = candidateComponents.keys.firstOrNull(),
                    messageZh = "${candForm.genericNameZh}距上次含相同成分用药仅 ${"%.1f".format(minElapsedSameMoiety)} 小时，低于参考最短间隔 ${"%.1f".format(minInterval)} 小时（非指令性参考）",
                    actualValue = minElapsedSameMoiety,
                    referenceLimit = minInterval
                )
            }
        }

        // 检查 2：单次最大剂量参考
        candForm.maxSingleDoseMg?.takeIf { it > 0.0 }?.let { maxSingle ->
            val singleMg = candidateComponents.values.sum()
            if (singleMg > maxSingle + 1e-6) {
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED,
                    moietyId = candidateComponents.keys.firstOrNull(),
                    messageZh = "${candForm.genericNameZh}本次剂量 ${"%.1f".format(singleMg)} mg 高于常规单次参考上限 ${"%.1f".format(maxSingle)} mg（非指令性参考）",
                    actualValue = singleMg,
                    referenceLimit = maxSingle
                )
            }
        }

        // 检查 3：跨复方同活性成分重复预警 & 24h 累计剂量参考上限
        for ((moietyId, _) in candidateComponents) {
            val prevFormulations = historicalMoietySources[moietyId].orEmpty()
            val otherFormulations = prevFormulations.filter { it != candForm.formulationId }
            val moietyName = candidate.formulationDetail.moieties
                .firstOrNull { it.moietyId == moietyId }?.canonicalNameZh ?: moietyId

            if (otherFormulations.isNotEmpty()) {
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.DUPLICATE_ACTIVE_MOIETY,
                    moietyId = moietyId,
                    messageZh = "24 小时内多个不同制剂均含活性成分「$moietyName」，请注意核对重复叠加剂量（非指令性参考）",
                    actualValue = cumulative24h[moietyId] ?: 0.0,
                    referenceLimit = candForm.maxDailyDoseMg ?: 0.0
                )
            }

            candForm.maxDailyDoseMg?.takeIf { it > 0.0 }?.let { maxDaily ->
                val total24h = cumulative24h[moietyId] ?: 0.0
                if (total24h > maxDaily + 1e-6) {
                    alerts += SafetyGuardAlert(
                        flagType = SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED,
                        moietyId = moietyId,
                        messageZh = "活性成分「$moietyName」24 小时累计 ${"%.1f".format(total24h)} mg，已超过常规日参考上限 ${"%.1f".format(maxDaily)} mg（非指令性参考）",
                        actualValue = total24h,
                        referenceLimit = maxDaily
                    )
                }
            }
        }

        return ClinicalSafetyGuardReport(
            alerts = alerts,
            cumulative24hMgByMoiety = cumulative24h,
            minElapsedHoursSinceSameMoiety = minElapsedSameMoiety
        )
    }

    private fun extractMoietyMgMap(record: HistoricalExposureRecord): Map<String, Double> {
        val components = record.formulationDetail.components
        if (components.isNotEmpty()) {
            val map = LinkedHashMap<String, Double>(components.size)
            for (comp in components) {
                val baseMg = comp.strengthMgEquivalent ?: comp.strengthValue ?: 0.0
                val mg = max(0.0, baseMg * record.doseMultiplier)
                map[comp.moietyId] = (map[comp.moietyId] ?: 0.0) + mg
            }
            return map
        }
        val fallbackMoiety = record.formulationDetail.moieties.firstOrNull()?.moietyId
            ?: record.formulationDetail.formulation.formulationId
        return mapOf(fallbackMoiety to max(0.0, record.fallbackDoseMg))
    }

    private fun matchesTarget(
        type: InteractionTargetType,
        targetId: String,
        moiety: ActiveMoietyDto,
        classesByMoiety: Map<String, Set<String>>,
        cypByMoiety: Map<String, Cyp450Profile>
    ): Boolean {
        val normTarget = targetId.trim().uppercase()
        return when (type) {
            InteractionTargetType.MOIETY -> moiety.moietyId.equals(targetId, ignoreCase = true)
            InteractionTargetType.PHARMA_CLASS -> normTarget in classesByMoiety[moiety.moietyId].orEmpty()
            InteractionTargetType.CYP_SUBSTRATE -> {
                val subs = cypByMoiety[moiety.moietyId]?.substrates?.map { it.uppercase() }.orEmpty()
                normTarget in subs
            }
        }
    }
}
