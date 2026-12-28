/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.journal.experience.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.substances.CypInteractionEffectType
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.ui.tabs.journal.experience.models.ExperiencePkViewportState
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import com.isaakhanimann.journal.ui.tabs.search.substance.PkModelMethodologyNotice
import com.isaakhanimann.journal.ui.tabs.search.substance.PkPoint
import com.isaakhanimann.journal.ui.tabs.search.substance.SubstanceLivePkProfile
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_MAX_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeNiceTimeTicks
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeSmartYAxisMaxFraction
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeViewportPeakNormalized
import com.isaakhanimann.journal.ui.tabs.stats.pk.drawDoseEventMarker
import com.isaakhanimann.journal.ui.tabs.stats.pk.drawNowAndCursorMarkers
import com.isaakhanimann.journal.ui.tabs.stats.pk.drawPkSeriesInViewport
import com.isaakhanimann.journal.ui.tabs.stats.pk.drawViewportBackdropAndAxes
import com.isaakhanimann.journal.ui.tabs.stats.pk.formatRelativeToNow
import com.isaakhanimann.journal.ui.tabs.stats.pk.pkTimelineGestures
import com.isaakhanimann.journal.ui.tabs.stats.pk.resolveMgPerNormalizedUnit
import com.isaakhanimann.journal.ui.theme.horizontalPadding
import com.isaakhanimann.journal.ui.utils.getLocalDateTime
import com.isaakhanimann.journal.ui.utils.getStringOfPattern
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ExperiencePkTimelineCard(
    simulation: ExperienceLivePkSimulation,
    firstIngestionTime: Instant,
    timeDisplayOption: TimeDisplayOption,
    verticalCardPadding: Dp,
    viewportState: ExperiencePkViewportState = ExperiencePkViewportState(),
    includeCarryover: Boolean = true,
    onToggleIncludeCarryover: (Boolean) -> Unit = {},
    onPanSeconds: (Long) -> Unit = {},
    onZoom: (scaleFactor: Float, anchorFraction: Float) -> Unit = { _, _ -> },
    onScrubChange: (Long) -> Unit = {},
    onResetViewport: () -> Unit = {},
    onExpandPkPanorama: (() -> Unit)? = null,
) {
    ElevatedCard(modifier = Modifier.padding(vertical = verticalCardPadding)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = horizontalPadding, end = 4.dp, top = 4.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (includeCarryover) {
                    stringResource(R.string.pk_live_title_carryover)
                } else {
                    stringResource(R.string.pk_live_title_current)
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onExpandPkPanorama != null) {
                IconButton(onClick = onExpandPkPanorama) {
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = stringResource(R.string.pk_live_cd_expand)
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        ExperiencePkTimelineContent(
            simulation = simulation,
            firstIngestionTime = firstIngestionTime,
            timeDisplayOption = timeDisplayOption,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .fillMaxWidth(),
            viewportState = viewportState,
            includeCarryover = includeCarryover,
            showSectionHeader = false,
            onToggleIncludeCarryover = onToggleIncludeCarryover,
            onPanSeconds = onPanSeconds,
            onZoom = onZoom,
            onScrubChange = onScrubChange,
            onResetViewport = onResetViewport,
            onExpandPkPanorama = null
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExperiencePkTimelineContent(
    simulation: ExperienceLivePkSimulation,
    firstIngestionTime: Instant,
    timeDisplayOption: TimeDisplayOption,
    modifier: Modifier = Modifier,
    viewportState: ExperiencePkViewportState = ExperiencePkViewportState(),
    includeCarryover: Boolean = true,
    showSectionHeader: Boolean = true,
    onToggleIncludeCarryover: (Boolean) -> Unit = {},
    onPanSeconds: (Long) -> Unit = {},
    onZoom: (scaleFactor: Float, anchorFraction: Float) -> Unit = { _, _ -> },
    onScrubChange: (Long) -> Unit = {},
    onResetViewport: () -> Unit = {},
    onExpandPkPanorama: (() -> Unit)? = null,
) {
    val profiles = simulation.profiles
    val isViewportAtDefault = viewportState.isViewportAtDefault
    if (profiles.isEmpty() && includeCarryover && isViewportAtDefault) return

    val isZh = SubstanceLocalizationHelper.isChinese()
    val isDarkTheme = isSystemInDarkTheme()
    val haptic = LocalHapticFeedback.current
    val textMeasurer = rememberTextMeasurer()

    // 单一物质默认直接进入详细分解模式（母体 vs 各活性代谢物 vs 总活性暴露），多物质默认全部叠加
    var selectedCanonical by remember(profiles.map { it.canonicalName }) {
        mutableStateOf(if (profiles.size == 1) profiles.first().canonicalName else null)
    }

    LaunchedEffect(profiles) {
        if (selectedCanonical != null && profiles.none { it.canonicalName == selectedCanonical }) {
            selectedCanonical = if (profiles.size == 1) profiles.first().canonicalName else null
        }
    }

    val selectedProfile = profiles.firstOrNull { it.canonicalName == selectedCanonical }
    val activeProfiles = remember(selectedProfile, profiles) {
        if (selectedProfile != null) listOf(selectedProfile) else profiles
    }

    val vpStart = if (viewportState.hasValidRange) {
        viewportState.viewportStartEpochSecond
    } else {
        simulation.windowStartEpochSecond
    }
    val safeVpEnd = (if (viewportState.hasValidRange) {
        viewportState.viewportEndEpochSecond
    } else {
        simulation.windowEndEpochSecond
    }).coerceAtLeast(vpStart + 3600L)
    val vpSpanSeconds = safeVpEnd - vpStart
    val vpSpanHours = vpSpanSeconds / 3600.0
    val defaultStart = viewportState.defaultStartEpochSecond
        .takeIf { it > 0L } ?: simulation.windowStartEpochSecond
    val nowEpoch = viewportState.nowEpochSecond
        .takeIf { it > 0L }
        ?: simulation.currentTimeEpochSecond
        ?: Instant.now().epochSecond
    val scrubEpoch = if (viewportState.hasValidRange) {
        viewportState.scrubEpochSecond.coerceIn(vpStart, safeVpEnd)
    } else {
        nowEpoch.takeIf { it in vpStart..safeVpEnd } ?: ((vpStart + safeVpEnd) / 2L)
    }

    val scrubFrac = ((scrubEpoch - vpStart).toDouble() / vpSpanSeconds.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
    val nowFrac: Float? = when {
        nowEpoch in vpStart..safeVpEnd ->
            ((nowEpoch - vpStart).toDouble() / vpSpanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
        nowEpoch < vpStart -> 0f
        else -> null
    }
    val isCursorNearNow = abs(scrubEpoch - nowEpoch) <= 120L
    val showReset = !isViewportAtDefault || viewportState.isScrubPinned
    val canZoomIn = vpSpanSeconds > PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS + 60L
    val canZoomOut = vpSpanSeconds < PK_MAX_VIEWPORT_SPAN_SECONDS - 60L

    val samplesByCanonical = remember(activeProfiles, scrubEpoch) {
        activeProfiles.associate { profile ->
            val scrubHoursFromBuffer = ((scrubEpoch - profile.windowStartEpochSecond).toDouble() / 3600.0)
                .toFloat()
                .coerceIn(0f, profile.totalHorizonHours.coerceAtLeast(0f))
            profile.canonicalName to PkCurveCalculator.sampleProfileAtHours(profile, scrubHoursFromBuffer)
        }
    }

    val chartYAxisMaxFrac = remember(activeProfiles, vpStart, safeVpEnd) {
        val vpPeak = computeViewportPeakNormalized(
            profiles = activeProfiles,
            showUnadjustedDdiBaseline = true,
            viewportStartEpochSecond = vpStart,
            viewportEndEpochSecond = safeVpEnd,
        )
        computeSmartYAxisMaxFraction(vpPeak)
    }

    val singleProfileMgPerNormUnit = remember(selectedProfile, profiles) {
        val single = selectedProfile ?: profiles.singleOrNull()
        single?.let { resolveMgPerNormalizedUnit(it) }
    }

    val ticks = remember(vpStart, safeVpEnd) {
        computeNiceTimeTicks(
            viewportStartEpochSecond = vpStart,
            viewportEndEpochSecond = safeVpEnd,
        )
    }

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
    val futureShadeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.065f)
    val nowLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.78f)
    val cursorLineColor = MaterialTheme.colorScheme.primary
    val baselineCurveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val nowBadgeBg = MaterialTheme.colorScheme.errorContainer
    val nowBadgeFg = MaterialTheme.colorScheme.onErrorContainer
    val axisTextStyle = remember(axisLabelColor) {
        TextStyle(color = axisLabelColor, fontSize = 10.sp, fontWeight = FontWeight.Normal)
    }
    val eqAxisTextStyle = remember(axisLabelColor) {
        TextStyle(color = axisLabelColor.copy(alpha = 0.78f), fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
    }
    val nowBadgeStyle = remember(nowBadgeFg) {
        TextStyle(color = nowBadgeFg, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
    }
    val nowBadgeLabel = stringResource(R.string.pk_panorama_cursor_now)

    var measuredPlotLeftPx by remember { mutableFloatStateOf(0f) }
    var measuredPlotWidthPx by remember { mutableFloatStateOf(1f) }

    val latestVpStart by rememberUpdatedState(vpStart)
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

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 顶部精简控制栏：子标题 + 含残留/仅本次分段切换 + 可选全景展开按钮（单行对齐）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (showSectionHeader) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Timeline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.experience_pk_section_subtitle),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            }

            CompactCarryoverToggle(
                includeCarryover = includeCarryover,
                onToggle = onToggleIncludeCarryover,
                modifier = if (showSectionHeader) Modifier else Modifier.weight(1f, fill = false)
            )

            if (onExpandPkPanorama != null) {
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = onExpandPkPanorama,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = stringResource(R.string.pk_live_cd_expand),
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 仅在多物质时展示紧凑药名切换胶囊条；单物质直接进入母体+代谢物分解视图，节省一行纵向空间
        if (profiles.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactSubstancePill(
                    selected = selectedCanonical == null,
                    dotColor = null,
                    label = stringResource(R.string.pk_live_overlay_chip, profiles.size),
                    onClick = { selectedCanonical = null }
                )
                val carryoverBadge = stringResource(R.string.pk_live_badge_carryover)
                val priorBadge = stringResource(R.string.pk_live_badge_prior)
                profiles.forEach { profile ->
                    val hasPriorDoses = profile.carryoverIngestionCount > 0 ||
                        profile.doseEventsInWindow.any { !it.isFromCurrentExperience }
                    val badge = buildString {
                        append(profile.displayName)
                        if (profile.currentIngestionCount == 0 && hasPriorDoses) {
                            append(carryoverBadge)
                        } else if (hasPriorDoses) {
                            append(priorBadge)
                        }
                    }
                    CompactSubstancePill(
                        selected = selectedCanonical == profile.canonicalName,
                        dotColor = profile.color.getComposeColor(isDarkTheme),
                        label = badge,
                        onClick = { selectedCanonical = profile.canonicalName }
                    )
                }
            }
        }

        // 主交互血药曲线画布卡片（自由平移、双指缩放、点击/长按定格读数、单手 +/- 缩放）
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 读数头：游标时刻 + 相对时间标签 + 当前跨度 + 单手缩放/重置
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = formatCursorTimestampLabel(
                                epochSecond = scrubEpoch,
                                firstIngestionTime = firstIngestionTime,
                                timeDisplayOption = timeDisplayOption,
                                nowEpochSecond = nowEpoch,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                                text = formatRelativeToNow(
                                    targetEpochSecond = scrubEpoch,
                                    nowEpochSecond = nowEpoch,
                                    isZh = isZh,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isCursorNearNow) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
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

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        CompactZoomIconButton(
                            icon = Icons.Default.Remove,
                            contentDescription = stringResource(R.string.experience_pk_zoom_out_cd),
                            enabled = canZoomOut,
                            onClick = { onZoom(0.65f, 0.5f) }
                        )
                        CompactZoomIconButton(
                            icon = Icons.Default.Add,
                            contentDescription = stringResource(R.string.experience_pk_zoom_in_cd),
                            enabled = canZoomIn,
                            onClick = { onZoom(1.55f, 0.5f) }
                        )
                        if (showReset) {
                            Surface(
                                onClick = onResetViewport,
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MyLocation,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = stringResource(R.string.experience_pk_reset_viewport),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                // 游标时刻实时分层读数与图例（随滑动/缩放/点按动态更新）
                if (activeProfiles.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (selectedProfile != null) {
                            val sample = samplesByCanonical[selectedProfile.canonicalName]
                            val baseColor = selectedProfile.color.getComposeColor(isDarkTheme)
                            val hasMetabolites = selectedProfile.metaboliteSeries.isNotEmpty()
                            val eqHint = sample?.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
                            if (hasMetabolites) {
                                val pct = sample?.let { (it.normalizedTotal * 100f).roundToInt() } ?: 0
                                PkLegendChip(
                                    color = baseColor,
                                    isDashed = false,
                                    text = stringResource(R.string.pk_panorama_legend_total_active, pct, eqHint)
                                )
                            }
                            val pColor = if (hasMetabolites) secondaryColor else baseColor
                            val parentPct = sample?.let { "${(it.normalizedParent * 100f).roundToInt()}%" } ?: "--"
                            val parentEq = if (!hasMetabolites) eqHint else ""
                            PkLegendChip(
                                color = pColor,
                                isDashed = selectedProfile.pk.pkRole == "PRODRUG",
                                text = stringResource(
                                    R.string.pk_panorama_legend_parent,
                                    selectedProfile.displayName,
                                    parentPct,
                                    parentEq
                                )
                            )
                            selectedProfile.metaboliteSeries.forEachIndexed { idx, met ->
                                val metColor = metPalette[idx % metPalette.size]
                                val hlText = formatCompactHours(met.halfLifeHours, isZh)
                                val metPct = sample?.metaboliteNormalized?.get(met.name)?.let {
                                    " · ${(it * 100f).roundToInt()}%"
                                } ?: ""
                                PkLegendChip(
                                    color = metColor,
                                    isDashed = true,
                                    text = "${met.name} (t½ $hlText)$metPct"
                                )
                            }
                            if (selectedProfile.unadjustedTotalActivePoints.size >= 2) {
                                PkLegendChip(
                                    color = baselineCurveColor,
                                    isDashed = true,
                                    text = stringResource(R.string.journal_pk_unadjusted_baseline)
                                )
                            }
                        } else {
                            profiles.forEach { profile ->
                                val subColor = profile.color.getComposeColor(isDarkTheme)
                                val sample = samplesByCanonical[profile.canonicalName]
                                val pct = sample?.let { "${(it.normalizedTotal * 100f).roundToInt()}%" } ?: "--"
                                val eqHint = sample?.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
                                PkLegendChip(
                                    color = subColor,
                                    isDashed = false,
                                    text = "${profile.displayName} $pct$eqHint"
                                )
                            }
                            if (profiles.any { it.metaboliteSeries.isNotEmpty() }) {
                                PkLegendChip(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    isDashed = true,
                                    text = stringResource(R.string.pk_panorama_legend_primary_metabolite)
                                )
                            }
                            if (profiles.any { it.unadjustedTotalActivePoints.size >= 2 }) {
                                PkLegendChip(
                                    color = baselineCurveColor,
                                    isDashed = true,
                                    text = stringResource(R.string.journal_pk_unadjusted_baseline)
                                )
                            }
                        }
                    }
                }

                // 可自由平移缩放的交互式曲线画布
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(gestureModifier)
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(192.dp)
                    ) {
                        val yAxisWidth = 34.dp.toPx()
                        val padRight = 6.dp.toPx()
                        val padTop = 16.dp.toPx()
                        val padBottom = 20.dp.toPx()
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
                            yAxisMaxFrac = chartYAxisMaxFrac,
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

                        if (activeProfiles.isNotEmpty()) {
                            val baselineDash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                            val metDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))

                            clipRect(
                                left = plotLeft,
                                top = padTop - 4.dp.toPx(),
                                right = plotLeft + plotW,
                                bottom = padTop + plotH + 6.dp.toPx(),
                            ) {
                                if (selectedProfile != null) {
                                    val baseColor = selectedProfile.color.getComposeColor(isDarkTheme)
                                    val hasMetabolites = selectedProfile.metaboliteSeries.isNotEmpty()
                                    val bufStart = selectedProfile.windowStartEpochSecond

                                    if (selectedProfile.unadjustedTotalActivePoints.size >= 2) {
                                        drawPkSeriesInViewport(
                                            points = selectedProfile.unadjustedTotalActivePoints,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = vpStart,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = chartYAxisMaxFrac,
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
                                            points = selectedProfile.totalActivePoints,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = vpStart,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = chartYAxisMaxFrac,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = baseColor,
                                            strokeWidth = 2.8.dp.toPx(),
                                            withGradientFill = true,
                                            fillAlpha = 0.16f,
                                        )
                                    }

                                    val parentColor = if (hasMetabolites) secondaryColor else baseColor
                                    val isProdrug = selectedProfile.pk.pkRole == "PRODRUG"
                                    drawPkSeriesInViewport(
                                        points = selectedProfile.parentPoints,
                                        bufferStartEpochSecond = bufStart,
                                        viewportStartEpochSecond = vpStart,
                                        viewportEndEpochSecond = safeVpEnd,
                                        yAxisMaxFrac = chartYAxisMaxFrac,
                                        plotLeft = plotLeft,
                                        padTop = padTop,
                                        plotW = plotW,
                                        plotH = plotH,
                                        color = parentColor,
                                        strokeWidth = if (hasMetabolites) 1.9.dp.toPx() else 2.7.dp.toPx(),
                                        withGradientFill = !hasMetabolites,
                                        fillAlpha = 0.16f,
                                        pathEffect = if (isProdrug) metDash else null,
                                    )

                                    selectedProfile.metaboliteSeries.forEachIndexed { idx, met ->
                                        val metColor = metPalette[idx % metPalette.size]
                                        drawPkSeriesInViewport(
                                            points = met.points,
                                            bufferStartEpochSecond = bufStart,
                                            viewportStartEpochSecond = vpStart,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = chartYAxisMaxFrac,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = metColor,
                                            strokeWidth = 2.1.dp.toPx(),
                                            withGradientFill = false,
                                            pathEffect = metDash,
                                        )
                                    }

                                    selectedProfile.doseEventsInWindow.forEach { ev ->
                                        if (ev.timeEpochSecond in vpStart..safeVpEnd) {
                                            val xFrac = ((ev.timeEpochSecond - vpStart).toDouble() /
                                                vpSpanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
                                            drawDoseEventMarker(
                                                center = Offset(plotLeft + plotW * xFrac, padTop + plotH),
                                                subColor = baseColor,
                                                surfaceColor = surfaceColor,
                                                isConfirmed = ev.isConfirmed,
                                                radiusPx = 3.3.dp.toPx(),
                                            )
                                        }
                                    }
                                } else {
                                    profiles.forEach { profile ->
                                        val subColor = profile.color.getComposeColor(isDarkTheme)
                                        val bufStart = profile.windowStartEpochSecond
                                        if (profile.unadjustedTotalActivePoints.size >= 2) {
                                            drawPkSeriesInViewport(
                                                points = profile.unadjustedTotalActivePoints,
                                                bufferStartEpochSecond = bufStart,
                                                viewportStartEpochSecond = vpStart,
                                                viewportEndEpochSecond = safeVpEnd,
                                                yAxisMaxFrac = chartYAxisMaxFrac,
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
                                            viewportStartEpochSecond = vpStart,
                                            viewportEndEpochSecond = safeVpEnd,
                                            yAxisMaxFrac = chartYAxisMaxFrac,
                                            plotLeft = plotLeft,
                                            padTop = padTop,
                                            plotW = plotW,
                                            plotH = plotH,
                                            color = subColor,
                                            strokeWidth = 2.5.dp.toPx(),
                                            withGradientFill = true,
                                            fillAlpha = 0.12f,
                                        )
                                        val primaryMet = profile.metaboliteSeries
                                            .maxByOrNull { it.halfLifeHours * it.exposureRatio }
                                        if (primaryMet != null) {
                                            drawPkSeriesInViewport(
                                                points = primaryMet.points,
                                                bufferStartEpochSecond = bufStart,
                                                viewportStartEpochSecond = vpStart,
                                                viewportEndEpochSecond = safeVpEnd,
                                                yAxisMaxFrac = chartYAxisMaxFrac,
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
                                            if (ev.timeEpochSecond in vpStart..safeVpEnd) {
                                                val xFrac = ((ev.timeEpochSecond - vpStart).toDouble() /
                                                    vpSpanSeconds.toDouble()).toFloat().coerceIn(0f, 1f)
                                                drawDoseEventMarker(
                                                    center = Offset(plotLeft + plotW * xFrac, padTop + plotH),
                                                    subColor = subColor,
                                                    surfaceColor = surfaceColor,
                                                    isConfirmed = ev.isConfirmed,
                                                    radiusPx = 3.1.dp.toPx(),
                                                )
                                            }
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

                        // 游标与活跃曲线交点高亮圆点
                        if (activeProfiles.isNotEmpty()) {
                            val cursorX = plotLeft + plotW * scrubFrac
                            activeProfiles.forEach { profile ->
                                val sample = samplesByCanonical[profile.canonicalName] ?: return@forEach
                                val subColor = profile.color.getComposeColor(isDarkTheme)
                                val scaledY = (sample.normalizedTotal / chartYAxisMaxFrac).coerceIn(0f, 1f)
                                val py = padTop + plotH * (1f - scaledY)
                                drawCircle(
                                    color = surfaceColor,
                                    radius = 4.8.dp.toPx(),
                                    center = Offset(cursorX, py),
                                )
                                drawCircle(
                                    color = subColor,
                                    radius = 3.3.dp.toPx(),
                                    center = Offset(cursorX, py),
                                )
                            }
                        }
                    }

                    // 空视口或仅本次体验无数据时的友好提示浮层
                    if (profiles.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 20.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = if (!includeCarryover && isViewportAtDefault) {
                                        stringResource(R.string.journal_pk_current_only_empty)
                                    } else {
                                        stringResource(R.string.experience_pk_empty_panned)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (!isViewportAtDefault) {
                                    Surface(
                                        onClick = onResetViewport,
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.experience_pk_back_to_experience),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                // 底部轻量操作提示行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.experience_pk_gesture_hint),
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

        // 跨日蓄积 / 峰值等效剂量摘要条（仅在存在有效数据时显示）
        if (profiles.isNotEmpty()) {
            if (selectedProfile != null) {
                ProfileCarryoverBanner(
                    profile = selectedProfile,
                    defaultStartEpochSecond = defaultStart,
                )
            } else {
                val priorCounts = profiles.map { profile ->
                    val inBufPrior = profile.doseEventsInWindow.count {
                        !it.isFromCurrentExperience && it.timeEpochSecond < defaultStart
                    }
                    profile to (profile.carryoverIngestionCount + inBufPrior)
                }.filter { it.second > 0 }
                if (priorCounts.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.50f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val totalPrior = priorCounts.sumOf { it.second }
                        val maxDays = priorCounts.maxOf { (p, _) -> p.lookbackDaysMax.coerceAtLeast(1) }
                        Text(
                            text = stringResource(R.string.pk_live_overlay_carryover_summary, totalPrior, maxDays),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            // CYP450 酶动力学 DDI 修正对比提示条
            val visibleFindings = if (selectedProfile != null) {
                selectedProfile.ddiFindings
            } else {
                profiles.flatMap { it.ddiFindings }
            }.distinctBy {
                "${it.perpetratorName.lowercase(Locale.ROOT)}|${it.victimName.lowercase(Locale.ROOT)}|${it.enzyme.lowercase(Locale.ROOT)}"
            }
            if (visibleFindings.isNotEmpty()) {
                EnzymaticDdiFindingsBanner(findings = visibleFindings, isZh = isZh)
            }

            val activeMethodologies = remember(selectedProfile, profiles) {
                if (selectedProfile != null) {
                    setOf(selectedProfile.modelMethodology)
                } else {
                    profiles.mapTo(linkedSetOf()) { it.modelMethodology }
                }
            }
            PkModelMethodologyNotice(
                methodologies = activeMethodologies,
                isZh = isZh
            )
        }
    }
}

@Composable
private fun CompactCarryoverToggle(
    includeCarryover: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SegmentedTogglePill(
                label = stringResource(R.string.experience_pk_carryover_short),
                selected = includeCarryover,
                onClick = { if (!includeCarryover) onToggle(true) }
            )
            SegmentedTogglePill(
                label = stringResource(R.string.experience_pk_current_only_short),
                selected = !includeCarryover,
                onClick = { if (includeCarryover) onToggle(false) }
            )
        }
    }
}

@Composable
private fun SegmentedTogglePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun CompactSubstancePill(
    selected: Boolean,
    dotColor: Color?,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            }
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CompactZoomIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.85f else 0.35f),
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.4f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun formatCursorTimestampLabel(
    epochSecond: Long,
    firstIngestionTime: Instant,
    timeDisplayOption: TimeDisplayOption,
    nowEpochSecond: Long,
): String {
    val instant = Instant.ofEpochSecond(epochSecond)
    return when (timeDisplayOption) {
        TimeDisplayOption.RELATIVE_TO_START -> {
            val diffH = (epochSecond - firstIngestionTime.epochSecond) / 3600.0
            val clock = instant.getStringOfPattern("HH:mm")
            when {
                abs(diffH) < 0.05 -> "0h ($clock)"
                diffH > 0 -> String.format(Locale.ROOT, "+%.1fh (%s)", diffH, clock)
                else -> String.format(Locale.ROOT, "%.1fh (%s)", diffH, clock)
            }
        }
        else -> {
            val dt = instant.getLocalDateTime()
            val refDt = Instant.ofEpochSecond(nowEpochSecond).getLocalDateTime()
            if (dt.toLocalDate() == refDt.toLocalDate()) {
                instant.getStringOfPattern("HH:mm")
            } else {
                instant.getStringOfPattern("MM/dd HH:mm")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCarryoverBanner(
    profile: SubstanceLivePkProfile,
    defaultStartEpochSecond: Long,
) {
    val inBufPriorCount = remember(profile, defaultStartEpochSecond) {
        profile.doseEventsInWindow.count { !it.isFromCurrentExperience && it.timeEpochSecond < defaultStartEpochSecond }
    }
    val totalPriorCount = profile.carryoverIngestionCount + inBufPriorCount
    val startBaselinePct = remember(profile, defaultStartEpochSecond) {
        val hoursAtDefaultStart = ((defaultStartEpochSecond - profile.windowStartEpochSecond).toDouble() / 3600.0)
            .toFloat()
            .coerceIn(0f, profile.totalHorizonHours.coerceAtLeast(0f))
        val sampled = PkCurveCalculator.sampleProfileAtHours(profile, hoursAtDefaultStart)
        (sampled.normalizedTotal * 100f).roundToInt()
    }
    val showSteadyGain = profile.windowPeakRelativeToSingleDose >= 1.25f
    val peakEq = profile.peakActiveEquivalentMg

    if (totalPriorCount == 0 && !showSteadyGain && peakEq == null) return

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (profile.currentIngestionCount == 0) {
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.58f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f)
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (totalPriorCount > 0) {
                val prefix = if (profile.currentIngestionCount == 0) {
                    stringResource(R.string.pk_live_banner_carryover_prefix)
                } else {
                    ""
                }
                val lookbackDays = profile.lookbackDaysMax.coerceAtLeast(1)
                Text(
                    text = stringResource(
                        R.string.pk_live_banner_stacked_prior,
                        prefix,
                        totalPriorCount,
                        lookbackDays,
                        startBaselinePct
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            if (showSteadyGain) {
                val factorStr = String.format(Locale.ROOT, "%.1f", profile.windowPeakRelativeToSingleDose)
                Text(
                    text = stringResource(R.string.pk_live_banner_accumulation, factorStr),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (peakEq != null) {
                Text(
                    text = stringResource(
                        R.string.journal_pk_active_equivalent_peak,
                        formatEquivalentDoseMg(peakEq)
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EnzymaticDdiFindingsBanner(
    findings: List<EnzymaticDdiFinding>,
    isZh: Boolean,
) {
    if (findings.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.journal_cyp_ddi_section_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            findings.forEach { finding ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = if (isZh) finding.summaryZh else finding.summaryEn,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val effectLabel = when (finding.effectType) {
                            CypInteractionEffectType.INHIBITION ->
                                stringResource(R.string.cyp_effect_inhibition, finding.enzyme)
                            CypInteractionEffectType.INDUCTION ->
                                stringResource(R.string.cyp_effect_induction, finding.enzyme)
                        }
                        Text(
                            text = effectLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (abs(finding.halfLifeMultiplier - 1.0) >= 0.05) {
                            Text(
                                text = stringResource(
                                    R.string.journal_pk_ddi_halflife_multiplier,
                                    formatMultiplier(finding.halfLifeMultiplier)
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        if (abs(finding.activeMetaboliteMultiplier - 1.0) >= 0.05) {
                            Text(
                                text = stringResource(
                                    R.string.journal_pk_ddi_metabolite_multiplier,
                                    formatMultiplier(finding.activeMetaboliteMultiplier)
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        if (finding.isProdrugActivationBlocked) {
                            Text(
                                text = stringResource(R.string.journal_pk_ddi_prodrug_blocked),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PkLegendChip(
    color: Color,
    isDashed: Boolean,
    text: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (isDashed) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(
                    modifier = Modifier
                        .size(width = 5.dp, height = 3.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(color)
                )
                Box(
                    modifier = Modifier
                        .size(width = 5.dp, height = 3.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(color)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(width = 12.dp, height = 3.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPkSeriesPath(
    points: List<PkPoint>,
    horizonHours: Double,
    padLeft: Float,
    padTop: Float,
    plotW: Float,
    plotH: Float,
    color: Color,
    strokeWidth: Float,
    withGradientFill: Boolean,
    fillAlpha: Float = 0.20f,
    pathEffect: PathEffect? = null,
) {
    if (points.size < 2 || horizonHours <= 0.0) return
    val linePath = Path()
    val fillPath = Path()
    points.forEachIndexed { idx, pt ->
        val xFrac = (pt.hoursFromStart / horizonHours.toFloat()).coerceIn(0f, 1f)
        val yFrac = pt.normalizedValue.coerceIn(0f, 1f)
        val px = padLeft + plotW * xFrac
        val py = padTop + plotH * (1f - yFrac)
        if (idx == 0) {
            linePath.moveTo(px, py)
            fillPath.moveTo(px, padTop + plotH)
            fillPath.lineTo(px, py)
        } else {
            linePath.lineTo(px, py)
            fillPath.lineTo(px, py)
        }
        if (idx == points.lastIndex) {
            fillPath.lineTo(px, padTop + plotH)
            fillPath.close()
        }
    }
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

@Composable
internal fun formatWindowTimeLabel(
    epochSecond: Long,
    firstIngestionTime: Instant,
    timeDisplayOption: TimeDisplayOption,
    nowEpochSecond: Long?,
    @Suppress("UNUSED_PARAMETER") isZh: Boolean = false,
): String {
    val instant = Instant.ofEpochSecond(epochSecond)
    return when (timeDisplayOption) {
        TimeDisplayOption.RELATIVE_TO_START -> {
            val diffH = (epochSecond - firstIngestionTime.epochSecond) / 3600.0
            if (abs(diffH) < 0.05) "0h"
            else if (diffH > 0) String.format(Locale.ROOT, "+%.1fh", diffH)
            else String.format(Locale.ROOT, "%.1fh", diffH)
        }
        TimeDisplayOption.RELATIVE_TO_NOW -> {
            val nowSec = nowEpochSecond ?: Instant.now().epochSecond
            val diffH = (epochSecond - nowSec) / 3600.0
            when {
                abs(diffH) < 0.15 -> stringResource(R.string.pk_time_now)
                diffH > 0 -> String.format(Locale.ROOT, "+%.1fh", diffH)
                else -> String.format(Locale.ROOT, "%.1fh", diffH)
            }
        }
        else -> {
            val dt = instant.getLocalDateTime()
            val firstDt = firstIngestionTime.getLocalDateTime()
            if (dt.toLocalDate() == firstDt.toLocalDate()) {
                instant.getStringOfPattern("HH:mm")
            } else {
                instant.getStringOfPattern("MM/dd HH:mm")
            }
        }
    }
}

@Composable
internal fun formatCompactHours(hours: Double, @Suppress("UNUSED_PARAMETER") isZh: Boolean = false): String {
    return if (hours >= 48.0) {
        val days = String.format(Locale.ROOT, "%.1f", hours / 24.0)
        stringResource(R.string.pk_time_days_short, days)
    } else {
        String.format(Locale.ROOT, "%.1fh", hours)
    }
}

internal fun formatEquivalentDoseMg(mg: Double): String {
    return when {
        mg <= 1e-6 -> "0 mg"
        mg < 0.001 -> String.format(Locale.ROOT, "%.2f µg", mg * 1000.0)
        mg < 0.1 -> String.format(Locale.ROOT, "%.1f µg", mg * 1000.0)
        mg < 1.0 -> String.format(Locale.ROOT, "%.0f µg", mg * 1000.0)
        mg < 1000.0 -> String.format(Locale.ROOT, "%.1f mg", mg)
        else -> String.format(Locale.ROOT, "%.0f mg", mg)
    }
}

internal fun formatMultiplier(multiplier: Double): String {
    return if (multiplier >= 10.0) {
        String.format(Locale.ROOT, "%.1f", multiplier)
    } else {
        String.format(Locale.ROOT, "%.2f", multiplier)
    }
}
