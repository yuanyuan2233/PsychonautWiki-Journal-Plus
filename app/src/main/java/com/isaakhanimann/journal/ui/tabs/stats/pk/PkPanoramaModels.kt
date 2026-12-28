/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.annotation.StringRes
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import com.isaakhanimann.journal.ui.tabs.search.substance.UnmodeledPkSubstance
import java.time.Instant
import kotlin.math.roundToInt
import kotlin.math.roundToLong

const val PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS: Long = 2L * 3600L
const val PK_MIN_VIEWPORT_SPAN_SECONDS: Long = 6L * 3600L
const val PK_MAX_VIEWPORT_SPAN_SECONDS: Long = 90L * 24L * 3600L
const val PK_MAX_PAN_OFFSET_SECONDS: Long = 3650L * 24L * 3600L

enum class PkPanoramaRange(
    @StringRes val labelRes: Int,
    val pastHours: Long,
    val futureHours: Long,
    val gridSteps: Int,
) {
    EXPERIENCE_WINDOW(R.string.pk_panorama_range_experience, 0L, 0L, 180),
    HOURS_24(R.string.pk_panorama_range_24h, 12L, 12L, 160),
    DAYS_3(R.string.pk_panorama_range_3d, 36L, 36L, 240),
    DAYS_7(R.string.pk_panorama_range_7d, 84L, 84L, 320),
    DAYS_14(R.string.pk_panorama_range_14d, 168L, 168L, 400),
    DAYS_30(R.string.pk_panorama_range_30d, 360L, 360L, 480);

    fun computeWindowBounds(nowEpochSecond: Long): Pair<Long, Long> {
        val safePast = pastHours.coerceAtLeast(1L)
        val safeFuture = futureHours.coerceAtLeast(1L)
        return (nowEpochSecond - safePast * 3600L) to (nowEpochSecond + safeFuture * 3600L)
    }

    companion object {
        fun availableRanges(hasAnchoredExperience: Boolean): List<PkPanoramaRange> {
            return if (hasAnchoredExperience) {
                entries
            } else {
                entries.filter { it != EXPERIENCE_WINDOW }
            }
        }
    }
}

/**
 * 围绕当前可见视口计算前后预计算缓冲区边界：
 * 左右各延展 [bufferSideMultiplier] 倍视口跨度（默认 1.5×，总宽约 4× 视口），
 * 让单指左右自由平移在缓冲区内实现 60fps 零卡顿滑动。
 */
fun computeSimulationBufferBounds(
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    bufferSideMultiplier: Double = 1.5,
    minSidePadSeconds: Long = 12L * 3600L,
): Pair<Long, Long> {
    val span = (viewportEndEpochSecond - viewportStartEpochSecond).coerceAtLeast(3600L)
    val sidePad = (span * bufferSideMultiplier).roundToLong().coerceAtLeast(minSidePadSeconds)
    return (viewportStartEpochSecond - sidePad) to (viewportEndEpochSecond + sidePad)
}

/**
 * 判断当前可见视口是否逼近预计算缓冲区边缘，或因大幅缩放导致网格分辨率失配，
 * 需要后台触发一次无缝缓冲重算。
 */
fun shouldRecenterSimulationBuffer(
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    bufferStartEpochSecond: Long,
    bufferEndEpochSecond: Long,
): Boolean {
    val span = (viewportEndEpochSecond - viewportStartEpochSecond).coerceAtLeast(3600L)
    val bufferSpan = (bufferEndEpochSecond - bufferStartEpochSecond).coerceAtLeast(3600L)
    val edgeMargin = (span * 0.35).roundToLong()
    if (viewportStartEpochSecond < bufferStartEpochSecond + edgeMargin) return true
    if (viewportEndEpochSecond > bufferEndEpochSecond - edgeMargin) return true
    if (bufferSpan > span * 8L || bufferSpan < (span * 1.8).roundToLong()) return true
    return false
}

/**
 * 以手势焦点 [anchorFraction] 为锚点计算双指缩放后的新视口起止时间戳。
 * [scaleFactor] > 1 表示放大（缩短时间跨度），< 1 表示缩小（拉长时间跨度）。
 */
fun computeZoomedViewport(
    currentStartEpochSecond: Long,
    currentEndEpochSecond: Long,
    scaleFactor: Float,
    anchorFraction: Float,
    minSpanSeconds: Long = PK_MIN_VIEWPORT_SPAN_SECONDS,
    maxSpanSeconds: Long = PK_MAX_VIEWPORT_SPAN_SECONDS,
): Pair<Long, Long> {
    if (!scaleFactor.isFinite() || scaleFactor <= 0f) {
        return currentStartEpochSecond to currentEndEpochSecond
    }
    val oldSpan = (currentEndEpochSecond - currentStartEpochSecond).coerceAtLeast(3600L)
    val safeAnchor = anchorFraction.coerceIn(0f, 1f).toDouble()
    val newSpan = (oldSpan.toDouble() / scaleFactor.toDouble())
        .coerceIn(minSpanSeconds.toDouble(), maxSpanSeconds.toDouble())
        .roundToLong()
    val anchorEpoch = currentStartEpochSecond + (oldSpan * safeAnchor).roundToLong()
    val newStart = anchorEpoch - (newSpan * safeAnchor).roundToLong()
    return newStart to (newStart + newSpan)
}

/**
 * 按缓冲区与可见视口的宽度比例动态分配采样网格点数，保证视口内曲线光滑且计算耗时可控。
 */
fun computeBufferGridSteps(
    baseGridSteps: Int,
    viewportSpanSeconds: Long,
    bufferSpanSeconds: Long,
): Int {
    val ratio = (bufferSpanSeconds.toDouble() / viewportSpanSeconds.coerceAtLeast(3600L).toDouble())
        .coerceIn(1.0, 5.0)
    return (baseGridSteps * (ratio * 0.65).coerceAtLeast(1.2))
        .roundToInt()
        .coerceIn(240, 720)
}

/**
 * 智能纵轴上限档位：
 * - 当视口内最高浓度 >= 40%（或完全无有效曲线）时保持 100% 满量程；
 * - 当视口内最高浓度 < 40% 时自动按整洁档位（50% / 30% / 20% / 10%）放大纵轴，
 *   并保留约 18% 顶部余量，避免低浓度衰减贴底成直线。
 */
fun computeSmartYAxisMaxFraction(viewportMaxNormalized: Float): Float {
    if (!viewportMaxNormalized.isFinite() || viewportMaxNormalized <= 0.001f) return 1.0f
    if (viewportMaxNormalized >= 0.40f) return 1.0f
    val withHeadroom = viewportMaxNormalized * 1.18f
    return when {
        withHeadroom <= 0.10f -> 0.10f
        withHeadroom <= 0.20f -> 0.20f
        withHeadroom <= 0.30f -> 0.30f
        else -> 0.50f
    }
}

enum class PkPanoramaChartLayout(@StringRes val labelRes: Int) {
    OVERLAY(R.string.pk_panorama_layout_overlay),
    MULTI_TRACK(R.string.pk_panorama_layout_tracks),
}

data class PkPanoramaUiState(
    val isLoading: Boolean = true,
    val anchoredExperienceId: Int? = null,
    val anchoredExperienceTitle: String? = null,
    val consumerName: String? = null,
    val availableConsumers: List<String> = emptyList(),
    val selectedRange: PkPanoramaRange = PkPanoramaRange.DAYS_3,
    val availableRanges: List<PkPanoramaRange> = PkPanoramaRange.availableRanges(false),
    val chartLayout: PkPanoramaChartLayout = PkPanoramaChartLayout.OVERLAY,
    val includeCarryover: Boolean = true,
    val includeUnconfirmedRoutineDoses: Boolean = false,
    val showUnadjustedDdiBaseline: Boolean = true,
    val simulation: ExperienceLivePkSimulation? = null,
    val activeDdiFindings: List<EnzymaticDdiFinding> = emptyList(),
    val unmodeledSubstances: List<UnmodeledPkSubstance> = emptyList(),
    val hiddenSubstanceKeys: Set<String> = emptySet(),
    val expandedSubstanceKeys: Set<String> = emptySet(),
    val scrubEpochSecond: Long? = null,
    val viewportStartEpochSecond: Long = Instant.now().epochSecond - 36L * 3600L,
    val viewportEndEpochSecond: Long = Instant.now().epochSecond + 36L * 3600L,
    val isViewportAtDefault: Boolean = true,
    val hasPendingFutureRoutineDoses: Boolean = false,
    val latestDoseEpochSecond: Long? = null,
    val nowEpochSecond: Long = Instant.now().epochSecond,
    val firstAnchorTime: Instant = Instant.now(),
)
