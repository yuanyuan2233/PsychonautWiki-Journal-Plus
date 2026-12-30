package com.isaakhanimann.journal.data.pharma.engine

import android.content.Context
import androidx.annotation.StringRes
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * L1 结构化 CYP450 酶图谱（对应 active_moiety.cyp450_profile_json）。
 */
@Serializable
data class Cyp450Profile(
    val substrates: List<String> = emptyList(),
    val strongInhibitors: List<String> = emptyList(),
    val moderateInhibitors: List<String> = emptyList(),
    val weakInhibitors: List<String> = emptyList(),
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
    val summaryZh: String,
    val summaryEn: String = summaryZh,
    val detailZh: String? = null,
    val detailEn: String? = detailZh,
    @StringRes val summaryResId: Int? = null,
    val summaryArgsZh: List<Any> = emptyList(),
    val summaryArgsEn: List<Any> = emptyList()
) {
    fun localizedSummary(isZh: Boolean): String =
        if (isZh) summaryZh else summaryEn.takeIf { it.isNotBlank() } ?: summaryZh

    fun resolveSummary(context: Context, isZh: Boolean): String {
        val resId = summaryResId ?: return localizedSummary(isZh)
        val args = if (isZh) summaryArgsZh else summaryArgsEn
        return if (args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *args.toTypedArray())
        }
    }

    fun localizedDetail(isZh: Boolean): String? =
        if (isZh) detailZh else detailEn?.takeIf { it.isNotBlank() } ?: detailZh
}

data class InteractionEvaluationReport(
    val findings: List<InteractionEvaluationFinding>,
    /** 按目标 moietyId 聚合后的净 PK 动力学修正因子（可直接喂给 ClinicalPkSimulator） */
    val kineticModifiersByMoiety: Map<String, PkKineticModifier>,
    /** JSON 酶谱/药理分类解析异常告警（避免静默漏报） */
    val parseWarnings: List<String> = emptyList()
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
    DUPLICATE_ACTIVE_MOIETY,
    INVALID_DOSE_INPUT,
    UNCONVERTIBLE_UNIT_WARNING
}

data class SafetyGuardAlert(
    val flagType: SafetyGuardFlagType,
    val moietyId: String?,
    val messageZh: String,
    val actualValue: Double,
    val referenceLimit: Double,
    val messageEn: String = messageZh,
    @StringRes val messageResId: Int? = null,
    val messageArgsZh: List<Any> = emptyList(),
    val messageArgsEn: List<Any> = emptyList()
) {
    fun localizedMessage(isZh: Boolean): String =
        if (isZh) messageZh else messageEn.takeIf { it.isNotBlank() } ?: messageZh

    fun resolveMessage(context: Context, isZh: Boolean): String {
        val resId = messageResId ?: return localizedMessage(isZh)
        val args = if (isZh) messageArgsZh else messageArgsEn
        return if (args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *args.toTypedArray())
        }
    }
}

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
    private const val WINDOW_HOURS = 24.0

    fun parsePharmaClasses(moiety: ActiveMoietyDto): Set<String> =
        parsePharmaClassesWithWarning(moiety).first

    fun parseCyp450Profile(moiety: ActiveMoietyDto): Cyp450Profile =
        parseCyp450ProfileWithWarning(moiety).first

    private fun parsePharmaClassesWithWarning(moiety: ActiveMoietyDto): Pair<Set<String>, String?> {
        if (moiety.pharmaClassCodesJson.isBlank()) return emptySet<String>() to null
        return try {
            val parsed = json.decodeFromString<List<String>>(moiety.pharmaClassCodesJson)
                .map { it.trim().uppercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .toSet()
            parsed to null
        } catch (e: SerializationException) {
            emptySet<String>() to "Failed to parse pharmaClassCodesJson for active moiety ${moiety.moietyId}: ${e.message}"
        } catch (e: IllegalArgumentException) {
            emptySet<String>() to "Invalid pharmaClassCodesJson for active moiety ${moiety.moietyId}: ${e.message}"
        }
    }

    private fun parseCyp450ProfileWithWarning(moiety: ActiveMoietyDto): Pair<Cyp450Profile, String?> {
        if (moiety.cyp450ProfileJson.isBlank()) return Cyp450Profile() to null
        return try {
            json.decodeFromString<Cyp450Profile>(moiety.cyp450ProfileJson) to null
        } catch (e: SerializationException) {
            Cyp450Profile() to "Failed to parse cyp450ProfileJson for active moiety ${moiety.moietyId}: ${e.message}"
        } catch (e: IllegalArgumentException) {
            Cyp450Profile() to "Invalid cyp450ProfileJson for active moiety ${moiety.moietyId}: ${e.message}"
        }
    }

    /**
     * 基于 L1 结构化 CYP 图谱与 L4 规则评估并发活性成分间的相互作用与 PK 动态修正因子。
     *
     * @param prodrugMoietyIds 可选：明确标注为前药的活性成分 ID 集合（用于 CYP 强抑制剂自动推理时精准判断是否触发前药阻断）。
     * @param routesByMoiety 可选：每个活性成分当前涉及的给药途径集合（大写），用于匹配限定 `subjectRoute` 的规则（如口服 vs 透皮雌二醇）。
     */
    fun evaluateInteractions(
        activeMoieties: List<ActiveMoietyDto>,
        rules: List<DrugInteractionRuleDto>,
        prodrugMoietyIds: Set<String> = emptySet(),
        routesByMoiety: Map<String, Set<String>> = emptyMap()
    ): InteractionEvaluationReport {
        val uniqueMoieties = activeMoieties.distinctBy { it.moietyId }
        val parseWarnings = ArrayList<String>()
        val classesByMoiety = LinkedHashMap<String, Set<String>>(uniqueMoieties.size)
        val cypByMoiety = LinkedHashMap<String, Cyp450Profile>(uniqueMoieties.size)
        val normalizedRoutesByMoiety = LinkedHashMap<String, Set<String>>(routesByMoiety.size)
        for ((mid, routes) in routesByMoiety) {
            val normSet = routes.map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
            if (normSet.isNotEmpty()) {
                normalizedRoutesByMoiety[mid] = normSet
            }
        }

        for (moiety in uniqueMoieties) {
            val (classes, classWarn) = parsePharmaClassesWithWarning(moiety)
            val (cyp, cypWarn) = parseCyp450ProfileWithWarning(moiety)
            classesByMoiety[moiety.moietyId] = classes
            cypByMoiety[moiety.moietyId] = cyp
            classWarn?.let { parseWarnings += it }
            cypWarn?.let { parseWarnings += it }
        }

        if (uniqueMoieties.size < 2) {
            return InteractionEvaluationReport(emptyList(), emptyMap(), parseWarnings)
        }

        val normalizedProdrugIds = prodrugMoietyIds.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val findings = ArrayList<InteractionEvaluationFinding>()
        val seenKeys = HashSet<String>()
        // 记录已被 L4 显式规则覆盖的 (perpetrator, victim, enzyme, mechanismFamily)，防止 Step 2 自动推理双重叠乘
        val coveredExplicitCypKeys = HashSet<String>()

        // 1. 规则表匹配（支持 MOIETY / PHARMA_CLASS / CYP_SUBSTRATE，并支持主体给药途径限定）
        for (rule in rules) {
            val reqRoute = rule.subjectRoute?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            for (subj in uniqueMoieties) {
                if (!matchesTarget(rule.subjectType, rule.subjectId, subj, classesByMoiety, cypByMoiety)) continue
                val subjRoutes = normalizedRoutesByMoiety[subj.moietyId]
                if (reqRoute != null && subjRoutes != null && reqRoute !in subjRoutes) {
                    continue
                }
                for (obj in uniqueMoieties) {
                    if (subj.moietyId == obj.moietyId) continue
                    if (!matchesTarget(rule.objectType, rule.objectId, obj, classesByMoiety, cypByMoiety)) continue

                    val isSymmetricNonPkRule = rule.subjectType == rule.objectType &&
                        rule.subjectId.equals(rule.objectId, ignoreCase = true) &&
                        reqRoute == null &&
                        cypMechanismFamily(rule.mechanismType) == null
                    val key = if (isSymmetricNonPkRule) {
                        val a = minOf(subj.moietyId, obj.moietyId)
                        val b = maxOf(subj.moietyId, obj.moietyId)
                        "${rule.ruleId}:$a:$b"
                    } else {
                        "${rule.ruleId}:${subj.moietyId}:${obj.moietyId}"
                    }
                    if (seenKeys.add(key)) {
                        // 若规则限定了主体给药途径但调用方未提供任何途径，保留提示性 finding 但不盲目施加 PK 乘子
                        val applyRouteScopedPk = reqRoute == null || subjRoutes != null
                        val safeHlMult = if (applyRouteScopedPk) {
                            rule.halfLifeMultiplier?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                        } else {
                            1.0
                        }
                        val safeMetMult = if (applyRouteScopedPk) {
                            rule.activeMetaboliteMultiplier?.takeIf { it.isFinite() && it >= 0.0 } ?: 1.0
                        } else {
                            1.0
                        }
                        val normEnz = rule.enzymeCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                        if (normEnz != null) {
                            val family = cypMechanismFamily(rule.mechanismType)
                            if (family != null) {
                                coveredExplicitCypKeys += "${subj.moietyId}:${obj.moietyId}:$normEnz:$family"
                            }
                        }
                        findings += InteractionEvaluationFinding(
                            ruleId = rule.ruleId,
                            subjectMoietyId = subj.moietyId,
                            objectMoietyId = obj.moietyId,
                            mechanismType = rule.mechanismType,
                            enzymeCode = normEnz,
                            severityLevel = rule.severityLevel,
                            halfLifeMultiplier = safeHlMult,
                            activeMetaboliteMultiplier = safeMetMult,
                            isProdrugBlocked = rule.isProdrugBlocked,
                            summaryZh = rule.summaryZh,
                            summaryEn = rule.localizedSummary(isZh = false),
                            detailZh = rule.detailZh,
                            detailEn = rule.localizedDetail(isZh = false)
                        )
                    }
                }
            }
        }

        // 2. 结构化 L1 CYP450 引擎自动推理（若 L4 已针对同一对成分与酶定义显式规则，则跳过避免双重叠乘）
        for (perpetrator in uniqueMoieties) {
            val perpCyp = cypByMoiety[perpetrator.moietyId] ?: continue
            for (victim in uniqueMoieties) {
                if (perpetrator.moietyId == victim.moietyId) continue
                val vicSubstrates = cypByMoiety[victim.moietyId]?.substrates
                    ?.map { it.trim().uppercase(Locale.ROOT) }
                    ?.filter { it.isNotEmpty() }
                    ?.toSet()
                    .orEmpty()
                if (vicSubstrates.isEmpty()) continue

                val victimIsProdrug = isKnownProdrug(
                    moiety = victim,
                    pharmaClasses = classesByMoiety[victim.moietyId].orEmpty(),
                    explicitProdrugIds = normalizedProdrugIds
                )

                fun emitCyp(
                    enzyme: String,
                    mechanism: InteractionMechanismType,
                    severity: InteractionSeverityLevel,
                    hlMult: Double,
                    metMult: Double,
                    prodrugBlocked: Boolean,
                    @StringRes summaryResId: Int,
                    descEn: String
                ) {
                    val normEnz = enzyme.trim().uppercase(Locale.ROOT)
                    if (normEnz.isEmpty() || normEnz !in vicSubstrates) return
                    val family = cypMechanismFamily(mechanism)
                    if (family != null && "${perpetrator.moietyId}:${victim.moietyId}:$normEnz:$family" in coveredExplicitCypKeys) {
                        return
                    }
                    val key = "auto_cyp:$normEnz:${perpetrator.moietyId}:${victim.moietyId}:$mechanism"
                    if (seenKeys.add(key)) {
                        val perpEn = perpetrator.localizedName(isZh = false)
                        val victimEn = victim.localizedName(isZh = false)
                        val isInduction = mechanism == InteractionMechanismType.PK_CYP_INDUCTION
                        val isStrong = severity == InteractionSeverityLevel.UNSAFE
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
                            summaryZh = UnitAndProfileLocalization.formatCypInteractionSummaryZh(
                                perpetratorZh = perpetrator.canonicalNameZh,
                                enzymeCode = normEnz,
                                victimZh = victim.canonicalNameZh,
                                isInduction = isInduction,
                                isStrong = isStrong
                            ),
                            summaryEn = "$perpEn $descEn $normEnz; may affect $victimEn clearance (non-prescriptive reference)",
                            summaryResId = summaryResId,
                            summaryArgsZh = listOf(perpetrator.canonicalNameZh, normEnz, victim.canonicalNameZh),
                            summaryArgsEn = listOf(perpEn, normEnz, victimEn)
                        )
                    }
                }

                perpCyp.strongInhibitors.forEach {
                    emitCyp(
                        enzyme = it,
                        mechanism = if (victimIsProdrug) {
                            InteractionMechanismType.PK_PRODRUG_BLOCK
                        } else {
                            InteractionMechanismType.PK_CYP_INHIBITION
                        },
                        severity = InteractionSeverityLevel.UNSAFE,
                        hlMult = if (victimIsProdrug) 1.0 else 2.5,
                        metMult = if (victimIsProdrug) 0.3 else 0.7,
                        prodrugBlocked = victimIsProdrug,
                        summaryResId = R.string.clinical_cyp_strong_inhibitor,
                        descEn = "strongly inhibits"
                    )
                }
                perpCyp.moderateInhibitors.forEach {
                    emitCyp(
                        enzyme = it,
                        mechanism = InteractionMechanismType.PK_CYP_INHIBITION,
                        severity = InteractionSeverityLevel.CAUTION,
                        hlMult = 1.6,
                        metMult = if (victimIsProdrug) 0.5 else 0.85,
                        prodrugBlocked = false,
                        summaryResId = R.string.clinical_cyp_moderate_inhibitor,
                        descEn = "moderately inhibits"
                    )
                }
                perpCyp.strongInducers.forEach {
                    emitCyp(
                        it,
                        InteractionMechanismType.PK_CYP_INDUCTION,
                        InteractionSeverityLevel.UNSAFE,
                        0.5,
                        1.3,
                        false,
                        R.string.clinical_cyp_strong_inducer,
                        "strongly induces"
                    )
                }
                perpCyp.moderateInducers.forEach {
                    emitCyp(
                        it,
                        InteractionMechanismType.PK_CYP_INDUCTION,
                        InteractionSeverityLevel.CAUTION,
                        0.65,
                        1.15,
                        false,
                        R.string.clinical_cyp_moderate_inducer,
                        "moderately induces"
                    )
                }
            }
        }

        // 3. 聚合每个受害活性成分的净 PK 动力学修正因子（同酶同方向取最强效应防叠乘爆炸，跨通路安全有限值合并）
        data class PathwayBucketKey(
            val objectMoietyId: String,
            val enzymeKey: String,
            val family: String
        )
        data class PathwayModifier(
            var halfLifeMultiplier: Double = 1.0,
            var activeMetaboliteMultiplier: Double = 1.0,
            var isProdrugBlocked: Boolean = false
        )

        val buckets = LinkedHashMap<PathwayBucketKey, PathwayModifier>()
        for (finding in findings) {
            val family = cypMechanismFamily(finding.mechanismType) ?: continue
            val enzymeKey = finding.enzymeCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "GENERAL"
            val bucketKey = PathwayBucketKey(finding.objectMoietyId, enzymeKey, family)
            val safeHl = finding.halfLifeMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            val safeMet = finding.activeMetaboliteMultiplier.takeIf { it.isFinite() && it >= 0.0 } ?: 1.0

            val existing = buckets[bucketKey]
            if (existing == null) {
                buckets[bucketKey] = PathwayModifier(
                    halfLifeMultiplier = safeHl,
                    activeMetaboliteMultiplier = safeMet,
                    isProdrugBlocked = finding.isProdrugBlocked
                )
            } else {
                // 同酶同方向取最强偏离，避免同一 CYP 上多个抑制剂无限叠乘
                existing.halfLifeMultiplier = when (family) {
                    "INHIBITION" -> max(existing.halfLifeMultiplier, safeHl)
                    "INDUCTION" -> min(existing.halfLifeMultiplier, safeHl)
                    else -> existing.halfLifeMultiplier
                }
                existing.activeMetaboliteMultiplier = when {
                    existing.isProdrugBlocked || finding.isProdrugBlocked ->
                        min(existing.activeMetaboliteMultiplier, safeMet)
                    family == "INDUCTION" -> max(existing.activeMetaboliteMultiplier, safeMet)
                    else -> min(existing.activeMetaboliteMultiplier, safeMet)
                }
                existing.isProdrugBlocked = existing.isProdrugBlocked || finding.isProdrugBlocked
            }
        }

        data class MoietyMultiplierAccumulator(
            var sumLogHl: Double = 0.0,
            var sumLogMet: Double = 0.0,
            var hasZeroMet: Boolean = false,
            var isProdrugBlocked: Boolean = false
        )

        val accumulators = LinkedHashMap<String, MoietyMultiplierAccumulator>()
        for ((bucketKey, bucketMod) in buckets) {
            val acc = accumulators.getOrPut(bucketKey.objectMoietyId) { MoietyMultiplierAccumulator() }
            val hl = bucketMod.halfLifeMultiplier
            if (hl.isFinite() && hl > 0.0) {
                acc.sumLogHl += ln(hl)
            }
            val met = bucketMod.activeMetaboliteMultiplier
            if (met.isFinite() && met >= 0.0) {
                if (met == 0.0) {
                    acc.hasZeroMet = true
                } else {
                    acc.sumLogMet += ln(met)
                }
            }
            acc.isProdrugBlocked = acc.isProdrugBlocked || bucketMod.isProdrugBlocked
        }

        val modifiers = LinkedHashMap<String, PkKineticModifier>(accumulators.size)
        for ((moietyId, acc) in accumulators) {
            val rawHl = exp(acc.sumLogHl)
            val safeHl = if (rawHl.isFinite() && rawHl > 0.0) rawHl.coerceIn(0.15, 10.0) else 1.0
            val safeMet = if (acc.hasZeroMet) {
                0.05
            } else {
                val rawMet = exp(acc.sumLogMet)
                if (rawMet.isFinite() && rawMet >= 0.0) rawMet.coerceIn(0.05, 12.0) else 1.0
            }
            modifiers[moietyId] = PkKineticModifier(
                halfLifeMultiplier = safeHl,
                activeMetaboliteMultiplier = safeMet,
                isProdrugBlocked = acc.isProdrugBlocked
            )
        }

        val sortedFindings = findings.sortedByDescending { it.severityLevel.ordinal }
        return InteractionEvaluationReport(
            findings = sortedFindings,
            kineticModifiersByMoiety = modifiers,
            parseWarnings = parseWarnings
        )
    }

    /**
     * 临床安全守卫：针对一次拟服药（如补服 LATE_TAKEN、补录历史记录或常规录入），检查：
     * 1. 同成分最短给药间隔（minIntervalHours，跨全历史双向计算，支持 > 24h 长间隔与补录）；
     * 2. 单次最大剂量参考上限（maxSingleDoseMg，与复方主成分口径保持一致）；
     * 3. 跨不同复方/不同药盒的同活性成分 24h 滑动窗口峰值累计剂量参考上限（maxDailyDoseMg）与重复成分提醒；
     * 4. 非有限剂量输入（NaN/Infinity/负值）与非毫克不可换算单位的显式守卫告警。
     */
    fun evaluateSafetyGuard(
        candidate: HistoricalExposureRecord,
        recentHistory: List<HistoricalExposureRecord>,
        knownDailyLimitsByMoiety: Map<String, Double> = emptyMap()
    ): ClinicalSafetyGuardReport {
        val alerts = ArrayList<SafetyGuardAlert>()
        val candForm = candidate.formulationDetail.formulation

        val candNameEn = candForm.localizedGenericName(isZh = false)
        if (!candidate.timeHours.isFinite()) {
            val msgEn = "$candNameEn has an invalid dosing timestamp; safety window calculation skipped (non-prescriptive reference)"
            alerts += SafetyGuardAlert(
                flagType = SafetyGuardFlagType.INVALID_DOSE_INPUT,
                moietyId = resolvePrimaryMoietyId(candidate),
                messageZh = UnitAndProfileLocalization.formatSafetyInvalidTimeZh(candForm.genericNameZh),
                actualValue = 0.0,
                referenceLimit = 0.0,
                messageEn = msgEn,
                messageResId = R.string.clinical_safety_invalid_time,
                messageArgsZh = listOf(candForm.genericNameZh),
                messageArgsEn = listOf(candNameEn)
            )
            return ClinicalSafetyGuardReport(
                alerts = alerts,
                cumulative24hMgByMoiety = emptyMap(),
                minElapsedHoursSinceSameMoiety = null
            )
        }

        val candidateExtraction = extractMoietyExposure(candidate)
        if (candidateExtraction.invalidReasons.isNotEmpty()) {
            val msgEn = "$candNameEn has an invalid dose input (${candidateExtraction.invalidReasons.joinToString("; ")}); please verify before logging (non-prescriptive reference)"
            alerts += SafetyGuardAlert(
                flagType = SafetyGuardFlagType.INVALID_DOSE_INPUT,
                moietyId = resolvePrimaryMoietyId(candidate),
                messageZh = UnitAndProfileLocalization.formatSafetyInvalidDoseZh(candForm.genericNameZh),
                actualValue = Double.NaN,
                referenceLimit = candForm.maxSingleDoseMg ?: 0.0,
                messageEn = msgEn,
                messageResId = R.string.clinical_safety_invalid_dose,
                messageArgsZh = listOf(candForm.genericNameZh),
                messageArgsEn = listOf(candNameEn)
            )
        }
        for (unconv in candidateExtraction.unconvertibleComponents) {
            val unitText = unconv.rawUnit ?: "unknown"
            val msgEn = "$candNameEn component unit '$unitText' cannot be auto-converted to mg and was excluded from mg ceiling totals (non-prescriptive reference)"
            alerts += SafetyGuardAlert(
                flagType = SafetyGuardFlagType.UNCONVERTIBLE_UNIT_WARNING,
                moietyId = unconv.moietyId,
                messageZh = UnitAndProfileLocalization.formatSafetyUnconvertibleUnitZh(candForm.genericNameZh, unitText),
                actualValue = unconv.rawValue,
                referenceLimit = 0.0,
                messageEn = msgEn,
                messageResId = R.string.clinical_safety_unconvertible_unit,
                messageArgsZh = listOf(candForm.genericNameZh, unitText),
                messageArgsEn = listOf(candNameEn, unitText)
            )
        }

        val candidateMoietyMg = candidateExtraction.mgByMoiety
        val candidateAllMoieties = candidateExtraction.presentMoieties

        // 解析历史有效记录（过滤非有限时间与非法输入，避免 NaN/Infinity 污染累计值）
        val validHistory = recentHistory.mapNotNull { hist ->
            if (!hist.timeHours.isFinite()) return@mapNotNull null
            val extracted = extractMoietyExposure(hist)
            hist to extracted
        }

        // 1. 双向全历史最短间隔检查（不受 24h 窗口截断，覆盖 minIntervalHours > 24h 及历史补录）
        var minElapsedSameMoiety: Double? = null
        var minElapsedMoietyId: String? = null
        for ((hist, histExt) in validHistory) {
            val overlap = histExt.presentMoieties.intersect(candidateAllMoieties)
            if (overlap.isEmpty()) continue
            val elapsed = abs(candidate.timeHours - hist.timeHours)
            if (minElapsedSameMoiety == null || elapsed < minElapsedSameMoiety) {
                minElapsedSameMoiety = elapsed
                minElapsedMoietyId = overlap.first()
            }
        }

        // 2. 包含 candidate.timeHours 的所有 24h 滑动窗口峰值累计（同时覆盖当前录入与历史补录）
        val nearWindowRecords = validHistory.filter { (hist, _) ->
            abs(candidate.timeHours - hist.timeHours) <= WINDOW_HOURS
        }
        val cumulative24h = LinkedHashMap<String, Double>()
        val historicalMoietySources = HashMap<String, MutableSet<String>>()
        val knownSingleAgentDailyLimits = HashMap<String, Double>()
        for ((moietyId, limit) in knownDailyLimitsByMoiety) {
            if (limit.isFinite() && limit > 0.0) {
                val prev = knownSingleAgentDailyLimits[moietyId]
                if (prev == null || limit < prev) {
                    knownSingleAgentDailyLimits[moietyId] = limit
                }
            }
        }

        fun recordSingleAgentLimit(detail: ClinicalFormulationDetailDto, primaryMoietyId: String?) {
            val form = detail.formulation
            val maxDaily = form.maxDailyDoseMg?.takeIf { it.isFinite() && it > 0.0 } ?: return
            if (!form.isCompound && detail.components.size <= 1 && primaryMoietyId != null) {
                val prev = knownSingleAgentDailyLimits[primaryMoietyId]
                if (prev == null || maxDaily < prev) {
                    knownSingleAgentDailyLimits[primaryMoietyId] = maxDaily
                }
            }
        }
        recordSingleAgentLimit(candidate.formulationDetail, resolvePrimaryMoietyId(candidate))

        val allRelevantMoieties = LinkedHashSet<String>()
        allRelevantMoieties += candidateAllMoieties
        for ((hist, histExt) in nearWindowRecords) {
            allRelevantMoieties += histExt.presentMoieties
            recordSingleAgentLimit(hist.formulationDetail, resolvePrimaryMoietyId(hist))
            for (moietyId in histExt.presentMoieties) {
                historicalMoietySources.getOrPut(moietyId) { LinkedHashSet() } +=
                    hist.formulationDetail.formulation.formulationId
            }
        }

        // 针对每个活性成分计算包含 candidate.timeHours 的所有 24h 窗口中的最大累计剂量
        for (moietyId in allRelevantMoieties) {
            val candMg = candidateMoietyMg[moietyId] ?: 0.0
            val events = ArrayList<Pair<Double, Double>>(nearWindowRecords.size + 1)
            events += candidate.timeHours to candMg
            for ((hist, histExt) in nearWindowRecords) {
                val mg = histExt.mgByMoiety[moietyId] ?: 0.0
                if (mg > 0.0) {
                    events += hist.timeHours to mg
                }
            }
            val peak24h = max24hWindowSumCovering(candidate.timeHours, events)
            if (peak24h > 0.0 || moietyId in candidateMoietyMg) {
                cumulative24h[moietyId] = peak24h
            }
        }

        // 检查 1：最短给药间隔（精准归因到触发最小间隔的活性成分）
        candForm.minIntervalHours?.takeIf { it.isFinite() && it > 0.0 }?.let { minInterval ->
            if (minElapsedSameMoiety != null && minElapsedSameMoiety < minInterval) {
                val actualStr = "%.1f".format(Locale.US, minElapsedSameMoiety)
                val limitStr = "%.1f".format(Locale.US, minInterval)
                val msgEn = "$candNameEn is only $actualStr h from an adjacent dose with the same active moiety, below the $limitStr h reference minimum interval (non-prescriptive reference)"
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.MIN_INTERVAL_VIOLATION,
                    moietyId = minElapsedMoietyId ?: resolvePrimaryMoietyId(candidate),
                    messageZh = UnitAndProfileLocalization.formatSafetyMinIntervalZh(candForm.genericNameZh, actualStr, limitStr),
                    actualValue = minElapsedSameMoiety,
                    referenceLimit = minInterval,
                    messageEn = msgEn,
                    messageResId = R.string.clinical_safety_min_interval,
                    messageArgsZh = listOf(candForm.genericNameZh, actualStr, limitStr),
                    messageArgsEn = listOf(candNameEn, actualStr, limitStr)
                )
            }
        }

        // 检查 2：单次最大剂量参考（与复方主成分口径一致，不再把复方多成分异构毫克直接求和比对主成分上限）
        val primaryMoietyId = resolvePrimaryMoietyId(candidate)
        candForm.maxSingleDoseMg?.takeIf { it.isFinite() && it > 0.0 }?.let { maxSingle ->
            val singleMg = if (candForm.isCompound || candidate.formulationDetail.components.size > 1) {
                primaryMoietyId?.let { candidateMoietyMg[it] }
            } else {
                candidateMoietyMg.values.takeIf { it.isNotEmpty() }?.sum()
            }
            if (singleMg != null && singleMg.isFinite() && singleMg > maxSingle + 1e-6) {
                val actualStr = "%.1f".format(Locale.US, singleMg)
                val limitStr = "%.1f".format(Locale.US, maxSingle)
                val msgEn = "$candNameEn single dose ($actualStr mg) exceeds the $limitStr mg reference limit (non-prescriptive reference)"
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED,
                    moietyId = primaryMoietyId,
                    messageZh = UnitAndProfileLocalization.formatSafetySingleDoseExceededZh(candForm.genericNameZh, actualStr, limitStr),
                    actualValue = singleMg,
                    referenceLimit = maxSingle,
                    messageEn = msgEn,
                    messageResId = R.string.clinical_safety_single_dose_exceeded,
                    messageArgsZh = listOf(candForm.genericNameZh, actualStr, limitStr),
                    messageArgsEn = listOf(candNameEn, actualStr, limitStr)
                )
            }
        }

        // 检查 3：跨复方同活性成分重复预警 & 24h 累计剂量参考上限
        val isCompoundCandidate = candForm.isCompound || candidate.formulationDetail.components.size > 1
        for (moietyId in candidateAllMoieties) {
            val prevFormulations = historicalMoietySources[moietyId].orEmpty()
            val otherFormulations = prevFormulations.filter { it != candForm.formulationId }
            val moietyDto = candidate.formulationDetail.moieties.firstOrNull { it.moietyId == moietyId }
            val moietyNameZh = moietyDto?.canonicalNameZh ?: moietyId
            val moietyNameEn = moietyDto?.localizedName(isZh = false) ?: moietyId

            val effectiveDailyLimit: Double? = when {
                !isCompoundCandidate -> candForm.maxDailyDoseMg?.takeIf { it.isFinite() && it > 0.0 }
                moietyId == primaryMoietyId -> {
                    val candLimit = candForm.maxDailyDoseMg?.takeIf { it.isFinite() && it > 0.0 }
                    val singleLimit = knownSingleAgentDailyLimits[moietyId]
                    listOfNotNull(candLimit, singleLimit).minOrNull()
                }
                else -> knownSingleAgentDailyLimits[moietyId]
            }

            if (otherFormulations.isNotEmpty()) {
                val msgEn = "Multiple formulations taken within 24h share active moiety '$moietyNameEn'; check for duplicate dosing (non-prescriptive reference)"
                alerts += SafetyGuardAlert(
                    flagType = SafetyGuardFlagType.DUPLICATE_ACTIVE_MOIETY,
                    moietyId = moietyId,
                    messageZh = UnitAndProfileLocalization.formatSafetyDuplicateMoietyZh(moietyNameZh),
                    actualValue = cumulative24h[moietyId] ?: 0.0,
                    referenceLimit = effectiveDailyLimit ?: 0.0,
                    messageEn = msgEn,
                    messageResId = R.string.clinical_safety_duplicate_moiety,
                    messageArgsZh = listOf(moietyNameZh),
                    messageArgsEn = listOf(moietyNameEn)
                )
            }

            effectiveDailyLimit?.let { maxDaily ->
                val total24h = cumulative24h[moietyId] ?: 0.0
                if (total24h.isFinite() && total24h > maxDaily + 1e-6) {
                    val actualStr = "%.1f".format(Locale.US, total24h)
                    val limitStr = "%.1f".format(Locale.US, maxDaily)
                    val msgEn = "24h cumulative '$moietyNameEn' ($actualStr mg) exceeds the $limitStr mg daily reference ceiling (non-prescriptive reference)"
                    alerts += SafetyGuardAlert(
                        flagType = SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED,
                        moietyId = moietyId,
                        messageZh = UnitAndProfileLocalization.formatSafetyDailyCumulativeExceededZh(moietyNameZh, actualStr, limitStr),
                        actualValue = total24h,
                        referenceLimit = maxDaily,
                        messageEn = msgEn,
                        messageResId = R.string.clinical_safety_daily_cumulative_exceeded,
                        messageArgsZh = listOf(moietyNameZh, actualStr, limitStr),
                        messageArgsEn = listOf(moietyNameEn, actualStr, limitStr)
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

    private data class UnconvertibleComponentInfo(
        val moietyId: String,
        val rawValue: Double,
        val rawUnit: String?
    )

    private data class MoietyExposureExtraction(
        val mgByMoiety: Map<String, Double>,
        val presentMoieties: Set<String>,
        val invalidReasons: List<String>,
        val unconvertibleComponents: List<UnconvertibleComponentInfo>
    )

    private fun extractMoietyExposure(record: HistoricalExposureRecord): MoietyExposureExtraction {
        val components = record.formulationDetail.components
        val invalidReasons = ArrayList<String>()
        val unconvertible = ArrayList<UnconvertibleComponentInfo>()
        val mgMap = LinkedHashMap<String, Double>()
        val present = LinkedHashSet<String>()

        if (components.isNotEmpty()) {
            val multiplier = record.doseMultiplier
            val multiplierValid = multiplier.isFinite() && multiplier >= 0.0
            if (!multiplierValid) {
                invalidReasons += "Dose multiplier must be a finite non-negative number ($multiplier)"
            }
            for (comp in components.sortedBy { it.sortOrder }) {
                present += comp.moietyId
                if (!multiplierValid) continue

                val baseMg = resolveComponentMgEquivalent(
                    strengthMgEquivalent = comp.strengthMgEquivalent,
                    strengthValue = comp.strengthValue,
                    strengthUnit = comp.strengthUnit
                )
                when (baseMg) {
                    is MgConversionResult.Valid -> {
                        val product = baseMg.mg * multiplier
                        if (!product.isFinite() || product < 0.0) {
                            invalidReasons += "Dose calculation overflow for component ${comp.moietyId}"
                        } else {
                            mgMap[comp.moietyId] = (mgMap[comp.moietyId] ?: 0.0) + max(0.0, product)
                        }
                    }
                    is MgConversionResult.InvalidNumeric -> {
                        invalidReasons += "Invalid strength value (${baseMg.rawValue}) for component ${comp.moietyId}"
                    }
                    is MgConversionResult.UnconvertibleUnit -> {
                        unconvertible += UnconvertibleComponentInfo(
                            moietyId = comp.moietyId,
                            rawValue = baseMg.rawValue,
                            rawUnit = baseMg.unit
                        )
                    }
                    MgConversionResult.Missing -> Unit
                }
            }
            // 若组分均因浓度型单位（如 mg/5ml）无法直接换算毫克，但上游已通过液体浓度元数据精确算得 fallbackDoseMg，
            // 必须回退采信 fallbackDoseMg 归属主组分，防止液体制剂单次/24h 超量守卫被静默归零。
            if (mgMap.isEmpty() && record.fallbackDoseMg.isFinite() && record.fallbackDoseMg > 0.0) {
                val primaryComp = components.minByOrNull { it.sortOrder }
                if (primaryComp != null) {
                    mgMap[primaryComp.moietyId] = record.fallbackDoseMg
                    unconvertible.removeAll { it.moietyId == primaryComp.moietyId }
                }
            }
            return MoietyExposureExtraction(mgMap, present, invalidReasons, unconvertible)
        }

        // 无 components 明细时的回退路径：保留全部已知 moieties，避免多活性成分丢失
        val moieties = record.formulationDetail.moieties
        if (moieties.isNotEmpty()) {
            moieties.forEach { present += it.moietyId }
        } else {
            present += record.formulationDetail.formulation.formulationId
        }

        val fallback = record.fallbackDoseMg
        if (!fallback.isFinite() || fallback < 0.0) {
            invalidReasons += "Invalid fallback dose value ($fallback)"
        } else if (present.size == 1) {
            mgMap[present.first()] = fallback
        } else if (fallback > 0.0) {
            // 多成分缺少组分表时仅将回退总毫克归属首位主成分，但其余成分仍留在 present 中触发重复成分与最短间隔守卫
            mgMap[present.first()] = fallback
        }
        return MoietyExposureExtraction(mgMap, present, invalidReasons, unconvertible)
    }

    private sealed interface MgConversionResult {
        data class Valid(val mg: Double) : MgConversionResult
        data class InvalidNumeric(val rawValue: Double) : MgConversionResult
        data class UnconvertibleUnit(val rawValue: Double, val unit: String?) : MgConversionResult
        data object Missing : MgConversionResult
    }

    private fun resolveComponentMgEquivalent(
        strengthMgEquivalent: Double?,
        strengthValue: Double?,
        strengthUnit: String?
    ): MgConversionResult {
        if (strengthMgEquivalent != null) {
            return if (strengthMgEquivalent.isFinite() && strengthMgEquivalent >= 0.0) {
                MgConversionResult.Valid(strengthMgEquivalent)
            } else {
                MgConversionResult.InvalidNumeric(strengthMgEquivalent)
            }
        }
        if (strengthValue == null) return MgConversionResult.Missing
        if (!strengthValue.isFinite() || strengthValue < 0.0) {
            return MgConversionResult.InvalidNumeric(strengthValue)
        }
        val normUnit = UnitAndProfileLocalization.normalizeUnitCode(strengthUnit.orEmpty())
        return when (normUnit) {
            "mg" -> MgConversionResult.Valid(strengthValue)
            "g" -> MgConversionResult.Valid(strengthValue * 1000.0)
            "mcg" -> MgConversionResult.Valid(strengthValue / 1000.0)
            else -> MgConversionResult.UnconvertibleUnit(strengthValue, strengthUnit)
        }
    }

    private fun resolvePrimaryMoietyId(record: HistoricalExposureRecord): String? {
        return record.formulationDetail.components.minByOrNull { it.sortOrder }?.moietyId
            ?: record.formulationDetail.moieties.firstOrNull()?.moietyId
            ?: record.formulationDetail.formulation.formulationId
    }

    /**
     * 计算所有包含 [anchorTimeHours] 的 24 小时闭区间窗口内的最大累计毫克数。
     * 当所有历史事件均早于 anchorTimeHours 时，自动等价于 [anchorTimeHours - 24, anchorTimeHours]。
     */
    private fun max24hWindowSumCovering(
        anchorTimeHours: Double,
        events: List<Pair<Double, Double>>
    ): Double {
        if (events.isEmpty()) return 0.0
        val sorted = events.sortedBy { it.first }
        var maxSum = 0.0
        // 候选窗口起点：每个事件时刻 t_i（覆盖 [t_i, t_i + 24]）以及 anchor - 24（覆盖 [anchor - 24, anchor]）
        val candidateStarts = ArrayList<Double>(sorted.size + 1)
        candidateStarts += anchorTimeHours - WINDOW_HOURS
        for ((t, _) in sorted) {
            if (t <= anchorTimeHours && anchorTimeHours <= t + WINDOW_HOURS + 1e-9) {
                candidateStarts += t
            } else if (t > anchorTimeHours && t - WINDOW_HOURS <= anchorTimeHours + 1e-9) {
                candidateStarts += (t - WINDOW_HOURS)
            }
        }
        for (start in candidateStarts) {
            val end = start + WINDOW_HOURS
            if (anchorTimeHours < start - 1e-9 || anchorTimeHours > end + 1e-9) continue
            var sum = 0.0
            for ((t, mg) in sorted) {
                if (t >= start - 1e-9 && t <= end + 1e-9) {
                    sum += mg
                }
            }
            if (sum > maxSum) {
                maxSum = sum
            }
        }
        return maxSum
    }

    private fun cypMechanismFamily(mechanismType: InteractionMechanismType): String? = when (mechanismType) {
        InteractionMechanismType.PK_CYP_INHIBITION,
        InteractionMechanismType.PK_NON_CYP_INHIBITION,
        InteractionMechanismType.PK_PRODRUG_BLOCK -> "INHIBITION"
        InteractionMechanismType.PK_CYP_INDUCTION,
        InteractionMechanismType.PK_NON_CYP_INDUCTION -> "INDUCTION"
        else -> null
    }

    private fun isKnownProdrug(
        moiety: ActiveMoietyDto,
        pharmaClasses: Set<String>,
        explicitProdrugIds: Set<String>
    ): Boolean {
        if (moiety.moietyId.lowercase(Locale.ROOT) in explicitProdrugIds) return true
        return pharmaClasses.any { it == "PRODRUG" || it.endsWith("_PRODRUG") || it.contains("PRODRUG") }
    }

    private fun matchesTarget(
        type: InteractionTargetType,
        targetId: String,
        moiety: ActiveMoietyDto,
        classesByMoiety: Map<String, Set<String>>,
        cypByMoiety: Map<String, Cyp450Profile>
    ): Boolean {
        val normTarget = targetId.trim().uppercase(Locale.ROOT)
        return when (type) {
            InteractionTargetType.MOIETY -> moiety.moietyId.equals(targetId, ignoreCase = true)
            InteractionTargetType.PHARMA_CLASS -> normTarget in classesByMoiety[moiety.moietyId].orEmpty()
            InteractionTargetType.CYP_SUBSTRATE -> {
                val subs = cypByMoiety[moiety.moietyId]?.substrates?.map { it.trim().uppercase(Locale.ROOT) }.orEmpty()
                normTarget in subs
            }
        }
    }
}
