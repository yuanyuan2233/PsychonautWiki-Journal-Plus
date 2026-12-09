/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.routine.SmartExperienceSelector
import com.isaakhanimann.journal.data.substances.PkCustomizationStore
import com.isaakhanimann.journal.ui.main.navigation.graphs.PkPanoramaRoute
import com.isaakhanimann.journal.ui.tabs.search.substance.LivePkAssemblyResult
import com.isaakhanimann.journal.ui.tabs.search.substance.LivePkTimelineAssembler
import com.isaakhanimann.journal.ui.tabs.settings.combinations.CombinationSettingsStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

@HiltViewModel
class PkPanoramaViewModel @Inject constructor(
    private val experienceRepo: ExperienceRepository,
    combinationSettingsStorage: CombinationSettingsStorage,
    pkCustomizationStore: PkCustomizationStore,
    private val livePkTimelineAssembler: LivePkTimelineAssembler,
    state: SavedStateHandle,
) : ViewModel() {

    private val route = state.toRoute<PkPanoramaRoute>()
    private val anchoredExperienceId: Int? = route.experienceId
    private val availableRanges: List<PkPanoramaRange> =
        PkPanoramaRange.availableRanges(hasAnchoredExperience = anchoredExperienceId != null)

    private val _consumerNameFlow = MutableStateFlow(route.consumerName)
    private val _selectedRangeFlow = MutableStateFlow(
        if (anchoredExperienceId != null) PkPanoramaRange.EXPERIENCE_WINDOW else PkPanoramaRange.DAYS_3
    )
    private val _chartLayoutFlow = MutableStateFlow(PkPanoramaChartLayout.OVERLAY)
    private val _includeCarryoverFlow = MutableStateFlow(true)
    private val _includeUnconfirmedFlow = MutableStateFlow(false)
    private val _showDdiBaselineFlow = MutableStateFlow(true)
    private val _hiddenKeysFlow = MutableStateFlow<Set<String>>(emptySet())
    private val _expandedKeysFlow = MutableStateFlow<Set<String>>(emptySet())
    private val _scrubEpochFlow = MutableStateFlow<Long?>(null)
    private val _zoomFactorFlow = MutableStateFlow(1f)

    private val currentTimeFlow: Flow<Instant> = flow {
        while (true) {
            emit(Instant.now())
            delay(timeMillis = 10_000L)
        }
    }

    private val minuteNowFlow: Flow<Long> = currentTimeFlow
        .map { now -> (now.epochSecond / 60L) * 60L }
        .distinctUntilChanged()

    private val availableConsumersFlow: Flow<List<String>> =
        experienceRepo.getSortedIngestions(limit = 500)
            .map { ingestions ->
                ingestions.mapNotNull { it.consumerName?.trim()?.takeIf { name -> name.isNotEmpty() } }
                    .distinct()
                    .sorted()
            }

    private val anchoredExperienceFlow = if (anchoredExperienceId != null) {
        experienceRepo.getExperienceFlow(anchoredExperienceId)
    } else {
        flowOf(null)
    }

    private val anchoredIngestionsFlow = if (anchoredExperienceId != null) {
        experienceRepo.getIngestionsWithCompanionsFlow(anchoredExperienceId)
    } else {
        flowOf(emptyList())
    }

    private data class WindowSpec(
        val range: PkPanoramaRange,
        val consumerName: String?,
        val winStart: Instant,
        val winEnd: Instant,
        val nowEpochSecond: Long,
        val firstAnchorTime: Instant,
        val anchoredTitle: String?,
    )

    private val windowSpecFlow: Flow<WindowSpec> = combine(
        _selectedRangeFlow,
        _consumerNameFlow,
        minuteNowFlow,
        anchoredExperienceFlow,
        anchoredIngestionsFlow,
    ) { range, consumerName, nowEpoch, anchoredExp, anchoredIngestions ->
        if (range == PkPanoramaRange.EXPERIENCE_WINDOW && anchoredExperienceId != null) {
            val matchingIngestions = anchoredIngestions
                .filter { it.ingestion.consumerName == consumerName }
                .ifEmpty { anchoredIngestions }
            val firstTime = matchingIngestions.minOfOrNull { it.ingestion.time }
                ?: anchoredExp?.sortDate
                ?: Instant.ofEpochSecond(nowEpoch)
            val lastTime = matchingIngestions.maxOfOrNull { it.ingestion.endTime ?: it.ingestion.time }
                ?: firstTime
            val winStart = firstTime.minus(1, ChronoUnit.HOURS)
            val plusFirst = firstTime.plus(24, ChronoUnit.HOURS)
            val plusLast = lastTime.plus(18, ChronoUnit.HOURS)
            val winEnd = if (plusLast.isAfter(plusFirst)) plusLast else plusFirst
            WindowSpec(
                range = range,
                consumerName = consumerName,
                winStart = winStart,
                winEnd = winEnd,
                nowEpochSecond = nowEpoch,
                firstAnchorTime = firstTime,
                anchoredTitle = anchoredExp?.title,
            )
        } else {
            val (startSec, endSec) = range.computeWindowBounds(nowEpoch)
            val startInstant = Instant.ofEpochSecond(startSec)
            val endInstant = Instant.ofEpochSecond(endSec)
            WindowSpec(
                range = range,
                consumerName = consumerName,
                winStart = startInstant,
                winEnd = endInstant,
                nowEpochSecond = nowEpoch,
                firstAnchorTime = startInstant,
                anchoredTitle = anchoredExp?.title,
            )
        }
    }.distinctUntilChanged()

    private val pkContextFlow = combine(
        experienceRepo.getCustomSubstancesFlow(),
        pkCustomizationStore.customizationsFlow,
        combinationSettingsStorage.enabledInteractionsFlow,
    ) { customSubstances, pkCustomizations, enabledExtraInteractions ->
        Triple(customSubstances, pkCustomizations, enabledExtraInteractions)
    }

    private data class ComputedPanoramaPayload(
        val spec: WindowSpec,
        val assembly: LivePkAssemblyResult,
        val includeCarryover: Boolean,
        val includeUnconfirmed: Boolean,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val computedPayloadFlow: Flow<ComputedPanoramaPayload?> = windowSpecFlow
        .flatMapLatest { spec ->
            val lookbackStart = spec.winStart.minus(
                SmartExperienceSelector.MAX_PK_CARRYOVER_LOOKBACK_HOURS,
                ChronoUnit.HOURS
            )
            combine(
                experienceRepo.getIngestionsWithExperiencesFlow(
                    fromInstant = lookbackStart,
                    toInstant = spec.winEnd.plusSeconds(1)
                ),
                experienceRepo.getAllSubstanceCompanionsFlow(),
                pkContextFlow,
                _includeCarryoverFlow,
                _includeUnconfirmedFlow,
            ) { windowIngestions, companions, pkContext, includeCarryover, includeUnconfirmed ->
                val (customSubstances, pkCustomizations, enabledExtraInteractions) = pkContext
                val scopeExperienceId = if (spec.range == PkPanoramaRange.EXPERIENCE_WINDOW) {
                    anchoredExperienceId
                } else {
                    null
                }
                val assembly = livePkTimelineAssembler.assemble(
                    windowIngestions = windowIngestions,
                    companions = companions,
                    customSubstances = customSubstances,
                    pkCustomizations = pkCustomizations,
                    enabledExtraInteractions = enabledExtraInteractions,
                    windowStartEpochSecond = spec.winStart.epochSecond,
                    windowEndEpochSecond = spec.winEnd.epochSecond,
                    currentTimeEpochSecond = spec.nowEpochSecond,
                    consumerName = spec.consumerName,
                    currentExperienceId = scopeExperienceId,
                    includeCarryover = includeCarryover,
                    includeUnconfirmedRoutineDoses = includeUnconfirmed,
                    gridSteps = spec.range.gridSteps,
                )
                ComputedPanoramaPayload(
                    spec = spec,
                    assembly = assembly,
                    includeCarryover = includeCarryover,
                    includeUnconfirmed = includeUnconfirmed,
                )
            }
        }
        .flowOn(Dispatchers.Default)

    private data class UiInteractionPrefs(
        val chartLayout: PkPanoramaChartLayout,
        val showDdiBaseline: Boolean,
        val hiddenKeys: Set<String>,
        val expandedKeys: Set<String>,
        val scrubEpochSecond: Long?,
        val zoomFactor: Float,
    )

    private val uiInteractionPrefsFlow: Flow<UiInteractionPrefs> = combine(
        combine(_chartLayoutFlow, _showDdiBaselineFlow, _hiddenKeysFlow) { layout, ddi, hidden ->
            Triple(layout, ddi, hidden)
        },
        combine(_expandedKeysFlow, _scrubEpochFlow, _zoomFactorFlow) { expanded, scrub, zoom ->
            Triple(expanded, scrub, zoom)
        },
    ) { left, right ->
        UiInteractionPrefs(
            chartLayout = left.first,
            showDdiBaseline = left.second,
            hiddenKeys = left.third,
            expandedKeys = right.first,
            scrubEpochSecond = right.second,
            zoomFactor = right.third,
        )
    }

    val uiState: StateFlow<PkPanoramaUiState> = combine(
        computedPayloadFlow,
        availableConsumersFlow,
        uiInteractionPrefsFlow,
    ) { payload, consumers, prefs ->
        if (payload == null) {
            PkPanoramaUiState(
                isLoading = true,
                anchoredExperienceId = anchoredExperienceId,
                consumerName = _consumerNameFlow.value,
                availableConsumers = consumers,
                selectedRange = _selectedRangeFlow.value,
                availableRanges = availableRanges,
            )
        } else {
            val sim = payload.assembly.simulation
            val clampedScrub = if (sim != null) {
                val winStart = sim.windowStartEpochSecond
                val winEnd = sim.windowEndEpochSecond
                val rawScrub = prefs.scrubEpochSecond ?: payload.spec.nowEpochSecond.coerceIn(winStart, winEnd)
                rawScrub.coerceIn(winStart, winEnd)
            } else {
                null
            }
            PkPanoramaUiState(
                isLoading = false,
                anchoredExperienceId = anchoredExperienceId,
                anchoredExperienceTitle = payload.spec.anchoredTitle,
                consumerName = payload.spec.consumerName,
                availableConsumers = consumers,
                selectedRange = payload.spec.range,
                availableRanges = availableRanges,
                chartLayout = prefs.chartLayout,
                includeCarryover = payload.includeCarryover,
                includeUnconfirmedRoutineDoses = payload.includeUnconfirmed,
                showUnadjustedDdiBaseline = prefs.showDdiBaseline,
                simulation = sim,
                activeDdiFindings = payload.assembly.activeDdiFindings,
                unmodeledSubstances = payload.assembly.unmodeledSubstances,
                hiddenSubstanceKeys = prefs.hiddenKeys,
                expandedSubstanceKeys = prefs.expandedKeys,
                scrubEpochSecond = clampedScrub,
                zoomFactor = prefs.zoomFactor,
                nowEpochSecond = payload.spec.nowEpochSecond,
                firstAnchorTime = payload.spec.firstAnchorTime,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = PkPanoramaUiState(
            isLoading = true,
            anchoredExperienceId = anchoredExperienceId,
            consumerName = route.consumerName,
            selectedRange = if (anchoredExperienceId != null) PkPanoramaRange.EXPERIENCE_WINDOW else PkPanoramaRange.DAYS_3,
            availableRanges = availableRanges,
        )
    )

    fun selectRange(range: PkPanoramaRange) {
        _selectedRangeFlow.value = range
        _scrubEpochFlow.value = null
    }

    fun selectConsumer(consumerName: String?) {
        _consumerNameFlow.value = consumerName
        _hiddenKeysFlow.value = emptySet()
        _expandedKeysFlow.value = emptySet()
    }

    fun selectChartLayout(layout: PkPanoramaChartLayout) {
        _chartLayoutFlow.value = layout
    }

    fun setIncludeCarryover(include: Boolean) {
        _includeCarryoverFlow.value = include
    }

    fun setIncludeUnconfirmedRoutineDoses(include: Boolean) {
        _includeUnconfirmedFlow.value = include
    }

    fun setShowUnadjustedDdiBaseline(show: Boolean) {
        _showDdiBaselineFlow.value = show
    }

    fun toggleSubstanceVisibility(canonicalName: String) {
        _hiddenKeysFlow.update { current ->
            if (canonicalName in current) current - canonicalName else current + canonicalName
        }
    }

    fun showAllSubstances() {
        _hiddenKeysFlow.value = emptySet()
    }

    fun toggleSubstanceExpanded(canonicalName: String) {
        _expandedKeysFlow.update { current ->
            if (canonicalName in current) current - canonicalName else current + canonicalName
        }
    }

    fun expandAllSubstances(canonicalNames: List<String>) {
        _expandedKeysFlow.value = canonicalNames.toSet()
    }

    fun collapseAllSubstances() {
        _expandedKeysFlow.value = emptySet()
    }

    fun updateScrubEpochSecond(epochSecond: Long) {
        _scrubEpochFlow.value = epochSecond
    }

    fun jumpScrubToNow() {
        _scrubEpochFlow.value = null
    }

    fun updateZoomFactor(zoom: Float) {
        _zoomFactorFlow.value = zoom.coerceIn(1f, 5f)
    }
}
