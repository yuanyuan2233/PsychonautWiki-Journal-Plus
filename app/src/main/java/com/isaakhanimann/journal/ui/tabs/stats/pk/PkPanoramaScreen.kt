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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
        onPanSeconds = viewModel::panViewportBySeconds,
        onZoom = viewModel::zoomViewport,
        onScrubChange = viewModel::updateScrubEpochSecond,
        onJumpToNow = viewModel::jumpScrubToNow,
        onJumpToLatestDose = viewModel::jumpToLatestDose,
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
    onPanSeconds: (Long) -> Unit,
    onZoom: (scaleFactor: Float, anchorFraction: Float) -> Unit,
    onScrubChange: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onJumpToLatestDose: () -> Unit,
) {
    val isZh = SubstanceLocalizationHelper.isChinese()
    BackHandler(onBack = navigateBack)

    val allProfiles = uiState.simulation?.profiles.orEmpty()
    val hasDdiBaseline = remember(allProfiles) {
        allProfiles.any { it.unadjustedTotalActivePoints.size >= 2 }
    }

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
                    // 视图模式与计算口径收纳菜单
                    Box {
                        var optionsExpanded by remember { mutableStateOf(false) }
                        IconButton(onClick = { optionsExpanded = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = stringResource(R.string.pk_panorama_options_cd)
                            )
                        }
                        DropdownMenu(
                            expanded = optionsExpanded,
                            onDismissRequest = { optionsExpanded = false }
                        ) {
                            if (allProfiles.size > 1) {
                                Text(
                                    text = stringResource(R.string.pk_panorama_options_layout),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                                PkPanoramaChartLayout.entries.forEach { layout ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(layout.labelRes)) },
                                        onClick = {
                                            onSelectChartLayout(layout)
                                            optionsExpanded = false
                                        },
                                        leadingIcon = {
                                            if (uiState.chartLayout == layout) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(ButtonDefaults.IconSize)
                                                )
                                            }
                                        }
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            }
                            Text(
                                text = stringResource(R.string.pk_panorama_options_data),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pk_panorama_toggle_carryover)) },
                                onClick = {
                                    onToggleCarryover(!uiState.includeCarryover)
                                    optionsExpanded = false
                                },
                                leadingIcon = {
                                    if (uiState.includeCarryover) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(ButtonDefaults.IconSize)
                                        )
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pk_panorama_toggle_unconfirmed)) },
                                onClick = {
                                    onToggleUnconfirmed(!uiState.includeUnconfirmedRoutineDoses)
                                    optionsExpanded = false
                                },
                                leadingIcon = {
                                    if (uiState.includeUnconfirmedRoutineDoses) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(ButtonDefaults.IconSize)
                                        )
                                    }
                                }
                            )
                            if (hasDdiBaseline) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pk_panorama_toggle_ddi_baseline)) },
                                    onClick = {
                                        onToggleDdiBaseline(!uiState.showUnadjustedDdiBaseline)
                                        optionsExpanded = false
                                    },
                                    leadingIcon = {
                                        if (uiState.showUnadjustedDdiBaseline) {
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

                    if (uiState.availableConsumers.isNotEmpty() || uiState.consumerName != null) {
                        Box {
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

        val visibleProfiles = remember(allProfiles, uiState.hiddenSubstanceKeys) {
            allProfiles.filter { it.canonicalName !in uiState.hiddenSubstanceKeys }
        }
        val vpStart = uiState.viewportStartEpochSecond
        val vpEnd = uiState.viewportEndEpochSecond.coerceAtLeast(vpStart + 3600L)
        val effectiveScrubEpoch = (uiState.scrubEpochSecond ?: uiState.nowEpochSecond)
            .coerceIn(vpStart, vpEnd)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. 手机全宽均分分段跨度条（<=5 档铺满全宽零留白，含体验窗 6 档时平滑横向滚动）+ 非默认口径徽标
            item(key = "range_controls") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val useEqualFill = uiState.availableRanges.size <= 5
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val rowModifier = if (useEqualFill) {
                            Modifier
                                .fillMaxWidth()
                                .padding(3.dp)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(3.dp)
                        }
                        Row(
                            modifier = rowModifier,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            uiState.availableRanges.forEach { range ->
                                val isSelected = uiState.selectedRange == range && uiState.isViewportAtDefault
                                Surface(
                                    onClick = { onSelectRange(range) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        Color.Transparent
                                    },
                                    modifier = if (useEqualFill) Modifier.weight(1f) else Modifier
                                ) {
                                    Text(
                                        text = stringResource(range.labelRes),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .then(if (useEqualFill) Modifier.fillMaxWidth() else Modifier)
                                            .padding(horizontal = if (useEqualFill) 4.dp else 11.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!uiState.includeCarryover || uiState.includeUnconfirmedRoutineDoses) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!uiState.includeCarryover) {
                                DismissibleStatusPill(
                                    text = stringResource(R.string.pk_panorama_card_current_only_badge),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    onDismiss = { onToggleCarryover(true) },
                                )
                            }
                            if (uiState.includeUnconfirmedRoutineDoses) {
                                DismissibleStatusPill(
                                    text = stringResource(R.string.pk_panorama_toggle_unconfirmed),
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    onDismiss = { onToggleUnconfirmed(false) },
                                )
                            }
                        }
                    }
                }
            }

            // 2. 多药筛选胶囊（仅当存在 >= 2 种药物时展示）
            if (allProfiles.size > 1) {
                item(key = "substance_filter_chips") {
                    val isDarkTheme = isSystemInDarkTheme()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = uiState.hiddenSubstanceKeys.isEmpty(),
                            onClick = onShowAllSubstances,
                            label = {
                                Text(
                                    text = stringResource(R.string.pk_panorama_filter_all, allProfiles.size),
                                    style = MaterialTheme.typography.labelMedium,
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
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) dotColor else dotColor.copy(alpha = 0.35f))
                                    )
                                },
                                label = {
                                    Text(
                                        text = profile.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // 3. CYP450 相互作用汇总
            if (uiState.activeDdiFindings.isNotEmpty()) {
                item(key = "ddi_banner") {
                    EnzymaticDdiFindingsBanner(
                        findings = uiState.activeDdiFindings,
                        isZh = isZh,
                    )
                }
            }

            // 4. 主可自由滑动图表卡片
            item(key = "main_chart") {
                PkPanoramaMainChartCard(
                    visibleProfiles = visibleProfiles,
                    hasAnyProfilesInBuffer = allProfiles.isNotEmpty(),
                    chartLayout = if (allProfiles.size <= 1) PkPanoramaChartLayout.OVERLAY else uiState.chartLayout,
                    showUnadjustedDdiBaseline = uiState.showUnadjustedDdiBaseline,
                    includeUnconfirmedRoutineDoses = uiState.includeUnconfirmedRoutineDoses,
                    hasPendingFutureRoutineDoses = uiState.hasPendingFutureRoutineDoses,
                    latestDoseEpochSecond = uiState.latestDoseEpochSecond,
                    viewportStartEpochSecond = vpStart,
                    viewportEndEpochSecond = vpEnd,
                    isViewportAtDefault = uiState.isViewportAtDefault,
                    scrubEpochSecond = effectiveScrubEpoch,
                    nowEpochSecond = uiState.nowEpochSecond,
                    isZh = isZh,
                    onPanSeconds = onPanSeconds,
                    onZoom = onZoom,
                    onScrubChange = onScrubChange,
                    onJumpToNow = onJumpToNow,
                    onJumpToLatestDose = onJumpToLatestDose,
                    onToggleUnconfirmedRoutineDoses = onToggleUnconfirmed,
                )
            }

            if (allProfiles.isNotEmpty()) {
                // 5. 全部药物卡片列表头
                item(key = "substance_list_header") {
                    val allExpanded = allProfiles.all { it.canonicalName in uiState.expandedSubstanceKeys }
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

                // 6. 全部药物独立可展开卡片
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
                        viewportStartEpochSecond = vpStart,
                        viewportEndEpochSecond = vpEnd,
                        scrubEpochSecond = effectiveScrubEpoch,
                        nowEpochSecond = uiState.nowEpochSecond,
                        isZh = isZh,
                        onToggleExpand = { onToggleSubstanceExpanded(profile.canonicalName) },
                    )
                }
            }

            // 7. 近期缺少 PK 参数的物质折叠提示
            if (uiState.unmodeledSubstances.isNotEmpty()) {
                item(key = "unmodeled_substances") {
                    UnmodeledSubstancesNoticeCard(unmodeled = uiState.unmodeledSubstances)
                }
            }

            // 8. 折叠式模型口径说明与免责声明（默认收起为单行，点击展开）
            if (allProfiles.isNotEmpty()) {
                item(key = "methodology_and_note") {
                    CollapsibleMethodologyCard(
                        allProfiles = allProfiles,
                        includeCarryover = uiState.includeCarryover,
                        isZh = isZh,
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun CollapsibleMethodologyCard(
    allProfiles: List<SubstanceLivePkProfile>,
    includeCarryover: Boolean,
    isZh: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    val methodologies = remember(allProfiles) {
        allProfiles.mapTo(linkedSetOf()) { it.modelMethodology }
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        text = stringResource(R.string.pk_panorama_methodology_header),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PkModelMethodologyNotice(
                        methodologies = methodologies,
                        isZh = isZh,
                    )
                    Text(
                        text = stringResource(
                            if (includeCarryover) R.string.pk_panorama_note_carryover
                            else R.string.pk_panorama_note_window_only
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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
    viewportStartEpochSecond: Long,
    viewportEndEpochSecond: Long,
    scrubEpochSecond: Long,
    nowEpochSecond: Long,
    isZh: Boolean,
    onToggleExpand: () -> Unit,
) {
    val isDarkTheme = isSystemInDarkTheme()
    val subColor = profile.color.getComposeColor(isDarkTheme)
    val bufStart = profile.windowStartEpochSecond
    val scrubHours = ((scrubEpochSecond - bufStart).toDouble() / 3600.0)
        .toFloat()
        .coerceIn(0f, profile.totalHorizonHours.coerceAtLeast(0f))
    val sampleAtCursor = remember(profile, scrubHours) {
        PkCurveCalculator.sampleProfileAtHours(profile, scrubHours)
    }
    val remainingWashoutHours = remember(profile, scrubHours) {
        PkCurveCalculator.estimateRemainingWashoutHours(profile, fromHours = scrubHours)
    }
    val cursorPct = (sampleAtCursor.normalizedTotal * 100f).roundToInt()

    val viewportPeakPct = remember(profile.totalActivePoints, bufStart, viewportStartEpochSecond, viewportEndEpochSecond) {
        val vpPeak = profile.totalActivePoints
            .filter { pt ->
                val epoch = bufStart + (pt.hoursFromStart * 3600.0).toLong()
                epoch in viewportStartEpochSecond..viewportEndEpochSecond
            }
            .maxOfOrNull { it.normalizedValue }
            ?: profile.totalActivePoints.maxOfOrNull { it.normalizedValue }
            ?: 0f
        (vpPeak * 100f).roundToInt()
    }

    val doseEventsInViewport = remember(profile.doseEventsInWindow, viewportStartEpochSecond, viewportEndEpochSecond) {
        profile.doseEventsInWindow.filter { it.timeEpochSecond in viewportStartEpochSecond..viewportEndEpochSecond }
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
                        text = stringResource(R.string.pk_panorama_cursor_reading, cursorPct, eqCursor),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = subColor
                    )
                }
                if (!isExpanded) {
                    SubstanceMiniSparkline(
                        profile = profile,
                        viewportStartEpochSecond = viewportStartEpochSecond,
                        viewportEndEpochSecond = viewportEndEpochSecond,
                        scrubEpochSecond = scrubEpochSecond,
                        nowEpochSecond = nowEpochSecond,
                        modifier = Modifier
                            .width(76.dp)
                            .height(34.dp)
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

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
                        viewportPeakPct.toString(),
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
                        viewportStartEpochSecond = viewportStartEpochSecond,
                        viewportEndEpochSecond = viewportEndEpochSecond,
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
                            doseEventsInViewport.size
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (doseEventsInViewport.isEmpty()) {
                        Text(
                            text = stringResource(R.string.pk_panorama_card_no_doses_in_window),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            val doseUnspecifiedText = stringResource(R.string.pk_panorama_dose_unspecified)
                            val pendingTagText = stringResource(R.string.pk_panorama_pending_suffix)
                            doseEventsInViewport.forEach { ev ->
                                val timeStr = Instant.ofEpochSecond(ev.timeEpochSecond)
                                    .getStringOfPattern("MM/dd HH:mm")
                                val doseStr = ev.dose?.let { d ->
                                    val dFormatted = if (d % 1.0 == 0.0) d.toInt().toString() else String.format(Locale.ROOT, "%.2f", d)
                                    val u = ev.units.orEmpty()
                                    "$dFormatted $u".trim()
                                } ?: doseUnspecifiedText
                                val pendingSuffix = if (!ev.isConfirmed) pendingTagText else ""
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
private fun DismissibleStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    onDismiss: () -> Unit,
) {
    Surface(
        onClick = onDismiss,
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
            )
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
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
