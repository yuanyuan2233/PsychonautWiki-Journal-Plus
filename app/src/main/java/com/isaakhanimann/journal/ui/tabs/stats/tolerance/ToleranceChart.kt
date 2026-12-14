/*
 * Copyright (c) 2026. PsychonautWiki Journal Chinese Maintenance Branch.
 */

package com.isaakhanimann.journal.ui.tabs.stats.tolerance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.max

/**
 * 高性能 Canvas 自定义绘制的耐受度时序甘特图。
 * 零额外三方依赖，支持双阶段色块、今日基准线、单指触摸准线探针与自适应修改响应。
 */
@Composable
fun ToleranceChart(
    toleranceWindows: List<ToleranceWindow>,
    timeRange: ToleranceTimeRange,
    onSubstanceClick: (substanceName: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (toleranceWindows.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(200.dp)
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.tolerance_chart_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val isDark = isSystemInDarkTheme()
    val textMeasurer = rememberTextMeasurer()

    // 提取所有涉及的唯一物质名称列表（按顺序排列）
    val substances = remember(toleranceWindows) {
        toleranceWindows.map { it.substanceName }.distinct()
    }

    val rowHeightDp = 58.dp
    val headerHeightDp = 36.dp
    val totalHeightDp = headerHeightDp + (rowHeightDp * substances.size)

    val now = remember(toleranceWindows, timeRange) { Instant.now() }
    val rangeStart = remember(timeRange, now) {
        now.minus(timeRange.days, ChronoUnit.DAYS)
    }
    val rangeEnd = remember(timeRange, now) {
        now.plus(max(10L, (timeRange.days * 0.2).toLong()), ChronoUnit.DAYS)
    }
    val totalSeconds = remember(rangeStart, rangeEnd) {
        ChronoUnit.SECONDS.between(rangeStart, rangeEnd).coerceAtLeast(1)
    }

    val zoneId = remember { ZoneId.systemDefault() }
    val spansMultipleYears = remember(rangeStart, rangeEnd, zoneId) {
        rangeStart.atZone(zoneId).year != rangeEnd.atZone(zoneId).year
    }
    val beyondViewText = stringResource(R.string.tolerance_chart_beyond_view)
    val missingFullText = stringResource(R.string.tolerance_chart_missing_full)
    val missingDataText = stringResource(R.string.tolerance_chart_missing_data)
    val resetFormat = stringResource(R.string.tolerance_chart_reset_suffix, "%1\$s")
    val datePattern = stringResource(
        if (spansMultipleYears) R.string.tolerance_date_pattern_multi_year
        else R.string.tolerance_date_pattern_same_year
    )
    val activeLocale = java.util.Locale.getDefault()
    val dateFormatter = remember(datePattern, activeLocale, zoneId) {
        DateTimeFormatter.ofPattern(datePattern, activeLocale).withZone(zoneId)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeightDp)
    ) {
        val width = size.width
        val labelColumnWidth = 110.dp.toPx() // 左侧留出物质名宽度
        val chartPlotWidth = (width - labelColumnWidth - 16.dp.toPx()).coerceAtLeast(1f)
        val plotRight = labelColumnWidth + chartPlotWidth
        val headerHeight = headerHeightDp.toPx()
        val rowHeight = rowHeightDp.toPx()

        fun instantToRawRatio(instant: Instant): Float {
            return computeToleranceRawRatio(instant, rangeStart, totalSeconds)
        }

        fun ratioToX(ratio: Float): Float {
            return labelColumnWidth + ratio.coerceIn(0f, 1f) * chartPlotWidth
        }

        fun instantToX(instant: Instant): Float {
            return ratioToX(instantToRawRatio(instant))
        }

        fun xToInstant(x: Float): Instant {
            val ratio = ((x - labelColumnWidth) / chartPlotWidth).coerceIn(0f, 1f)
            val seconds = (ratio * totalSeconds).toLong()
            return rangeStart.plusSeconds(seconds)
        }

        // 1. 绘制顶部时间刻度与垂直网格参考线
        val tickCount = 4
        val tickIntervalSeconds = totalSeconds / tickCount
        for (i in 0..tickCount) {
            val tickInstant = rangeStart.plusSeconds(i * tickIntervalSeconds)
            val tickX = instantToX(tickInstant)
            val dateStr = dateFormatter.format(tickInstant)

            // 竖向网格细线
            drawLine(
                color = if (isDark) Color(0x22FFFFFF) else Color(0x18000000),
                start = Offset(tickX, headerHeight),
                end = Offset(tickX, size.height),
                strokeWidth = 1f
            )

            // 顶部刻度文字
            drawText(
                textMeasurer = textMeasurer,
                text = dateStr,
                topLeft = Offset(tickX - 20.dp.toPx(), 8.dp.toPx()),
                style = TextStyle(
                    fontSize = 11.sp,
                    color = if (isDark) Color(0x88FFFFFF) else Color(0x88000000)
                )
            )
        }

        // 2. 绘制各物质行
        substances.forEachIndexed { index, substanceName ->
            val rowY = headerHeight + index * rowHeight
            val localizedName = SubstanceLocalizationHelper.getLocalizedName(substanceName)
            val windowsForSubstance = toleranceWindows.filter { it.substanceName == substanceName }
            val hasFull = windowsForSubstance.any { it.toleranceType == ToleranceType.FULL }
            val hasHalf = windowsForSubstance.any { it.toleranceType == ToleranceType.HALF }
            val isFullMissing = !hasFull && hasHalf

            // 左侧物质中文名称
            drawText(
                textMeasurer = textMeasurer,
                text = localizedName,
                topLeft = Offset(8.dp.toPx(), rowY + 10.dp.toPx()),
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color.White else Color(0xFF1A1A1A)
                )
            )

            // 若完全耐受缺失，在第二行（或英文名旁边）醒目标注
            val badgeText = when {
                isFullMissing -> missingFullText
                windowsForSubstance.isEmpty() -> missingDataText
                else -> null
            }

            val subTitleText = buildString {
                if (localizedName != substanceName) {
                    append(substanceName)
                }
                if (badgeText != null) {
                    if (isNotEmpty()) append(" ")
                    append(badgeText)
                }
            }

            if (subTitleText.isNotEmpty()) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = subTitleText,
                    topLeft = Offset(8.dp.toPx(), rowY + 30.dp.toPx()),
                    style = TextStyle(
                        fontSize = 9.sp,
                        fontWeight = if (badgeText != null) FontWeight.Medium else FontWeight.Normal,
                        color = if (badgeText != null) Color(0xFFFFA726) else if (isDark) Color(0x77FFFFFF) else Color(0x77000000)
                    )
                )
            }

            // 右侧甘特槽背景
            val barY = rowY + 16.dp.toPx()
            val barHeight = 26.dp.toPx()
            drawRoundRect(
                color = if (isDark) Color(0x15FFFFFF) else Color(0x0C000000),
                topLeft = Offset(labelColumnWidth, barY),
                size = Size(chartPlotWidth, barHeight),
                cornerRadius = CornerRadius(6.dp.toPx())
            )

            // 找出属于该物质的所有耐受窗口
            for (window in windowsForSubstance) {
                val startRawRatio = instantToRawRatio(window.start)
                val endRawRatio = instantToRawRatio(window.end)
                // 完全落在视图左界之前或右界之后的窗口不绘制，避免夹断后在边界处画出虚假条带
                if (endRawRatio <= 0f || startRawRatio >= 1f) continue

                val startX = ratioToX(startRawRatio)
                val endX = ratioToX(endRawRatio)
                val maxDrawableWidth = (plotRight - startX).coerceAtLeast(0f)
                val barWidth = (endX - startX).coerceAtLeast(minOf(4.dp.toPx(), maxDrawableWidth))
                if (barWidth <= 0f) continue

                val baseColor = window.adaptiveColor.getComposeColor(isDark)
                val barColor = when (window.toleranceType) {
                    ToleranceType.FULL -> baseColor // 完全耐受：高饱和实心
                    ToleranceType.HALF -> baseColor.copy(alpha = 0.45f) // 半耐受：半透明
                }

                // 绘制耐受色块
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(startX, barY),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(6.dp.toPx())
                )

                // 若包含用户自适应调整，在条带上绘制小徽章点
                if (window.isUserCustomized) {
                    val dotCenterX = (startX + 6.dp.toPx())
                        .coerceAtMost((startX + barWidth - 4.dp.toPx()).coerceAtLeast(startX + barWidth / 2f))
                    drawCircle(
                        color = Color(0xFFFFD54F),
                        radius = 3.dp.toPx(),
                        center = Offset(dotCenterX, barY + barHeight / 2)
                    )
                }
            }

            // 若存在完全耐受向半耐受过渡（双阶段完整），仅当分界点处于当前视图区间内时才绘制阶段分界虚线
            if (hasFull && hasHalf) {
                val fullEndInstant = windowsForSubstance
                    .filter { it.toleranceType == ToleranceType.FULL }
                    .map { it.end }
                    .maxOrNull()
                if (fullEndInstant != null) {
                    val transitionRawRatio = instantToRawRatio(fullEndInstant)
                    if (transitionRawRatio in 0f..1f) {
                        val transitionX = ratioToX(transitionRawRatio)
                        drawLine(
                            color = if (isDark) Color(0x88FFFFFF) else Color(0x88000000),
                            start = Offset(transitionX, barY),
                            end = Offset(transitionX, barY + barHeight),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))
                        )
                    }
                }
            }

            // 绘制“结束耐受 / 归零”醒目标记线与日期标签；若归零晚于视图右界，则在右边界绘制向右延续标识
            val maxEndInstant = windowsForSubstance.map { it.end }.maxOrNull()
            if (maxEndInstant != null) {
                val endRawRatio = instantToRawRatio(maxEndInstant)
                if (endRawRatio in 0f..1f) {
                    val endX = ratioToX(endRawRatio)
                    val isRecoveredFuture = maxEndInstant.isAfter(now)
                    val markerColor = if (isRecoveredFuture) Color(0xFF00E676) else Color(0x9900E676)

                    // 1. 条带末端立起的垂直标界线（微凸显，贯穿色块并略微延伸）
                    drawLine(
                        color = markerColor,
                        start = Offset(endX, barY - 2.dp.toPx()),
                        end = Offset(endX, barY + barHeight + 2.dp.toPx()),
                        strokeWidth = 2.5.dp.toPx()
                    )

                    // 2. 顶部小端标圆点
                    drawCircle(
                        color = markerColor,
                        radius = 3.5.dp.toPx(),
                        center = Offset(endX, barY - 2.dp.toPx())
                    )

                    // 3. 归零日期文字
                    val dateText = String.format(activeLocale, resetFormat, dateFormatter.format(maxEndInstant))
                    val textLayout = textMeasurer.measure(
                        text = dateText,
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = markerColor
                        )
                    )
                    val textWidth = textLayout.size.width.toFloat()

                    // 智能避让：优先排布在末端右侧，若超出右界则向左微移
                    val textTopLeftX = if (endX + textWidth + 4.dp.toPx() <= width) {
                        endX + 4.dp.toPx()
                    } else {
                        (endX - textWidth - 4.dp.toPx()).coerceAtLeast(labelColumnWidth)
                    }
                    val textTopLeftY = barY - 14.dp.toPx()

                    drawText(
                        textLayoutResult = textLayout,
                        topLeft = Offset(textTopLeftX, textTopLeftY)
                    )
                } else if (endRawRatio > 1f) {
                    // 归零晚于视图右界 rangeEnd：仅在右边界绘制向右延续/超出当前视图指示，避免误判为右边界当天归零
                    val continuationColor = if (isDark) Color(0xFFFFB74D) else Color(0xFFE65100)
                    val centerY = barY + barHeight / 2f
                    val chevronHalfH = 4.dp.toPx()
                    val chevronW = 3.5.dp.toPx()
                    val chevronStroke = 1.8.dp.toPx()
                    val c1X = plotRight + 3.dp.toPx()
                    drawLine(
                        color = continuationColor,
                        start = Offset(c1X, centerY - chevronHalfH),
                        end = Offset(c1X + chevronW, centerY),
                        strokeWidth = chevronStroke,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = continuationColor,
                        start = Offset(c1X + chevronW, centerY),
                        end = Offset(c1X, centerY + chevronHalfH),
                        strokeWidth = chevronStroke,
                        cap = StrokeCap.Round
                    )
                    val c2X = c1X + 4.dp.toPx()
                    drawLine(
                        color = continuationColor,
                        start = Offset(c2X, centerY - chevronHalfH),
                        end = Offset(c2X + chevronW, centerY),
                        strokeWidth = chevronStroke,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = continuationColor,
                        start = Offset(c2X + chevronW, centerY),
                        end = Offset(c2X, centerY + chevronHalfH),
                        strokeWidth = chevronStroke,
                        cap = StrokeCap.Round
                    )

                    val beyondTextLayout = textMeasurer.measure(
                        text = beyondViewText,
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = continuationColor
                        )
                    )
                    val beyondTextX = (width - beyondTextLayout.size.width.toFloat() - 4.dp.toPx())
                        .coerceAtLeast(labelColumnWidth)
                    drawText(
                        textLayoutResult = beyondTextLayout,
                        topLeft = Offset(beyondTextX, barY - 14.dp.toPx())
                    )
                }
            }

            // 行间分割细线
            drawLine(
                color = if (isDark) Color(0x12FFFFFF) else Color(0x10000000),
                start = Offset(0f, rowY + rowHeight),
                end = Offset(width, rowY + rowHeight),
                strokeWidth = 1f
            )
        }

        // 3. 绘制“今日 (Today)”发光垂直基准参考线
        val todayRawRatio = instantToRawRatio(now)
        if (todayRawRatio in 0f..1f) {
            val todayX = ratioToX(todayRawRatio)
            drawLine(
                color = Color(0xFF00E5FF),
                start = Offset(todayX, 6.dp.toPx()),
                end = Offset(todayX, size.height),
                strokeWidth = 2.dp.toPx()
            )
            // 今日顶部小圆点
            drawCircle(
                color = Color(0xFF00E5FF),
                radius = 4.dp.toPx(),
                center = Offset(todayX, 6.dp.toPx())
            )
        }
    }
}

/**
 * 计算时刻在当前图表时间跨度内的未夹断线性比例。
 * 返回值落在 0f..1f 之外表示该时刻早于视图左界或晚于视图右界。
 */
internal fun computeToleranceRawRatio(
    instant: Instant,
    rangeStart: Instant,
    totalSeconds: Long
): Float {
    val safeTotalSeconds = totalSeconds.coerceAtLeast(1L)
    val secondsFromStart = ChronoUnit.SECONDS.between(rangeStart, instant)
    return (secondsFromStart.toDouble() / safeTotalSeconds.toDouble()).toFloat()
}
