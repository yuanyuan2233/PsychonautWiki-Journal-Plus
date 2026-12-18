/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.search.substance

import androidx.annotation.VisibleForTesting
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
) {
    @Inject
    constructor(
        routineDao: RoutineDao,
        unifiedSubstanceResolver: UnifiedSubstanceResolver,
    ) : this(
        unifiedSubstanceResolver = unifiedSubstanceResolver,
        scheduleHalfLifeLookup = { scheduleId -> routineDao.getSchedule(scheduleId)?.customHalfLifeHours },
    )

    @VisibleForTesting
    internal constructor(
        unifiedSubstanceResolver: UnifiedSubstanceResolver,
        scheduleHalfLifeMap: Map<Int, Double?> = emptyMap(),
    ) : this(
        unifiedSubstanceResolver = unifiedSubstanceResolver,
        scheduleHalfLifeLookup = { scheduleId -> scheduleHalfLifeMap[scheduleId] },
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

        val activeAllSubstancesByKey = linkedMapOf<String, Substance>()
        val activePlotSubstancesByKey = linkedMapOf<String, Substance>()
        val groupedEvents = linkedMapOf<String, MutableList<Pair<Substance, RealDoseEvent>>>()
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

            if (!isInTargetScope) {
                val washoutHours = SmartExperienceSelector.resolvePkCarryoverWashoutHours(
                    customHalfLifeHours = scheduleHalfLife,
                    substance = substance,
                    route = ing.administrationRoute
                )
                if (washoutHours <= 0.0 ||
                    (ing.time.epochSecond + washoutHours * 3600.0) <= windowStartEpochSecond
                ) {
                    continue
                }
            }

            val canonicalKey = substance.name.lowercase(Locale.ROOT)
            activeAllSubstancesByKey.putIfAbsent(canonicalKey, substance)
            if (isInTargetScope || includeCarryover) {
                activePlotSubstancesByKey.putIfAbsent(canonicalKey, substance)
            }

            val basePk = substance.pharmacokinetics
            if (basePk == null || !hasPlottableHalfLife(basePk)) {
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
                ?: customByName[canonicalKey]?.bioavailabilityFraction
                ?: customByName[ing.substanceName.lowercase(Locale.ROOT)]?.bioavailabilityFraction
            val bioFactor = basePk.resolveBioavailabilityFraction(
                route = ing.administrationRoute,
                roa = substance.getRoa(ing.administrationRoute),
                customFraction = customFraction,
            )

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
            )
            groupedEvents.getOrPut(substance.name) { mutableListOf() }.add(substance to event)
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
            val substance = entries.firstOrNull()?.first ?: return@mapNotNull null
            val basePk = substance.pharmacokinetics ?: return@mapNotNull null
            val events = entries.map { it.second }
            if (!includeCarryover && events.none { it.isFromCurrentExperience }) {
                return@mapNotNull null
            }
            val victimFindings = plotDdiFindings.filter {
                it.victimName.equals(substance.name, ignoreCase = true)
            }
            val substanceFindings = plotDdiFindings.filter {
                it.victimName.equals(substance.name, ignoreCase = true) ||
                    it.perpetratorName.equals(substance.name, ignoreCase = true)
            }
            val adjustedPk = if (victimFindings.isNotEmpty()) {
                EnzymaticDdiModifier.applyModifiers(
                    victimName = substance.name,
                    basePk = basePk,
                    findings = victimFindings,
                )
            } else {
                basePk
            }
            val unadjustedPk = if (victimFindings.isNotEmpty()) basePk else null

            val resolvedColor = events.firstNotNullOfOrNull { ev ->
                companionByName[ev.substanceName]?.color
            } ?: companionByName[substance.name]?.color
                ?: fallbackPalette[(colorIdx++) % fallbackPalette.size]
            val displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(
                name = substance.name,
                commonNames = substance.commonNames
            )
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
