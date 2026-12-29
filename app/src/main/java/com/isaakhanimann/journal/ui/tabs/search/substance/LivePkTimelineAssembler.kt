/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.search.substance

import androidx.annotation.VisibleForTesting
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.experiences.relations.IngestionWithExperienceAndCustomUnit
import com.isaakhanimann.journal.data.routine.SmartExperienceSelector
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.SubstancePkCustomization
import com.isaakhanimann.journal.data.substances.UnifiedSubstanceResolver
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class UnmodeledPkSubstance(
    val rawName: String,
    val displayName: String,
    val ingestionCount: Int,
)

data class LivePkAssemblyResult(
    val simulation: ExperienceLivePkSimulation?,
    val activeDdiFindings: List<EnzymaticDdiFinding>,
    val unmodeledSubstances: List<UnmodeledPkSubstance>,
)

/**
 * 实时血药浓度与历史残留卷积聚合器：
 * 供单条体验页与全局血药浓度全景页共用，确保给药权重、生物利用度覆盖、
 * 动态历史洗脱回溯与 CYP450 酶动力学修正口径 100% 同源一致。
 */
@Singleton
class LivePkTimelineAssembler private constructor(
    private val unifiedSubstanceResolver: UnifiedSubstanceResolver,
    private val scheduleHalfLifeLookup: suspend (Int) -> Double?,
    private val formulationDetailLookup: suspend (String) -> ClinicalFormulationDetailDto?,
) {
    @Inject
    constructor(
        routineDao: RoutineDao,
        unifiedSubstanceResolver: UnifiedSubstanceResolver,
        clinicalCatalogReader: ClinicalDrugCatalogReader,
    ) : this(
        unifiedSubstanceResolver = unifiedSubstanceResolver,
        scheduleHalfLifeLookup = { scheduleId -> routineDao.getSchedule(scheduleId)?.customHalfLifeHours },
        formulationDetailLookup = { formulationId ->
            try {
                clinicalCatalogReader.getFormulationDetail(formulationId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        },
    )

    @VisibleForTesting
    internal constructor(
        unifiedSubstanceResolver: UnifiedSubstanceResolver,
        scheduleHalfLifeMap: Map<Int, Double?> = emptyMap(),
        formulationDetailMap: Map<String, ClinicalFormulationDetailDto?> = emptyMap(),
    ) : this(
        unifiedSubstanceResolver = unifiedSubstanceResolver,
        scheduleHalfLifeLookup = { scheduleId -> scheduleHalfLifeMap[scheduleId] },
        formulationDetailLookup = { formulationId -> formulationDetailMap[formulationId] },
    )

    private data class GroupedDoseEntry(
        val substance: Substance,
        val event: RealDoseEvent,
        val moietyDisplayName: String?,
        val formulationDetail: ClinicalFormulationDetailDto?,
    )

    suspend fun assemble(
        windowIngestions: List<IngestionWithExperienceAndCustomUnit>,
        companions: List<SubstanceCompanion>,
        customSubstances: Collection<CustomSubstance>,
        pkCustomizations: Map<String, SubstancePkCustomization>,
        enabledExtraInteractions: Collection<String>,
        windowStartEpochSecond: Long,
        windowEndEpochSecond: Long,
        currentTimeEpochSecond: Long?,
        consumerName: String? = null,
        currentExperienceId: Int? = null,
        includeCarryover: Boolean = true,
        includeUnconfirmedRoutineDoses: Boolean = false,
        gridSteps: Int = 140,
    ): LivePkAssemblyResult {
        val customByName = customSubstances.associateBy { it.name.lowercase(Locale.ROOT) }
        val scheduleHalfLifeMap = loadScheduleHalfLifeMap(windowIngestions.map { it.ingestion })
        val companionByName = companions.associateBy { it.substanceName }
        val formulationCache = HashMap<String, ClinicalFormulationDetailDto?>()
        val isZh = SubstanceLocalizationHelper.isChinese()

        suspend fun resolveFormulationCached(formulationId: String?): ClinicalFormulationDetailDto? {
            val clean = formulationId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (formulationCache.containsKey(clean)) return formulationCache[clean]
            val fetched = formulationDetailLookup(clean)
            formulationCache[clean] = fetched
            return fetched
        }

        val activeAllSubstancesByKey = linkedMapOf<String, Substance>()
        val activePlotSubstancesByKey = linkedMapOf<String, Substance>()
        val groupedEvents = linkedMapOf<String, MutableList<GroupedDoseEntry>>()
        val unmodeledAccumulator = linkedMapOf<String, UnmodeledPkSubstance>()
        var hasAnyPkEventsInWindow = false

        val normalizedConsumerName = consumerName?.trim()?.takeIf { it.isNotEmpty() }
        for (item in windowIngestions) {
            val ing = item.ingestion
            val ingConsumerName = ing.consumerName?.trim()?.takeIf { it.isNotEmpty() }
            if (ingConsumerName != normalizedConsumerName) continue
            if (ing.time.epochSecond > windowEndEpochSecond) continue

            val endEpoch = ing.endTime?.epochSecond ?: ing.time.epochSecond
            val isInTargetScope = if (currentExperienceId != null) {
                ing.experienceId == currentExperienceId
            } else {
                (ing.time.epochSecond in windowStartEpochSecond..windowEndEpochSecond) ||
                    (endEpoch in windowStartEpochSecond..windowEndEpochSecond) ||
                    (ing.time.epochSecond < windowStartEpochSecond && endEpoch > windowStartEpochSecond)
            }

            if (!includeUnconfirmedRoutineDoses && !ing.isConfirmed) {
                if (currentExperienceId == null || !isInTargetScope) {
                    continue
                }
            }

            val scheduleHalfLife = ing.routineScheduleId?.let { scheduleHalfLifeMap[it] }
            val substance = unifiedSubstanceResolver.resolveSubstance(
                substanceName = ing.substanceName,
                customSubstances = customSubstances,
                scheduleCustomHalfLifeHours = scheduleHalfLife,
            )

            if (substance == null) {
                if (isInTargetScope) {
                    recordUnmodeledSubstance(
                        accumulator = unmodeledAccumulator,
                        rawName = ing.substanceName.trim(),
                        displayName = SubstanceLocalizationHelper.getLocalizedName(ing.substanceName),
                    )
                }
                continue
            }

            val explicitFormulationId = ing.formulationId?.trim()?.takeIf { it.isNotEmpty() }
                ?: substance.clinicalFormulationId?.trim()?.takeIf { it.isNotEmpty() }
            val formulationDetail = resolveFormulationCached(explicitFormulationId)
            val clinicalForm = formulationDetail?.formulation

            if (!isInTargetScope) {
                val baseWashoutHours = SmartExperienceSelector.resolvePkCarryoverWashoutHours(
                    customHalfLifeHours = scheduleHalfLife,
                    substance = substance,
                    route = ing.administrationRoute
                )
                val formReleaseExtra = clinicalForm?.releaseDurationHours?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
                val formHlWashout = clinicalForm?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }?.let { it * 5.0 } ?: 0.0
                val washoutHours = maxOf(baseWashoutHours, formReleaseExtra + formHlWashout)
                if (washoutHours <= 0.0 ||
                    (ing.time.epochSecond + washoutHours * 3600.0) <= windowStartEpochSecond
                ) {
                    continue
                }
            }

            val singleMoietyId = if (clinicalForm != null && !clinicalForm.isCompound) {
                formulationDetail.components.singleOrNull()?.moietyId
                    ?: formulationDetail.moieties.singleOrNull()?.moietyId
            } else {
                null
            } ?: substance.clinicalMoietyId

            val groupKey = singleMoietyId?.lowercase(Locale.ROOT)
                ?: substance.name.lowercase(Locale.ROOT)

            val isSubErOrDepot = substance.clinicalReleaseMechanism.equals("ER", ignoreCase = true) ||
                substance.clinicalReleaseMechanism.equals("CR", ignoreCase = true) ||
                substance.clinicalReleaseMechanism.equals("DEPOT", ignoreCase = true) ||
                substance.pharmacokinetics?.pkRole == "EXTENDED_RELEASE" ||
                substance.pharmacokinetics?.pkRole == "DEPOT_FLIP_FLOP"
            activeAllSubstancesByKey[groupKey] = mergeDdiSubstanceRepresentative(
                existing = activeAllSubstancesByKey[groupKey],
                incoming = substance,
                isIncomingErOrDepot = isSubErOrDepot,
            )
            if (isInTargetScope || includeCarryover) {
                activePlotSubstancesByKey[groupKey] = mergeDdiSubstanceRepresentative(
                    existing = activePlotSubstancesByKey[groupKey],
                    incoming = substance,
                    isIncomingErOrDepot = isSubErOrDepot,
                )
            }

            val basePk = substance.pharmacokinetics
            val hasFormHl = clinicalForm?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() } != null
            if ((basePk == null || !hasPlottableHalfLife(basePk)) && !hasFormHl) {
                if (isInTargetScope) {
                    recordUnmodeledSubstance(
                        accumulator = unmodeledAccumulator,
                        rawName = substance.name,
                        displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(
                            name = substance.name,
                            commonNames = substance.commonNames,
                        ),
                    )
                }
                continue
            }

            hasAnyPkEventsInWindow = true

            val pureDose = item.customUnit?.dose?.let { perUnit ->
                ing.dose?.times(perUnit)
            } ?: ing.dose
            val units = item.customUnit?.originalUnit ?: ing.units

            val customization = pkCustomizations[substance.name]
                ?: pkCustomizations[ing.substanceName]
                ?: pkCustomizations.entries.firstOrNull {
                    it.key.equals(substance.name, ignoreCase = true) ||
                        it.key.equals(ing.substanceName, ignoreCase = true)
                }?.value
            val customFraction = customization?.customBioavailabilityFraction
                ?: customByName[substance.name.lowercase(Locale.ROOT)]?.bioavailabilityFraction
                ?: customByName[ing.substanceName.lowercase(Locale.ROOT)]?.bioavailabilityFraction
            val formBioFraction = clinicalForm?.bioavailabilityFraction?.takeIf { it.isFinite() && it > 0.0 && it <= 1.0 }
            val effectiveBioOverride = customFraction ?: formBioFraction
            val bioFactor = (basePk ?: Pharmacokinetics()).resolveBioavailabilityFraction(
                route = ing.administrationRoute,
                roa = substance.getRoa(ing.administrationRoute),
                customFraction = effectiveBioOverride,
            )

            val customTMax = customization?.customTMaxHours?.takeIf { it > 0.0 && it.isFinite() }
            val customHl = customization?.customHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            val customPkRole = customization?.customPkRole?.trim()?.takeIf { it.isNotEmpty() }

            val eventReleaseMechanism = clinicalForm?.releaseMechanism?.name
                ?: basePk?.releaseMechanism
                ?: substance.clinicalReleaseMechanism
            val eventPkRole = customPkRole ?: when {
                clinicalForm?.releaseMechanism == ReleaseMechanism.DEPOT ||
                    clinicalForm?.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP -> ClinicalPkRole.DEPOT_FLIP_FLOP.name
                clinicalForm?.releaseMechanism == ReleaseMechanism.ER ||
                    clinicalForm?.releaseMechanism == ReleaseMechanism.CR ||
                    clinicalForm?.pkRole == ClinicalPkRole.EXTENDED_RELEASE -> ClinicalPkRole.EXTENDED_RELEASE.name
                clinicalForm?.pkRole == ClinicalPkRole.PRODRUG ||
                    clinicalForm?.pkRole == ClinicalPkRole.ZERO_ORDER ||
                    clinicalForm?.pkRole == ClinicalPkRole.IRREVERSIBLE_INHIBITOR -> clinicalForm.pkRole.name
                clinicalForm != null && (
                    basePk?.pkRole == "PRODRUG" ||
                        basePk?.pkRole == "ZERO_ORDER" ||
                        basePk?.pkRole == "ACTIVE_METABOLITE" ||
                        basePk?.pkRole == "IRREVERSIBLE_PD"
                    ) -> basePk.pkRole
                clinicalForm != null -> clinicalForm.pkRole.name
                else -> basePk?.pkRole
            }
            val eventReleaseDuration = clinicalForm?.releaseDurationHours?.takeIf { it > 0.0 && it.isFinite() }
                ?: basePk?.releaseDurationHours?.takeIf { it > 0.0 && it.isFinite() }
            val eventTMax = customTMax
                ?: clinicalForm?.tmaxHours?.takeIf { it > 0.0 && it.isFinite() }
                ?: basePk?.tMaxHours?.takeIf { it > 0.0 && it.isFinite() }
            val eventHl = scheduleHalfLife?.takeIf { it > 0.0 && it.isFinite() }
                ?: customHl
                ?: clinicalForm?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
                ?: basePk?.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }

            val event = RealDoseEvent(
                substanceName = ing.substanceName,
                timeEpochSecond = ing.time.epochSecond,
                dose = pureDose,
                units = units,
                isFromCurrentExperience = isInTargetScope,
                isConfirmed = ing.isConfirmed,
                endTimeEpochSecond = ing.endTime?.epochSecond,
                route = ing.administrationRoute,
                bioavailabilityFactor = bioFactor,
                formulationId = explicitFormulationId,
                releaseMechanism = eventReleaseMechanism,
                releaseDurationHours = eventReleaseDuration,
                eventTMaxHours = eventTMax,
                eventHalfLifeHours = eventHl,
                eventPkRole = eventPkRole,
            )
            val moietyLocalizedName = formulationDetail?.moieties?.singleOrNull()?.localizedName(isZh)
            groupedEvents.getOrPut(groupKey) { mutableListOf() }.add(
                GroupedDoseEntry(
                    substance = substance,
                    event = event,
                    moietyDisplayName = moietyLocalizedName,
                    formulationDetail = formulationDetail,
                )
            )
        }

        enabledExtraInteractions.forEach { extra ->
            val resolvedExtra = resolveExtraSubstance(
                extra = extra,
                customSubstances = customSubstances,
            ) ?: return@forEach
            val key = resolvedExtra.name.lowercase(Locale.ROOT)
            activeAllSubstancesByKey.putIfAbsent(key, resolvedExtra)
            activePlotSubstancesByKey.putIfAbsent(key, resolvedExtra)
        }

        val activeDdiFindings = analyzeDistinctDdiFindings(activeAllSubstancesByKey.values)
        val plotDdiFindings = if (includeCarryover) {
            activeDdiFindings
        } else {
            analyzeDistinctDdiFindings(activePlotSubstancesByKey.values)
        }

        val fallbackPalette = listOf(
            AppColor.BLUE,
            AppColor.TEAL,
            AppColor.PURPLE,
            AppColor.ORANGE,
            AppColor.GREEN,
            AppColor.PINK,
            AppColor.INDIGO
        )
        var colorIdx = 0

        val inputs = groupedEvents.values.mapNotNull { entries ->
            if (entries.isEmpty()) return@mapNotNull null
            val events = entries.map { it.event }
            if (!includeCarryover && events.none { it.isFromCurrentExperience }) {
                return@mapNotNull null
            }
            val hasEr = events.any { isErEvent(it) }
            val hasDepot = events.any { isDepotEvent(it) }
            val hasIr = events.any { !isErEvent(it) && !isDepotEvent(it) }
            val isMixedRelease = listOf(hasEr, hasDepot, hasIr).count { it } >= 2

            // 混合常释+缓释时优先选常释/基础母体条目作为基准 PK（DDI 修饰作用在分子消除常数上），
            // 单一释药类型时直接使用对应制剂条目
            val representativeEntry = if (isMixedRelease) {
                entries.firstOrNull { !isErEvent(it.event) && !isDepotEvent(it.event) } ?: entries.first()
            } else {
                entries.first()
            }
            val substance = representativeEntry.substance
            val rawBasePk = substance.pharmacokinetics ?: Pharmacokinetics(
                halfLifeHours = representativeEntry.event.eventHalfLifeHours,
                tMaxHours = representativeEntry.event.eventTMaxHours,
                pkRole = representativeEntry.event.eventPkRole,
                releaseMechanism = representativeEntry.event.releaseMechanism,
                releaseDurationHours = representativeEntry.event.releaseDurationHours,
            )
            val basePk = if (!isMixedRelease) {
                val repEv = representativeEntry.event
                rawBasePk.copy(
                    halfLifeHours = repEv.eventHalfLifeHours ?: rawBasePk.halfLifeHours,
                    tMaxHours = repEv.eventTMaxHours ?: rawBasePk.tMaxHours,
                    pkRole = repEv.eventPkRole ?: rawBasePk.pkRole,
                    releaseMechanism = repEv.releaseMechanism ?: rawBasePk.releaseMechanism,
                    releaseDurationHours = repEv.releaseDurationHours ?: rawBasePk.releaseDurationHours,
                )
            } else {
                rawBasePk
            }
            if (!hasPlottableHalfLife(basePk)) return@mapNotNull null

            val groupSubstanceNames = entries.mapTo(HashSet()) { it.substance.name.lowercase(Locale.ROOT) }
            val victimFindings = plotDdiFindings.filter {
                it.victimName.lowercase(Locale.ROOT) in groupSubstanceNames
            }
            val substanceFindings = plotDdiFindings.filter {
                it.victimName.lowercase(Locale.ROOT) in groupSubstanceNames ||
                    it.perpetratorName.lowercase(Locale.ROOT) in groupSubstanceNames
            }
            val normalizedVictimFindings = victimFindings.map { finding ->
                if (finding.victimName.equals(substance.name, ignoreCase = true)) {
                    finding
                } else {
                    finding.copy(victimName = substance.name)
                }
            }
            val adjustedPk = if (normalizedVictimFindings.isNotEmpty()) {
                EnzymaticDdiModifier.applyModifiers(
                    victimName = substance.name,
                    basePk = basePk,
                    findings = normalizedVictimFindings,
                )
            } else {
                basePk
            }
            val unadjustedPk = if (victimFindings.isNotEmpty()) basePk else null

            val resolvedColor = events.firstNotNullOfOrNull { ev ->
                companionByName[ev.substanceName]?.color
            } ?: companionByName[substance.name]?.color
                ?: fallbackPalette[(colorIdx++) % fallbackPalette.size]
            val baseDisplayName = if (isMixedRelease) {
                entries.firstNotNullOfOrNull { it.moietyDisplayName }
                    ?: SubstanceLocalizationHelper.getSubstanceDisplayName(
                        name = substance.name,
                        commonNames = substance.commonNames
                    )
            } else {
                val singleForm = representativeEntry.formulationDetail?.formulation
                val repIsErOrDepot = isErEvent(representativeEntry.event) || isDepotEvent(representativeEntry.event)
                val subIsErOrDepot = substance.clinicalReleaseMechanism.equals("ER", ignoreCase = true) ||
                    substance.clinicalReleaseMechanism.equals("CR", ignoreCase = true) ||
                    substance.clinicalReleaseMechanism.equals("DEPOT", ignoreCase = true) ||
                    substance.pharmacokinetics?.pkRole == "EXTENDED_RELEASE" ||
                    substance.pharmacokinetics?.pkRole == "DEPOT_FLIP_FLOP"
                if (singleForm != null && repIsErOrDepot && !subIsErOrDepot) {
                    // 存量药箱/计划记录：substanceName 为旧基础名，但 formulationId 指向缓释/长效制剂
                    singleForm.localizedGenericName(isZh)
                } else {
                    SubstanceLocalizationHelper.getSubstanceDisplayName(
                        name = substance.name,
                        commonNames = substance.commonNames
                    )
                }
            }
            val displayName = if (isMixedRelease) {
                UnitAndProfileLocalization.formatMixedReleaseChartLabel(
                    baseDisplayName = baseDisplayName,
                    hasEr = hasEr,
                    hasDepot = hasDepot,
                    hasIr = hasIr,
                    isZh = isZh,
                )
            } else {
                baseDisplayName
            }
            LivePkSubstanceInput(
                canonicalName = substance.name,
                displayName = displayName,
                color = resolvedColor,
                pk = adjustedPk,
                doseEvents = events,
                unadjustedPk = unadjustedPk,
                ddiFindings = substanceFindings,
            )
        }

        val simulation = if (inputs.isEmpty()) {
            if (!includeCarryover && hasAnyPkEventsInWindow) {
                PkCurveCalculator.simulateExperienceLivePk(
                    substances = emptyList(),
                    windowStartEpochSecond = windowStartEpochSecond,
                    windowEndEpochSecond = windowEndEpochSecond,
                    currentTimeEpochSecond = currentTimeEpochSecond,
                    gridSteps = gridSteps,
                    includeCarryover = false,
                )
            } else {
                null
            }
        } else {
            val sim = PkCurveCalculator.simulateExperienceLivePk(
                substances = inputs,
                windowStartEpochSecond = windowStartEpochSecond,
                windowEndEpochSecond = windowEndEpochSecond,
                currentTimeEpochSecond = currentTimeEpochSecond,
                gridSteps = gridSteps,
                includeCarryover = includeCarryover,
            )
            if (sim.profiles.isNotEmpty() || (!includeCarryover && hasAnyPkEventsInWindow)) {
                sim
            } else {
                null
            }
        }

        return LivePkAssemblyResult(
            simulation = simulation,
            activeDdiFindings = activeDdiFindings,
            unmodeledSubstances = unmodeledAccumulator.values.toList(),
        )
    }

    private fun mergeDdiSubstanceRepresentative(
        existing: Substance?,
        incoming: Substance,
        isIncomingErOrDepot: Boolean,
    ): Substance {
        if (existing == null) return incoming
        val isExistingErOrDepot = existing.clinicalReleaseMechanism.equals("ER", ignoreCase = true) ||
            existing.clinicalReleaseMechanism.equals("CR", ignoreCase = true) ||
            existing.clinicalReleaseMechanism.equals("DEPOT", ignoreCase = true) ||
            existing.pharmacokinetics?.pkRole == "EXTENDED_RELEASE" ||
            existing.pharmacokinetics?.pkRole == "DEPOT_FLIP_FLOP"
        // 优先保留常释基础条目作为 DDI 分析代表名，同时无损合并双方携带的 CYP450 酶谱标签
        val preferred = if (isExistingErOrDepot && !isIncomingErOrDepot) incoming else existing
        val secondary = if (preferred === incoming) existing else incoming
        val mergedCyps = (
            preferred.pharmacokinetics?.cypEnzymes.orEmpty() +
                secondary.pharmacokinetics?.cypEnzymes.orEmpty()
            ).distinct()
        val basePk = preferred.pharmacokinetics
        return if (basePk != null && mergedCyps != basePk.cypEnzymes) {
            preferred.copy(pharmacokinetics = basePk.copy(cypEnzymes = mergedCyps))
        } else if (basePk == null && mergedCyps.isNotEmpty()) {
            preferred.copy(pharmacokinetics = Pharmacokinetics(cypEnzymes = mergedCyps))
        } else {
            preferred
        }
    }

    private fun isErEvent(ev: RealDoseEvent): Boolean {
        val rm = ev.releaseMechanism?.trim()?.uppercase(Locale.ROOT)
        val role = ev.eventPkRole?.trim()?.uppercase(Locale.ROOT)
        return rm == "ER" || rm == "CR" || role == "EXTENDED_RELEASE"
    }

    private fun isDepotEvent(ev: RealDoseEvent): Boolean {
        val rm = ev.releaseMechanism?.trim()?.uppercase(Locale.ROOT)
        val role = ev.eventPkRole?.trim()?.uppercase(Locale.ROOT)
        return rm == "DEPOT" || role == "DEPOT_FLIP_FLOP"
    }

    private fun hasPlottableHalfLife(pk: Pharmacokinetics): Boolean {
        val parentHl = pk.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
        val effHl = pk.resolvedEffectiveHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
        return parentHl != null || effHl != null
    }

    private fun recordUnmodeledSubstance(
        accumulator: MutableMap<String, UnmodeledPkSubstance>,
        rawName: String,
        displayName: String,
    ) {
        if (rawName.isBlank()) return
        val key = rawName.lowercase(Locale.ROOT)
        val existing = accumulator[key]
        if (existing == null) {
            accumulator[key] = UnmodeledPkSubstance(
                rawName = rawName,
                displayName = displayName,
                ingestionCount = 1,
            )
        } else {
            accumulator[key] = existing.copy(ingestionCount = existing.ingestionCount + 1)
        }
    }

    private suspend fun loadScheduleHalfLifeMap(ingestions: List<Ingestion>): Map<Int, Double?> {
        val scheduleIds = ingestions.mapNotNull { it.routineScheduleId }.distinct()
        if (scheduleIds.isEmpty()) return emptyMap()
        val result = mutableMapOf<Int, Double?>()
        for (scheduleId in scheduleIds) {
            result[scheduleId] = scheduleHalfLifeLookup(scheduleId)
        }
        return result
    }

    private fun resolveExtraSubstance(
        extra: String,
        customSubstances: Collection<CustomSubstance>,
    ): Substance? {
        return unifiedSubstanceResolver.resolveSubstance(
            substanceName = extra,
            customSubstances = customSubstances,
        ) ?: if (extra.equals("Grapefruit", ignoreCase = true)) {
            Substance(
                name = "Grapefruit",
                commonNames = EnzymaticDdiModifier.GRAPEFRUIT_COMMON_NAMES,
                url = "",
                isApproved = false,
                tolerance = null,
                crossTolerances = emptyList(),
                addictionPotential = null,
                toxicities = emptyList(),
                categories = emptyList(),
                roas = emptyList(),
            )
        } else {
            null
        }
    }

    private fun analyzeDistinctDdiFindings(
        substances: Collection<Substance>,
    ): List<EnzymaticDdiFinding> {
        val list = substances.toList()
        if (list.size < 2) return emptyList()
        return EnzymaticDdiModifier.analyzeCoAdministeredSubstances(list)
            .distinctBy {
                "${it.perpetratorName.lowercase(Locale.ROOT)}|${it.victimName.lowercase(Locale.ROOT)}|${it.enzyme.lowercase(Locale.ROOT)}"
            }
    }
}
