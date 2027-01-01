/*
 * Copyright (c) 2022-2023. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.ui.tabs.journal.experience

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.data.routine.SmartExperienceSelector
import com.isaakhanimann.journal.data.room.experiences.entities.AdaptiveColor
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.relations.IngestionWithCompanionAndCustomUnit
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.data.substances.PkCustomizationStore
import com.isaakhanimann.journal.data.substances.SubstancePkCustomization
import com.isaakhanimann.journal.data.substances.UnifiedSubstanceResolver
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDose
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDuration
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import com.isaakhanimann.journal.ui.main.navigation.graphs.ExperienceRoute
import com.isaakhanimann.journal.ui.tabs.journal.addingestion.interactions.InteractionChecker
import com.isaakhanimann.journal.ui.tabs.journal.addingestion.time.hourLimitToSeparateIngestions
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.DataForOneEffectLine
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.SavedTimeDisplayOption
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.TimeDisplayOption
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.getStrengthRelativeToCommonDose
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.ConsumerWithIngestions
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.CumulativeDose
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.CumulativeRouteAndDose
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.ExperiencePkViewportState
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.IngestionElement
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.InteractionExplanation
import com.isaakhanimann.journal.ui.tabs.journal.experience.timeline.AllTimelinesModel
import com.isaakhanimann.journal.ui.tabs.journal.experience.timeline.DataForOneRating
import com.isaakhanimann.journal.ui.tabs.journal.experience.timeline.DataForOneTimedNote
import com.isaakhanimann.journal.ui.tabs.settings.combinations.CombinationSettingsStorage
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import com.isaakhanimann.journal.ui.tabs.search.substance.LivePkTimelineAssembler
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_MAX_PAN_OFFSET_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_MAX_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeBufferGridSteps
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeSimulationBufferBounds
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeZoomedViewport
import com.isaakhanimann.journal.ui.tabs.stats.pk.shouldRecenterSimulationBuffer
import kotlin.math.abs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ExperienceViewModel @Inject constructor(
    private val experienceRepo: ExperienceRepository,
    private val substanceRepo: SubstanceRepository,
    private val interactionChecker: InteractionChecker,
    private val userPreferences: UserPreferences,
    private val combinationSettingsStorage: CombinationSettingsStorage,
    private val routineDao: RoutineDao,
    private val routineSchedulerManager: RoutineSchedulerManager,
    private val medicationActionCoordinator: MedicationActionCoordinator,
    private val unifiedSubstanceResolver: UnifiedSubstanceResolver,
    private val pkCustomizationStore: PkCustomizationStore,
    private val livePkTimelineAssembler: LivePkTimelineAssembler,
    private val clinicalCatalogReader: ClinicalDrugCatalogReader,
    state: SavedStateHandle
) : ViewModel() {

    private val _includePkCarryoverFlow = MutableStateFlow(true)
    val includePkCarryoverFlow: StateFlow<Boolean> = _includePkCarryoverFlow.asStateFlow()

    /** 用户手动平移/缩放后的血药视口 (startEpochSec, endEpochSec)；null 表示跟随体验默认窗口。 */
    private val _pkCustomViewportFlow = MutableStateFlow<Pair<Long, Long>?>(null)

    /** 后台预计算模拟缓冲区间；仅在逼近边缘或大幅缩放时刷新，保证拖动 60fps 零卡顿。 */
    private val _pkBufferOverrideFlow = MutableStateFlow<Pair<Long, Long>?>(null)

    /** 用户点击/长按定格的游标时间戳；null 表示自动跟读（默认视口盯住此刻或视口中心）。 */
    private val _pkScrubEpochFlow = MutableStateFlow<Long?>(null)

    @Volatile
    private var latestDefaultPkViewport: Pair<Long, Long>? = null

    @Volatile
    private var latestPkBufferBounds: Pair<Long, Long>? = null

    @Volatile
    private var latestNowEpochSecond: Long = Instant.now().epochSecond

    @Volatile
    private var hasEverHadPkSimulation: Boolean = false

    fun setIncludePkCarryover(include: Boolean) {
        _includePkCarryoverFlow.value = include
    }

    fun updatePkScrubEpochSecond(epochSecond: Long) {
        val (vpStart, vpEnd) = _pkCustomViewportFlow.value ?: latestDefaultPkViewport ?: return
        _pkScrubEpochFlow.value = epochSecond.coerceIn(vpStart, vpEnd.coerceAtLeast(vpStart + 3600L))
    }

    fun panPkViewportBySeconds(deltaSeconds: Long) {
        if (deltaSeconds == 0L) return
        val defaultBounds = latestDefaultPkViewport ?: return
        val (curStart, curEnd) = _pkCustomViewportFlow.value ?: defaultBounds
        val span = (curEnd - curStart).coerceIn(
            PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
            PK_MAX_VIEWPORT_SPAN_SECONDS,
        )
        val lowerAnchor = minOf(latestNowEpochSecond, defaultBounds.first)
        val upperAnchor = maxOf(latestNowEpochSecond, defaultBounds.second)
        val minStart = lowerAnchor - PK_MAX_PAN_OFFSET_SECONDS
        val maxStart = maxOf(minStart, upperAnchor + PK_MAX_PAN_OFFSET_SECONDS - span)
        val newStart = (curStart + deltaSeconds).coerceIn(minStart, maxStart)
        val newEnd = newStart + span
        _pkCustomViewportFlow.value = newStart to newEnd
        _pkScrubEpochFlow.value = null
        maybeRecenterPkBuffer(newStart, newEnd)
    }

    fun zoomPkViewport(scaleFactor: Float, anchorFraction: Float) {
        if (!scaleFactor.isFinite() || abs(scaleFactor - 1f) < 0.002f) return
        val defaultBounds = latestDefaultPkViewport ?: return
        val (curStart, curEnd) = _pkCustomViewportFlow.value ?: defaultBounds
        val (rawStart, rawEnd) = computeZoomedViewport(
            currentStartEpochSecond = curStart,
            currentEndEpochSecond = curEnd,
            scaleFactor = scaleFactor,
            anchorFraction = anchorFraction,
            minSpanSeconds = PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
            maxSpanSeconds = PK_MAX_VIEWPORT_SPAN_SECONDS,
        )
        val span = (rawEnd - rawStart).coerceIn(
            PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
            PK_MAX_VIEWPORT_SPAN_SECONDS,
        )
        val lowerAnchor = minOf(latestNowEpochSecond, defaultBounds.first)
        val upperAnchor = maxOf(latestNowEpochSecond, defaultBounds.second)
        val minStart = lowerAnchor - PK_MAX_PAN_OFFSET_SECONDS
        val maxStart = maxOf(minStart, upperAnchor + PK_MAX_PAN_OFFSET_SECONDS - span)
        val newStart = rawStart.coerceIn(minStart, maxStart)
        val newEnd = newStart + span
        _pkCustomViewportFlow.value = newStart to newEnd
        _pkScrubEpochFlow.value?.let { currentScrub ->
            if (currentScrub !in newStart..newEnd) {
                _pkScrubEpochFlow.value = null
            }
        }
        maybeRecenterPkBuffer(newStart, newEnd)
    }

    fun resetPkViewport() {
        _pkCustomViewportFlow.value = null
        _pkBufferOverrideFlow.value = null
        _pkScrubEpochFlow.value = null
    }

    private fun maybeRecenterPkBuffer(viewportStart: Long, viewportEnd: Long) {
        val currentBuffer = _pkBufferOverrideFlow.value ?: latestPkBufferBounds
        if (currentBuffer == null || shouldRecenterSimulationBuffer(
                viewportStartEpochSecond = viewportStart,
                viewportEndEpochSecond = viewportEnd,
                bufferStartEpochSecond = currentBuffer.first,
                bufferEndEpochSecond = currentBuffer.second,
            )
        ) {
            val newBuffer = computeSimulationBufferBounds(
                viewportStartEpochSecond = viewportStart,
                viewportEndEpochSecond = viewportEnd,
                minSidePadSeconds = EXPERIENCE_PK_BUFFER_MIN_SIDE_PAD_SECONDS,
            )
            latestPkBufferBounds = newBuffer
            _pkBufferOverrideFlow.value = newBuffer
        }
    }

    private val allCustomSubstancesFlow: Flow<List<CustomSubstance>> =
        experienceRepo.getCustomSubstancesFlow()

    private val pkCustomizationsFlow: StateFlow<Map<String, SubstancePkCustomization>> =
        pkCustomizationStore.customizationsFlow

    private val pkContextFlow = combine(
        allCustomSubstancesFlow,
        pkCustomizationsFlow,
        combinationSettingsStorage.enabledInteractionsFlow
    ) { customSubstances, pkCustomizations, enabledExtraInteractions ->
        Triple(customSubstances, pkCustomizations, enabledExtraInteractions)
    }

    fun confirmRoutineIngestion(ingestionId: Int) {
        viewModelScope.launch {
            routineSchedulerManager.confirmDose(ingestionId)
        }
    }

    fun skipRoutineIngestion(ingestionId: Int) {
        viewModelScope.launch {
            routineSchedulerManager.skipOrDeleteRoutineIngestion(ingestionId)
        }
    }

    private val areSubstanceHeightsIndependentFlow =
        userPreferences.areSubstanceHeightsIndependentFlow.stateIn(
            initialValue = false,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val isTimelineHiddenFlow = userPreferences.isTimelineHiddenFlow.stateIn(
        initialValue = true,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun saveTimeDisplayOption(savedTimeDisplayOption: SavedTimeDisplayOption) {
        viewModelScope.launch {
            userPreferences.saveTimeDisplayOption(savedTimeDisplayOption)
        }
    }

    val isOralTimelineDisclaimerHidden = userPreferences.isOralDisclaimerHiddenFlow.stateIn(
        initialValue = true,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val areDosageDotsHiddenFlow = userPreferences.areDosageDotsHiddenFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun saveOralDisclaimerIsHidden(isOralDisclaimerHidden: Boolean) {
        viewModelScope.launch {
            userPreferences.saveOralDisclaimerIsHidden(isOralDisclaimerHidden)
        }
    }

    private val experienceId: Int

    private val localIsFavoriteFlow = MutableStateFlow(false)

    val isFavoriteFlow = localIsFavoriteFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    init {
        val experienceRoute = state.toRoute<ExperienceRoute>()
        val expId = experienceRoute.experienceId
        experienceId = expId
        viewModelScope.launch {
            val experience = experienceRepo.getExperience(expId)
            val isFavorite = experience?.isFavorite ?: false
            localIsFavoriteFlow.emit(isFavorite)
        }
    }

    fun saveIsFavorite(isFavorite: Boolean) {
        viewModelScope.launch {
            localIsFavoriteFlow.emit(isFavorite)
            val experience = experienceFlow.firstOrNull()
            if (experience != null) {
                experience.isFavorite = isFavorite
                experienceRepo.update(experience)
            }
        }
    }

    val ingestionsWithCompanionsFlow =
        experienceRepo.getIngestionsWithCompanionsFlow(experienceId)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val ratingsFlow =
        experienceRepo.getRatingsFlow(experienceId)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val timedNotesSortedFlow =
        experienceRepo.getTimedNotesFlowSorted(experienceId)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val experienceFlow = experienceRepo.getExperienceFlow(experienceId).stateIn(
        initialValue = null,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    private val currentTimeFlow: Flow<Instant> = flow {
        while (true) {
            emit(Instant.now())
            delay(timeMillis = 1000 * 10)
        }
    }

    val isCurrentExperienceFlow =
        ingestionsWithCompanionsFlow.combine(currentTimeFlow) { ingestionsWithCompanions, currentTime ->
            val ingestionTimes =
                ingestionsWithCompanions.map { it.ingestion.time }
            val lastIngestionTime = ingestionTimes.maxOrNull() ?: return@combine false
            val limitAgo = currentTime.minus(hourLimitToSeparateIngestions, ChronoUnit.HOURS)
            return@combine limitAgo < lastIngestionTime
        }.stateIn(
            initialValue = false,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val savedTimeDisplayOption = userPreferences.savedTimeDisplayOptionFlow.stateIn(
        initialValue = SavedTimeDisplayOption.REGULAR,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val timeDisplayOptionFlow =
        userPreferences.savedTimeDisplayOptionFlow.combine(isCurrentExperienceFlow) { savedOption: SavedTimeDisplayOption, isCurrentExperience: Boolean ->
            when (savedOption) {
                SavedTimeDisplayOption.AUTO -> if (isCurrentExperience) TimeDisplayOption.RELATIVE_TO_NOW else TimeDisplayOption.REGULAR
                SavedTimeDisplayOption.RELATIVE_TO_NOW -> TimeDisplayOption.RELATIVE_TO_NOW
                SavedTimeDisplayOption.RELATIVE_TO_START -> TimeDisplayOption.RELATIVE_TO_START
                SavedTimeDisplayOption.TIME_BETWEEN -> TimeDisplayOption.TIME_BETWEEN
                SavedTimeDisplayOption.REGULAR -> TimeDisplayOption.REGULAR
            }
        }.stateIn(
            initialValue = TimeDisplayOption.REGULAR,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    private val sortedIngestionsWithCompanionsFlow =
        ingestionsWithCompanionsFlow.map { ingestionsWithCompanions ->
            ingestionsWithCompanions.sortedBy { it.ingestion.time }
        }

    private val ingestionsWithAssociatedDataFlow: Flow<List<IngestionWithAssociatedData>> =
        combine(
            sortedIngestionsWithCompanionsFlow,
            allCustomSubstancesFlow,
            pkCustomizationsFlow,
        ) { ingestionsWithComps, customSubstances, _ ->
            val scheduleHalfLifeMap = loadScheduleHalfLifeMap(ingestionsWithComps.map { it.ingestion })
            val formulationCache = HashMap<String, com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto?>()
            ingestionsWithComps.map { oneIngestionWithComp ->
                val ingestion = oneIngestionWithComp.ingestion
                val scheduleHalfLife = ingestion.routineScheduleId?.let { scheduleHalfLifeMap[it] }
                val substance = unifiedSubstanceResolver.resolveSubstance(
                    substanceName = ingestion.substanceName,
                    customSubstances = customSubstances,
                    scheduleCustomHalfLifeHours = scheduleHalfLife,
                )
                val roa = substance?.getRoa(ingestion.administrationRoute)
                val explicitForm = ingestion.formulationId?.trim()?.takeIf { it.isNotEmpty() }?.let { fid ->
                    if (formulationCache.containsKey(fid)) {
                        formulationCache[fid]
                    } else {
                        val loaded = runCatching { clinicalCatalogReader.getFormulationById(fid) }.getOrNull()
                        formulationCache[fid] = loaded
                        loaded
                    }
                }
                val isFormSustained = explicitForm != null && (
                    explicitForm.releaseMechanism == ReleaseMechanism.ER ||
                        explicitForm.releaseMechanism == ReleaseMechanism.CR ||
                        explicitForm.releaseMechanism == ReleaseMechanism.DEPOT ||
                        explicitForm.pkRole == ClinicalPkRole.EXTENDED_RELEASE ||
                        explicitForm.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP ||
                        explicitForm.releaseDurationHours > 0.0
                    )
                val isSubSustained = substance != null && (
                    substance.clinicalReleaseMechanism.equals("ER", ignoreCase = true) ||
                        substance.clinicalReleaseMechanism.equals("CR", ignoreCase = true) ||
                        substance.clinicalReleaseMechanism.equals("DEPOT", ignoreCase = true) ||
                        substance.pharmacokinetics?.pkRole == "EXTENDED_RELEASE" ||
                        substance.pharmacokinetics?.pkRole == "DEPOT_FLIP_FLOP" ||
                        (substance.pharmacokinetics?.releaseDurationHours ?: 0.0) > 0.0
                    )
                val formulationOverrideDuration = if (isFormSustained && !isSubSustained) {
                    val form = explicitForm!!
                    val basePk = substance?.pharmacokinetics ?: Pharmacokinetics()
                    val overrideRole = when {
                        form.releaseMechanism == ReleaseMechanism.DEPOT ||
                            form.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP -> "DEPOT_FLIP_FLOP"
                        else -> "EXTENDED_RELEASE"
                    }
                    val userCustomPk = pkCustomizationStore.getCustomization(substance?.name ?: ingestion.substanceName)
                        ?: pkCustomizationStore.getCustomization(ingestion.substanceName)
                    val userCustomHalfLife = userCustomPk?.customHalfLifeHours?.takeIf { it.isFinite() && it > 0.0 }
                    val userCustomTmax = userCustomPk?.customTMaxHours?.takeIf { it.isFinite() && it > 0.0 }
                    basePk.copy(
                        halfLifeHours = scheduleHalfLife?.takeIf { it > 0.0 }
                            ?: userCustomHalfLife
                            ?: form.halfLifeHours?.takeIf { it > 0.0 }
                            ?: basePk.halfLifeHours,
                        tMaxHours = userCustomTmax
                            ?: form.tmaxHours?.takeIf { it > 0.0 }
                            ?: basePk.tMaxHours,
                        pkRole = overrideRole,
                        releaseMechanism = form.releaseMechanism.name,
                        releaseDurationHours = form.releaseDurationHours.takeIf { it > 0.0 }
                            ?: basePk.releaseDurationHours,
                    ).toFallbackRoaDuration(ingestion.administrationRoute)
                } else {
                    null
                }
                val roaDuration = formulationOverrideDuration
                    ?: roa?.roaDuration
                    ?: substance?.pharmacokinetics?.toFallbackRoaDuration(ingestion.administrationRoute)
                IngestionWithAssociatedData(
                    ingestionWithCompanionAndCustomUnit = oneIngestionWithComp,
                    roaDuration = roaDuration,
                    roaDose = roa?.roaDose
                )
            }
        }

    private val myIngestionsWithAssociatedDataFlow =
        ingestionsWithAssociatedDataFlow.map { ingestions ->
            ingestions.filter { it.ingestionWithCompanionAndCustomUnit.ingestion.consumerName == null }
        }

    val consumersWithIngestionsFlow = combine(
        ingestionsWithAssociatedDataFlow,
        isTimelineHiddenFlow,
        areSubstanceHeightsIndependentFlow,
        allCustomSubstancesFlow,
        pkCustomizationsFlow,
    ) { ingestions, isTimelineHidden, areSubstanceHeightsIndependent, customSubstances, _ ->
        val scheduleHalfLifeMap = loadScheduleHalfLifeMap(
            ingestions.map { it.ingestionWithCompanionAndCustomUnit.ingestion }
        )
        val otherIngestions =
            ingestions.filter { it.ingestionWithCompanionAndCustomUnit.ingestion.consumerName != null }
        val groupedByConsumer =
            otherIngestions.groupBy { it.ingestionWithCompanionAndCustomUnit.ingestion.consumerName }
        return@combine groupedByConsumer.mapNotNull { entry ->
            val consumerName = entry.key ?: return@mapNotNull null
            val sortedIngestionsWith =
                entry.value.sortedBy { it.ingestionWithCompanionAndCustomUnit.ingestion.time }
            val ingestionElements =
                getIngestionElements(sortedIngestionsWith = sortedIngestionsWith)
            val substances =
                ingestionElements.mapNotNull { elem ->
                    val ing = elem.ingestionWithCompanionAndCustomUnit.ingestion
                    unifiedSubstanceResolver.resolveSubstance(
                        substanceName = ing.substanceName,
                        customSubstances = customSubstances,
                        scheduleCustomHalfLifeHours = ing.routineScheduleId?.let { scheduleHalfLifeMap[it] },
                    )
                }
            val dataForEffectLines = getDataForEffectTimelines(ingestionElements, substances)
            val timelineDisplayOption = if (isTimelineHidden) {
                TimelineDisplayOption.Hidden
            } else {
                val isWorthDrawing =
                    ingestionElements.isNotEmpty() && !(ingestionElements.all { it.roaDuration == null })
                if (isWorthDrawing) {
                    val model = AllTimelinesModel(
                        dataForLines = dataForEffectLines,
                        dataForRatings = emptyList(),
                        timedNotes = emptyList(),
                        areSubstanceHeightsIndependent = areSubstanceHeightsIndependent
                    )
                    TimelineDisplayOption.Shown(model)
                } else {
                    TimelineDisplayOption.NotWorthDrawing
                }
            }
            return@mapNotNull ConsumerWithIngestions(
                consumerName = consumerName,
                ingestionElements = ingestionElements,
                dataForEffectLines = dataForEffectLines,
                timelineDisplayOption = timelineDisplayOption
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val ingestionElementsFlow = myIngestionsWithAssociatedDataFlow.map {
        getIngestionElements(it)
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val dataForEffectTimelinesFlow = combine(
        ingestionElementsFlow,
        allCustomSubstancesFlow,
        pkCustomizationsFlow,
    ) { ingestionElements, customSubstances, _ ->
        val scheduleHalfLifeMap = loadScheduleHalfLifeMap(
            ingestionElements.map { it.ingestionWithCompanionAndCustomUnit.ingestion }
        )
        val substances = ingestionElements.mapNotNull { elem ->
            val ing = elem.ingestionWithCompanionAndCustomUnit.ingestion
            unifiedSubstanceResolver.resolveSubstance(
                substanceName = ing.substanceName,
                customSubstances = customSubstances,
                scheduleCustomHalfLifeHours = ing.routineScheduleId?.let { scheduleHalfLifeMap[it] },
            )
        }
        getDataForEffectTimelines(ingestionElements = ingestionElements, substances = substances)
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val cumulativeDosesFlow = myIngestionsWithAssociatedDataFlow.map {
        getCumulativeDoses(it)
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    private val allSubstanceCompanionsFlow = experienceRepo.getAllSubstanceCompanionsFlow()

    private data class PkWindowState(
        val simulation: ExperienceLivePkSimulation? = null,
        val activeDdiFindings: List<EnzymaticDdiFinding> = emptyList(),
    )

    private data class PkBufferSpec(
        val defaultStartEpochSecond: Long,
        val defaultEndEpochSecond: Long,
        val bufferStartEpochSecond: Long,
        val bufferEndEpochSecond: Long,
        val gridSteps: Int,
        val isCustomBuffer: Boolean,
    )

    private val minuteNowFlow: Flow<Long> = currentTimeFlow
        .map { now -> (now.epochSecond / 60L) * 60L }
        .distinctUntilChanged()

    private val defaultPkWindowFlow: Flow<Pair<Long, Long>?> = combine(
        sortedIngestionsWithCompanionsFlow,
        experienceFlow
    ) { ingestions, exp ->
        val myIngestions = ingestions.filter { it.ingestion.consumerName == null }
        if (myIngestions.isEmpty()) {
            if (ingestions.isNotEmpty()) return@combine null
            val fallbackAnchor = exp?.sortDate ?: return@combine null
            val winStart = fallbackAnchor.minus(1, ChronoUnit.HOURS).epochSecond
            val winEnd = fallbackAnchor.plus(24, ChronoUnit.HOURS).epochSecond
            val bounds = winStart to winEnd
            latestDefaultPkViewport = bounds
            return@combine bounds
        }
        val firstTime = myIngestions.minOf { it.ingestion.time }
        val lastTime = myIngestions.maxOf { it.ingestion.endTime ?: it.ingestion.time }
        val winStart = firstTime.minus(1, ChronoUnit.HOURS).epochSecond
        val plusFirst = firstTime.plus(24, ChronoUnit.HOURS).epochSecond
        val plusLast = lastTime.plus(18, ChronoUnit.HOURS).epochSecond
        val winEnd = maxOf(plusFirst, plusLast)
        val bounds = winStart to winEnd
        latestDefaultPkViewport = bounds
        bounds
    }.distinctUntilChanged()

    private val pkBufferSpecFlow: Flow<PkBufferSpec?> = combine(
        defaultPkWindowFlow,
        _pkBufferOverrideFlow,
    ) { defaultWindow, overrideBounds ->
        if (defaultWindow == null) return@combine null
        val (defaultStart, defaultEnd) = defaultWindow
        val (bufStart, bufEnd) = overrideBounds ?: computeSimulationBufferBounds(
            viewportStartEpochSecond = defaultStart,
            viewportEndEpochSecond = defaultEnd,
            minSidePadSeconds = EXPERIENCE_PK_BUFFER_MIN_SIDE_PAD_SECONDS,
        )
        latestPkBufferBounds = bufStart to bufEnd
        val refViewportSpan = _pkCustomViewportFlow.value?.let { (s, e) -> (e - s).coerceAtLeast(3600L) }
            ?: (defaultEnd - defaultStart).coerceAtLeast(3600L)
        val gridSteps = computeBufferGridSteps(
            baseGridSteps = 180,
            viewportSpanSeconds = refViewportSpan,
            bufferSpanSeconds = (bufEnd - bufStart).coerceAtLeast(3600L),
        )
        PkBufferSpec(
            defaultStartEpochSecond = defaultStart,
            defaultEndEpochSecond = defaultEnd,
            bufferStartEpochSecond = bufStart,
            bufferEndEpochSecond = bufEnd,
            gridSteps = gridSteps,
            isCustomBuffer = overrideBounds != null,
        )
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val pkWindowStateFlow: StateFlow<PkWindowState> = pkBufferSpecFlow
        .flatMapLatest { spec ->
            if (spec == null) {
                flowOf(PkWindowState())
            } else {
                val bufStartInstant = Instant.ofEpochSecond(spec.bufferStartEpochSecond)
                val bufEndInstant = Instant.ofEpochSecond(spec.bufferEndEpochSecond)
                val lookbackStart = bufStartInstant.minus(
                    SmartExperienceSelector.MAX_PK_CARRYOVER_LOOKBACK_HOURS,
                    ChronoUnit.HOURS
                )
                val effectiveNowFlow: Flow<Long> = if (spec.isCustomBuffer) {
                    flowOf(latestNowEpochSecond)
                } else {
                    minuteNowFlow
                }
                combine(
                    experienceRepo.getIngestionsWithExperiencesFlow(
                        fromInstant = lookbackStart,
                        toInstant = bufEndInstant.plusSeconds(1)
                    ),
                    allSubstanceCompanionsFlow,
                    effectiveNowFlow,
                    _includePkCarryoverFlow,
                    pkContextFlow,
                ) { windowIngestions, companions, nowMinuteEpoch, includeCarryover, pkContext ->
                    latestNowEpochSecond = nowMinuteEpoch
                    val (customSubstances, pkCustomizations, enabledExtraInteractions) = pkContext
                    val assembled = livePkTimelineAssembler.assemble(
                        windowIngestions = windowIngestions,
                        companions = companions,
                        customSubstances = customSubstances,
                        pkCustomizations = pkCustomizations,
                        enabledExtraInteractions = enabledExtraInteractions,
                        windowStartEpochSecond = spec.bufferStartEpochSecond,
                        windowEndEpochSecond = spec.bufferEndEpochSecond,
                        currentTimeEpochSecond = nowMinuteEpoch,
                        consumerName = null,
                        currentExperienceId = experienceId,
                        includeCarryover = includeCarryover,
                        includeUnconfirmedRoutineDoses = false,
                        gridSteps = spec.gridSteps,
                    )
                    if (assembled.simulation != null && assembled.simulation.profiles.isNotEmpty()) {
                        hasEverHadPkSimulation = true
                    }
                    val effectiveSimulation = assembled.simulation ?: if (hasEverHadPkSimulation && _pkCustomViewportFlow.value != null) {
                        ExperienceLivePkSimulation(
                            windowStartEpochSecond = spec.bufferStartEpochSecond,
                            windowEndEpochSecond = spec.bufferEndEpochSecond,
                            currentTimeEpochSecond = nowMinuteEpoch,
                            profiles = emptyList(),
                        )
                    } else {
                        null
                    }
                    PkWindowState(
                        simulation = effectiveSimulation,
                        activeDdiFindings = assembled.activeDdiFindings,
                    )
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = PkWindowState(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val pkViewportStateFlow: StateFlow<ExperiencePkViewportState> = combine(
        defaultPkWindowFlow,
        _pkCustomViewportFlow,
        _pkScrubEpochFlow,
        minuteNowFlow,
    ) { defaultWindow, customViewport, scrubEpoch, liveNowEpoch ->
        latestNowEpochSecond = liveNowEpoch
        if (defaultWindow == null) {
            ExperiencePkViewportState(nowEpochSecond = liveNowEpoch)
        } else {
            val (defaultStart, defaultEnd) = defaultWindow
            val (vpStart, vpEnd) = customViewport ?: defaultWindow
            val safeVpEnd = vpEnd.coerceAtLeast(vpStart + 3600L)
            val isAtDefault = customViewport == null || (
                abs(vpStart - defaultStart) <= 120L &&
                    abs(safeVpEnd - defaultEnd) <= 120L
                )
            val clampedScrub = when {
                scrubEpoch != null -> scrubEpoch.coerceIn(vpStart, safeVpEnd)
                isAtDefault && liveNowEpoch in vpStart..safeVpEnd -> liveNowEpoch
                else -> (vpStart + safeVpEnd) / 2L
            }
            ExperiencePkViewportState(
                viewportStartEpochSecond = vpStart,
                viewportEndEpochSecond = safeVpEnd,
                defaultStartEpochSecond = defaultStart,
                defaultEndEpochSecond = defaultEnd,
                scrubEpochSecond = clampedScrub,
                nowEpochSecond = liveNowEpoch,
                isViewportAtDefault = isAtDefault,
                isScrubPinned = scrubEpoch != null,
            )
        }
    }.stateIn(
        initialValue = ExperiencePkViewportState(nowEpochSecond = latestNowEpochSecond),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val livePkSimulationFlow: StateFlow<ExperienceLivePkSimulation?> =
        pkWindowStateFlow
            .map { it.simulation }
            .stateIn(
                initialValue = null,
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val enzymaticDdiFindingsFlow: StateFlow<List<EnzymaticDdiFinding>> =
        pkWindowStateFlow
            .map { it.activeDdiFindings }
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    private suspend fun loadScheduleHalfLifeMap(ingestions: List<Ingestion>): Map<Int, Double?> {
        val scheduleIds = ingestions.mapNotNull { it.routineScheduleId }.distinct()
        if (scheduleIds.isEmpty()) return emptyMap()
        val result = mutableMapOf<Int, Double?>()
        for (scheduleId in scheduleIds) {
            result[scheduleId] = routineDao.getSchedule(scheduleId)?.customHalfLifeHours
        }
        return result
    }

    private fun getIngestionElements(sortedIngestionsWith: List<IngestionWithAssociatedData>): List<IngestionElement> {
        return sortedIngestionsWith.map { ingestionWith ->
            val numDots =
                if (ingestionWith.ingestionWithCompanionAndCustomUnit.customUnit != null) {
                    ingestionWith.roaDose?.getNumDots(
                        ingestionDose = ingestionWith.ingestionWithCompanionAndCustomUnit.customUnitDose?.calculatedDose,
                        ingestionUnits = ingestionWith.ingestionWithCompanionAndCustomUnit.customUnit?.originalUnit
                    )
                } else {
                    ingestionWith.roaDose?.getNumDots(
                        ingestionWith.ingestionWithCompanionAndCustomUnit.ingestion.dose,
                        ingestionUnits = ingestionWith.ingestionWithCompanionAndCustomUnit.ingestion.units
                    )
                }
            IngestionElement(
                ingestionWithCompanionAndCustomUnit = ingestionWith.ingestionWithCompanionAndCustomUnit,
                roaDuration = ingestionWith.roaDuration,
                numDots = numDots
            )
        }
    }

    val interactionsFlow =
        combine(
            sortedIngestionsWithCompanionsFlow,
            combinationSettingsStorage.enabledInteractionsFlow,
            allCustomSubstancesFlow,
            pkCustomizationsFlow,
        ) { ingestions, enabledInteractions, customSubstances, _ ->
            val currentUserIngestions = ingestions.filter {
                it.ingestion.consumerName == null && it.ingestion.isConfirmed
            }
            val currentSubstanceNames = currentUserIngestions.map { it.ingestion.substanceName }
            val expStart = currentUserIngestions.minOfOrNull { it.ingestion.time }
                ?: ingestions.minOfOrNull { it.ingestion.time }
                ?: Instant.now()
            val expEnd = currentUserIngestions.maxOfOrNull { it.ingestion.endTime ?: it.ingestion.time }
                ?: ingestions.maxOfOrNull { it.ingestion.endTime ?: it.ingestion.time }
                ?: expStart
            val lookbackIngestions = routineDao.getRoutineIngestionsBetween(
                fromTime = expStart.minus(SmartExperienceSelector.MAX_INTERACTION_LOOKBACK_HOURS, ChronoUnit.HOURS),
                toTime = expEnd
            ).filter { routineIng ->
                routineIng.isConfirmed && routineIng.consumerName == null && routineIng.experienceId != experienceId
            }
            val residualRoutineIngestions = lookbackIngestions.filter { routineIng ->
                val windowHours = routineSchedulerManager.getInteractionWashoutHoursForIngestion(routineIng)
                SmartExperienceSelector.isRoutineDoseActiveForInteractions(
                    routineTime = routineIng.time,
                    experienceStartTime = expStart,
                    experienceEndTime = expEnd,
                    windowHours = windowHours
                )
            }
            val residualRoutineSubstances = residualRoutineIngestions.map { it.substanceName }
            val scheduleHalfLifeMap = loadScheduleHalfLifeMap(
                currentUserIngestions.map { it.ingestion } + residualRoutineIngestions
            )
            val resolvedAdditionalSubstances = buildList {
                (currentUserIngestions.map { it.ingestion } + residualRoutineIngestions).forEach { ing ->
                    unifiedSubstanceResolver.resolveSubstance(
                        substanceName = ing.substanceName,
                        customSubstances = customSubstances,
                        scheduleCustomHalfLifeHours = ing.routineScheduleId?.let { scheduleHalfLifeMap[it] },
                    )?.let { add(it) }
                }
            }
            val interactionsToCheck =
                (currentSubstanceNames + residualRoutineSubstances + enabledInteractions).distinct()
            return@combine interactionsToCheck.flatMapIndexed { index: Int, interaction: String ->
                return@flatMapIndexed interactionsToCheck.drop(index + 1).mapNotNull { other ->
                    interactionChecker.getInteractionBetween(
                        aName = interaction,
                        bName = other,
                        additionalSubstances = resolvedAdditionalSubstances,
                    )
                }
            }.sortedByDescending { it.interactionType.dangerCount }
        }
            .flowOn(Dispatchers.IO) // if this wasn't on the background the navigation from journal screen to this screen would jump
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val interactionExplanationsFlow = interactionsFlow.map { interactions ->
        interactions.flatMap {
            listOf(it.aName, it.bName)
        }.distinct().mapNotNull {
            val substance = substanceRepo.getSubstance(substanceName = it) ?: return@mapNotNull null
            return@mapNotNull InteractionExplanation(
                name = substance.name,
                url = substance.interactionExplanationURL
            )
        }
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun deleteExperience(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            medicationActionCoordinator.deleteExperienceWithInventory(experienceId = experienceId)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone()
            }
        }
    }

    fun saveLastIngestionTimeOfExperience() = viewModelScope.launch {
        val lastIngestionTime =
            ingestionElementsFlow.value.maxOfOrNull { it.ingestionWithCompanionAndCustomUnit.ingestion.time }
        if (lastIngestionTime != null) {
            userPreferences.saveLastIngestionTimeOfExperience(lastIngestionTime)
            userPreferences.saveClonedIngestionTime(null)
        }
    }

    val timelineDisplayOptionFlow = combine(
        dataForEffectTimelinesFlow,
        isTimelineHiddenFlow,
        ratingsFlow,
        timedNotesSortedFlow,
        ingestionElementsFlow,
        areSubstanceHeightsIndependentFlow
    ) { dataForEffectLines, isTimelineHidden, ratings, timedNotesSorted, ingestionElements, areSubstanceHeightsIndependent ->
        if (isTimelineHidden) {
            return@combine TimelineDisplayOption.Hidden
        } else if (dataForEffectLines.isEmpty()) {
            return@combine TimelineDisplayOption.NotWorthDrawing
        } else {
            val dataForRatings = ratings.mapNotNull {
                val ratingTime = it.time
                return@mapNotNull if (ratingTime == null) {
                    null
                } else {
                    DataForOneRating(
                        time = ratingTime,
                        option = it.option
                    )
                }
            }
            val dataForTimedNotes =
                timedNotesSorted.filter { it.isPartOfTimeline }
                    .map {
                        DataForOneTimedNote(time = it.time, color = it.color)
                    }
            val isWorthDrawing =
                ingestionElements.isNotEmpty() && !(ingestionElements.all { it.roaDuration == null } && dataForRatings.isEmpty() && dataForTimedNotes.isEmpty())
            if (isWorthDrawing) {
                val model = AllTimelinesModel(
                    dataForLines = dataForEffectLines,
                    dataForRatings = dataForRatings,
                    timedNotes = dataForTimedNotes,
                    areSubstanceHeightsIndependent = areSubstanceHeightsIndependent
                )
                return@combine TimelineDisplayOption.Shown(model)
            } else {
                return@combine TimelineDisplayOption.NotWorthDrawing
            }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = TimelineDisplayOption.Loading,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    companion object {
        internal const val EXPERIENCE_PK_BUFFER_MIN_SIDE_PAD_SECONDS: Long = 3L * 3600L

        fun getDataForEffectTimelines(
            ingestionElements: List<IngestionElement>,
            substances: List<Substance>
        ) =
            ingestionElements.map { oneElement ->
                val horizontalWeight = if (oneElement.numDots == null) {
                    0.5f
                } else if (oneElement.numDots > 4) {
                    1f
                } else {
                    oneElement.numDots.toFloat() / 4f
                }
                val ingestion = oneElement.ingestionWithCompanionAndCustomUnit.ingestion
                val canonical = SubstanceLocalizationHelper.getCanonicalEnglishName(ingestion.substanceName)
                val matchedSubstance = substances.firstOrNull { s ->
                    s.name.equals(ingestion.substanceName, ignoreCase = true) ||
                        (canonical != null && s.name.equals(canonical, ignoreCase = true)) ||
                        s.commonNames.any { alias -> alias.equals(ingestion.substanceName, ignoreCase = true) }
                }
                DataForOneEffectLine(
                    substanceName = ingestion.substanceName,
                    route = ingestion.administrationRoute,
                    roaDuration = oneElement.roaDuration,
                    height = getStrengthRelativeToCommonDose(
                        ingestion = oneElement.ingestionWithCompanionAndCustomUnit,
                        allIngestions = ingestionElements.map { it.ingestionWithCompanionAndCustomUnit },
                        roaDose = matchedSubstance?.getRoa(ingestion.administrationRoute)?.roaDose
                    ).toFloat(),
                    horizontalWeight = horizontalWeight,
                    color = oneElement.ingestionWithCompanionAndCustomUnit.substanceCompanion?.color
                        ?: AppColor.RED,
                    startTime = ingestion.time,
                    endTime = ingestion.endTime
                )
            }

        fun getCumulativeDoses(ingestions: List<IngestionWithAssociatedData>): List<CumulativeDose> {
            return ingestions.groupBy { it.ingestionWithCompanionAndCustomUnit.ingestion.substanceName }
                .map { groupedBySubstanceName ->
                    val ingestionsOfSameSubstance = groupedBySubstanceName.value
                    val cumulativeRouteDose =
                        ingestionsOfSameSubstance.groupBy { it.ingestionWithCompanionAndCustomUnit.ingestion.administrationRoute }
                            .mapNotNull { groupedByRoute ->
                                val groupedIngestions = groupedByRoute.value
                                if (groupedIngestions.any { it.ingestionWithCompanionAndCustomUnit.pureDose == null }) return@mapNotNull null
                                val firstIngestion =
                                    groupedIngestions.first().ingestionWithCompanionAndCustomUnit
                                val units = firstIngestion.originalUnit ?: return@mapNotNull null
                                if (groupedIngestions.any { it.ingestionWithCompanionAndCustomUnit.originalUnit != units }) return@mapNotNull null
                                val isEstimate =
                                    groupedIngestions.any { it.ingestionWithCompanionAndCustomUnit.ingestion.isDoseAnEstimate || it.ingestionWithCompanionAndCustomUnit.customUnit?.isEstimate ?: false }
                                val cumulativeDose =
                                    groupedIngestions.mapNotNull { it.ingestionWithCompanionAndCustomUnit.pureDose }
                                        .sum()
                                val sumVariance = groupedIngestions
                                    .mapNotNull { it.ingestionWithCompanionAndCustomUnit.pureDoseStandardDeviation }
                                    .filter { it.isFinite() && it > 0.0 }
                                    .sumOf { it * it }
                                val cumulativeDoseStandardDeviation = kotlin.math.sqrt(sumVariance)
                                val numDots = groupedIngestions.first().roaDose?.getNumDots(
                                    ingestionDose = cumulativeDose,
                                    ingestionUnits = units
                                )
                                CumulativeRouteAndDose(
                                    cumulativeDose = cumulativeDose,
                                    units = units,
                                    isEstimate = isEstimate,
                                    cumulativeDoseStandardDeviation = if (cumulativeDoseStandardDeviation > 0) cumulativeDoseStandardDeviation else null,
                                    numDots = numDots,
                                    route = firstIngestion.ingestion.administrationRoute,
                                    hasMoreThanOneIngestion = groupedIngestions.size > 1
                                )
                            }
                    return@map CumulativeDose(
                        substanceName = groupedBySubstanceName.key,
                        cumulativeRouteAndDose = cumulativeRouteDose
                    )
                }
                .filter { cumulativeDose ->
                    cumulativeDose.cumulativeRouteAndDose.isNotEmpty() && cumulativeDose.cumulativeRouteAndDose.any { it.hasMoreThanOneIngestion }
                }
        }
    }
}

inline fun <T1, T2, T3, T4, T5, T6, R> combine(
    flow: Flow<T1>,
    flow2: Flow<T2>,
    flow3: Flow<T3>,
    flow4: Flow<T4>,
    flow5: Flow<T5>,
    flow6: Flow<T6>,
    crossinline transform: suspend (T1, T2, T3, T4, T5, T6) -> R
): Flow<R> {
    return combine(
        flow,
        flow2,
        flow3,
        flow4,
        flow5,
        flow6
    ) { args: Array<*> ->
        @Suppress("UNCHECKED_CAST")
        transform(
            args[0] as T1,
            args[1] as T2,
            args[2] as T3,
            args[3] as T4,
            args[4] as T5,
            args[5] as T6,
        )
    }
}

sealed class TimelineDisplayOption {
    data object Loading : TimelineDisplayOption()
    data object Hidden : TimelineDisplayOption()
    data object NotWorthDrawing : TimelineDisplayOption()
    data class Shown(val allTimelinesModel: AllTimelinesModel) : TimelineDisplayOption()
}

data class IngestionWithAssociatedData(
    val ingestionWithCompanionAndCustomUnit: IngestionWithCompanionAndCustomUnit,
    val roaDuration: RoaDuration?,
    val roaDose: RoaDose?
)