package com.isaakhanimann.journal.data.memory.impl

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.pharma.engine.ClinicalInteractionAndSafetyEngine
import com.isaakhanimann.journal.data.pharma.engine.ClinicalSafetyGuardReport
import com.isaakhanimann.journal.data.pharma.engine.HistoricalExposureRecord
import com.isaakhanimann.journal.data.pharma.engine.InteractionEvaluationReport
import com.isaakhanimann.journal.data.pharma.engine.SafetyGuardFlagType
import com.isaakhanimann.journal.data.room.experiences.ExperienceDao
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil

/**
 * 单活性成分 24h 累计暴露汇总（含复方拆解）。
 */
data class MoietyCumulativeSummary(
    val moietyId: String,
    val moietyNameZh: String,
    val cumulative24hMg: Double,
    val maxDailyDoseMgRef: Double? = null,
    val exceedsDailyLimit: Boolean = false,
    val moietyNameEn: String? = null
) {
    fun localizedMoietyName(isZh: Boolean): String =
        if (isZh) moietyNameZh else moietyNameEn?.takeIf { it.isNotBlank() } ?: moietyNameZh
}

/**
 * 核对抽屉使用的临床安全守卫与相互作用综合参考结果（严格非指令，不阻断用户操作）。
 */
data class MemorySafetyGuardSummary(
    val formulationId: String,
    val formulationNameZh: String,
    val minIntervalHoursRef: Double?,
    val safetyReport: ClinicalSafetyGuardReport,
    val interactionReport: InteractionEvaluationReport,
    val moietySummaries: List<MoietyCumulativeSummary>,
    val hasAnyWarning: Boolean
)

/**
 * 临床安全守卫桥接器：
 * 在用户打开核对抽屉进行迟服/存疑评估时，读取近 24h（及更长 minIntervalHours 覆盖窗口）的
 * [Ingestion] 记录，通过 [ClinicalDrugCatalogReader] 还原完整 [ClinicalFormulationDetailDto]，
 * 并直接调用全 App 唯一药理安全真源 [ClinicalInteractionAndSafetyEngine] 输出 24h 同活性成分
 * （含复方拆解）累计暴露、最短间隔守卫与相互作用参考。
 */
@Singleton
class MemorySafetyGuardHelper private constructor(
    private val routineDao: RoutineDao,
    private val experienceDao: ExperienceDao?,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val clock: Clock
) {

    @Inject
    constructor(
        routineDao: RoutineDao,
        experienceDao: ExperienceDao,
        catalogReader: ClinicalDrugCatalogReader
    ) : this(routineDao, experienceDao, catalogReader, Clock.systemDefaultZone())

    /**
     * 供纯 JVM 单元测试使用的构造函数（可省略 ExperienceDao 并注入确定性 Clock）。
     */
    constructor(
        routineDao: RoutineDao,
        catalogReader: ClinicalDrugCatalogReader,
        experienceDao: ExperienceDao? = null,
        clock: Clock = Clock.systemDefaultZone()
    ) : this(routineDao, experienceDao, catalogReader, clock)

    /**
     * 评估一次待核对/补服给药的 24h 累计暴露、最短给药间隔与相互作用参考。
     * 当临床库未收录对应制剂时返回 null，调用方可优雅回退至计划级时间参考。
     */
    suspend fun evaluateForPendingDose(
        profileId: String,
        formulationId: String?,
        substanceName: String,
        candidateDoseValue: Double? = null,
        candidateUnits: String? = null,
        actionTime: Instant = clock.instant(),
        excludeIngestionId: Int? = null
    ): MemorySafetyGuardSummary? {
        val candidateDetail = resolveFormulationDetail(
            formulationId = formulationId,
            substanceName = substanceName
        ) ?: return null

        val minIntervalHours = candidateDetail.formulation.minIntervalHours
            ?.takeIf { it.isFinite() && it > 0.0 }
        val lookbackHours = maxOf(
            DEFAULT_WINDOW_HOURS,
            minIntervalHours?.let { ceil(it).toLong() + 1L } ?: DEFAULT_WINDOW_HOURS
        )
        val fromInstant = actionTime.minus(lookbackHours, ChronoUnit.HOURS)
        val toInstant = actionTime.plus(DEFAULT_WINDOW_HOURS, ChronoUnit.HOURS)

        val recentIngestions = loadRecentConfirmedIngestions(
            profileId = profileId,
            fromInstant = fromInstant,
            toInstant = toInstant,
            excludeIngestionId = excludeIngestionId
        )

        val detailCache = HashMap<String, ClinicalFormulationDetailDto?>()
        val anchorMillis = actionTime.toEpochMilli()

        val (candMultiplier, candFallbackMg) = resolveDoseMultiplierAndFallback(
            detail = candidateDetail,
            doseValue = candidateDoseValue,
            units = candidateUnits
        )
        val candidateRecord = HistoricalExposureRecord(
            formulationDetail = candidateDetail,
            timeHours = 0.0,
            doseMultiplier = candMultiplier,
            fallbackDoseMg = candFallbackMg
        )

        val historyRecords = ArrayList<HistoricalExposureRecord>(recentIngestions.size)
        val interactionMoieties = LinkedHashMap<String, ActiveMoietyDto>()
        val prodrugMoietyIds = HashSet<String>()
        val routesByMoiety = HashMap<String, MutableSet<String>>()

        fun collectMoietiesFrom(detail: ClinicalFormulationDetailDto) {
            val routeNorm = detail.formulation.route.trim().uppercase(Locale.ROOT)
            detail.moieties.forEach { moiety ->
                interactionMoieties.putIfAbsent(moiety.moietyId, moiety)
                if (routeNorm.isNotEmpty()) {
                    routesByMoiety.getOrPut(moiety.moietyId) { LinkedHashSet() } += routeNorm
                }
            }
            if (routeNorm.isNotEmpty()) {
                detail.components.forEach { comp ->
                    routesByMoiety.getOrPut(comp.moietyId) { LinkedHashSet() } += routeNorm
                }
            }
            if (detail.formulation.pkRole == ClinicalPkRole.PRODRUG) {
                detail.components.forEach { prodrugMoietyIds += it.moietyId }
                detail.moieties.forEach { prodrugMoietyIds += it.moietyId }
            }
        }
        collectMoietiesFrom(candidateDetail)

        for (ingestion in recentIngestions) {
            val cacheKey = ingestion.formulationId?.takeIf(String::isNotBlank)
                ?: "legacy:${ingestion.substanceName.trim().lowercase(Locale.ROOT)}"
            val detail = detailCache.getOrPut(cacheKey) {
                resolveFormulationDetail(
                    formulationId = ingestion.formulationId,
                    substanceName = ingestion.substanceName
                )
            } ?: continue

            val deltaHours = (ingestion.time.toEpochMilli() - anchorMillis).toDouble() / MILLIS_PER_HOUR
            val (mult, fallbackMg) = resolveDoseMultiplierAndFallback(
                detail = detail,
                doseValue = ingestion.dose,
                units = ingestion.units
            )
            historyRecords += HistoricalExposureRecord(
                formulationDetail = detail,
                timeHours = deltaHours,
                doseMultiplier = mult,
                fallbackDoseMg = fallbackMg
            )

            // 仅将 24h 窗口内并发成分纳入相互作用评估
            if (kotlin.math.abs(deltaHours) <= DEFAULT_WINDOW_HOURS.toDouble()) {
                collectMoietiesFrom(detail)
            }
        }

        val externalDailyLimitsByMoiety = HashMap<String, Double>()
        for (moiety in interactionMoieties.values) {
            val hits = catalogReader.searchFormulations(moiety.canonicalNameZh, limit = 10)
            for (f in hits) {
                val daily = f.maxDailyDoseMg?.takeIf { it.isFinite() && it > 0.0 } ?: continue
                if (!f.isCompound) {
                    val detail = catalogReader.getFormulationDetail(f.formulationId)
                    val isMatchingSingleMoiety = detail != null &&
                        detail.components.size <= 1 &&
                        detail.components.any { it.moietyId == moiety.moietyId }
                    if (isMatchingSingleMoiety) {
                        val prev = externalDailyLimitsByMoiety[moiety.moietyId]
                        if (prev == null || daily < prev) {
                            externalDailyLimitsByMoiety[moiety.moietyId] = daily
                        }
                    }
                }
            }
        }

        val safetyReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = candidateRecord,
            recentHistory = historyRecords,
            knownDailyLimitsByMoiety = externalDailyLimitsByMoiety
        )

        val uniqueMoieties = interactionMoieties.values.toList()
        val interactionReport = if (uniqueMoieties.size >= 2) {
            val moietyIds = uniqueMoieties.map { it.moietyId }.toSet()
            val pharmaClasses = LinkedHashSet<String>()
            val cypSubstrates = LinkedHashSet<String>()
            for (moiety in uniqueMoieties) {
                pharmaClasses += ClinicalInteractionAndSafetyEngine.parsePharmaClasses(moiety)
                cypSubstrates += ClinicalInteractionAndSafetyEngine.parseCyp450Profile(moiety)
                    .substrates
                    .map { it.trim().uppercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
            }
            val rules = catalogReader.findInteractionRules(
                moietyIds = moietyIds,
                pharmaClassCodes = pharmaClasses,
                cypSubstrateEnzymes = cypSubstrates
            )
            ClinicalInteractionAndSafetyEngine.evaluateInteractions(
                activeMoieties = uniqueMoieties,
                rules = rules,
                prodrugMoietyIds = prodrugMoietyIds,
                routesByMoiety = routesByMoiety
            )
        } else {
            InteractionEvaluationReport(
                findings = emptyList(),
                kineticModifiersByMoiety = emptyMap(),
                parseWarnings = emptyList()
            )
        }

        val exceededDailyMoietyIds = safetyReport.alerts
            .filter { it.flagType == SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED }
            .mapNotNull { it.moietyId }
            .toSet()

        val dailyLimitByMoiety = HashMap<String, Double>()
        for (alert in safetyReport.alerts) {
            if (alert.moietyId != null && alert.referenceLimit > 0.0 &&
                (alert.flagType == SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED ||
                    alert.flagType == SafetyGuardFlagType.DUPLICATE_ACTIVE_MOIETY)
            ) {
                dailyLimitByMoiety.putIfAbsent(alert.moietyId, alert.referenceLimit)
            }
        }
        val primaryCandMoietyId = candidateDetail.components.minByOrNull { it.sortOrder }?.moietyId
            ?: candidateDetail.moieties.firstOrNull()?.moietyId
        if (primaryCandMoietyId != null && !candidateDetail.formulation.isCompound) {
            candidateDetail.formulation.maxDailyDoseMg?.takeIf { it.isFinite() && it > 0.0 }?.let {
                dailyLimitByMoiety.putIfAbsent(primaryCandMoietyId, it)
            }
        }
        externalDailyLimitsByMoiety.forEach { (moietyId, limit) ->
            dailyLimitByMoiety.putIfAbsent(moietyId, limit)
        }

        val moietySummaries = safetyReport.cumulative24hMgByMoiety.map { (moietyId, totalMg) ->
            val moietyObj = interactionMoieties[moietyId]
                ?: candidateDetail.moieties.firstOrNull { it.moietyId == moietyId }
            val nameZh = moietyObj?.canonicalNameZh ?: moietyId
            MoietyCumulativeSummary(
                moietyId = moietyId,
                moietyNameZh = nameZh,
                cumulative24hMg = totalMg,
                maxDailyDoseMgRef = dailyLimitByMoiety[moietyId],
                exceedsDailyLimit = moietyId in exceededDailyMoietyIds,
                moietyNameEn = moietyObj?.canonicalNameEn
            )
        }

        val hasAnyWarning = safetyReport.hasAnyAlert || interactionReport.findings.isNotEmpty()

        return MemorySafetyGuardSummary(
            formulationId = candidateDetail.formulation.formulationId,
            formulationNameZh = candidateDetail.formulation.genericNameZh,
            minIntervalHoursRef = minIntervalHours,
            safetyReport = safetyReport,
            interactionReport = interactionReport,
            moietySummaries = moietySummaries,
            hasAnyWarning = hasAnyWarning
        )
    }

    private suspend fun loadRecentConfirmedIngestions(
        profileId: String,
        fromInstant: Instant,
        toInstant: Instant,
        excludeIngestionId: Int?
    ): List<Ingestion> {
        val mergedById = LinkedHashMap<Int, Ingestion>()
        val withoutId = ArrayList<Ingestion>()

        fun accept(ingestion: Ingestion) {
            if (ingestion.profileId != profileId) return
            if (!ingestion.isConfirmed) return
            if (excludeIngestionId != null && ingestion.id == excludeIngestionId) return
            if (ingestion.id > 0) {
                mergedById.putIfAbsent(ingestion.id, ingestion)
            } else {
                withoutId += ingestion
            }
        }

        experienceDao?.getIngestionsWithCompanions(fromInstant, toInstant)?.forEach { item ->
            accept(item.ingestion)
        }
        routineDao.getRoutineIngestionsBetween(fromInstant, toInstant).forEach { ingestion ->
            accept(ingestion)
        }

        return mergedById.values.toList() + withoutId
    }

    private suspend fun resolveFormulationDetail(
        formulationId: String?,
        substanceName: String
    ): ClinicalFormulationDetailDto? {
        if (!formulationId.isNullOrBlank()) {
            catalogReader.getFormulationDetail(formulationId)?.let { return it }
        }
        if (substanceName.isNotBlank()) {
            val resolved = catalogReader.resolveLegacySubstanceName(substanceName)
            if (resolved != null) {
                return catalogReader.getFormulationDetail(resolved.formulationId)
            }
        }
        return null
    }

    private fun resolveDoseMultiplierAndFallback(
        detail: ClinicalFormulationDetailDto,
        doseValue: Double?,
        units: String?
    ): Pair<Double, Double> {
        val validDose = doseValue?.takeIf { it.isFinite() && it > 0.0 }
        val normalizedUnit = units?.trim()?.lowercase(Locale.ROOT)
        val unitCode = normalizedUnit?.let { UnitAndProfileLocalization.normalizeUnitCode(it).lowercase(Locale.ROOT) }

        val doseMg = if (validDose != null && normalizedUnit != null) {
            convertMassUnitToMg(validDose, normalizedUnit)
        } else {
            null
        }

        // 显式拦截液体体积单位（mL / L）：优先按浓度元数据精确换算毫克，无浓度元数据则安全置 0.0，
        // 严禁将 "5 mL" 当作 "5" 整瓶/整支乘以总毫克数放大 10~100 倍暴露。
        val resolvedLiquidDoseMg: Double? = if (validDose != null && (unitCode == "ml" || unitCode == "l")) {
            val doseMl = if (unitCode == "l") validDose * 1000.0 else validDose
            val mgPerMl = resolveLiquidConcentrationMgPerMl(detail)
            if (mgPerMl != null && mgPerMl.isFinite() && mgPerMl > 0.0) {
                doseMl * mgPerMl
            } else {
                return 0.0 to 0.0
            }
        } else {
            null
        }

        val effectiveDoseMg = doseMg ?: resolvedLiquidDoseMg

        if (detail.components.isEmpty()) {
            val fallbackMg = effectiveDoseMg ?: validDose ?: 0.0
            return 1.0 to fallbackMg
        }

        if (effectiveDoseMg != null) {
            val primaryComp = detail.components.minByOrNull { it.sortOrder }
            val primaryCompMg = primaryComp?.let { comp ->
                comp.strengthMgEquivalent?.takeIf { it.isFinite() && it > 0.0 }
                    ?: comp.strengthValue?.takeIf { it.isFinite() && it > 0.0 }?.let { sv ->
                        comp.strengthUnit?.trim()?.lowercase(Locale.ROOT)?.let { su ->
                            convertMassUnitToMg(sv, su)
                        }
                    }
            }
            val multiplier = if (primaryCompMg != null && primaryCompMg > 0.0) {
                effectiveDoseMg / primaryCompMg
            } else {
                1.0
            }
            return multiplier to effectiveDoseMg
        }

        // 计数单位（片/粒/袋等）或未填写单位时直接作为制剂份数乘子（未填则默认 1 份）
        val countMultiplier = validDose ?: 1.0
        return countMultiplier to 0.0
    }

    private fun resolveLiquidConcentrationMgPerMl(detail: ClinicalFormulationDetailDto): Double? {
        // 1. 优先从主组分的浓度单位提取（如 strengthValue=100, strengthUnit="mg/5ml" 或 "mg/ml"）
        val primaryComp = detail.components.minByOrNull { it.sortOrder }
        if (primaryComp != null) {
            val sv = primaryComp.strengthValue?.takeIf { it.isFinite() && it > 0.0 }
            val su = primaryComp.strengthUnit?.trim()?.lowercase(Locale.ROOT)
            if (sv != null && !su.isNullOrEmpty()) {
                parseConcentrationUnitMgPerMl(sv, su)?.let { return it }
            }
        }

        // 2. 从关联 L3 品种规格标签提取（如 "100ml:2g" / "10ml:100mg" / "100mg/5ml"），仅当所有可解析规格浓度一致时采信
        val parsedConcs = detail.variants.mapNotNull { variant ->
            parseSpecLabelConcentrationMgPerMl(variant.specLabelZh)
                ?: variant.specLabelEn?.let { parseSpecLabelConcentrationMgPerMl(it) }
        }
        if (parsedConcs.isNotEmpty()) {
            val first = parsedConcs.first()
            val allConsistent = parsedConcs.all { c ->
                kotlin.math.abs(c - first) <= first * 0.02
            }
            if (allConsistent) {
                return first
            }
        }
        return null
    }

    private fun parseConcentrationUnitMgPerMl(strengthValue: Double, rawUnit: String): Double? {
        val compact = rawUnit.trim().lowercase(Locale.ROOT).replace(" ", "")
        if (compact == "%" || compact == "%w/v" || compact == "w/v%" || compact == "%(w/v)") {
            // 药典通用 w/v 百分比浓度：1% = 1 g / 100 mL = 10 mg / mL
            return (strengthValue * 10.0).takeIf { it.isFinite() && it > 0.0 }
        }
        val m = CONC_UNIT_REGEX.matchEntire(compact) ?: return null
        val massUnit = m.groupValues[1]
        val denomVal = m.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val volUnit = m.groupValues[3]
        val massMg = convertMassUnitToMg(strengthValue, massUnit) ?: return null
        val volMl = convertVolumeUnitToMl(denomVal, volUnit) ?: return null
        return (massMg / volMl).takeIf { it.isFinite() && it > 0.0 }
    }

    private fun parseSpecLabelConcentrationMgPerMl(specLabel: String): Double? {
        val text = specLabel.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return null
        VOL_COLON_MASS_REGEX.find(text)?.let { m ->
            val vol = m.groupValues[1].toDoubleOrNull() ?: return@let
            val volUnit = m.groupValues[2]
            val mass = m.groupValues[3].toDoubleOrNull() ?: return@let
            val massUnit = m.groupValues[4]
            val volMl = convertVolumeUnitToMl(vol, volUnit) ?: return@let
            val massMg = convertMassUnitToMg(mass, massUnit) ?: return@let
            if (volMl > 0.0 && massMg > 0.0) return massMg / volMl
        }
        MASS_SLASH_VOL_REGEX.find(text)?.let { m ->
            val mass = m.groupValues[1].toDoubleOrNull() ?: return@let
            val massUnit = m.groupValues[2]
            val vol = m.groupValues[3].toDoubleOrNull() ?: 1.0
            val volUnit = m.groupValues[4]
            val volMl = convertVolumeUnitToMl(vol, volUnit) ?: return@let
            val massMg = convertMassUnitToMg(mass, massUnit) ?: return@let
            if (volMl > 0.0 && massMg > 0.0) return massMg / volMl
        }
        PERCENT_WV_REGEX.find(text)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return@let
            if (pct.isFinite() && pct > 0.0) return pct * 10.0
        }
        return null
    }

    private fun convertVolumeUnitToMl(value: Double, rawUnit: String): Double? {
        if (!value.isFinite() || value <= 0.0) return null
        return when (rawUnit.trim().lowercase(Locale.ROOT)) {
            "ml", "毫升" -> value
            "l", "升" -> value * 1000.0
            else -> null
        }
    }

    private fun convertMassUnitToMg(value: Double, normalizedUnit: String): Double? {
        return when (normalizedUnit.trim().lowercase(Locale.ROOT)) {
            "mg", "毫克" -> value
            "g", "克" -> value * 1000.0
            "mcg", "ug", "μg", "\u00B5g", "微克" -> value / 1000.0
            else -> when (UnitAndProfileLocalization.normalizeUnitCode(normalizedUnit).lowercase(Locale.ROOT)) {
                "mg" -> value
                "g" -> value * 1000.0
                "mcg" -> value / 1000.0
                else -> null
            }
        }
    }

    companion object {
        private const val DEFAULT_WINDOW_HOURS: Long = 24L
        private const val MILLIS_PER_HOUR: Double = 3_600_000.0
        private const val MASS_UNIT_PATTERN = "(?:mg|g|mcg|ug|μg|\u00B5g|毫克|微克|克)"
        private const val VOL_UNIT_PATTERN = "(?:ml|l|毫升|升)"
        private val CONC_UNIT_REGEX = Regex("""^($MASS_UNIT_PATTERN)/(\d+(?:\.\d+)?)?($VOL_UNIT_PATTERN)$""")
        private val VOL_COLON_MASS_REGEX = Regex("""(\d+(?:\.\d+)?)\s*($VOL_UNIT_PATTERN)\s*[:：]\s*(\d+(?:\.\d+)?)\s*($MASS_UNIT_PATTERN)""")
        private val MASS_SLASH_VOL_REGEX = Regex("""(\d+(?:\.\d+)?)\s*($MASS_UNIT_PATTERN)\s*[/／:：]\s*(\d+(?:\.\d+)?)?\s*($VOL_UNIT_PATTERN)""")
        private val PERCENT_WV_REGEX = Regex("""(?<![A-Za-z0-9.])(\d+(?:\.\d+)?)\s*%(?:\s*\(?w/v\)?)?""")
    }
}
