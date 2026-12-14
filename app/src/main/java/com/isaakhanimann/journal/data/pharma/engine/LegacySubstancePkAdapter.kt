package com.isaakhanimann.journal.data.pharma.engine

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.classes.ActiveMetabolite
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.roa.DurationRange
import com.isaakhanimann.journal.data.substances.classes.roa.DurationUnits
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDuration
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * 参数来源置信度标注（严格区分权威临床分片库与存量旧药典兼容口径，绝不混为一谈）。
 */
enum class PkParameterProvenance {
    AUTHORITATIVE_FORMULATION_DB,
    LEGACY_SUBSTANCE_PK,
    DERIVED_FROM_LEGACY_DURATION
}

/**
 * 剂量单位换算结果类型：
 * - [EXACT_MG]：标准质量单位（µg/mg/g）或复合倍数单位（如实机 `"100mg"` -> `× 100 mg`）；
 * - [RELATIVE_NON_MASS]：非质量单位（如 `"mL"`、`"片"`），以原始数值作为相对剂量权重参与归一化曲线；
 * - [FALLBACK_UNIT]：缺失剂量时的单位权重兜底。
 */
enum class DoseUnitConversionKind {
    EXACT_MG,
    RELATIVE_NON_MASS,
    FALLBACK_UNIT
}

data class AdaptedClinicalDoseEvent(
    val event: ClinicalDoseEvent,
    val conversionKind: DoseUnitConversionKind,
    val originalDose: Double?,
    val originalUnits: String?
)

data class AdaptedLegacyPkBundle(
    val moiety: ActiveMoietyDto,
    val formulation: ClinicalFormulationDto,
    val activeMetabolites: List<ActiveMetaboliteDto>,
    val provenance: PkParameterProvenance,
    val methodology: PkModelMethodology = when (provenance) {
        PkParameterProvenance.AUTHORITATIVE_FORMULATION_DB -> PkModelMethodology.CLINICAL_COMPARTMENT_V2
        PkParameterProvenance.LEGACY_SUBSTANCE_PK -> PkModelMethodology.LEGACY_EQUIVALENT_V1
        PkParameterProvenance.DERIVED_FROM_LEGACY_DURATION -> PkModelMethodology.LEGACY_DURATION_FALLBACK
    }
)

/**
 * 存量旧药典（Substances.json）兼容转换器：
 *
 * 1. 老物质保留旧版等效暴露口径（[PkModelMethodology.LEGACY_EQUIVALENT_V1] / [PkModelMethodology.LEGACY_DURATION_FALLBACK]），
 *    避免多代谢物与跨日曲线相对既有版本发生认知跳变；
 * 2. 完整桥接 CYP450 酶谱、药理分类、零级消除、不可逆药效学、前药/毒性代谢物分类、复合剂量单位（如 `"100mg"`）
 *    与持续给药区间（`endTime`），确保老物质在 s0 引擎与相互作用引擎下均可零失真运行；
 * 3. 后续新增临床药物不再走本兼容转换器，统一直接采用 L1-L4 临床分片库与 [PkModelMethodology.CLINICAL_COMPARTMENT_V2]。
 */
object LegacySubstancePkAdapter {

    private val json = Json { encodeDefaults = false }
    private val COMPOUND_MASS_UNIT_REGEX = Regex(
        """^(\d+(?:\.\d+)?)\s*(ug|µg|μg|mcg|mg|g)$""",
        RegexOption.IGNORE_CASE
    )

    private val TOXIC_ONLY_METABOLITE_KEYWORDS = listOf(
        "无中枢镇静收益",
        "几乎无镇痛益处",
        "致癌毒性",
        "心源性猝死",
        "心肌钠通道阻塞",
        "no central sedative benefit",
        "negligible analgesic benefit",
        "carcinogenic",
        "sudden cardiac death",
        "cardiac sodium channel block",
        "toxic metabolite only",
        "neurotoxic only",
        "cardiotoxic only",
    )

    private val DEPOT_ELIGIBLE_ROUTES = setOf(
        AdministrationRoute.INTRAMUSCULAR,
        AdministrationRoute.SUBCUTANEOUS,
        AdministrationRoute.TRANSDERMAL
    )

    fun adapt(
        substance: Substance,
        route: AdministrationRoute,
        customHalfLifeHours: Double? = null,
        customTmaxHours: Double? = null,
        customBioavailabilityFraction: Double? = null,
        customWashoutHours: Double? = null,
        customPkRole: String? = null
    ): AdaptedLegacyPkBundle {
        val roa: Roa? = substance.getRoa(route)
        val pk: Pharmacokinetics? = substance.pharmacokinetics
        val normKey = normalizeId(substance.name)
        val routeKey = route.name.lowercase(Locale.ROOT)
        val moietyId = "legacy:moiety:$normKey"
        val formulationId = "legacy:formulation:$normKey:$routeKey"

        val rawPkRole = customPkRole?.trim()?.takeIf { it.isNotEmpty() } ?: pk?.pkRole
        val pkRole = resolveClinicalPkRole(rawPkRole, substance.name, route)
        val releaseMechanism = resolveReleaseMechanism(pkRole, route)

        val explicitHalfLife = resolveParentHalfLifeHours(
            pk = pk,
            route = route,
            customHalfLifeHours = customHalfLifeHours,
            rawPkRole = rawPkRole
        )
        val durationDerivedHalfLife = if (explicitHalfLife == null) {
            deriveHalfLifeFromLegacyDuration(roa?.roaDuration)
        } else {
            null
        }
        val resolvedHalfLife = explicitHalfLife ?: durationDerivedHalfLife ?: 4.0

        val explicitTmax = customTmaxHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: pk?.resolveTMaxHoursForRoute(route, roa)?.takeIf { it > 0.0 && it.isFinite() }
        val durationDerivedTmax = if (explicitTmax == null) {
            deriveTmaxFromLegacyDuration(roa?.roaDuration)
        } else {
            null
        }
        val resolvedTmax = explicitTmax ?: durationDerivedTmax ?: 1.5

        val resolvedBio = customBioavailabilityFraction?.takeIf { it > 0.0 && it <= 1.0 }
            ?: pk?.resolveBioavailabilityFraction(route, roa)
            ?: defaultRouteBioavailability(route)

        val provenance = when {
            explicitHalfLife != null -> PkParameterProvenance.LEGACY_SUBSTANCE_PK
            else -> PkParameterProvenance.DERIVED_FROM_LEGACY_DURATION
        }
        val methodology = when (provenance) {
            PkParameterProvenance.LEGACY_SUBSTANCE_PK -> PkModelMethodology.LEGACY_EQUIVALENT_V1
            PkParameterProvenance.DERIVED_FROM_LEGACY_DURATION -> PkModelMethodology.LEGACY_DURATION_FALLBACK
            PkParameterProvenance.AUTHORITATIVE_FORMULATION_DB -> PkModelMethodology.CLINICAL_COMPARTMENT_V2
        }

        val resolvedWashout = customWashoutHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: pk?.resolvedWashoutHours

        val displayNameZh = resolveDisplayNameZh(substance)
        val structuredCyp = EnzymaticDdiModifier.extractStructuredCypProfile(substance)
        val cypProfile = Cyp450Profile(
            substrates = structuredCyp.substrates,
            strongInhibitors = structuredCyp.strongInhibitors,
            moderateInhibitors = structuredCyp.moderateInhibitors,
            strongInducers = structuredCyp.strongInducers,
            moderateInducers = structuredCyp.moderateInducers
        )
        val cypProfileJson = if (
            cypProfile.substrates.isEmpty() &&
            cypProfile.strongInhibitors.isEmpty() &&
            cypProfile.moderateInhibitors.isEmpty() &&
            cypProfile.strongInducers.isEmpty() &&
            cypProfile.moderateInducers.isEmpty()
        ) {
            "{}"
        } else {
            json.encodeToString(cypProfile)
        }

        val pharmaClasses = substance.categories
            .map { it.trim().uppercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
        val pharmaClassesJson = if (pharmaClasses.isEmpty()) "[]" else json.encodeToString(pharmaClasses)

        val moiety = ActiveMoietyDto(
            moietyId = moietyId,
            canonicalNameZh = displayNameZh,
            canonicalNameEn = substance.name,
            pharmaClassCodesJson = pharmaClassesJson,
            cyp450ProfileJson = cypProfileJson,
            referenceHalfLifeHours = resolvedHalfLife,
            defaultWashoutHours = resolvedWashout
        )

        val formulation = ClinicalFormulationDto(
            formulationId = formulationId,
            genericNameZh = displayNameZh,
            genericNameEn = substance.name,
            dosageForm = route.name,
            releaseMechanism = releaseMechanism,
            route = route.name,
            isCompound = false,
            compartmentCount = 1,
            halfLifeHours = resolvedHalfLife,
            tmaxHours = resolvedTmax,
            lagTimeHours = 0.0,
            releaseDurationHours = if (releaseMechanism == ReleaseMechanism.ER) {
                (resolvedTmax * 1.5).coerceIn(4.0, 12.0)
            } else {
                0.0
            },
            bioavailabilityFraction = resolvedBio,
            pkRole = pkRole
        )

        val metabolites = pk?.activeMetabolites.orEmpty()
            .filter { it.halfLifeHours != null && it.halfLifeHours > 0.0 && it.halfLifeHours.isFinite() }
            .mapIndexed { idx, m ->
                val role = classifyMetaboliteRole(m, pkRole)
                ActiveMetaboliteDto(
                    metaboliteId = "legacy:met:$normKey:$idx",
                    parentMoietyId = moietyId,
                    nameZh = m.name,
                    nameEn = m.name,
                    pathwayEnzyme = m.pathway,
                    // 老物质走 LEGACY_EQUIVALENT_V1 独立等效卷积口径，formationFraction 固定 1.0 绝不与 exposureRatio 双重相乘
                    formationFraction = 1.0,
                    halfLifeHours = m.halfLifeHours!!,
                    tmaxHours = m.tMaxHours?.takeIf { it > 0.0 && it.isFinite() },
                    exposureRatio = (m.exposureRatio ?: 0.5).coerceIn(0.01, 25.0),
                    potencyWeight = 1.0,
                    pharmacologicalRole = role
                )
            }

        return AdaptedLegacyPkBundle(
            moiety = moiety,
            formulation = formulation,
            activeMetabolites = metabolites,
            provenance = provenance,
            methodology = methodology
        )
    }

    /**
     * 解析实机记录剂量到 mg：
     * - 支持标准质量单位 `ug/µg/μg/mcg`、`mg`、`g`；
     * - 支持复合倍数单位（如雷电实机中的 `"100mg"`、`6 × 100mg = 600mg`，或 `"0.5g"` -> `500mg`）；
     * - 对 `mL`、`片`、`粒` 等非质量单位返回 `null`，由调用方按 [DoseUnitConversionKind.RELATIVE_NON_MASS] 处理。
     */
    fun parseDoseToMg(dose: Double?, units: String?): Double? {
        val value = dose?.takeIf { it > 0.0 && it.isFinite() } ?: return null
        val trimmed = units?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = trimmed.lowercase(Locale.ROOT)
        when (lower) {
            "ug", "µg", "μg", "mcg" -> return value * 0.001
            "mg" -> return value
            "g" -> return value * 1000.0
        }
        val compound = COMPOUND_MASS_UNIT_REGEX.matchEntire(trimmed)
        if (compound != null) {
            val multiplier = compound.groupValues[1].toDoubleOrNull()
            val baseUnit = compound.groupValues[2].lowercase(Locale.ROOT)
            if (multiplier != null && multiplier > 0.0 && multiplier.isFinite()) {
                val factor = when (baseUnit) {
                    "ug", "µg", "μg", "mcg" -> 0.001
                    "mg" -> 1.0
                    "g" -> 1000.0
                    else -> return null
                }
                return value * multiplier * factor
            }
        }
        return null
    }

    /**
     * 将旧版实机单次给药记录（含 `endTime` 持续区间与非标剂量单位）转换为 s0 [ClinicalDoseEvent]。
     */
    fun adaptDoseEvent(
        timeHours: Double,
        endTimeHours: Double? = null,
        dose: Double?,
        units: String?,
        fallbackRelativeDose: Double = 1.0
    ): AdaptedClinicalDoseEvent {
        val duration = endTimeHours
            ?.takeIf { it.isFinite() && it > timeHours }
            ?.let { it - timeHours }
            ?: 0.0
        val exactMg = parseDoseToMg(dose, units)
        if (exactMg != null) {
            return AdaptedClinicalDoseEvent(
                event = ClinicalDoseEvent(
                    timeHours = timeHours,
                    doseMg = exactMg,
                    infusionDurationHours = duration
                ),
                conversionKind = DoseUnitConversionKind.EXACT_MG,
                originalDose = dose,
                originalUnits = units
            )
        }
        val positiveRaw = dose?.takeIf { it > 0.0 && it.isFinite() }
        if (positiveRaw != null) {
            return AdaptedClinicalDoseEvent(
                event = ClinicalDoseEvent(
                    timeHours = timeHours,
                    doseMg = positiveRaw,
                    infusionDurationHours = duration
                ),
                conversionKind = DoseUnitConversionKind.RELATIVE_NON_MASS,
                originalDose = dose,
                originalUnits = units
            )
        }
        return AdaptedClinicalDoseEvent(
            event = ClinicalDoseEvent(
                timeHours = timeHours,
                doseMg = fallbackRelativeDose.coerceAtLeast(1e-6),
                infusionDurationHours = duration
            ),
            conversionKind = DoseUnitConversionKind.FALLBACK_UNIT,
            originalDose = dose,
            originalUnits = units
        )
    }

    /**
     * 单向投影：将临床 PK 制剂参数投影为旧视图兼容的 [RoaDuration]（仅用于过渡期旧组件防空，不作真源）。
     */
    fun projectToLegacyDuration(formulation: ClinicalFormulationDto): RoaDuration? {
        val hl = formulation.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }?.toFloat() ?: return null
        val tMax = (formulation.tmaxHours?.takeIf { it > 0.0 && it.isFinite() } ?: 1.5).toFloat()
        val lag = formulation.lagTimeHours.coerceAtLeast(0.0).toFloat()
        val onsetMin = (lag + tMax * 0.15f).coerceIn(0.02f, 4.0f)
        val onsetMax = (lag + tMax * 0.35f).coerceIn(onsetMin + 0.05f, 6.0f)
        val comeupMin = (tMax * 0.45f).coerceIn(0.05f, 4.0f)
        val comeupMax = (tMax * 0.90f).coerceIn(comeupMin + 0.05f, 6.0f)
        val peakMin = (hl * 0.25f).coerceIn(0.5f, 8.0f)
        val peakMax = (hl * 0.55f).coerceIn(peakMin + 0.25f, 16.0f)
        val offsetMin = (hl * 0.50f).coerceIn(0.75f, 10.0f)
        val offsetMax = (hl * 1.20f).coerceIn(offsetMin + 0.5f, 20.0f)
        val totalMin = (onsetMin + comeupMin + peakMin + offsetMin).coerceIn(1.0f, 24.0f)
        val totalMax = (onsetMax + comeupMax + peakMax + offsetMax).coerceIn(totalMin + 0.5f, 48.0f)

        return RoaDuration(
            onset = DurationRange(onsetMin, onsetMax, DurationUnits.HOURS),
            comeup = DurationRange(comeupMin, comeupMax, DurationUnits.HOURS),
            peak = DurationRange(peakMin, peakMax, DurationUnits.HOURS),
            offset = DurationRange(offsetMin, offsetMax, DurationUnits.HOURS),
            total = DurationRange(totalMin, totalMax, DurationUnits.HOURS),
            afterglow = null
        )
    }

    private fun resolveClinicalPkRole(
        rawPkRole: String?,
        substanceName: String,
        route: AdministrationRoute
    ): ClinicalPkRole {
        val upper = rawPkRole?.trim()?.uppercase(Locale.ROOT)
        return when (upper) {
            "PRODRUG" -> ClinicalPkRole.PRODRUG
            "EXTENDED_RELEASE" -> ClinicalPkRole.EXTENDED_RELEASE
            "DEPOT_FLIP_FLOP" -> if (route in DEPOT_ELIGIBLE_ROUTES) {
                ClinicalPkRole.DEPOT_FLIP_FLOP
            } else {
                ClinicalPkRole.STANDARD
            }
            "IRREVERSIBLE_INHIBITOR", "IRREVERSIBLE_PD" -> ClinicalPkRole.IRREVERSIBLE_INHIBITOR
            "ZERO_ORDER" -> ClinicalPkRole.ZERO_ORDER
            else -> if (
                substanceName.equals("Alcohol", ignoreCase = true) ||
                substanceName.equals("Ethanol", ignoreCase = true)
            ) {
                ClinicalPkRole.ZERO_ORDER
            } else {
                ClinicalPkRole.STANDARD
            }
        }
    }

    private fun resolveReleaseMechanism(
        pkRole: ClinicalPkRole,
        route: AdministrationRoute
    ): ReleaseMechanism {
        return when {
            pkRole == ClinicalPkRole.EXTENDED_RELEASE && route == AdministrationRoute.ORAL -> ReleaseMechanism.ER
            pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP && route in DEPOT_ELIGIBLE_ROUTES -> ReleaseMechanism.DEPOT
            else -> ReleaseMechanism.IR
        }
    }

    private fun resolveParentHalfLifeHours(
        pk: Pharmacokinetics?,
        route: AdministrationRoute,
        customHalfLifeHours: Double?,
        rawPkRole: String?
    ): Double? {
        customHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }?.let { return it }
        if (pk == null) return null
        val baseHl = pk.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
        val effHl = pk.effectiveHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
        // 透皮贴剂等无代谢物但存在表观长半衰期（如 Fentanyl 透皮 20h vs 静脉/舌下 5h）时优先取表观半衰期
        if (route == AdministrationRoute.TRANSDERMAL &&
            pk.activeMetabolites.isEmpty() &&
            effHl != null &&
            (baseHl == null || effHl > baseHl)
        ) {
            return effHl
        }
        // Depot 药物走口服途径时（如戊酸雌二醇补佳乐口服 vs 肌注油剂 96h）避免误套肌注超长表观半衰期
        if (rawPkRole.equals("DEPOT_FLIP_FLOP", ignoreCase = true) &&
            route == AdministrationRoute.ORAL &&
            baseHl != null &&
            baseHl >= 48.0
        ) {
            val metHl = pk.activeMetabolites.firstOrNull()?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            if (metHl != null && metHl < baseHl) {
                return metHl
            }
        }
        return baseHl ?: effHl
    }

    private fun classifyMetaboliteRole(
        met: ActiveMetabolite,
        parentPkRole: ClinicalPkRole
    ): MetaboliteRole {
        val desc = met.pharmacologicalRole.orEmpty()
        val isToxicOnly = TOXIC_ONLY_METABOLITE_KEYWORDS.any { kw -> desc.contains(kw, ignoreCase = true) }
        if (isToxicOnly) {
            return MetaboliteRole.TOXIC_METABOLITE
        }
        if (desc.contains("PRODRUG", ignoreCase = true) || parentPkRole == ClinicalPkRole.PRODRUG) {
            return MetaboliteRole.PRODRUG_ACTIVE
        }
        return MetaboliteRole.ACTIVE_METABOLITE
    }

    private fun resolveDisplayNameZh(substance: Substance): String {
        val localized = runCatching {
            SubstanceLocalizationHelper.getSubstanceDisplayName(
                name = substance.name,
                commonNames = substance.commonNames
            )
        }.getOrNull()
        if (!localized.isNullOrBlank() && localized.any { it in '\u4e00'..'\u9fff' }) {
            return localized
        }
        return substance.commonNames.firstOrNull { alias ->
            alias.any { ch -> ch in '\u4e00'..'\u9fff' }
        } ?: localized?.takeIf { it.isNotBlank() } ?: substance.name
    }

    private fun deriveTmaxFromLegacyDuration(duration: RoaDuration?): Double? {
        if (duration == null) return null
        val onsetSec = duration.onset?.interpolateAtValueInSeconds(0.5f)?.toDouble() ?: 0.0
        val comeupSec = duration.comeup?.interpolateAtValueInSeconds(0.5f)?.toDouble() ?: 0.0
        val peakSec = duration.peak?.interpolateAtValueInSeconds(0.5f)?.toDouble() ?: 0.0
        val hours = when {
            onsetSec + comeupSec > 0.0 -> (onsetSec + comeupSec) / 3600.0
            peakSec > 0.0 -> (peakSec * 0.5) / 3600.0
            else -> return null
        }
        return hours.takeIf { it > 0.0 && it.isFinite() }?.coerceIn(0.05, 24.0)
    }

    private fun deriveHalfLifeFromLegacyDuration(duration: RoaDuration?): Double? {
        if (duration == null) return null
        val totalHours = duration.total?.interpolateAtValueInSeconds(0.5f)?.toDouble()?.div(3600.0)
        if (totalHours != null && totalHours > 0.0) {
            return (totalHours / 3.5).coerceIn(0.25, 168.0)
        }
        val offsetHours = duration.offset?.interpolateAtValueInSeconds(0.5f)?.toDouble()?.div(3600.0)
        if (offsetHours != null && offsetHours > 0.0) {
            return (offsetHours / 1.2).coerceIn(0.25, 168.0)
        }
        return null
    }

    private fun defaultRouteBioavailability(route: AdministrationRoute): Double {
        return when (route) {
            AdministrationRoute.INTRAVENOUS -> 1.0
            AdministrationRoute.INTRAMUSCULAR, AdministrationRoute.SUBCUTANEOUS -> 0.9
            AdministrationRoute.INHALED, AdministrationRoute.SMOKED -> 0.7
            AdministrationRoute.INSUFFLATED,
            AdministrationRoute.RECTAL,
            AdministrationRoute.SUBLINGUAL,
            AdministrationRoute.BUCCAL -> 0.65
            AdministrationRoute.ORAL, AdministrationRoute.TRANSDERMAL -> 0.55
        }
    }

    private fun normalizeId(name: String): String {
        return name.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]+"), "_")
    }
}
