package com.isaakhanimann.journal.data.catalog

import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepositoryInterface
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import java.util.Locale
import kotlin.math.abs

data class FormulationReleaseOption(
    val formulationId: String,
    val releaseBucketKey: String,
    val releaseMechanism: ReleaseMechanism,
    val badgeLabel: String,
    val displayName: String,
    val pkHint: String?,
    val linkedSubstanceName: String?,
)

object FormulationBindingResolver {

    fun releaseBucketKey(
        releaseMechanism: ReleaseMechanism?,
        pkRole: ClinicalPkRole? = null,
    ): String {
        if (releaseMechanism == ReleaseMechanism.DEPOT || pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP) {
            return "DEPOT"
        }
        if (releaseMechanism == ReleaseMechanism.ER ||
            releaseMechanism == ReleaseMechanism.CR ||
            pkRole == ClinicalPkRole.EXTENDED_RELEASE
        ) {
            return "ER_CR"
        }
        return "IR"
    }

    fun releaseBucketKeyFromRaw(rawRelease: String?, rawPkRole: String? = null): String {
        val rm = rawRelease?.trim()?.uppercase(Locale.ROOT)
        val role = rawPkRole?.trim()?.uppercase(Locale.ROOT)
        if (rm == "DEPOT" || role == "DEPOT_FLIP_FLOP") return "DEPOT"
        if (rm == "ER" || rm == "CR" || role == "EXTENDED_RELEASE") return "ER_CR"
        return "IR"
    }

    suspend fun resolveBestFormulationId(
        substance: Substance?,
        dose: Double?,
        units: String?,
        route: AdministrationRoute?,
        catalogReader: ClinicalDrugCatalogReader,
    ): String? {
        if (substance == null) return null
        val fallbackId = substance.clinicalFormulationId?.takeIf { it.isNotBlank() }
        val moietyId = substance.clinicalMoietyId?.takeIf { it.isNotBlank() } ?: return fallbackId

        val candidates = runCatching { catalogReader.findFormulationsByMoietyId(moietyId) }
            .getOrDefault(emptyList())
        if (candidates.isEmpty()) return fallbackId

        val targetBucket = releaseBucketKeyFromRaw(
            rawRelease = substance.clinicalReleaseMechanism ?: substance.pharmacokinetics?.releaseMechanism,
            rawPkRole = substance.pharmacokinetics?.pkRole,
        )
        val sameBucket = candidates.filter {
            releaseBucketKey(it.releaseMechanism, it.pkRole) == targetBucket
        }.ifEmpty { candidates }

        val targetRouteName = route?.name?.uppercase(Locale.ROOT)
        val sameRoute = if (targetRouteName != null) {
            sameBucket.filter { matchesRoute(it.route, targetRouteName) }.ifEmpty { sameBucket }
        } else {
            sameBucket
        }

        val doseMg = toMgOrNull(dose, units)
        if (doseMg != null && sameRoute.size > 1) {
            var bestId: String? = null
            var bestDiff = Double.POSITIVE_INFINITY
            for (cand in sameRoute) {
                val detail = runCatching { catalogReader.getFormulationDetail(cand.formulationId) }.getOrNull()
                val strengthMg = detail?.components?.singleOrNull()?.let { comp ->
                    comp.strengthMgEquivalent ?: toMgOrNull(comp.strengthValue, comp.strengthUnit)
                } ?: continue
                val diff = abs(strengthMg - doseMg)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestId = cand.formulationId
                }
            }
            if (bestId != null && bestDiff <= maxOf(0.5, doseMg * 0.15)) {
                return bestId
            }
        }

        return sameRoute.firstOrNull { it.formulationId == fallbackId }?.formulationId
            ?: fallbackId
            ?: sameRoute.firstOrNull()?.formulationId
    }

    suspend fun loadReleaseOptionsForIngestion(
        substanceName: String,
        currentFormulationId: String?,
        substanceRepo: SubstanceRepositoryInterface,
        catalogReader: ClinicalDrugCatalogReader,
        route: AdministrationRoute? = null,
        isZh: Boolean = SubstanceLocalizationHelper.isChinese(),
    ): List<FormulationReleaseOption> {
        val currentDetail = currentFormulationId?.trim()?.takeIf { it.isNotEmpty() }?.let { fid ->
            runCatching { catalogReader.getFormulationDetail(fid) }.getOrNull()
        }
        val currentSub = substanceRepo.getSubstance(substanceName)
        val moietyId = currentDetail?.takeIf { !it.formulation.isCompound }?.let { detail ->
            detail.components.singleOrNull()?.moietyId ?: detail.moieties.singleOrNull()?.moietyId
        } ?: currentSub?.clinicalMoietyId
            ?: runCatching { catalogReader.resolveLegacySubstanceName(substanceName) }.getOrNull()?.let { f ->
                runCatching { catalogReader.getFormulationDetail(f.formulationId) }.getOrNull()
                    ?.takeIf { !it.formulation.isCompound }
                    ?.let { d -> d.components.singleOrNull()?.moietyId ?: d.moieties.singleOrNull()?.moietyId }
            }
            ?: return emptyList()

        val rawFormulations = runCatching { catalogReader.findFormulationsByMoietyId(moietyId) }
            .getOrDefault(emptyList())
        if (rawFormulations.isEmpty()) return emptyList()

        val targetRouteUpper = route?.name?.uppercase(Locale.ROOT)
        val allFormulations = if (targetRouteUpper != null) {
            rawFormulations.filter { matchesRoute(it.route, targetRouteUpper) }
        } else {
            rawFormulations
        }
        if (allFormulations.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<ClinicalFormulationDto>>()
        for (f in allFormulations) {
            val bucket = releaseBucketKey(f.releaseMechanism, f.pkRole)
            grouped.getOrPut(bucket) { ArrayList() }.add(f)
        }
        if (grouped.size < 2) return emptyList()

        val moietySubstances = substanceRepo.getAllSubstances().filter { it.clinicalMoietyId == moietyId }
        val orderedKeys = listOf("IR", "ER_CR", "DEPOT").filter { grouped.containsKey(it) }

        return orderedKeys.mapNotNull { bucketKey ->
            val items = grouped[bucketKey].orEmpty()
            val rep = items.firstOrNull { it.formulationId == currentFormulationId }
                ?: items.firstOrNull { !UnitAndProfileLocalization.isPlaceholderGenericName(it.genericNameZh) }
                ?: items.firstOrNull()
                ?: return@mapNotNull null

            val bucketSubstances = moietySubstances.filter { sub ->
                releaseBucketKeyFromRaw(
                    rawRelease = sub.clinicalReleaseMechanism ?: sub.pharmacokinetics?.releaseMechanism,
                    rawPkRole = sub.pharmacokinetics?.pkRole,
                ) == bucketKey
            }
            val linkedSub = (if (route != null) {
                bucketSubstances.firstOrNull { sub -> sub.getRoa(route) != null }
            } else {
                null
            }) ?: bucketSubstances.firstOrNull()
            val displayName = linkedSub?.let {
                SubstanceLocalizationHelper.getSubstanceDisplayName(it.name, it.commonNames)
            } ?: rep.localizedGenericName(isZh)

            val badge = UnitAndProfileLocalization.localizeReleaseMechanismBadge(rep.releaseMechanism.name, isZh)
            val pkHint = buildPkHint(rep, isZh)
            FormulationReleaseOption(
                formulationId = rep.formulationId,
                releaseBucketKey = bucketKey,
                releaseMechanism = rep.releaseMechanism,
                badgeLabel = badge,
                displayName = displayName,
                pkHint = pkHint,
                linkedSubstanceName = linkedSub?.name,
            )
        }
    }

    private fun buildPkHint(f: ClinicalFormulationDto, isZh: Boolean): String? {
        val parts = ArrayList<String>(3)
        if (f.releaseDurationHours > 0.0 && f.releaseDurationHours.isFinite()) {
            val relText = formatHourNum(f.releaseDurationHours)
            parts.add(UnitAndProfileLocalization.formatReleaseDurationHint(relText, isZh))
        }
        f.tmaxHours?.takeIf { it > 0.0 && it.isFinite() }?.let { tmax ->
            parts.add("Tmax ${formatHourNum(tmax)}h")
        }
        f.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }?.let { hl ->
            parts.add("t\u00bd ${formatHourNum(hl)}h")
        }
        return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    private fun formatHourNum(v: Double): String {
        return if (v % 1.0 == 0.0) v.toInt().toString() else String.format(Locale.US, "%.1f", v)
    }

    private fun matchesRoute(clinicalRoute: String, targetRouteUpper: String): Boolean {
        val c = clinicalRoute.trim().uppercase(Locale.ROOT)
        return when (targetRouteUpper) {
            "INSUFFLATED" -> c == "NASAL" || c == "INSUFFLATED"
            "INHALED" -> c == "INHALATION" || c == "INHALED"
            else -> c == targetRouteUpper
        }
    }

    private fun toMgOrNull(dose: Double?, units: String?): Double? {
        val value = dose?.takeIf { it > 0.0 && it.isFinite() } ?: return null
        return when (units?.trim()?.lowercase(Locale.ROOT)) {
            "mg" -> value
            "g" -> value * 1000.0
            "ug", "µg", "μg", "mcg" -> value * 0.001
            else -> null
        }
    }
}
