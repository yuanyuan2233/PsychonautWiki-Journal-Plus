/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.PkLegendChip
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatCompactHours
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatEquivalentDoseMg
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import com.isaakhanimann.journal.ui.tabs.search.substance.PkPoint
import com.isaakhanimann.journal.ui.tabs.search.substance.PkSampleAtTime
import com.isaakhanimann.journal.ui.tabs.search.substance.SubstanceLivePkProfile
import com.isaakhanimann.journal.ui.utils.getStringOfPattern
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class AxisTimeTick(
    val epochSecond: Long,
    val fraction: Float,
    val label: String,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PkPanoramaMainChartCard(
    visibleProfiles: List<SubstanceLivePkProfile>,
    hasAnyProfilesInBuffer: Boolean,
    chartLayout: PkPanoramaChartLayout,
    showUnadjustedDdiBaseline: Boolean,
    includeUnconfirmedRoutineDoses: Boolean,
    hasPendingFutureRoutineDoses: Boolean,
    latestDoseEpochSecond: Long?,
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    isViewportAtDefault: Boolean,
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
    onPanSeconds: (Long) -> Unit,
    onZoom: (scaleFactor: Float, anchorFraction: Float) -> Unit,
    onScrubChange: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onJumpToLatestDose: () -> Unit,
    onToggleUnconfirmedRoutineDoses: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val haptic = LocalHapticFeedback.current
    val textMeasurer = rememberTextMeasurer()

    val safeVpEnd = viewportEndEpochSecond.coerceAtLeast(viewportStartEpochSecond + 3600L)
    val vpSpanSeconds = safeVpEnd - viewportStartEpochSecond
    val vpSpanHours = vpSpanSeconds / 3600.0
    val scrubFrac = ((scrubEpochSecond - viewportStartEpochSecond).toDouble() / vpSpanSeconds.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
    val nowFrac: Float? = when {
        nowEpochSecond in viewportStartEpochSecond..safeVpEnd ->
            ((nowEpochSecond - viewportStartEpochSecond).toDouble() / vpSpanSeconds.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        nowEpochSecond < viewportStartEpochSecond -> 0f
        else -> null
    }
    val isEntirelyFuture = nowEpochSecond <= viewportStartEpochSecond
    val isCursorNearNow = abs(scrubEpochSecond - nowEpochSecond) <= 120L
    val showJumpToNow = !isViewportAtDefault || !isCursorNearNow

    val samplesByCanonical = remember(visibleProfiles, scrubEpochSecond) {
        visibleProfiles.associate { profile ->
            val scrubHoursFromBuffer = ((scrubEpochSecond - profile.windowStartEpochSecond).toDouble() / 3600.0)
                .toFloat()
                .coerceIn(0f, profile.totalHorizonHours.coerceAtLeast(0f))
            profile.canonicalName to PkCurveCalculator.sampleProfileAtHours(profile, scrubHoursFromBuffer)
        }
    }

    val overlayYAxisMaxFrac = remember(visibleProfiles, showUnadjustedDdiBaseline, viewportStartEpochSecond, safeVpEnd) {
        val vpPeak = computeViewportPeakNormalized(
            profiles = visibleProfiles,
            showUnadjustedDdiBaseline = showUnadjustedDdiBaseline,
            viewportStartEpochSecond = viewportStartEpochSecond,
            viewportEndEpochSecond = safeVpEnd,
        )
        computeSmartYAxisMaxFraction(vpPeak)
    }

    val singleProfileMgPerNormUnit = remember(visibleProfiles) {
        visibleProfiles.singleOrNull()?.let { resolveMgPerNormalizedUnit(it) }
    }

    val hasVisibleMetaboliteDash = remember(visibleProfiles) {
        visibleProfiles.any { it.metaboliteSeries.isNotEmpty() }
    }

    val hasPendingDoseInViewport = remember(visibleProfiles, viewportStartEpochSecond, safeVpEnd) {
        visibleProfiles.any { profile ->
            profile.doseEventsInWindow.any { !it.isConfirmed && it.timeEpochSecond in viewportStartEpochSecond..safeVpEnd }
        }
    }

    val ticks = remember(viewportStartEpochSecond, safeVpEnd) {
        computeNiceTimeTicks(
            viewportStartEpochSecond = viewportStartEpochSecond,
            viewportEndEpochSecond = safeVpEnd,
        )
    }

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    val futureShadeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.065f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.78f)
    val cursorLineColor = MaterialTheme.colorScheme.primary
    val baselineCurveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val nowBadgeBg = MaterialTheme.colorScheme.errorContainer
    val nowBadgeFg = MaterialTheme.colorScheme.onErrorContainer
    val axisTextStyle = remember(axisLabelColor) {
        TextStyle(
            color = axisLabelColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Normal,
        )
    }
    val eqAxisTextStyle = remember(axisLabelColor) {
        TextStyle(
            color = axisLabelColor.copy(alpha = 0.78f),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val nowBadgeStyle = remember(nowBadgeFg) {
        TextStyle(
            color = nowBadgeFg,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    val nowBadgeLabel = stringResource(R.string.pk_panorama_cursor_now)

    var measuredPlotLeftPx by remember { mutableFloatStateOf(0f) }
    var measuredPlotWidthPx by remember { mutableFloatStateOf(1f) }

    val latestVpStart by rememberUpdatedState(viewportStartEpochSecond)
    val latestVpEnd by rememberUpdatedState(safeVpEnd)
    val latestOnPan by rememberUpdatedState(onPanSeconds)
    val latestOnZoom by rememberUpdatedState(onZoom)
    val latestOnScrub by rememberUpdatedState(onScrubChange)

    val gestureModifier = Modifier.pkTimelineGestures(
        plotLeftPx = { measuredPlotLeftPx },
        plotWidthPx = { measuredPlotWidthPx },
        viewportStartEpochSecond = { latestVpStart },
        viewportEndEpochSecond = { latestVpEnd },
        onPanSeconds = { latestOnPan(it) },
        onZoom = { scale, anchor -> latestOnZoom(scale, anchor) },
        onScrubToEpoch = { latestOnScrub(it) },
        onLongPressScrubFeedback = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        },
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶部紧凑读数头：游标时间 + 相对此刻标签 + 回到此刻按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val cursorTimeStr = Instant.ofEpochSecond(scrubEpochSecond)
                        .getStringOfPattern("MM/dd HH:mm")
                    Text(
                        text = cursorTimeStr,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    val relText = formatRelativeToNow(
                        targetEpochSecond = scrubEpochSecond,
                        nowEpochSecond = nowEpochSecond,
                        isZh = isZh,
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isCursorNearNow) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Text(
                            text = relText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCursorNearNow) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            maxLines = 1,
                        )
                    }
                    if (!isViewportAtDefault) {
                        Text(
                            text = "· ${formatCompactHours(vpSpanHours, isZh)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }

                if (showJumpToNow) {
                    Surface(
                        onClick = onJumpToNow,
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.MyLocation,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.pk_panorama_cursor_reset_now),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                            )
                        }
                    }
                } else if (isEntirelyFuture) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = stringResource(R.string.pk_panorama_chart_future_only_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            maxLines = 1,
                        )
                    }
                }
            }

            // 游标时刻各药物实时读数摘要 + 虚线代谢物/空心待确认点图例说明
            if (visibleProfiles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    visibleProfiles.forEach { profile ->
                        val subColor = profile.color.getComposeColor(isDarkTheme)
                        val sample = samplesByCanonical[profile.canonicalName]
                        val pct = sample?.let { "${(it.normalizedTotal * 100f).roundToInt()}%" } ?: "--"
                        val eq = sample?.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
                        PkLegendChip(
                            color = subColor,
                            isDashed = false,
                            text = "${profile.displayName} $pct$eq"
                        )
                    }
                    if (hasVisibleMetaboliteDash) {
                        PkLegendChip(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            isDashed = true,
                            text = stringResource(R.string.pk_panorama_legend_primary_metabolite)
                        )
                    }
                    if (hasPendingDoseInViewport) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                            )
                            Text(
                                text = stringResource(R.string.pk_panorama_legend_pending_dose),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 主交互绘图区（支持直接单指自由平移居中跟读、点击/长按定格游标、双指缩放）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(gestureModifier)
            ) {
                if (visibleProfiles.isEmpty() || chartLayout == PkPanoramaChartLayout.OVERLAY) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(216.dp)
                    ) {
                        val yAxisWidth = 34.dp.toPx()
                        val padRight = 8.dp.toPx()
                        val padTop = 18.dp.toPx()
                        val padBottom = 22.dp.toPx()
                        val plotLeft = yAxisWidth
                        val plotW = (size.width - plotLeft - padRight).coerceAtLeast(1f)
                        val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                        measuredPlotLeftPx = plotLeft
                        measuredPlotWidthPx = plotW

                        drawViewportBackdropAndAxes(
                            plotLeft = plotLeft,
                            padTop = padTop,
                            plotW = plotW,
                            plotH = plotH,
                            yAxisMaxFrac = overlayYAxisMaxFrac,
                            mgPerNormUnit = singleProfileMgPerNormUnit,
                            gridColor = gridColor,
                            futureShadeColor = futureShadeColor,
                            nowFrac = nowFrac,
                            ticks = ticks,
                            textMeasurer = textMeasurer,
                            axisTextStyle = axisTextStyle,
                            eqAxisTextStyle = eqAxisTextStyle,
                            showYAxisLabels = true,
                        )

                        if (visibleProfiles.isNotEmpty()) {
                            val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                            val metDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))

                            clipRect(
                                left = plotLeft,
                                top = padTop - 4.dp.toPx(),
                                right = plotLeft + plotW,
                                bottom = padTop + plotH + 6.dp.toPx(),
                            ) {
                                visibleProfiles.forEach { profile ->
                                    val subColor = profile.color.getComposeColor(isDarkTheme)
                                    val bufStart = profile.windowStartEpochSecond
                                    if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                                        drawPkSeriesInViewport(
                                            points = profile.unadjustedTotalActivePoints,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = viewportStartEpochSecond,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = overlayYAxisMaxFrac,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = baselineCurveColor,
                                            strokeWidth = 1.5.dp.toPx(),
                                            withGradientFill = false,
                                            pathEffect = baselineDash,
                                        )
                                    }
                                    drawPkSeriesInViewport(
                                        points = profile.totalActivePoints,
                                        bufferStartEpochSecond = bufStart,
                                        viewportStartEpochSecond = viewportStartEpochSecond,
                                        viewportEndEpochSecond = safeVpEnd,
                                        yAxisMaxFrac = overlayYAxisMaxFrac,
                                        plotLeft = plotLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        color = subColor,
                                        strokeWidth = 2.6.dp.toPx(),
                                        withGradientFill = true,
                                        fillAlpha = 0.13f,
                                    )
                                    val primaryMet = profile.metaboliteSeries
                                        .maxByOrNull { it.halfLifeHours * it.exposureRatio }
                                    if (primaryMet != null) {
                                        drawPkSeriesInViewport(
                                            points = primaryMet.points,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = viewportStartEpochSecond,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = overlayYAxisMaxFrac,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = subColor.copy(alpha = 0.78f),
                                            strokeWidth = 1.5.dp.toPx(),
                                            withGradientFill = false,
                                            pathEffect = metDash,
                                        )
                                    }
                                    profile.doseEventsInWindow.forEach { ev ->
                                        if (ev.timeEpochSecond in viewportStartEpochSecond..safeVpEnd) {
                                            val xFrac = ((ev.timeEpochSecond - viewportStartEpochSecond).toDouble() /
                                                vpSpanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
                                            drawDoseEventMarker(
                                                center = Offset(plotLeft + plotW * xFrac, padTop + plotH),
                                                subColor = subColor,
                                                surfaceColor = surfaceColor,
                                                isConfirmed = ev.isConfirmed,
                                                radiusPx = 3.3.dp.toPx(),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        drawNowAndCursorMarkers(
                            plotLeft = plotLeft,
                            padTop = padTop,
                            plotW = plotW,
                            plotH = plotH,
                            nowFrac = nowFrac,
                            scrubFrac = scrubFrac,
                            isCursorNearNow = isCursorNearNow,
                            nowLineColor = nowLineColor,
                            cursorLineColor = cursorLineColor,
                            nowBadgeLabel = nowBadgeLabel,
                            nowBadgeBg = nowBadgeBg,
                            nowBadgeStyle = nowBadgeStyle,
                            textMeasurer = textMeasurer,
                        )

                        if (visibleProfiles.isNotEmpty()) {
                            val cursorX = plotLeft + plotW * scrubFrac
                            visibleProfiles.forEach { profile ->
                                val sample = samplesByCanonical[profile.canonicalName] ?: return@forEach
                                val subColor = profile.color.getComposeColor(isDarkTheme)
                                val scaledY = (sample.normalizedTotal / overlayYAxisMaxFrac).coerceIn(0f, 1f)
                                val py = padTop + plotH * (1f - scaledY)
                                drawCircle(
                                    color = surfaceColor,
                                    radius = 5.2.dp.toPx(),
                                    center = Offset(cursorX, py),
                                )
                                drawCircle(
                                    color = subColor,
                                    radius = 3.6.dp.toPx(),
                                    center = Offset(cursorX, py),
                                )
                            }
                        }
                    }

                    if (visibleProfiles.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = if (hasAnyProfilesInBuffer) {
                                        stringResource(R.string.pk_panorama_filter_clear_hint)
                                    } else {
                                        stringResource(R.string.pk_panorama_chart_empty_viewport)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (!hasAnyProfilesInBuffer &&
                                    latestDoseEpochSecond != null &&
                                    latestDoseEpochSecond !in viewportStartEpochSecond..safeVpEnd
                                ) {
                                    val latestDateStr = Instant.ofEpochSecond(latestDoseEpochSecond)
                                        .getStringOfPattern("MM/dd")
                                    Surface(
                                        onClick = onJumpToLatestDose,
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.History,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = stringResource(R.string.pk_panorama_chart_jump_latest_dose, latestDateStr),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // 共享时间轴分轨视图（每条轨独立智能纵轴，支持拖拽平移与双指缩放）
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        visibleProfiles.forEach { profile ->
                            val sample = samplesByCanonical[profile.canonicalName]
                            val subColor = profile.color.getComposeColor(isDarkTheme)
                            val pctText = sample?.let { "${(it.normalizedTotal * 100f).roundToInt()}%" } ?: "--"
                            val eqText = sample?.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
                            val trackYMax = remember(profile, showUnadjustedDdiBaseline, viewportStartEpochSecond, safeVpEnd) {
                                computeSmartYAxisMaxFraction(
                                    computeViewportPeakNormalized(
                                        profiles = listOf(profile),
                                        showUnadjustedDdiBaseline = showUnadjustedDdiBaseline,
                                        viewportStartEpochSecond = viewportStartEpochSecond,
                                        viewportEndEpochSecond = safeVpEnd,
                                    )
                                )
                            }
                            val trackMgPerNorm = remember(profile) { resolveMgPerNormalizedUnit(profile) }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(subColor)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = profile.displayName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = "$pctText$eqText",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = subColor
                                    )
                                }
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(66.dp)
                                ) {
                                    val yAxisWidth = 28.dp.toPx()
                                    val padRight = 4.dp.toPx()
                                    val padTop = 6.dp.toPx()
                                    val padBottom = 6.dp.toPx()
                                    val plotLeft = yAxisWidth
                                    val plotW = (size.width - plotLeft - padRight).coerceAtLeast(1f)
                                    val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                                    measuredPlotLeftPx = plotLeft
                                    measuredPlotWidthPx = plotW

                                    drawViewportBackdropAndAxes(
                                        plotLeft = plotLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        yAxisMaxFrac = trackYMax,
                                        mgPerNormUnit = trackMgPerNorm,
                                        gridColor = gridColor,
                                        futureShadeColor = futureShadeColor,
                                        nowFrac = nowFrac,
                                        ticks = ticks,
                                        textMeasurer = textMeasurer,
                                        axisTextStyle = axisTextStyle,
                                        eqAxisTextStyle = eqAxisTextStyle,
                                        showYAxisLabels = true,
                                        showXAxisLabels = false,
                                        showMidEqLabel = false,
                                    )

                                    val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                                    val metDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                                    val bufStart = profile.windowStartEpochSecond

                                    clipRect(
                                        left = plotLeft,
                                        top = padTop - 2.dp.toPx(),
                                        right = plotLeft + plotW,
                                        bottom = padTop + plotH + 4.dp.toPx(),
                                    ) {
                                        if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                                            drawPkSeriesInViewport(
                                                points = profile.unadjustedTotalActivePoints,
                                                bufferStartEpochSecond = bufStart,
                                                viewportStartEpochSecond = viewportStartEpochSecond,
                                                viewportEndEpochSecond = safeVpEnd,
                                                yAxisMaxFrac = trackYMax,
                                                plotLeft = plotLeft,
                                                padTop = padTop,
                                                plotW = plotW,
                                                plotH = plotH,
                                                color = baselineCurveColor,
                                                strokeWidth = 1.4.dp.toPx(),
                                                withGradientFill = false,
                                                pathEffect = baselineDash,
                                            )
                                        }
                                        drawPkSeriesInViewport(
                                            points = profile.totalActivePoints,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = viewportStartEpochSecond,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = trackYMax,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = subColor,
                                            strokeWidth = 2.4.dp.toPx(),
                                            withGradientFill = true,
                                            fillAlpha = 0.16f,
                                        )
                                        val primaryMet = profile.metaboliteSeries
                                            .maxByOrNull { it.halfLifeHours * it.exposureRatio }
                                        if (primaryMet != null) {
                                            drawPkSeriesInViewport(
                                                points = primaryMet.points,
                                                bufferStartEpochSecond = bufStart,
                                                viewportStartEpochSecond = viewportStartEpochSecond,
                                                viewportEndEpochSecond = safeVpEnd,
                                                yAxisMaxFrac = trackYMax,
                                                plotLeft = plotLeft,
                                                padTop = padTop,
                                                plotW = plotW,
                                                plotH = plotH,
                                                color = subColor.copy(alpha = 0.78f),
                                                strokeWidth = 1.4.dp.toPx(),
                                                withGradientFill = false,
                                                pathEffect = metDash,
                                            )
                                        }
                                        profile.doseEventsInWindow.forEach { ev ->
                                            if (ev.timeEpochSecond in viewportStartEpochSecond..safeVpEnd) {
                                                val xFrac = ((ev.timeEpochSecond - viewportStartEpochSecond).toDouble() /
                                                    vpSpanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
                                                drawDoseEventMarker(
                                                    center = Offset(plotLeft + plotW * xFrac, padTop + plotH),
                                                    subColor = subColor,
                                                    surfaceColor = surfaceColor,
                                                    isConfirmed = ev.isConfirmed,
                                                    radiusPx = 2.8.dp.toPx(),
                                                )
                                            }
                                        }
                                    }

                                    drawNowAndCursorMarkers(
                                        plotLeft = plotLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        nowFrac = nowFrac,
                                        scrubFrac = scrubFrac,
                                        isCursorNearNow = isCursorNearNow,
                                        nowLineColor = nowLineColor,
                                        cursorLineColor = cursorLineColor,
                                        nowBadgeLabel = null,
                                        nowBadgeBg = nowBadgeBg,
                                        nowBadgeStyle = nowBadgeStyle,
                                        textMeasurer = textMeasurer,
                                    )

                                    if (sample != null) {
                                        val cursorX = plotLeft + plotW * scrubFrac
                                        val scaledY = (sample.normalizedTotal / trackYMax).coerceIn(0f, 1f)
                                        val py = padTop + plotH * (1f - scaledY)
                                        drawCircle(
                                            color = surfaceColor,
                                            radius = 4.4.dp.toPx(),
                                            center = Offset(cursorX, py),
                                        )
                                        drawCircle(
                                            color = subColor,
                                            radius = 3.1.dp.toPx(),
                                            center = Offset(cursorX, py),
                                        )
                                    }
                                }
                            }
                        }

                        // 分轨底部的共享时间轴刻度
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(20.dp)
                                .padding(horizontal = 8.dp)
                        ) {
                            val plotLeft = 28.dp.toPx()
                            val padRight = 4.dp.toPx()
                            val plotW = (size.width - plotLeft - padRight).coerceAtLeast(1f)
                            drawXAxisLabels(
                                plotLeft = plotLeft,
                                labelTop = 2.dp.toPx(),
                                plotW = plotW,
                                ticks = ticks,
                                textMeasurer = textMeasurer,
                                axisTextStyle = axisTextStyle,
                            )
                        }
                    }
                }
            }

            // 包含未来区间且存在待确认日程（或已手动开启）时，支持一键纳入 / 一键取消未来预测
            if (safeVpEnd > nowEpochSecond && (hasPendingFutureRoutineDoses || includeUnconfirmedRoutineDoses)) {
                val isIncluded = includeUnconfirmedRoutineDoses
                Surface(
                    onClick = { onToggleUnconfirmedRoutineDoses(!isIncluded) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isIncluded) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.60f)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = if (isIncluded) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                },
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = stringResource(
                                    if (isIncluded) R.string.pk_panorama_chart_pending_cancel
                                    else R.string.pk_panorama_chart_pending_prompt
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (isIncluded) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isIncluded) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            // 底部轻量提示行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.pk_panorama_chart_gesture_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (nowFrac != null && nowFrac < 0.98f) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.pk_panorama_chart_future_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun SubstanceMiniSparkline(
    profile: SubstanceLivePkProfile,
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    scrubEpochSecond: Long?,
    nowEpochSecond: Long,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val subColor = profile.color.getComposeColor(isDarkTheme)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
    val cursorLineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    val safeVpEnd = viewportEndEpochSecond.coerceAtLeast(viewportStartEpochSecond + 3600L)
    val spanSec = safeVpEnd - viewportStartEpochSecond
    val nowFrac = if (nowEpochSecond in viewportStartEpochSecond..safeVpEnd) {
        ((nowEpochSecond - viewportStartEpochSecond).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
    } else null
    val scrubFrac = scrubEpochSecond?.let {
        ((it - viewportStartEpochSecond).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
    }
    val sparkYMax = remember(profile, viewportStartEpochSecond, safeVpEnd) {
        computeSmartYAxisMaxFraction(
            computeViewportPeakNormalized(
                profiles = listOf(profile),
                showUnadjustedDdiBaseline = false,
                viewportStartEpochSecond = viewportStartEpochSecond,
                viewportEndEpochSecond = safeVpEnd,
            )
        )
    }

    Canvas(modifier = modifier) {
        val pad = 3.dp.toPx()
        val plotW = (size.width - pad * 2f).coerceAtLeast(1f)
        val plotH = (size.height - pad * 2f).coerceAtLeast(1f)
        drawLine(
            color = gridColor,
            start = Offset(pad, pad + plotH),
            end = Offset(pad + plotW, pad + plotH),
            strokeWidth = 1.dp.toPx()
        )
        clipRect(
            left = pad,
            top = pad - 1.dp.toPx(),
            right = pad + plotW,
            bottom = pad + plotH + 1.dp.toPx(),
        ) {
            drawPkSeriesInViewport(
                points = profile.totalActivePoints,
                bufferStartEpochSecond = profile.windowStartEpochSecond,
                viewportStartEpochSecond = viewportStartEpochSecond,
                viewportEndEpochSecond = safeVpEnd,
                yAxisMaxFrac = sparkYMax,
                plotLeft = pad,
                padTop = pad,
                plotW = plotW,
                plotH = plotH,
                color = subColor,
                strokeWidth = 2.dp.toPx(),
                withGradientFill = true,
                fillAlpha = 0.16f,
            )
        }
        if (nowFrac != null) {
            val nx = pad + plotW * nowFrac
            drawLine(
                color = nowLineColor,
                start = Offset(nx, pad),
                end = Offset(nx, pad + plotH),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            )
        }
        if (scrubFrac != null) {
            val cx = pad + plotW * scrubFrac
            drawLine(
                color = cursorLineColor,
                start = Offset(cx, pad),
                end = Offset(cx, pad + plotH),
                strokeWidth = 1.2.dp.toPx()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubstanceExpandedDetailChart(
    profile: SubstanceLivePkProfile,
    sampleAtCursor: PkSampleAtTime,
    showUnadjustedDdiBaseline: Boolean,
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val textMeasurer = rememberTextMeasurer()
    val baseColor = profile.color.getComposeColor(isDarkTheme)
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val metPalette = remember(tertiaryColor) {
        listOf(
            tertiaryColor,
            Color(0xFFE67E22),
            Color(0xFF00897B),
        )
    }
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    val futureShadeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.78f)
    val cursorLineColor = MaterialTheme.colorScheme.primary
    val baselineCurveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val nowBadgeBg = MaterialTheme.colorScheme.errorContainer
    val nowBadgeFg = MaterialTheme.colorScheme.onErrorContainer
    val axisTextStyle = remember(axisLabelColor) {
        TextStyle(color = axisLabelColor, fontSize = 9.5.sp)
    }
    val eqAxisTextStyle = remember(axisLabelColor) {
        TextStyle(color = axisLabelColor.copy(alpha = 0.78f), fontSize = 9.sp, fontWeight = FontWeight.Medium)
    }
    val nowBadgeStyle = remember(nowBadgeFg) {
        TextStyle(color = nowBadgeFg, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
    }

    val safeVpEnd = viewportEndEpochSecond.coerceAtLeast(viewportStartEpochSecond + 3600L)
    val spanSec = safeVpEnd - viewportStartEpochSecond
    val nowFrac = when {
        nowEpochSecond in viewportStartEpochSecond..safeVpEnd ->
            ((nowEpochSecond - viewportStartEpochSecond).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
        nowEpochSecond < viewportStartEpochSecond -> 0f
        else -> null
    }
    val scrubFrac = ((scrubEpochSecond - viewportStartEpochSecond).toDouble() / spanSec.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
    val isCursorNearNow = abs(scrubEpochSecond - nowEpochSecond) <= 120L
    val hasMetabolites = profile.metaboliteSeries.isNotEmpty()
    val ticks = remember(viewportStartEpochSecond, safeVpEnd) {
        computeNiceTimeTicks(viewportStartEpochSecond, safeVpEnd)
    }
    val detailYMax = remember(profile, showUnadjustedDdiBaseline, viewportStartEpochSecond, safeVpEnd) {
        computeSmartYAxisMaxFraction(
            computeViewportPeakNormalized(
                profiles = listOf(profile),
                showUnadjustedDdiBaseline = showUnadjustedDdiBaseline,
                viewportStartEpochSecond = viewportStartEpochSecond,
                viewportEndEpochSecond = safeVpEnd,
            )
        )
    }
    val mgPerNormUnit = remember(profile) { resolveMgPerNormalizedUnit(profile) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(164.dp)
                ) {
                    val plotLeft = 30.dp.toPx()
                    val padRight = 6.dp.toPx()
                    val padTop = 10.dp.toPx()
                    val padBottom = 20.dp.toPx()
                    val plotW = (size.width - plotLeft - padRight).coerceAtLeast(1f)
                    val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)

                    drawViewportBackdropAndAxes(
                        plotLeft = plotLeft,
                        padTop = padTop,
                        plotW = plotW,
                        plotH = plotH,
                        yAxisMaxFrac = detailYMax,
                        mgPerNormUnit = mgPerNormUnit,
                        gridColor = gridColor,
                        futureShadeColor = futureShadeColor,
                        nowFrac = nowFrac,
                        ticks = ticks,
                        textMeasurer = textMeasurer,
                        axisTextStyle = axisTextStyle,
                        eqAxisTextStyle = eqAxisTextStyle,
                        showYAxisLabels = true,
                    )

                    val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                    val dashPattern = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                    val bufStart = profile.windowStartEpochSecond

                    clipRect(
                        left = plotLeft,
                        top = padTop - 3.dp.toPx(),
                        right = plotLeft + plotW,
                        bottom = padTop + plotH + 5.dp.toPx(),
                    ) {
                        if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                            drawPkSeriesInViewport(
                                points = profile.unadjustedTotalActivePoints,
                                bufferStartEpochSecond = bufStart,
                                viewportStartEpochSecond = viewportStartEpochSecond,
                                viewportEndEpochSecond = safeVpEnd,
                                yAxisMaxFrac = detailYMax,
                                plotLeft = plotLeft,
                                padTop = padTop,
                                plotW = plotW,
                                plotH = plotH,
                                color = baselineCurveColor,
                                strokeWidth = 1.6.dp.toPx(),
                                withGradientFill = false,
                                pathEffect = baselineDash,
                            )
                        }

                        if (hasMetabolites) {
                            drawPkSeriesInViewport(
                                points = profile.totalActivePoints,
                                bufferStartEpochSecond = bufStart,
                                viewportStartEpochSecond = viewportStartEpochSecond,
                                viewportEndEpochSecond = safeVpEnd,
                                yAxisMaxFrac = detailYMax,
                                plotLeft = plotLeft,
                                padTop = padTop,
                                plotW = plotW,
                                plotH = plotH,
                                color = baseColor,
                                strokeWidth = 2.8.dp.toPx(),
                                withGradientFill = true,
                            )
                        }

                        val parentColor = if (hasMetabolites) secondaryColor else baseColor
                        val isProdrug = profile.pk.pkRole == "PRODRUG"
                        drawPkSeriesInViewport(
                            points = profile.parentPoints,
                            bufferStartEpochSecond = bufStart,
                            viewportStartEpochSecond = viewportStartEpochSecond,
                            viewportEndEpochSecond = safeVpEnd,
                            yAxisMaxFrac = detailYMax,
                            plotLeft = plotLeft,
                            padTop = padTop,
                            plotW = plotW,
                            plotH = plotH,
                            color = parentColor,
                            strokeWidth = if (hasMetabolites) 1.9.dp.toPx() else 2.7.dp.toPx(),
                            withGradientFill = !hasMetabolites,
                            pathEffect = if (isProdrug) dashPattern else null,
                        )

                        profile.metaboliteSeries.forEachIndexed { idx, met ->
                            val metColor = metPalette[idx % metPalette.size]
                            drawPkSeriesInViewport(
                                points = met.points,
                                bufferStartEpochSecond = bufStart,
                                viewportStartEpochSecond = viewportStartEpochSecond,
                                viewportEndEpochSecond = safeVpEnd,
                                yAxisMaxFrac = detailYMax,
                                plotLeft = plotLeft,
                                padTop = padTop,
                                plotW = plotW,
                                plotH = plotH,
                                color = metColor,
                                strokeWidth = 2.1.dp.toPx(),
                                withGradientFill = false,
                                pathEffect = dashPattern,
                            )
                        }

                        profile.doseEventsInWindow.forEach { ev ->
                            if (ev.timeEpochSecond in viewportStartEpochSecond..safeVpEnd) {
                                val xFrac = ((ev.timeEpochSecond - viewportStartEpochSecond).toDouble() /
                                    spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
                                drawDoseEventMarker(
                                    center = Offset(plotLeft + plotW * xFrac, padTop + plotH),
                                    subColor = baseColor,
                                    surfaceColor = surfaceColor,
                                    isConfirmed = ev.isConfirmed,
                                    radiusPx = 3.2.dp.toPx(),
                                )
                            }
                        }
                    }

                    drawNowAndCursorMarkers(
                        plotLeft = plotLeft,
                        padTop = padTop,
                        plotW = plotW,
                        plotH = plotH,
                        nowFrac = nowFrac,
                        scrubFrac = scrubFrac,
                        isCursorNearNow = isCursorNearNow,
                        nowLineColor = nowLineColor,
                        cursorLineColor = cursorLineColor,
                        nowBadgeLabel = null,
                        nowBadgeBg = nowBadgeBg,
                        nowBadgeStyle = nowBadgeStyle,
                        textMeasurer = textMeasurer,
                    )
                }
            }
        }

        // 母体与代谢物游标时刻图例与分层读数
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val eqHint = sampleAtCursor.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
            if (hasMetabolites) {
                PkLegendChip(
                    color = baseColor,
                    isDashed = false,
                    text = stringResource(
                        R.string.pk_panorama_legend_total_active,
                        (sampleAtCursor.normalizedTotal * 100f).roundToInt(),
                        eqHint
                    )
                )
            }
            val parentColor = if (hasMetabolites) secondaryColor else baseColor
            val parentPct = "${(sampleAtCursor.normalizedParent * 100f).roundToInt()}%"
            val parentEq = if (!hasMetabolites) eqHint else ""
            PkLegendChip(
                color = parentColor,
                isDashed = profile.pk.pkRole == "PRODRUG",
                text = stringResource(
                    R.string.pk_panorama_legend_parent,
                    profile.displayName,
                    parentPct,
                    parentEq
                )
            )
            profile.metaboliteSeries.forEachIndexed { idx, met ->
                val metColor = metPalette[idx % metPalette.size]
                val metPct = sampleAtCursor.metaboliteNormalized[met.name]?.let {
                    " · ${(it * 100f).roundToInt()}%"
                } ?: ""
                val hl = formatCompactHours(met.halfLifeHours, isZh)
                PkLegendChip(
                    color = metColor,
                    isDashed = true,
                    text = "${met.name} (t½ $hl)$metPct"
                )
            }
            if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                PkLegendChip(
                    color = baselineCurveColor,
                    isDashed = true,
                    text = stringResource(R.string.journal_pk_unadjusted_baseline)
                )
            }
        }
    }
}

internal fun computeViewportPeakNormalized(
    profiles: List<SubstanceLivePkProfile>,
    showUnadjustedDdiBaseline: Boolean,
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
): Float {
    var peak = 0f
    fun scanSeries(points: List<PkPoint>, bufStart: Long) {
        if (points.isEmpty()) return
        var firstIdx = -1
        var lastIdx = -1
        for (i in points.indices) {
            val ep = bufStart + (points[i].hoursFromStart * 3600.0).toLong()
            if (ep >= viewportStartEpochSecond && firstIdx == -1) firstIdx = i
            if (ep <= viewportEndEpochSecond) lastIdx = i
        }
        if (firstIdx == -1 || lastIdx == -1) return
        val start = (firstIdx - 1).coerceAtLeast(0)
        val end = (lastIdx + 1).coerceAtMost(points.lastIndex)
        for (i in start..end) {
            val v = points[i].normalizedValue
            if (v > peak) peak = v
        }
    }
    profiles.forEach { profile ->
        val bufStart = profile.windowStartEpochSecond
        scanSeries(profile.totalActivePoints, bufStart)
        scanSeries(profile.parentPoints, bufStart)
        profile.metaboliteSeries.forEach { met -> scanSeries(met.points, bufStart) }
        if (showUnadjustedDdiBaseline) {
            scanSeries(profile.unadjustedTotalActivePoints, bufStart)
        }
    }
    return peak.coerceIn(0f, 1f)
}

internal fun resolveMgPerNormalizedUnit(profile: SubstanceLivePkProfile): Double? {
    val refPoint = profile.totalActivePoints
        .filter { it.normalizedValue > 0.01f && it.activeEquivalentMg != null && it.activeEquivalentMg > 0.0 }
        .maxByOrNull { it.normalizedValue }
        ?: return null
    val mg = refPoint.activeEquivalentMg ?: return null
    return (mg / refPoint.normalizedValue.toDouble()).takeIf { it.isFinite() && it > 0.0 }
}

internal fun DrawScope.drawDoseEventMarker(
    center: Offset,
    subColor: Color,
    surfaceColor: Color,
    isConfirmed: Boolean,
    radiusPx: Float,
) {
    if (isConfirmed) {
        drawCircle(
            color = surfaceColor,
            radius = radiusPx + 1.2.dp.toPx(),
            center = center,
        )
        drawCircle(
            color = subColor,
            radius = radiusPx,
            center = center,
        )
    } else {
        drawCircle(
            color = surfaceColor,
            radius = radiusPx + 0.5.dp.toPx(),
            center = center,
        )
        drawCircle(
            color = subColor,
            radius = radiusPx,
            center = center,
            style = Stroke(width = 1.8.dp.toPx()),
        )
    }
}

/**
 * 零冲突图表手势识别器：
 * - 单指左右拖动：平滑平移时间轴并居中跟读（不拦截上下滑动，保证外层 LazyColumn 流畅滚动）；
 * - 单指轻点或长按拖动：临时定格/滑动游标时刻查看各药精准数值；
 * - 双指捏合：以手势中心为焦点自由缩放时间跨度。
 */
internal fun Modifier.pkTimelineGestures(
    plotLeftPx: () -> Float,
    plotWidthPx: () -> Float,
    viewportStartEpochSecond: () -> Long,
    viewportEndEpochSecond: () -> Long,
    onPanSeconds: (Long) -> Unit,
    onZoom: (scaleFactor: Float, anchorFraction: Float) -> Unit,
    onScrubToEpoch: (Long) -> Unit,
    onLongPressScrubFeedback: () -> Unit,
): Modifier = pointerInput(Unit) {
    val touchSlop = viewConfiguration.touchSlop
    val longPressTimeoutMs = 260L

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val startNano = System.nanoTime()
        val downPos = down.position

        // 0 = 未判定, 1 = 单指横向平移, 2 = 长按游标拖动, 3 = 双指缩放/平移
        var gestureMode = 0
        var totalDx = 0f
        var totalDy = 0f
        var pendingPanPx = 0f

        fun xToFraction(xPx: Float): Float {
            val w = plotWidthPx().coerceAtLeast(1f)
            return ((xPx - plotLeftPx()) / w).coerceIn(0f, 1f)
        }

        fun xToEpoch(xPx: Float): Long {
            val start = viewportStartEpochSecond()
            val end = viewportEndEpochSecond()
            val span = (end - start).coerceAtLeast(3600L)
            return start + (span.toDouble() * xToFraction(xPx)).roundToLong()
        }

        fun flushPan(dxPx: Float) {
            pendingPanPx += dxPx
            val w = plotWidthPx().coerceAtLeast(1f)
            val span = (viewportEndEpochSecond() - viewportStartEpochSecond()).coerceAtLeast(3600L)
            val secPerPx = span.toDouble() / w.toDouble()
            val deltaSeconds = (-pendingPanPx * secPerPx).toLong()
            if (deltaSeconds != 0L) {
                onPanSeconds(deltaSeconds)
                pendingPanPx += (deltaSeconds.toDouble() / secPerPx).toFloat()
            }
        }

        while (true) {
            val event = if (gestureMode == 0) {
                val elapsedMs = (System.nanoTime() - startNano) / 1_000_000L
                val waitMs = (longPressTimeoutMs - elapsedMs).coerceAtLeast(1L)
                withTimeoutOrNull(waitMs) { awaitPointerEvent() }
            } else {
                awaitPointerEvent()
            }

            if (event == null) {
                gestureMode = 2
                onLongPressScrubFeedback()
                onScrubToEpoch(xToEpoch(downPos.x))
                continue
            }

            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                if (gestureMode == 0) {
                    onScrubToEpoch(xToEpoch(downPos.x))
                }
                break
            }

            if (pressed.size >= 2) {
                gestureMode = 3
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()
                val centroid = event.calculateCentroid(useCurrent = true)
                if (zoom.isFinite() && abs(zoom - 1f) > 0.002f && centroid != Offset.Unspecified) {
                    onZoom(zoom, xToFraction(centroid.x))
                }
                if (abs(pan.x) > 0.5f) {
                    flushPan(pan.x)
                }
                event.changes.forEach { it.consume() }
                continue
            }

            val change = pressed.first()
            val delta = change.positionChange()

            when (gestureMode) {
                0 -> {
                    totalDx += delta.x
                    totalDy += delta.y
                    if (hypot(totalDx, totalDy) > touchSlop) {
                        if (abs(totalDy) > abs(totalDx) * 1.15f) {
                            break
                        } else {
                            gestureMode = 1
                            flushPan(totalDx)
                            change.consume()
                        }
                    }
                }
                1 -> {
                    if (delta.x != 0f) {
                        flushPan(delta.x)
                    }
                    change.consume()
                }
                2 -> {
                    onScrubToEpoch(xToEpoch(change.position.x))
                    change.consume()
                }
                3 -> {
                    if (delta.x != 0f) {
                        flushPan(delta.x)
                    }
                    change.consume()
                }
            }
        }
    }
}

internal fun DrawScope.drawPkSeriesInViewport(
    points: List<PkPoint>,
    bufferStartEpochSecond: Long,
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    yAxisMaxFrac: Float,
    plotLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    color: Color,
    strokeWidth: Float,
    withGradientFill: Boolean,
    fillAlpha: Float = 0.20f,
    pathEffect: PathEffect? = null,
) {
    if (points.size < 2) return
    val spanSec = (viewportEndEpochSecond - viewportStartEpochSecond).coerceAtLeast(3600L).toDouble()
    val safeYMax = yAxisMaxFrac.coerceIn(0.05f, 1f)

    var firstVisible = -1
    var lastVisible = -1
    for (i in points.indices) {
        val epoch = bufferStartEpochSecond + points[i].hoursFromStart * 3600.0
        if (epoch >= viewportStartEpochSecond && firstVisible == -1) {
            firstVisible = i
        }
        if (epoch <= viewportEndEpochSecond) {
            lastVisible = i
        }
    }
    if (firstVisible == -1 || lastVisible == -1) return

    val startIdx = (firstVisible - 1).coerceAtLeast(0)
    val endIdx = (lastVisible + 1).coerceAtMost(points.lastIndex)
    if (endIdx - startIdx < 1) return

    val linePath = Path()
    val fillPath = Path()
    var firstPx = 0f
    var lastPx = 0f

    for (idx in startIdx..endIdx) {
        val pt = points[idx]
        val epoch = bufferStartEpochSecond + pt.hoursFromStart * 3600.0
        val xFrac = ((epoch - viewportStartEpochSecond) / spanSec).toFloat()
        val yFrac = (pt.normalizedValue / safeYMax).coerceIn(0f, 1f)
        val px = plotLeft + plotW * xFrac
        val py = padTop + plotH * (1f - yFrac)
        if (idx == startIdx) {
            firstPx = px
            linePath.moveTo(px, py)
            fillPath.moveTo(px, padTop + plotH)
            fillPath.lineTo(px, py)
        } else {
            linePath.lineTo(px, py)
            fillPath.lineTo(px, py)
        }
        lastPx = px
    }
    fillPath.lineTo(lastPx, padTop + plotH)
    fillPath.lineTo(firstPx, padTop + plotH)
    fillPath.close()

    if (withGradientFill) {
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = fillAlpha), color.copy(alpha = 0.01f)),
                startY = padTop,
                endY = padTop + plotH
            )
        )
    }
    drawPath(
        path = linePath,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = pathEffect
        )
    )
}

internal fun DrawScope.drawViewportBackdropAndAxes(
    plotLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    yAxisMaxFrac: Float,
    mgPerNormUnit: Double?,
    gridColor: Color,
    futureShadeColor: Color,
    nowFrac: Float?,
    ticks: List<AxisTimeTick>,
    textMeasurer: TextMeasurer,
    axisTextStyle: TextStyle,
    eqAxisTextStyle: TextStyle,
    showYAxisLabels: Boolean = true,
    showXAxisLabels: Boolean = true,
    showMidEqLabel: Boolean = true,
) {
    // 未来消除预测阴影区
    if (nowFrac != null && nowFrac < 0.998f) {
        val startX = plotLeft + plotW * nowFrac.coerceIn(0f, 1f)
        drawRect(
            color = futureShadeColor,
            topLeft = Offset(startX, padTop),
            size = Size((plotLeft + plotW - startX).coerceAtLeast(0f), plotH),
        )
    }

    // 水平网格线 + 智能纵轴百分比刻度 + 单药等效剂量参考刻度
    val dashGrid = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
    val safeYMax = yAxisMaxFrac.coerceIn(0.05f, 1f)
    listOf(0f, 0.5f, 1f).forEach { frac ->
        val y = padTop + plotH * (1f - frac)
        drawLine(
            color = if (frac == 0f) gridColor.copy(alpha = 0.72f) else gridColor,
            start = Offset(plotLeft, y),
            end = Offset(plotLeft + plotW, y),
            strokeWidth = 1.dp.toPx(),
            pathEffect = if (frac == 0.5f) dashGrid else null,
        )
        if (showYAxisLabels) {
            val pctValue = (frac * safeYMax * 100f).roundToInt()
            val label = "$pctValue%"
            val layoutResult = textMeasurer.measure(label, axisTextStyle)
            val tx = (plotLeft - layoutResult.size.width - 5.dp.toPx()).coerceAtLeast(0f)
            val ty = (y - layoutResult.size.height / 2f).coerceIn(0f, size.height - layoutResult.size.height)
            drawText(
                textLayoutResult = layoutResult,
                topLeft = Offset(tx, ty),
            )
        }
        if (mgPerNormUnit != null && frac > 0f && (frac == 1f || showMidEqLabel)) {
            val eqText = "≈ ${formatEquivalentDoseMg(frac * safeYMax * mgPerNormUnit)}"
            val measured = textMeasurer.measure(eqText, eqAxisTextStyle)
            val ex = (plotLeft + plotW - measured.size.width - 4.dp.toPx()).coerceAtLeast(plotLeft)
            val ey = (y + 2.dp.toPx()).coerceIn(padTop, (padTop + plotH - measured.size.height).coerceAtLeast(padTop))
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(ex, ey),
            )
        }
    }

    // 整点对齐的垂直网格线
    ticks.forEach { tick ->
        val x = plotLeft + plotW * tick.fraction
        drawLine(
            color = gridColor.copy(alpha = 0.36f),
            start = Offset(x, padTop),
            end = Offset(x, padTop + plotH),
            strokeWidth = 1.dp.toPx(),
        )
    }

    if (showXAxisLabels) {
        drawXAxisLabels(
            plotLeft = plotLeft,
            labelTop = padTop + plotH + 5.dp.toPx(),
            plotW = plotW,
            ticks = ticks,
            textMeasurer = textMeasurer,
            axisTextStyle = axisTextStyle,
        )
    }
}

internal fun DrawScope.drawXAxisLabels(
    plotLeft: Float,
    labelTop: Float,
    plotW: Float,
    ticks: List<AxisTimeTick>,
    textMeasurer: TextMeasurer,
    axisTextStyle: TextStyle,
) {
    var lastLabelRight = Float.NEGATIVE_INFINITY
    val minGapPx = 10.dp.toPx()
    ticks.forEach { tick ->
        val measured = textMeasurer.measure(tick.label, axisTextStyle)
        val cx = plotLeft + plotW * tick.fraction
        val left = (cx - measured.size.width / 2f)
            .coerceIn(plotLeft, (plotLeft + plotW - measured.size.width).coerceAtLeast(plotLeft))
        if (left >= lastLabelRight + minGapPx) {
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(left, labelTop),
            )
            lastLabelRight = left + measured.size.width
        }
    }
}

internal fun DrawScope.drawNowAndCursorMarkers(
    plotLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    nowFrac: Float?,
    scrubFrac: Float,
    isCursorNearNow: Boolean,
    nowLineColor: Color,
    cursorLineColor: Color,
    nowBadgeLabel: String?,
    nowBadgeBg: Color,
    nowBadgeStyle: TextStyle,
    textMeasurer: TextMeasurer,
) {
    if (nowFrac != null && nowFrac in 0.005f..0.995f) {
        val nx = plotLeft + plotW * nowFrac
        if (!isCursorNearNow) {
            drawLine(
                color = nowLineColor,
                start = Offset(nx, padTop),
                end = Offset(nx, padTop + plotH),
                strokeWidth = 1.4.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            )
        }
        if (nowBadgeLabel != null) {
            val measured = textMeasurer.measure(nowBadgeLabel, nowBadgeStyle)
            val padH = 5.dp.toPx()
            val padV = 1.5.dp.toPx()
            val boxW = measured.size.width + padH * 2f
            val boxH = measured.size.height + padV * 2f
            val boxLeft = (nx - boxW / 2f).coerceIn(plotLeft, (plotLeft + plotW - boxW).coerceAtLeast(plotLeft))
            val boxTop = (padTop - boxH - 2.dp.toPx()).coerceAtLeast(0f)
            drawRoundRect(
                color = nowBadgeBg,
                topLeft = Offset(boxLeft, boxTop),
                size = Size(boxW, boxH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(boxLeft + padH, boxTop + padV),
            )
        }
    }

    val cx = plotLeft + plotW * scrubFrac.coerceIn(0f, 1f)
    drawLine(
        color = cursorLineColor.copy(alpha = 0.88f),
        start = Offset(cx, padTop),
        end = Offset(cx, padTop + plotH),
        strokeWidth = 1.8.dp.toPx()
    )
    drawCircle(
        color = cursorLineColor,
        radius = 3.5.dp.toPx(),
        center = Offset(cx, padTop)
    )
}

/**
 * 生成按本地整点/整日对齐的 X 轴刻度，取代零散的分钟戳（如 23:31），
 * 并在自由平移与缩放时保持平滑、可读的刻度密度。
 */
internal fun computeNiceTimeTicks(
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<AxisTimeTick> {
    val safeEnd = viewportEndEpochSecond.coerceAtLeast(viewportStartEpochSecond + 3600L)
    val spanSeconds = (safeEnd - viewportStartEpochSecond).toDouble()
    val spanHours = spanSeconds / 3600.0

    val startZdt = Instant.ofEpochSecond(viewportStartEpochSecond).atZone(zoneId)
    val dayFmt = DateTimeFormatter.ofPattern("MM/dd", Locale.ROOT)
    val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    val ticks = mutableListOf<AxisTimeTick>()

    if (spanHours <= 3.5) {
        val stepMinutes = 30L
        val midnight = startZdt.toLocalDate().atStartOfDay(zoneId)
        val minutesSinceMidnight = ((viewportStartEpochSecond - midnight.toEpochSecond()).coerceAtLeast(0L)) / 60L
        val firstStepIndex = (minutesSinceMidnight / stepMinutes) + 1L
        var current = midnight.plusMinutes(firstStepIndex * stepMinutes)
        while (current.toEpochSecond() <= safeEnd) {
            val epoch = current.toEpochSecond()
            if (epoch >= viewportStartEpochSecond) {
                val frac = ((epoch - viewportStartEpochSecond) / spanSeconds).toFloat().coerceIn(0f, 1f)
                val label = if (current.hour == 0 && current.minute == 0) {
                    current.format(dayFmt)
                } else {
                    current.format(timeFmt)
                }
                ticks.add(AxisTimeTick(epoch, frac, label))
            }
            current = current.plusMinutes(stepMinutes)
        }
    } else if (spanHours <= 72.0) {
        val stepHours: Long = when {
            spanHours <= 6.5 -> 1L
            spanHours <= 10.0 -> 2L
            spanHours <= 18.0 -> 3L
            spanHours <= 40.0 -> 6L
            else -> 12L
        }
        val midnight = startZdt.toLocalDate().atStartOfDay(zoneId)
        val hoursSinceMidnight = ((viewportStartEpochSecond - midnight.toEpochSecond()).coerceAtLeast(0L)) / 3600L
        val firstStepIndex = (hoursSinceMidnight / stepHours) + 1L
        var current = midnight.plusHours(firstStepIndex * stepHours)
        while (current.toEpochSecond() <= safeEnd) {
            val epoch = current.toEpochSecond()
            if (epoch >= viewportStartEpochSecond) {
                val frac = ((epoch - viewportStartEpochSecond) / spanSeconds).toFloat().coerceIn(0f, 1f)
                val label = if (current.hour == 0 && current.minute == 0) {
                    current.format(dayFmt)
                } else {
                    current.format(timeFmt)
                }
                ticks.add(AxisTimeTick(epoch, frac, label))
            }
            current = current.plusHours(stepHours)
        }
    } else {
        val stepDays: Long = when {
            spanHours <= 144.0 -> 1L
            spanHours <= 288.0 -> 2L
            spanHours <= 504.0 -> 3L
            spanHours <= 840.0 -> 5L
            spanHours <= 1440.0 -> 7L
            else -> 14L
        }
        var current = startZdt.toLocalDate().atStartOfDay(zoneId)
        if (current.toEpochSecond() < viewportStartEpochSecond) {
            current = current.plusDays(1)
        }
        if (stepDays > 1L) {
            val epochDay = current.toLocalDate().toEpochDay()
            val rem = Math.floorMod(epochDay, stepDays)
            if (rem != 0L) {
                current = current.plusDays(stepDays - rem)
            }
        }
        while (current.toEpochSecond() <= safeEnd) {
            val epoch = current.toEpochSecond()
            if (epoch >= viewportStartEpochSecond) {
                val frac = ((epoch - viewportStartEpochSecond) / spanSeconds).toFloat().coerceIn(0f, 1f)
                ticks.add(AxisTimeTick(epoch, frac, current.format(dayFmt)))
            }
            current = current.plusDays(stepDays)
        }
    }

    return ticks
}

@Composable
internal fun formatRelativeToNow(
    targetEpochSecond: Long,
    nowEpochSecond: Long,
    @Suppress("UNUSED_PARAMETER") isZh: Boolean = false,
): String {
    val diffHours = (targetEpochSecond - nowEpochSecond) / 3600.0
    return when {
        abs(diffHours) < 0.08 -> stringResource(R.string.pk_time_now)
        abs(diffHours) >= 48.0 -> {
            val days = diffHours / 24.0
            if (days > 0) {
                stringResource(R.string.pk_time_days_signed_pos, String.format(Locale.ROOT, "%.1f", days))
            } else {
                stringResource(R.string.pk_time_days_signed_neg, String.format(Locale.ROOT, "%.1f", days))
            }
        }
        diffHours > 0 -> String.format(Locale.ROOT, "+%.1fh", diffHours)
        else -> String.format(Locale.ROOT, "%.1fh", diffHours)
    }
}
