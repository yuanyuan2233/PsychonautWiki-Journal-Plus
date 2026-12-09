/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.EnzymaticDdiFindingsBanner
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatCompactHours
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.formatEquivalentDoseMg
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import com.isaakhanimann.journal.ui.tabs.search.substance.PkModelMethodologyNotice
import com.isaakhanimann.journal.ui.tabs.search.substance.SubstanceLivePkProfile
import com.isaakhanimann.journal.ui.tabs.search.substance.UnmodeledPkSubstance
import com.isaakhanimann.journal.ui.tabs.stats.EmptyScreenDisclaimer
import com.isaakhanimann.journal.ui.theme.horizontalPadding
import com.isaakhanimann.journal.ui.utils.getStringOfPattern
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun PkPanoramaScreen(
    navigateBack: () -> Unit,
    viewModel: PkPanoramaViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PkPanoramaScreen(
        uiState = uiState,
        navigateBack = navigateBack,
        onSelectRange = viewModel::selectRange,
        onSelectConsumer = viewModel::selectConsumer,
        onSelectChartLayout = viewModel::selectChartLayout,
        onToggleCarryover = viewModel::setIncludeCarryover,
        onToggleUnconfirmed = viewModel::setIncludeUnconfirmedRoutineDoses,
        onToggleDdiBaseline = viewModel::setShowUnadjustedDdiBaseline,
        onToggleSubstanceVisibility = viewModel::toggleSubstanceVisibility,
        onShowAllSubstances = viewModel::showAllSubstances,
        onToggleSubstanceExpanded = viewModel::toggleSubstanceExpanded,
        onExpandAllSubstances = viewModel::expandAllSubstances,
        onCollapseAllSubstances = viewModel::collapseAllSubstances,
        onScrubChange = viewModel::updateScrubEpochSecond,
        onJumpToNow = viewModel::jumpScrubToNow,
        onZoomChange = viewModel::updateZoomFactor,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PkPanoramaScreen(
    uiState: PkPanoramaUiState,
    navigateBack: () -> Unit,
    onSelectRange: (PkPanoramaRange) -> Unit,
    onSelectConsumer: (String?) -> Unit,
    onSelectChartLayout: (PkPanoramaChartLayout) -> Unit,
    onToggleCarryover: (Boolean) -> Unit,
    onToggleUnconfirmed: (Boolean) -> Unit,
    onToggleDdiBaseline: (Boolean) -> Unit,
    onToggleSubstanceVisibility: (String) -> Unit,
    onShowAllSubstances: () -> Unit,
    onToggleSubstanceExpanded: (String) -> Unit,
    onExpandAllSubstances: (List<String>) -> Unit,
    onCollapseAllSubstances: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onZoomChange: (Float) -> Unit,
) {
    val isZh = SubstanceLocalizationHelper.isChinese()
    BackHandler(onBack = navigateBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        val consumerSuffix = uiState.consumerName?.let { " · $it" } ?: ""
                        Text(
                            text = "${stringResource(R.string.pk_panorama_title)}$consumerSuffix",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (uiState.anchoredExperienceId != null && uiState.selectedRange == PkPanoramaRange.EXPERIENCE_WINDOW) {
                            val anchorLabel = uiState.anchoredExperienceTitle
                                ?.takeIf { it.isNotBlank() }
                                ?.let { SubstanceLocalizationHelper.getSubstanceDisplayName(it) }
                                ?: stringResource(R.string.pk_panorama_subtitle_anchored)
                            Text(
                                text = anchorLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = navigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.journal_action_back)
                        )
                    }
                },
                actions = {
                    if (uiState.availableConsumers.isNotEmpty() || uiState.consumerName != null) {
                        var consumerMenuExpanded by remember { mutableStateOf(false) }
                        IconButton(onClick = { consumerMenuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Person,
                                contentDescription = stringResource(R.string.pk_panorama_consumer_cd)
                            )
                        }
                        DropdownMenu(
                            expanded = consumerMenuExpanded,
                            onDismissRequest = { consumerMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pk_panorama_consumer_you)) },
                                onClick = {
                                    onSelectConsumer(null)
                                    consumerMenuExpanded = false
                                },
                                leadingIcon = {
                                    if (uiState.consumerName == null) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(ButtonDefaults.IconSize)
                                        )
                                    }
                                }
                            )
                            uiState.availableConsumers.forEach { consumer ->
                                DropdownMenuItem(
                                    text = { Text(consumer) },
                                    onClick = {
                                        onSelectConsumer(consumer)
                                        consumerMenuExpanded = false
                                    },
                                    leadingIcon = {
                                        if (uiState.consumerName == consumer) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(ButtonDefaults.IconSize)
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        val simulation = uiState.simulation
        val allProfiles = simulation?.profiles.orEmpty()
        val visibleProfiles = remember(allProfiles, uiState.hiddenSubstanceKeys) {
            allProfiles.filter { it.canonicalName !in uiState.hiddenSubstanceKeys }
        }
        val hasDdiBaseline = remember(allProfiles) {
            allProfiles.any { it.unadjustedTotalActivePoints.size >= 2 }
        }
        val effectiveScrubEpoch = simulation?.let { sim ->
            (uiState.scrubEpochSecond ?: uiState.nowEpochSecond)
                .coerceIn(sim.windowStartEpochSecond, sim.windowEndEpochSecond)
        } ?: uiState.nowEpochSecond

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. 时间窗选择栏
            item(key = "range_controls") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.availableRanges.forEach { range ->
                        FilterChip(
                            selected = uiState.selectedRange == range,
                            onClick = { onSelectRange(range) },
                            label = { Text(stringResource(range.labelRes), maxLines = 1) }
                        )
                    }
                }
            }

            // 2. 视图布局与数据口径开关
            item(key = "mode_controls") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PkPanoramaChartLayout.entries.forEach { layout ->
                        FilterChip(
                            selected = uiState.chartLayout == layout,
                            onClick = { onSelectChartLayout(layout) },
                            label = { Text(stringResource(layout.labelRes), maxLines = 1) }
                        )
                    }
                    FilterChip(
                        selected = uiState.includeCarryover,
                        onClick = { onToggleCarryover(!uiState.includeCarryover) },
                        label = { Text(stringResource(R.string.pk_panorama_toggle_carryover), maxLines = 1) }
                    )
                    FilterChip(
                        selected = uiState.includeUnconfirmedRoutineDoses,
                        onClick = { onToggleUnconfirmed(!uiState.includeUnconfirmedRoutineDoses) },
                        label = { Text(stringResource(R.string.pk_panorama_toggle_unconfirmed), maxLines = 1) }
                    )
                    if (hasDdiBaseline) {
                        FilterChip(
                            selected = uiState.showUnadjustedDdiBaseline,
                            onClick = { onToggleDdiBaseline(!uiState.showUnadjustedDdiBaseline) },
                            label = { Text(stringResource(R.string.pk_panorama_toggle_ddi_baseline), maxLines = 1) }
                        )
                    }
                }
            }

            if (allProfiles.isEmpty()) {
                item(key = "empty_state") {
                    EmptyScreenDisclaimer(
                        title = stringResource(R.string.pk_panorama_empty_title),
                        description = stringResource(R.string.pk_panorama_empty_desc)
                    )
                }
            } else {
                // 3. 全部药物多选过滤胶囊
                item(key = "substance_filter_chips") {
                    val isDarkTheme = isSystemInDarkTheme()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = uiState.hiddenSubstanceKeys.isEmpty(),
                            onClick = onShowAllSubstances,
                            label = {
                                Text(
                                    text = stringResource(R.string.pk_panorama_filter_all, allProfiles.size),
                                    maxLines = 1
                                )
                            }
                        )
                        allProfiles.forEach { profile ->
                            val isSelected = profile.canonicalName !in uiState.hiddenSubstanceKeys
                            val dotColor = profile.color.getComposeColor(isDarkTheme)
                            FilterChip(
                                selected = isSelected,
                                onClick = { onToggleSubstanceVisibility(profile.canonicalName) },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) dotColor else dotColor.copy(alpha = 0.35f))
                                    )
                                },
                                label = {
                                    Text(
                                        text = profile.displayName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }

                // 4. CYP450 相互作用汇总
                if (uiState.activeDdiFindings.isNotEmpty()) {
                    item(key = "ddi_banner") {
                        EnzymaticDdiFindingsBanner(
                            findings = uiState.activeDdiFindings,
                            isZh = isZh,
                        )
                    }
                }

                // 5. 主画布与时间游标交互卡片
                if (simulation != null) {
                    item(key = "main_chart") {
                        PkPanoramaMainChartCard(
                            simulation = simulation,
                            visibleProfiles = visibleProfiles,
                            chartLayout = uiState.chartLayout,
                            showUnadjustedDdiBaseline = uiState.showUnadjustedDdiBaseline,
                            scrubEpochSecond = effectiveScrubEpoch,
                            nowEpochSecond = uiState.nowEpochSecond,
                            zoomFactor = uiState.zoomFactor,
                            isZh = isZh,
                            onScrubChange = onScrubChange,
                            onJumpToNow = onJumpToNow,
                            onZoomChange = onZoomChange,
                        )
                    }
                }

                // 6. 全部药物卡片列表头
                item(key = "substance_list_header") {
                    val allExpanded = allProfiles.isNotEmpty() &&
                        allProfiles.all { it.canonicalName in uiState.expandedSubstanceKeys }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.pk_panorama_section_substances, allProfiles.size),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(
                            onClick = {
                                if (allExpanded) {
                                    onCollapseAllSubstances()
                                } else {
                                    onExpandAllSubstances(allProfiles.map { it.canonicalName })
                                }
                            }
                        ) {
                            Text(
                                text = stringResource(
                                    if (allExpanded) R.string.pk_panorama_collapse_all
                                    else R.string.pk_panorama_expand_all
                                )
                            )
                        }
                    }
                }

                // 7. 全部药物独立可展开卡片（全部药物并行展示，不再局限单药切换）
                items(
                    items = allProfiles,
                    key = { "pk_card_${it.canonicalName}" }
                ) { profile ->
                    val isExpanded = profile.canonicalName in uiState.expandedSubstanceKeys
                    val isVisibleInChart = profile.canonicalName !in uiState.hiddenSubstanceKeys
                    PkSubstanceDetailCard(
                        profile = profile,
                        isExpanded = isExpanded,
                        isVisibleInChart = isVisibleInChart,
                        showUnadjustedDdiBaseline = uiState.showUnadjustedDdiBaseline,
                        scrubEpochSecond = effectiveScrubEpoch,
                        nowEpochSecond = uiState.nowEpochSecond,
                        isZh = isZh,
                        onToggleExpand = { onToggleSubstanceExpanded(profile.canonicalName) },
                    )
                }
            }

            // 8. 近期缺少 PK 参数的物质折叠提示
            if (uiState.unmodeledSubstances.isNotEmpty()) {
                item(key = "unmodeled_substances") {
                    UnmodeledSubstancesNoticeCard(unmodeled = uiState.unmodeledSubstances)
                }
            }

            // 9. 模型口径说明与动态免责声明
            if (allProfiles.isNotEmpty()) {
                item(key = "methodology_and_note") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val methodologies = remember(allProfiles) {
                            allProfiles.mapTo(linkedSetOf()) { it.modelMethodology }
                        }
                        PkModelMethodologyNotice(
                            methodologies = methodologies,
                            isZh = isZh,
                        )
                        Text(
                            text = stringResource(
                                if (uiState.includeCarryover) R.string.pk_panorama_note_carryover
                                else R.string.pk_panorama_note_window_only
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PkSubstanceDetailCard(
    profile: SubstanceLivePkProfile,
    isExpanded: Boolean,
    isVisibleInChart: Boolean,
    showUnadjustedDdiBaseline: Boolean,
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
    onToggleExpand: () -> Unit,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val subColor = profile.color.getComposeColor(isDarkTheme)
    val winStart = profile.windowStartEpochSecond
    val scrubHours = ((scrubEpochSecond - winStart).toDouble() / 3600.0)
        .toFloat()
        .coerceIn(0f, profile.totalHorizonHours.coerceAtLeast(0f))
    val sampleAtCursor = remember(profile, scrubHours) {
        PkCurveCalculator.sampleProfileAtHours(profile, scrubHours)
    }
    val remainingWashoutHours = remember(profile, scrubHours) {
        PkCurveCalculator.estimateRemainingWashoutHours(profile, fromHours = scrubHours)
    }
    val cursorPct = (sampleAtCursor.normalizedTotal * 100f).roundToInt()
    val windowPeakPct = remember(profile.totalActivePoints) {
        ((profile.totalActivePoints.maxOfOrNull { it.normalizedValue } ?: 0f) * 100f).roundToInt()
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶部摘要行：色标 + 药名 + 游标读数 + 迷你折线 + 展开箭头
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(if (isVisibleInChart) subColor else subColor.copy(alpha = 0.35f))
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val eqCursor = sampleAtCursor.activeEquivalentMg?.let { " · ≈ ${formatEquivalentDoseMg(it)}" } ?: ""
                    Text(
                        text = "${if (isZh) "游标" else "At cursor"}: $cursorPct%$eqCursor",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = subColor
                    )
                }
                if (!isExpanded) {
                    SubstanceMiniSparkline(
                        profile = profile,
                        scrubEpochSecond = scrubEpochSecond,
                        nowEpochSecond = nowEpochSecond,
                        modifier = Modifier
                            .width(72.dp)
                            .height(34.dp)
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 关键状态胶囊（来源天数、蓄积倍率、排空参考时长）
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val badgeText = if (profile.carryoverIngestionCount > 0) {
                    stringResource(
                        R.string.pk_panorama_card_carryover_badge,
                        profile.lookbackDaysMax,
                        profile.carryoverIngestionCount
                    )
                } else {
                    stringResource(R.string.pk_panorama_card_current_only_badge)
                }
                StatusPill(
                    text = badgeText,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )

                val factorStr = String.format(Locale.ROOT, "%.1f", profile.windowPeakRelativeToSingleDose)
                StatusPill(
                    text = stringResource(
                        R.string.pk_panorama_card_peak_ratio,
                        windowPeakPct.toString(),
                        factorStr
                    ),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (remainingWashoutHours != null) {
                    val washoutText = if (remainingWashoutHours <= 0.1) {
                        stringResource(R.string.pk_panorama_card_washout_cleared)
                    } else {
                        stringResource(
                            R.string.pk_panorama_card_washout_est,
                            formatCompactHours(remainingWashoutHours, isZh)
                        )
                    }
                    StatusPill(
                        text = washoutText,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.pk_panorama_card_metabolites_header),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    SubstanceExpandedDetailChart(
                        profile = profile,
                        sampleAtCursor = sampleAtCursor,
                        showUnadjustedDdiBaseline = showUnadjustedDdiBaseline,
                        scrubEpochSecond = scrubEpochSecond,
                        nowEpochSecond = nowEpochSecond,
                        isZh = isZh,
                    )
                    if (profile.ddiFindings.isNotEmpty()) {
                        EnzymaticDdiFindingsBanner(
                            findings = profile.ddiFindings,
                            isZh = isZh,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.pk_panorama_card_doses_header,
                            profile.doseEventsInWindow.size
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (profile.doseEventsInWindow.isEmpty()) {
                        Text(
                            text = stringResource(R.string.pk_panorama_card_no_doses_in_window),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            profile.doseEventsInWindow.forEach { ev ->
                                val timeStr = Instant.ofEpochSecond(ev.timeEpochSecond)
                                    .getStringOfPattern("MM/dd HH:mm")
                                val doseStr = ev.dose?.let { d ->
                                    val dFormatted = if (d % 1.0 == 0.0) d.toInt().toString() else String.format(Locale.ROOT, "%.2f", d)
                                    val u = ev.units.orEmpty()
                                    "$dFormatted $u".trim()
                                } ?: (if (isZh) "未填剂量" else "Dose unspecified")
                                val pendingSuffix = if (!ev.isConfirmed) {
                                    if (isZh) " · 待确认日程" else " · Pending"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "• $timeStr · $doseStr$pendingSuffix",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun UnmodeledSubstancesNoticeCard(
    unmodeled: List<UnmodeledPkSubstance>,
) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.pk_panorama_unmodeled_title, unmodeled.size),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.pk_panorama_unmodeled_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    unmodeled.forEach { item ->
                        Text(
                            text = "• ${stringResource(R.string.pk_panorama_unmodeled_item_count, item.displayName, item.ingestionCount)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}
