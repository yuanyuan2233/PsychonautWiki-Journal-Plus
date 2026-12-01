package com.isaakhanimann.journal.data.pharma.engine

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.roa.DurationRange
import com.isaakhanimann.journal.data.substances.classes.roa.DurationUnits
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDuration
import java.util.Locale

/**
 * 参数来源置信度标注（严格区分权威 PK 实测与旧版五段式推导兜底，绝不混为一谈）。
 */
enum class PkParameterProvenance {
    AUTHORITATIVE_FORMULATION_DB,
    LEGACY_SUBSTANCE_PK,
    DERIVED_FROM_LEGACY_DURATION
}

data class AdaptedLegacyPkBundle(
    val moiety: ActiveMoietyDto,
    val formulation: ClinicalFormulationDto,
    val activeMetabolites: List<ActiveMetaboliteDto>,
    val provenance: PkParameterProvenance
)

/**
 * 旧版 PsychonautWiki 键值兼容转换器：
 *
 * 1. 彻底脱离把五段式（onset/comeup/peak/offset/afterglow）作为核心数据模型的历史包袱；
 * 2. 将旧版 [Substance] / [Roa] / [Pharmacokinetics] 统一归一化为标准 [ClinicalFormulationDto]
 *    + [ActiveMetaboliteDto] 输入给 [ClinicalPkSimulator]（底层由 LAPKB/pharmsol 求解）；
 * 3. 如个别老视图短期仍需读取 [RoaDuration]，提供单向投影函数 [projectToLegacyDuration]。
 */
object LegacySubstancePkAdapter {

    fun adapt(
        substance: Substance,
        route: AdministrationRoute,
        customHalfLifeHours: Double? = null,
        customTmaxHours: Double? = null,
        customBioavailabilityFraction: Double? = null
    ): AdaptedLegacyPkBundle {
        val roa: Roa? = substance.getRoa(route)
        val pk: Pharmacokinetics? = substance.pharmacokinetics
        val normKey = normalizeId(substance.name)
        val routeKey = route.name.lowercase(Locale.ROOT)
        val moietyId = "legacy:moiety:$normKey"
        val formulationId = "legacy:formulation:$normKey:$routeKey"

        val explicitHalfLife = customHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: pk?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: pk?.effectiveHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }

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

        val pkRole = when (pk?.pkRole?.uppercase(Locale.ROOT)) {
            "PRODRUG" -> ClinicalPkRole.PRODRUG
            "EXTENDED_RELEASE" -> ClinicalPkRole.EXTENDED_RELEASE
            "DEPOT_FLIP_FLOP" -> ClinicalPkRole.DEPOT_FLIP_FLOP
            "IRREVERSIBLE_INHIBITOR" -> ClinicalPkRole.IRREVERSIBLE_INHIBITOR
            else -> ClinicalPkRole.STANDARD
        }

        val releaseMechanism = when (pkRole) {
            ClinicalPkRole.EXTENDED_RELEASE -> ReleaseMechanism.ER
            ClinicalPkRole.DEPOT_FLIP_FLOP -> ReleaseMechanism.DEPOT
            else -> ReleaseMechanism.IR
        }

        val provenance = when {
            explicitHalfLife != null -> PkParameterProvenance.LEGACY_SUBSTANCE_PK
            else -> PkParameterProvenance.DERIVED_FROM_LEGACY_DURATION
        }

        val moiety = ActiveMoietyDto(
            moietyId = moietyId,
            canonicalNameZh = substance.name,
            canonicalNameEn = substance.name,
            referenceHalfLifeHours = resolvedHalfLife,
            defaultWashoutHours = pk?.resolvedWashoutHours
        )

        val formulation = ClinicalFormulationDto(
            formulationId = formulationId,
            genericNameZh = substance.name,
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
            .filter { it.halfLifeHours != null && it.halfLifeHours > 0.0 }
            .mapIndexed { idx, m ->
                ActiveMetaboliteDto(
                    metaboliteId = "legacy:met:$normKey:$idx",
                    parentMoietyId = moietyId,
                    nameZh = m.name,
                    nameEn = m.name,
                    pathwayEnzyme = m.pathway,
                    formationFraction = (m.exposureRatio ?: 0.5).coerceIn(0.05, 1.0),
                    halfLifeHours = m.halfLifeHours!!,
                    tmaxHours = m.tMaxHours,
                    exposureRatio = (m.exposureRatio ?: 1.0).coerceAtLeast(0.05),
                    pharmacologicalRole = if (m.pharmacologicalRole?.contains("PRODRUG", ignoreCase = true) == true) {
                        MetaboliteRole.PRODRUG_ACTIVE
                    } else {
                        MetaboliteRole.ACTIVE_METABOLITE
                    }
                )
            }

        return AdaptedLegacyPkBundle(
            moiety = moiety,
            formulation = formulation,
            activeMetabolites = metabolites,
            provenance = provenance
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
            // 约 3~4 个半衰期覆盖主观总药效窗口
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
