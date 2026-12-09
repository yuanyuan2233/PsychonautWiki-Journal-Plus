/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.PkLegendChip
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.drawPkSeriesPath
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatCompactHours
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatEquivalentDoseMg
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import com.isaakhanimann.journal.ui.tabs.search.substance.PkSampleAtTime
import com.isaakhanimann.journal.ui.tabs.search.substance.SubstanceLivePkProfile
import com.isaakhanimann.journal.ui.utils.getStringOfPattern
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PkPanoramaMainChartCard(
    simulation: ExperienceLivePkSimulation,
    visibleProfiles: List<SubstanceLivePkProfile>,
    chartLayout: PkPanoramaChartLayout,
    showUnadjustedDdiBaseline: Boolean,
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    zoomFactor: Float,
    isZh: Boolean,
    onScrubChange: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val winStart = simulation.windowStartEpochSecond
    val winEnd = simulation.windowEndEpochSecond
    val spanSeconds = (winEnd - winStart).coerceAtLeast(3600L)
    val totalHorizonHours = spanSeconds / 3600.0
    val scrubHours = ((scrubEpochSecond - winStart).toDouble() / 3600.0)
        .toFloat()
        .coerceIn(0f, totalHorizonHours.toFloat())
    val scrubFrac = ((scrubEpochSecond - winStart).toDouble() / spanSeconds.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
    val nowFrac = if (nowEpochSecond in winStart..winEnd) {
        ((nowEpochSecond - winStart).toDouble() / spanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (nowEpochSecond < winStart) {
        0f
    } else {
        null
    }

    val samplesByCanonical = remember(visibleProfiles, scrubHours) {
        visibleProfiles.associate { profile ->
            profile.canonicalName to PkCurveCalculator.sampleProfileAtHours(profile, scrubHours)
        }
    }

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
    val futureShadeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.80f)
    val cursorLineColor = MaterialTheme.colorScheme.primary
    val baselineCurveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f)
    val surfaceColor = MaterialTheme.colorScheme.surface

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (visibleProfiles.isEmpty()) {
                Text(
                    text = stringResource(R.string.pk_panorama_filter_clear_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val viewportWidth = maxWidth
                    val contentWidth = (viewportWidth * zoomFactor.coerceIn(1f, 5f))
                    val scrollState = rememberScrollState()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(scrollState)
                    ) {
                        Column(modifier = Modifier.width(contentWidth)) {
                            if (chartLayout == PkPanoramaChartLayout.OVERLAY) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(236.dp)
                                ) {
                                    val padLeft = 6.dp.toPx()
                                    val padRight = 6.dp.toPx()
                                    val padTop = 12.dp.toPx()
                                    val padBottom = 12.dp.toPx()
                                    val plotW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                                    val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)

                                    drawPanoramaBackdrop(
                                        padLeft = padLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        gridColor = gridColor,
                                        futureShadeColor = futureShadeColor,
                                        nowFrac = nowFrac,
                                    )

                                    val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                                    val metDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))

                                    visibleProfiles.forEach { profile ->
                                        val subColor = profile.color.getComposeColor(isDarkTheme)
                                        if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                                            drawPkSeriesPath(
                                                points = profile.unadjustedTotalActivePoints,
                                                horizonHours = totalHorizonHours,
                                                padLeft = padLeft,
                                                padTop = padTop,
                                                plotW = plotW,
                                                plotH = plotH,
                                                color = baselineCurveColor,
                                                strokeWidth = 1.5.dp.toPx(),
                                                withGradientFill = false,
                                                pathEffect = baselineDash,
                                            )
                                        }
                                        drawPkSeriesPath(
                                            points = profile.totalActivePoints,
                                            horizonHours = totalHorizonHours,
                                            padLeft = padLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = subColor,
                                            strokeWidth = 2.6.dp.toPx(),
                                            withGradientFill = true,
                                            fillAlpha = 0.11f,
                                        )
                                        val primaryMet = profile.metaboliteSeries.maxByOrNull { it.halfLifeHours * it.exposureRatio }
                                        if (primaryMet != null) {
                                            drawPkSeriesPath(
                                                points = primaryMet.points,
                                                horizonHours = totalHorizonHours,
                                                padLeft = padLeft,
                                                padTop = padTop,
                                                plotW = plotW,
                                                plotH = plotH,
                                                color = subColor.copy(alpha = 0.80f),
                                                strokeWidth = 1.5.dp.toPx(),
                                                withGradientFill = false,
                                                pathEffect = metDash,
                                            )
                                        }
                                        profile.doseEventsInWindow.forEach { ev ->
                                            val xFrac = ((ev.timeEpochSecond - winStart) / 3600.0 / totalHorizonHours)
                                                .toFloat()
                                                .coerceIn(0f, 1f)
                                            drawCircle(
                                                color = subColor,
                                                radius = 3.5.dp.toPx(),
                                                center = Offset(padLeft + plotW * xFrac, padTop + plotH),
                                            )
                                        }
                                    }

                                    drawNowAndCursorMarkers(
                                        padLeft = padLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        nowFrac = nowFrac,
                                        scrubFrac = scrubFrac,
                                        nowLineColor = nowLineColor,
                                        cursorLineColor = cursorLineColor,
                                    )

                                    val cursorX = padLeft + plotW * scrubFrac
                                    visibleProfiles.forEach { profile ->
                                        val sample = samplesByCanonical[profile.canonicalName] ?: return@forEach
                                        val subColor = profile.color.getComposeColor(isDarkTheme)
                                        val py = padTop + plotH * (1f - sample.normalizedTotal.coerceIn(0f, 1f))
                                        drawCircle(
                                            color = surfaceColor,
                                            radius = 5.dp.toPx(),
                                            center = Offset(cursorX, py),
                                        )
                                        drawCircle(
                                            color = subColor,
                                            radius = 3.6.dp.toPx(),
                                            center = Offset(cursorX, py),
                                        )
                                    }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    visibleProfiles.forEachIndexed { index, profile ->
                                        val sample = samplesByCanonical[profile.canonicalName]
                                        val subColor = profile.color.getComposeColor(isDarkTheme)
                                        val pctText = sample?.let { "${(it.normalizedTotal * 100f).roundToInt()}%" } ?: "--"
                                        val eqText = sample?.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""

                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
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
                                                    .height(70.dp)
                                            ) {
                                                val padLeft = 4.dp.toPx()
                                                val padRight = 4.dp.toPx()
                                                val padTop = 6.dp.toPx()
                                                val padBottom = 6.dp.toPx()
                                                val plotW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                                                val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)

                                                drawPanoramaBackdrop(
                                                    padLeft = padLeft,
                                                    padTop = padTop,
                                                    plotW = plotW,
                                                    plotH = plotH,
                                                    gridColor = gridColor,
                                                    futureShadeColor = futureShadeColor,
                                                    nowFrac = nowFrac,
                                                )

                                                val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                                                val metDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))

                                                if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                                                    drawPkSeriesPath(
                                                        points = profile.unadjustedTotalActivePoints,
                                                        horizonHours = totalHorizonHours,
                                                        padLeft = padLeft,
                                                        padTop = padTop,
                                                        plotW = plotW,
                                                        plotH = plotH,
                                                        color = baselineCurveColor,
                                                        strokeWidth = 1.4.dp.toPx(),
                                                        withGradientFill = false,
                                                        pathEffect = baselineDash,
                                                    )
                                                }
                                                drawPkSeriesPath(
                                                    points = profile.totalActivePoints,
                                                    horizonHours = totalHorizonHours,
                                                    padLeft = padLeft,
                                                    padTop = padTop,
                                                    plotW = plotW,
                                                    plotH = plotH,
                                                    color = subColor,
                                                    strokeWidth = 2.4.dp.toPx(),
                                                    withGradientFill = true,
                                                    fillAlpha = 0.16f,
                                                )
                                                val primaryMet = profile.metaboliteSeries.maxByOrNull { it.halfLifeHours * it.exposureRatio }
                                                if (primaryMet != null) {
                                                    drawPkSeriesPath(
                                                        points = primaryMet.points,
                                                        horizonHours = totalHorizonHours,
                                                        padLeft = padLeft,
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
                                                    val xFrac = ((ev.timeEpochSecond - winStart) / 3600.0 / totalHorizonHours)
                                                        .toFloat()
                                                        .coerceIn(0f, 1f)
                                                    drawCircle(
                                                        color = subColor,
                                                        radius = 3.dp.toPx(),
                                                        center = Offset(padLeft + plotW * xFrac, padTop + plotH),
                                                    )
                                                }

                                                drawNowAndCursorMarkers(
                                                    padLeft = padLeft,
                                                    padTop = padTop,
                                                    plotW = plotW,
                                                    plotH = plotH,
                                                    nowFrac = nowFrac,
                                                    scrubFrac = scrubFrac,
                                                    nowLineColor = nowLineColor,
                                                    cursorLineColor = cursorLineColor,
                                                )

                                                if (sample != null) {
                                                    val cursorX = padLeft + plotW * scrubFrac
                                                    val py = padTop + plotH * (1f - sample.normalizedTotal.coerceIn(0f, 1f))
                                                    drawCircle(
                                                        color = surfaceColor,
                                                        radius = 4.5.dp.toPx(),
                                                        center = Offset(cursorX, py),
                                                    )
                                                    drawCircle(
                                                        color = subColor,
                                                        radius = 3.2.dp.toPx(),
                                                        center = Offset(cursorX, py),
                                                    )
                                                }
                                            }
                                        }
                                        if (index < visibleProfiles.lastIndex) {
                                            Spacer(modifier = Modifier.height(1.dp))
                                        }
                                    }
                                }
                            }

                            // 共享时间轴刻度行
                            Spacer(modifier = Modifier.height(4.dp))
                            val tickFractions = if (zoomFactor >= 1.6f) {
                                listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
                            } else {
                                listOf(0f, 0.5f, 1f)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                tickFractions.forEach { frac ->
                                    val tickEpoch = winStart + (spanSeconds * frac.toDouble()).toLong()
                                    Text(
                                        text = formatPanoramaAxisLabel(
                                            epochSecond = tickEpoch,
                                            nowEpochSecond = nowEpochSecond,
                                            spanHours = totalHorizonHours,
                                            isZh = isZh,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                // 未来区间说明 + 图例
                if (nowFrac != null && nowFrac < 0.99f) {
                    Text(
                        text = stringResource(R.string.pk_panorama_chart_future_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // 零冲突时间游标控制区
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val cursorTimeStr = Instant.ofEpochSecond(scrubEpochSecond)
                                .getStringOfPattern("MM/dd HH:mm")
                            val relText = formatRelativeToNow(
                                targetEpochSecond = scrubEpochSecond,
                                nowEpochSecond = nowEpochSecond,
                                isZh = isZh,
                            )
                            Text(
                                text = "${stringResource(R.string.pk_panorama_cursor_label)}: $cursorTimeStr ($relText)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (abs(scrubEpochSecond - nowEpochSecond) > 120L && nowEpochSecond in winStart..winEnd) {
                            TextButton(onClick = onJumpToNow) {
                                Icon(
                                    imageVector = Icons.Default.MyLocation,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.pk_panorama_cursor_reset_now),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                    Slider(
                        value = scrubFrac,
                        onValueChange = { frac ->
                            val target = winStart + (spanSeconds.toDouble() * frac.coerceIn(0f, 1f)).toLong()
                            onScrubChange(target.coerceIn(winStart, winEnd))
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // 游标时刻各药物实时数值快览胶囊
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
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
                }

                // 横向缩放控制
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val zoomStr = String.format(Locale.ROOT, "%.1f", zoomFactor)
                    Text(
                        text = stringResource(R.string.pk_panorama_zoom_label, zoomStr),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = zoomFactor,
                        onValueChange = onZoomChange,
                        valueRange = 1f..5f,
                        modifier = Modifier.weight(1f)
                    )
                    listOf(1f, 2f, 4f).forEach { preset ->
                        FilterChip(
                            selected = abs(zoomFactor - preset) < 0.15f,
                            onClick = { onZoomChange(preset) },
                            label = {
                                Text(
                                    text = "${preset.roundToInt()}×",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SubstanceMiniSparkline(
    profile: SubstanceLivePkProfile,
    scrubEpochSecond: Long?,
    nowEpochSecond: Long,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val subColor = profile.color.getComposeColor(isDarkTheme)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
    val cursorLineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    val winStart = profile.windowStartEpochSecond
    val winEnd = profile.windowEndEpochSecond
    val spanSec = (winEnd - winStart).coerceAtLeast(3600L)
    val horizonHours = spanSec / 3600.0
    val nowFrac = if (nowEpochSecond in winStart..winEnd) {
        ((nowEpochSecond - winStart).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
    } else null
    val scrubFrac = scrubEpochSecond?.let {
        ((it - winStart).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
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
        drawPkSeriesPath(
            points = profile.totalActivePoints,
            horizonHours = horizonHours,
            padLeft = pad,
            padTop = pad,
            plotW = plotW,
            plotH = plotH,
            color = subColor,
            strokeWidth = 2.dp.toPx(),
            withGradientFill = true,
            fillAlpha = 0.16f,
        )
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
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = isSystemInDarkTheme()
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

    val winStart = profile.windowStartEpochSecond
    val winEnd = profile.windowEndEpochSecond
    val spanSec = (winEnd - winStart).coerceAtLeast(3600L)
    val horizonHours = spanSec / 3600.0
    val nowFrac = if (nowEpochSecond in winStart..winEnd) {
        ((nowEpochSecond - winStart).toDouble() / spanSec.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (nowEpochSecond < winStart) {
        0f
    } else {
        null
    }
    val scrubFrac = ((scrubEpochSecond - winStart).toDouble() / spanSec.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
    val hasMetabolites = profile.metaboliteSeries.isNotEmpty()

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
                        .height(168.dp)
                ) {
                    val padLeft = 5.dp.toPx()
                    val padRight = 5.dp.toPx()
                    val padTop = 8.dp.toPx()
                    val padBottom = 8.dp.toPx()
                    val plotW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                    val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)

                    drawPanoramaBackdrop(
                        padLeft = padLeft,
                        padTop = padTop,
                        plotW = plotW,
                        plotH = plotH,
                        gridColor = gridColor,
                        futureShadeColor = futureShadeColor,
                        nowFrac = nowFrac,
                    )

                    val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                    val dashPattern = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))

                    if (showUnadjustedDdiBaseline && profile.unadjustedTotalActivePoints.size >= 2) {
                        drawPkSeriesPath(
                            points = profile.unadjustedTotalActivePoints,
                            horizonHours = horizonHours,
                            padLeft = padLeft,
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
                        drawPkSeriesPath(
                            points = profile.totalActivePoints,
                            horizonHours = horizonHours,
                            padLeft = padLeft,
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
                    drawPkSeriesPath(
                        points = profile.parentPoints,
                        horizonHours = horizonHours,
                        padLeft = padLeft,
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
                        drawPkSeriesPath(
                            points = met.points,
                            horizonHours = horizonHours,
                            padLeft = padLeft,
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
                        val xFrac = ((ev.timeEpochSecond - winStart) / 3600.0 / horizonHours)
                            .toFloat()
                            .coerceIn(0f, 1f)
                        drawCircle(
                            color = baseColor,
                            radius = 3.5.dp.toPx(),
                            center = Offset(padLeft + plotW * xFrac, padTop + plotH),
                        )
                    }

                    drawNowAndCursorMarkers(
                        padLeft = padLeft,
                        padTop = padTop,
                        plotW = plotW,
                        plotH = plotH,
                        nowFrac = nowFrac,
                        scrubFrac = scrubFrac,
                        nowLineColor = nowLineColor,
                        cursorLineColor = cursorLineColor,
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
                    text = if (isZh) {
                        "总活性 ${(sampleAtCursor.normalizedTotal * 100f).roundToInt()}%$eqHint"
                    } else {
                        "Total Active ${(sampleAtCursor.normalizedTotal * 100f).roundToInt()}%$eqHint"
                    }
                )
            }
            val parentColor = if (hasMetabolites) secondaryColor else baseColor
            val parentPct = "${(sampleAtCursor.normalizedParent * 100f).roundToInt()}%"
            val parentEq = if (!hasMetabolites) eqHint else ""
            PkLegendChip(
                color = parentColor,
                isDashed = profile.pk.pkRole == "PRODRUG",
                text = if (isZh) {
                    "${profile.displayName}(母体) $parentPct$parentEq"
                } else {
                    "${profile.displayName} (Parent) $parentPct$parentEq"
                }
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

private fun DrawScope.drawPanoramaBackdrop(
    padLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    gridColor: Color,
    futureShadeColor: Color,
    nowFrac: Float?,
) {
    if (nowFrac != null && nowFrac < 0.995f) {
        val startX = padLeft + plotW * nowFrac.coerceIn(0f, 1f)
        drawRect(
            color = futureShadeColor,
            topLeft = Offset(startX, padTop),
            size = Size((padLeft + plotW - startX).coerceAtLeast(0f), plotH),
        )
    }
    listOf(0f, 0.5f, 1f).forEach { frac ->
        val y = padTop + plotH * (1f - frac)
        drawLine(
            color = gridColor,
            start = Offset(padLeft, y),
            end = Offset(padLeft + plotW, y),
            strokeWidth = 1.dp.toPx()
        )
    }
    listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
        val x = padLeft + plotW * frac
        drawLine(
            color = gridColor.copy(alpha = 0.38f),
            start = Offset(x, padTop),
            end = Offset(x, padTop + plotH),
            strokeWidth = 1.dp.toPx()
        )
    }
}

private fun DrawScope.drawNowAndCursorMarkers(
    padLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    nowFrac: Float?,
    scrubFrac: Float,
    nowLineColor: Color,
    cursorLineColor: Color,
) {
    if (nowFrac != null && nowFrac in 0.005f..0.995f) {
        val nx = padLeft + plotW * nowFrac
        drawLine(
            color = nowLineColor,
            start = Offset(nx, padTop),
            end = Offset(nx, padTop + plotH),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
        )
    }
    val cx = padLeft + plotW * scrubFrac.coerceIn(0f, 1f)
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

private fun formatPanoramaAxisLabel(
    epochSecond: Long,
    nowEpochSecond: Long,
    spanHours: Double,
    isZh: Boolean,
): String {
    if (abs(epochSecond - nowEpochSecond) <= 600L) {
        return if (isZh) "此刻" else "Now"
    }
    val instant = Instant.ofEpochSecond(epochSecond)
    return if (spanHours <= 48.0) {
        instant.getStringOfPattern("HH:mm")
    } else {
        instant.getStringOfPattern("MM/dd HH:mm")
    }
}

internal fun formatRelativeToNow(
    targetEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
): String {
    val diffHours = (targetEpochSecond - nowEpochSecond) / 3600.0
    return when {
        abs(diffHours) < 0.08 -> if (isZh) "此刻" else "Now"
        diffHours > 0 -> String.format(Locale.ROOT, "+%.1fh", diffHours)
        else -> String.format(Locale.ROOT, "%.1fh", diffHours)
    }
}
