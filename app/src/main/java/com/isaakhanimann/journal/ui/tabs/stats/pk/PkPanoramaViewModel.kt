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
import kotlin.math.abs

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

    /** 用户手动平移或双指缩放后的可见视口 (startEpochSec, endEpochSec)；null 表示跟随默认时间窗。 */
    private val _customViewportFlow = MutableStateFlow<Pair<Long, Long>?>(null)

    /** 后台曲线模拟缓冲区间 (bufferStartEpochSec, bufferEndEpochSec)；仅在逼近边缘或大幅缩放时更新。 */
    private val _bufferOverrideFlow = MutableStateFlow<Pair<Long, Long>?>(null)

    @Volatile
    private var latestDefaultViewport: Pair<Long, Long> =
        PkPanoramaRange.DAYS_3.computeWindowBounds(Instant.now().epochSecond)

    @Volatile
    private var latestBufferBounds: Pair<Long, Long> =
        computeSimulationBufferBounds(latestDefaultViewport.first, latestDefaultViewport.second)

    @Volatile
    private var latestNowEpochSecond: Long = Instant.now().epochSecond

    @Volatile
    private var latestDoseEpochForConsumer: Long? = null

    private data class IngestionMeta(
        val consumers: List<String>,
        val latestConfirmedEpochByConsumer: Map<String?, Long>,
        val unconfirmedEpochsByConsumer: Map<String?, List<Long>>,
    )

    private val currentTimeFlow: Flow<Instant> = flow {
        while (true) {
            emit(Instant.now())
            delay(timeMillis = 10_000L)
        }
    }

    private val minuteNowFlow: Flow<Long> = currentTimeFlow
        .map { now -> (now.epochSecond / 60L) * 60L }
        .distinctUntilChanged()

    private val ingestionMetaFlow: Flow<IngestionMeta> =
        experienceRepo.getSortedIngestions(limit = 500)
            .map { ingestions ->
                val consumers = ingestions
                    .mapNotNull { it.consumerName?.trim()?.takeIf { name -> name.isNotEmpty() } }
                    .distinct()
                    .sorted()
                val latestConfirmed = linkedMapOf<String?, Long>()
                val unconfirmed = linkedMapOf<String?, MutableList<Long>>()
                for (ing in ingestions) {
                    val key = ing.consumerName?.trim()?.takeIf { it.isNotEmpty() }
                    val ep = ing.time.epochSecond
                    if (ing.isConfirmed) {
                        val prev = latestConfirmed[key]
                        if (prev == null || ep > prev) {
                            latestConfirmed[key] = ep
                        }
                    } else {
                        unconfirmed.getOrPut(key) { mutableListOf() }.add(ep)
                    }
                }
                IngestionMeta(
                    consumers = consumers,
                    latestConfirmedEpochByConsumer = latestConfirmed,
                    unconfirmedEpochsByConsumer = unconfirmed,
                )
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

    private data class DefaultWindowSpec(
        val range: PkPanoramaRange,
        val consumerName: String?,
        val defaultViewportStart: Long,
        val defaultViewportEnd: Long,
        val nowEpochSecond: Long,
        val firstAnchorTime: Instant,
        val anchoredTitle: String?,
    )

    private val defaultWindowSpecFlow: Flow<DefaultWindowSpec> = combine(
        _selectedRangeFlow,
        _consumerNameFlow,
        minuteNowFlow,
        anchoredExperienceFlow,
        anchoredIngestionsFlow,
    ) { range, consumerName, nowEpoch, anchoredExp, anchoredIngestions ->
        latestNowEpochSecond = nowEpoch
        if (range == PkPanoramaRange.EXPERIENCE_WINDOW && anchoredExperienceId != null) {
            val normalizedConsumerName = consumerName?.trim()?.takeIf { it.isNotEmpty() }
            val matchingIngestions = anchoredIngestions
                .filter { it.ingestion.consumerName?.trim()?.takeIf { name -> name.isNotEmpty() } == normalizedConsumerName }
                .ifEmpty { anchoredIngestions }
            val firstTime = matchingIngestions.minOfOrNull { it.ingestion.time }
                ?: anchoredExp?.sortDate
                ?: Instant.ofEpochSecond(nowEpoch)
            val lastTime = matchingIngestions.maxOfOrNull { it.ingestion.endTime ?: it.ingestion.time }
                ?: firstTime
            val winStart = firstTime.minus(1, ChronoUnit.HOURS).epochSecond
            val plusFirst = firstTime.plus(24, ChronoUnit.HOURS).epochSecond
            val plusLast = lastTime.plus(18, ChronoUnit.HOURS).epochSecond
            val winEnd = maxOf(plusFirst, plusLast)
            latestDefaultViewport = winStart to winEnd
            DefaultWindowSpec(
                range = range,
                consumerName = consumerName,
                defaultViewportStart = winStart,
                defaultViewportEnd = winEnd,
                nowEpochSecond = nowEpoch,
                firstAnchorTime = firstTime,
                anchoredTitle = anchoredExp?.title,
            )
        } else {
            val (startSec, endSec) = range.computeWindowBounds(nowEpoch)
            latestDefaultViewport = startSec to endSec
            DefaultWindowSpec(
                range = range,
                consumerName = consumerName,
                defaultViewportStart = startSec,
                defaultViewportEnd = endSec,
                nowEpochSecond = nowEpoch,
                firstAnchorTime = Instant.ofEpochSecond(startSec),
                anchoredTitle = anchoredExp?.title,
            )
        }
    }.distinctUntilChanged()

    private data class BufferSimulationSpec(
        val defaultSpec: DefaultWindowSpec,
        val bufferStartEpochSecond: Long,
        val bufferEndEpochSecond: Long,
        val gridSteps: Int,
        val isCustomBuffer: Boolean,
    )

    private val bufferSpecFlow: Flow<BufferSimulationSpec> = combine(
        defaultWindowSpecFlow,
        _bufferOverrideFlow,
    ) { defaultSpec, overrideBounds ->
        val (bufStart, bufEnd) = overrideBounds ?: computeSimulationBufferBounds(
            viewportStartEpochSecond = defaultSpec.defaultViewportStart,
            viewportEndEpochSecond = defaultSpec.defaultViewportEnd,
        )
        latestBufferBounds = bufStart to bufEnd
        val refViewportSpan = _customViewportFlow.value?.let { (s, e) -> (e - s).coerceAtLeast(3600L) }
            ?: (defaultSpec.defaultViewportEnd - defaultSpec.defaultViewportStart).coerceAtLeast(3600L)
        val gridSteps = computeBufferGridSteps(
            baseGridSteps = defaultSpec.range.gridSteps,
            viewportSpanSeconds = refViewportSpan,
            bufferSpanSeconds = (bufEnd - bufStart).coerceAtLeast(3600L),
        )
        BufferSimulationSpec(
            defaultSpec = defaultSpec,
            bufferStartEpochSecond = bufStart,
            bufferEndEpochSecond = bufEnd,
            gridSteps = gridSteps,
            isCustomBuffer = overrideBounds != null,
        )
    }.distinctUntilChanged { old, new ->
        old.defaultSpec.range == new.defaultSpec.range &&
            old.defaultSpec.consumerName == new.defaultSpec.consumerName &&
            old.bufferStartEpochSecond == new.bufferStartEpochSecond &&
            old.bufferEndEpochSecond == new.bufferEndEpochSecond &&
            old.gridSteps == new.gridSteps &&
            old.defaultSpec.anchoredTitle == new.defaultSpec.anchoredTitle &&
            // 仅在默认视口下随分钟刷新重算；自由滑动到历史/未来时不打断当前缓冲
            (old.isCustomBuffer && new.isCustomBuffer || old.defaultSpec.nowEpochSecond == new.defaultSpec.nowEpochSecond)
    }

    private val pkContextFlow = combine(
        experienceRepo.getCustomSubstancesFlow(),
        pkCustomizationStore.customizationsFlow,
        combinationSettingsStorage.enabledInteractionsFlow,
    ) { customSubstances, pkCustomizations, enabledExtraInteractions ->
        Triple(customSubstances, pkCustomizations, enabledExtraInteractions)
    }

    private data class ComputedPanoramaPayload(
        val bufferSpec: BufferSimulationSpec,
        val assembly: LivePkAssemblyResult,
        val includeCarryover: Boolean,
        val includeUnconfirmed: Boolean,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val computedPayloadFlow: Flow<ComputedPanoramaPayload?> = bufferSpecFlow
        .flatMapLatest { spec ->
            val bufStartInstant = Instant.ofEpochSecond(spec.bufferStartEpochSecond)
            val bufEndInstant = Instant.ofEpochSecond(spec.bufferEndEpochSecond)
            val lookbackStart = bufStartInstant.minus(
                SmartExperienceSelector.MAX_PK_CARRYOVER_LOOKBACK_HOURS,
                ChronoUnit.HOURS
            )
            combine(
                experienceRepo.getIngestionsWithExperiencesFlow(
                    fromInstant = lookbackStart,
                    toInstant = bufEndInstant.plusSeconds(1)
                ),
                experienceRepo.getAllSubstanceCompanionsFlow(),
                pkContextFlow,
                _includeCarryoverFlow,
                _includeUnconfirmedFlow,
            ) { windowIngestions, companions, pkContext, includeCarryover, includeUnconfirmed ->
                val (customSubstances, pkCustomizations, enabledExtraInteractions) = pkContext
                val scopeExperienceId = if (spec.defaultSpec.range == PkPanoramaRange.EXPERIENCE_WINDOW && !spec.isCustomBuffer) {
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
                    windowStartEpochSecond = spec.bufferStartEpochSecond,
                    windowEndEpochSecond = spec.bufferEndEpochSecond,
                    currentTimeEpochSecond = spec.defaultSpec.nowEpochSecond,
                    consumerName = spec.defaultSpec.consumerName,
                    currentExperienceId = scopeExperienceId,
                    includeCarryover = includeCarryover,
                    includeUnconfirmedRoutineDoses = includeUnconfirmed,
                    gridSteps = spec.gridSteps,
                )
                ComputedPanoramaPayload(
                    bufferSpec = spec,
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
        val customViewport: Pair<Long, Long>?,
    )

    private val uiInteractionPrefsFlow: Flow<UiInteractionPrefs> = combine(
        combine(_chartLayoutFlow, _showDdiBaselineFlow, _hiddenKeysFlow) { layout, ddi, hidden ->
            Triple(layout, ddi, hidden)
        },
        combine(_expandedKeysFlow, _scrubEpochFlow, _customViewportFlow) { expanded, scrub, customVp ->
            Triple(expanded, scrub, customVp)
        },
    ) { left, right ->
        UiInteractionPrefs(
            chartLayout = left.first,
            showDdiBaseline = left.second,
            hiddenKeys = left.third,
            expandedKeys = right.first,
            scrubEpochSecond = right.second,
            customViewport = right.third,
        )
    }

    val uiState: StateFlow<PkPanoramaUiState> = combine(
        computedPayloadFlow,
        ingestionMetaFlow,
        uiInteractionPrefsFlow,
        minuteNowFlow,
    ) { payload, meta, prefs, liveNowEpoch ->
        if (payload == null) {
            val (initStart, initEnd) = latestDefaultViewport
            PkPanoramaUiState(
                isLoading = true,
                anchoredExperienceId = anchoredExperienceId,
                consumerName = _consumerNameFlow.value,
                availableConsumers = meta.consumers,
                selectedRange = _selectedRangeFlow.value,
                availableRanges = availableRanges,
                viewportStartEpochSecond = initStart,
                viewportEndEpochSecond = initEnd,
                isViewportAtDefault = true,
                nowEpochSecond = liveNowEpoch,
            )
        } else {
            val defaultSpec = payload.bufferSpec.defaultSpec
            val effectiveNow = maxOf(liveNowEpoch, defaultSpec.nowEpochSecond)
            val (vpStart, vpEnd) = prefs.customViewport
                ?: (defaultSpec.defaultViewportStart to defaultSpec.defaultViewportEnd)
            val safeVpEnd = vpEnd.coerceAtLeast(vpStart + 3600L)
            val isAtDefault = prefs.customViewport == null || (
                abs(vpStart - defaultSpec.defaultViewportStart) <= 120L &&
                    abs(safeVpEnd - defaultSpec.defaultViewportEnd) <= 120L
                )

            val consumerKey = defaultSpec.consumerName?.trim()?.takeIf { it.isNotEmpty() }
            val latestDoseEpoch = meta.latestConfirmedEpochByConsumer[consumerKey]
            latestDoseEpochForConsumer = latestDoseEpoch
            val hasPendingFuture = meta.unconfirmedEpochsByConsumer[consumerKey]
                .orEmpty()
                .any { it > effectiveNow }

            val sim = payload.assembly.simulation
            // 滑动即跟读（居中游标）：未通过点击/长按定格时，默认视口盯住此刻，滑动后自动跟随视口正中
            val clampedScrub = when {
                prefs.scrubEpochSecond != null -> prefs.scrubEpochSecond.coerceIn(vpStart, safeVpEnd)
                isAtDefault && effectiveNow in vpStart..safeVpEnd -> effectiveNow
                else -> (vpStart + safeVpEnd) / 2L
            }

            PkPanoramaUiState(
                isLoading = false,
                anchoredExperienceId = anchoredExperienceId,
                anchoredExperienceTitle = defaultSpec.anchoredTitle,
                consumerName = defaultSpec.consumerName,
                availableConsumers = meta.consumers,
                selectedRange = defaultSpec.range,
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
                viewportStartEpochSecond = vpStart,
                viewportEndEpochSecond = safeVpEnd,
                isViewportAtDefault = isAtDefault,
                hasPendingFutureRoutineDoses = hasPendingFuture,
                latestDoseEpochSecond = latestDoseEpoch,
                nowEpochSecond = effectiveNow,
                firstAnchorTime = defaultSpec.firstAnchorTime,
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
            viewportStartEpochSecond = latestDefaultViewport.first,
            viewportEndEpochSecond = latestDefaultViewport.second,
        )
    )

    fun selectRange(range: PkPanoramaRange) {
        _selectedRangeFlow.value = range
        _customViewportFlow.value = null
        _bufferOverrideFlow.value = null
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
        val (vpStart, vpEnd) = _customViewportFlow.value ?: latestDefaultViewport
        _scrubEpochFlow.value = epochSecond.coerceIn(vpStart, vpEnd)
    }

    fun panViewportBySeconds(deltaSeconds: Long) {
        if (deltaSeconds == 0L) return
        val defaultBounds = latestDefaultViewport
        val (curStart, curEnd) = _customViewportFlow.value ?: defaultBounds
        val span = (curEnd - curStart).coerceIn(PK_MIN_VIEWPORT_SPAN_SECONDS, PK_MAX_VIEWPORT_SPAN_SECONDS)
        val lowerAnchor = minOf(latestNowEpochSecond, defaultBounds.first)
        val upperAnchor = maxOf(latestNowEpochSecond, defaultBounds.second)
        val minStart = lowerAnchor - PK_MAX_PAN_OFFSET_SECONDS
        val maxStart = maxOf(minStart, upperAnchor + PK_MAX_PAN_OFFSET_SECONDS - span)
        val newStart = (curStart + deltaSeconds).coerceIn(minStart, maxStart)
        val newEnd = newStart + span
        _customViewportFlow.value = newStart to newEnd

        // 滑动即恢复居中跟读：清除临时点击定格，让游标平滑居中随曲线实时刷新
        _scrubEpochFlow.value = null
        maybeRecenterBuffer(newStart, newEnd)
    }

    fun zoomViewport(scaleFactor: Float, anchorFraction: Float) {
        if (!scaleFactor.isFinite() || abs(scaleFactor - 1f) < 0.002f) return
        val defaultBounds = latestDefaultViewport
        val (curStart, curEnd) = _customViewportFlow.value ?: defaultBounds
        val (rawStart, rawEnd) = computeZoomedViewport(
            currentStartEpochSecond = curStart,
            currentEndEpochSecond = curEnd,
            scaleFactor = scaleFactor,
            anchorFraction = anchorFraction,
        )
        val span = (rawEnd - rawStart).coerceIn(PK_MIN_VIEWPORT_SPAN_SECONDS, PK_MAX_VIEWPORT_SPAN_SECONDS)
        val lowerAnchor = minOf(latestNowEpochSecond, defaultBounds.first)
        val upperAnchor = maxOf(latestNowEpochSecond, defaultBounds.second)
        val minStart = lowerAnchor - PK_MAX_PAN_OFFSET_SECONDS
        val maxStart = maxOf(minStart, upperAnchor + PK_MAX_PAN_OFFSET_SECONDS - span)
        val newStart = rawStart.coerceIn(minStart, maxStart)
        val newEnd = newStart + span
        _customViewportFlow.value = newStart to newEnd

        _scrubEpochFlow.value?.let { currentScrub ->
            if (currentScrub !in newStart..newEnd) {
                _scrubEpochFlow.value = null
            }
        }
        maybeRecenterBuffer(newStart, newEnd)
    }

    fun jumpToLatestDose() {
        val targetEpoch = latestDoseEpochForConsumer ?: return
        val (curStart, curEnd) = _customViewportFlow.value ?: latestDefaultViewport
        val span = (curEnd - curStart).coerceAtLeast(PK_MIN_VIEWPORT_SPAN_SECONDS)
        val halfSpan = span / 2L
        val newStart = targetEpoch - halfSpan
        val newEnd = newStart + span
        _customViewportFlow.value = newStart to newEnd
        _scrubEpochFlow.value = null
        maybeRecenterBuffer(newStart, newEnd)
    }

    fun jumpScrubToNow() {
        val currentRange = _selectedRangeFlow.value
        if (currentRange == PkPanoramaRange.EXPERIENCE_WINDOW) {
            val (defStart, defEnd) = latestDefaultViewport
            if (latestNowEpochSecond !in defStart..defEnd) {
                _selectedRangeFlow.value = PkPanoramaRange.DAYS_3
            }
        }
        _customViewportFlow.value = null
        _bufferOverrideFlow.value = null
        _scrubEpochFlow.value = null
    }

    private fun maybeRecenterBuffer(viewportStart: Long, viewportEnd: Long) {
        val (bufStart, bufEnd) = _bufferOverrideFlow.value ?: latestBufferBounds
        if (shouldRecenterSimulationBuffer(viewportStart, viewportEnd, bufStart, bufEnd)) {
            val newBuffer = computeSimulationBufferBounds(viewportStart, viewportEnd)
            latestBufferBounds = newBuffer
            _bufferOverrideFlow.value = newBuffer
        }
    }
}
