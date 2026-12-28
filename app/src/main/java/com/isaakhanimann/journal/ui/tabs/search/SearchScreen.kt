/*
 * Copyright (c) 2023. Isaak Hanimann.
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

package com.isaakhanimann.journal.ui.tabs.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.ui.tabs.search.groups.SubstanceCategoryGroups
import com.isaakhanimann.journal.ui.tabs.search.groups.SubstanceGroupSection
import com.isaakhanimann.journal.ui.tabs.search.groups.SubstanceGroupSummary
import com.isaakhanimann.journal.ui.tabs.search.substancerow.SubstanceCard
import com.isaakhanimann.journal.ui.theme.horizontalPadding

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    searchViewModel: SearchViewModel = hiltViewModel(),
    onSubstanceTap: (substanceModel: SubstanceModel) -> Unit,
    onCustomSubstanceTap: (customSubstanceId: Int) -> Unit,
    onGroupTap: (groupId: String) -> Unit = {},
    navigateToAddCustomSubstanceScreen: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }

    val searchText by searchViewModel.searchTextFlow.collectAsStateWithLifecycle()
    val categories by searchViewModel.chipCategoriesFlow.collectAsStateWithLifecycle()
    val activeFilters = remember(categories) { categories.filter { it.isActive } }
    val isGlobalSearchActive by searchViewModel.isGlobalSearchActiveFlow.collectAsStateWithLifecycle()
    val filteredSubstances by searchViewModel.filteredSubstancesFlow.collectAsStateWithLifecycle()
    val filteredCustomSubstances by searchViewModel.filteredCustomSubstancesFlow.collectAsStateWithLifecycle()
    val groupSummaries by searchViewModel.groupSummariesFlow.collectAsStateWithLifecycle()
    val recentSubstances by searchViewModel.recentSubstancesFlow.collectAsStateWithLifecycle()
    val totalSubstanceCount by searchViewModel.totalSubstanceCountFlow.collectAsStateWithLifecycle()
    val totalCustomCount by searchViewModel.totalCustomCountFlow.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.substance_groups_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                actions = {
                    val addDesc = stringResource(R.string.substance_groups_action_add_custom)
                    IconButton(
                        onClick = navigateToAddCustomSubstanceScreen,
                        modifier = Modifier.semantics { contentDescription = addDesc },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = addDesc,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (!isFocused) {
                FloatingActionButton(
                    onClick = { focusRequester.requestFocus() }
                ) {
                    Icon(
                        Icons.Default.Keyboard,
                        contentDescription = stringResource(R.string.drugs_keyboard)
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            SearchField(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 6.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { focusState ->
                        isFocused = focusState.isFocused
                    },
                searchText = searchText,
                onChange = { searchViewModel.filterSubstances(searchText = it) },
                categories = categories,
                onFilterTapped = searchViewModel::onFilterTapped,
                onClearAllFilters = searchViewModel::clearAllFilters,
                isShowingFilter = true,
            )

            if (activeFilters.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                    modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                ) {
                    items(
                        items = activeFilters,
                        key = { "active_${it.chipName}" },
                    ) { categoryChipModel ->
                        CategoryChipDelete(categoryChipModel = categoryChipModel) {
                            searchViewModel.onFilterTapped(categoryChipModel.chipName)
                        }
                    }
                }
            }

            if (isGlobalSearchActive) {
                GlobalSearchResultsView(
                    filteredSubstances = filteredSubstances,
                    filteredCustomSubstances = filteredCustomSubstances,
                    activeFilters = activeFilters,
                    onSubstanceTap = onSubstanceTap,
                    onCustomSubstanceTap = onCustomSubstanceTap,
                    onClearFilters = searchViewModel::clearAllFilters,
                    navigateToAddCustomSubstanceScreen = navigateToAddCustomSubstanceScreen,
                )
            } else {
                CategoryDirectoryHomeView(
                    groupSummaries = groupSummaries,
                    recentSubstances = recentSubstances,
                    totalSubstanceCount = totalSubstanceCount,
                    totalCustomCount = totalCustomCount,
                    onGroupTap = onGroupTap,
                    onSubstanceTap = onSubstanceTap,
                )
            }
        }
    }
}

@Composable
private fun CategoryDirectoryHomeView(
    groupSummaries: List<SubstanceGroupSummary>,
    recentSubstances: List<SubstanceModel>,
    totalSubstanceCount: Int,
    totalCustomCount: Int,
    onGroupTap: (String) -> Unit,
    onSubstanceTap: (SubstanceModel) -> Unit,
) {
    val psychoactiveGroups = remember(groupSummaries) {
        groupSummaries.filter { it.definition.section == SubstanceGroupSection.PSYCHOACTIVE }
    }
    val clinicalGroups = remember(groupSummaries) {
        groupSummaries.filter { it.definition.section == SubstanceGroupSection.CLINICAL }
    }
    val psychoactiveRows = remember(psychoactiveGroups) { psychoactiveGroups.chunked(2) }
    val clinicalRows = remember(clinicalGroups) { clinicalGroups.chunked(2) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = horizontalPadding,
            end = horizontalPadding,
            top = 6.dp,
            bottom = 88.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 快捷入口行：自定义物质 + 全部物质
        item(key = "home_quick_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickShortcutCard(
                    title = stringResource(R.string.substance_groups_quick_custom),
                    countText = stringResource(R.string.substance_groups_item_count, totalCustomCount),
                    icon = Icons.Outlined.EditNote,
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    onClick = { onGroupTap(SubstanceCategoryGroups.GROUP_ID_CUSTOM) },
                    modifier = Modifier.weight(1f),
                )
                QuickShortcutCard(
                    title = stringResource(R.string.substance_groups_quick_all),
                    countText = stringResource(R.string.substance_groups_item_count, totalSubstanceCount),
                    icon = Icons.Outlined.Apps,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onClick = { onGroupTap(SubstanceCategoryGroups.GROUP_ID_ALL) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 最近使用横滑胶囊
        if (recentSubstances.isNotEmpty()) {
            item(key = "home_recent_section") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionHeadingRow(
                        title = stringResource(R.string.substance_groups_section_recent),
                        badge = recentSubstances.size.toString(),
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = recentSubstances,
                            key = { "recent_${it.name}" },
                        ) { substance ->
                            RecentSubstancePill(
                                substance = substance,
                                onClick = { onSubstanceTap(substance) },
                            )
                        }
                    }
                }
            }
        }

        // 区块一：精神活性大类 (8)
        item(key = "home_header_psychoactive") {
            Spacer(modifier = Modifier.height(2.dp))
            SectionHeadingRow(
                title = stringResource(R.string.substance_groups_section_psychoactive),
                badge = psychoactiveGroups.size.toString(),
            )
        }
        items(
            items = psychoactiveRows,
            key = { row -> "psy_row_${row.joinToString("_") { it.definition.id }}" },
        ) { rowItems ->
            GroupCardPairRow(
                rowItems = rowItems,
                onGroupTap = onGroupTap,
            )
        }

        // 区块二：临床与专科用药 (10)
        item(key = "home_header_clinical") {
            Spacer(modifier = Modifier.height(6.dp))
            SectionHeadingRow(
                title = stringResource(R.string.substance_groups_section_clinical),
                badge = clinicalGroups.size.toString(),
            )
        }
        items(
            items = clinicalRows,
            key = { row -> "cli_row_${row.joinToString("_") { it.definition.id }}" },
        ) { rowItems ->
            GroupCardPairRow(
                rowItems = rowItems,
                onGroupTap = onGroupTap,
            )
        }
    }
}

@Composable
private fun SectionHeadingRow(
    title: String,
    badge: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun QuickShortcutCard(
    title: String,
    countText: String,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedCard(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(
            width = 0.75.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun RecentSubstancePill(
    substance: SubstanceModel,
    onClick: () -> Unit,
) {
    val displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(
        substance.name,
        substance.commonNames
    )
    val dotColor = substance.categories.firstOrNull {
        !SubstanceCategoryGroups.isAttributeCategory(it.name)
    }?.color ?: MaterialTheme.colorScheme.primary

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = displayName,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GroupCardPairRow(
    rowItems: List<SubstanceGroupSummary>,
    onGroupTap: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rowItems.forEach { summary ->
            SubstanceGroupCard(
                summary = summary,
                onClick = { onGroupTap(summary.definition.id) },
                modifier = Modifier.weight(1f),
            )
        }
        if (rowItems.size == 1) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SubstanceGroupCard(
    summary: SubstanceGroupSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val def = summary.definition
    OutlinedCard(
        modifier = modifier
            .height(114.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(
            width = 0.85.dp,
            color = def.accentColor.copy(alpha = 0.28f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(def.accentColor.copy(alpha = 0.05f))
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(def.accentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = def.icon,
                        contentDescription = null,
                        tint = def.accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = def.accentColor.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = stringResource(R.string.substance_groups_count_badge, summary.count),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = def.accentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(def.titleRes),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(def.subtitleRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun GlobalSearchResultsView(
    filteredSubstances: List<SubstanceModel>,
    filteredCustomSubstances: List<CustomSubstance>,
    activeFilters: List<CategoryChipModel>,
    onSubstanceTap: (SubstanceModel) -> Unit,
    onCustomSubstanceTap: (Int) -> Unit,
    onClearFilters: () -> Unit,
    navigateToAddCustomSubstanceScreen: () -> Unit,
) {
    val totalResults = filteredSubstances.size + filteredCustomSubstances.size
    if (totalResults == 0) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val activeCategoryDisplayNames =
                activeFilters.filter { it.isActive }.map { getCategoryDisplayName(it.chipName) }
            val emptyMessage = when {
                activeCategoryDisplayNames.isEmpty() ->
                    stringResource(R.string.drugs_no_matching_substance_found)
                activeCategoryDisplayNames.size == 1 ->
                    stringResource(
                        R.string.drugs_no_matching_substance_with_tag_found,
                        activeCategoryDisplayNames[0]
                    )
                else ->
                    stringResource(
                        R.string.drugs_no_matching_substance_with_tags_found,
                        activeCategoryDisplayNames.joinToString(separator = "', '")
                    )
            }
            Text(
                text = emptyMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeFilters.isNotEmpty()) {
                    TextButton(onClick = onClearFilters) {
                        Text(text = stringResource(R.string.substance_groups_filter_clear))
                    }
                }
                TextButton(onClick = navigateToAddCustomSubstanceScreen) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.drugs_add),
                    )
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(text = stringResource(R.string.drugs_add_custom_substance))
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = 4.dp,
                bottom = 88.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "global_result_summary") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.substance_groups_filter_active_summary, totalResults),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (activeFilters.isNotEmpty()) {
                        TextButton(
                            onClick = onClearFilters,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.substance_groups_filter_clear),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            items(
                items = filteredCustomSubstances,
                key = { "cs_${it.id}" },
            ) { customSubstance ->
                SubstanceCard(
                    substanceModel = SubstanceModel(
                        name = customSubstance.name,
                        commonNames = emptyList(),
                        categories = listOf(CategoryModel(name = "custom", color = customColor)),
                        hasSaferUse = false,
                        hasInteractions = false,
                    ),
                    isCustom = true,
                    onTap = { onCustomSubstanceTap(customSubstance.id) },
                )
            }

            items(
                items = filteredSubstances,
                key = { "sub_${it.name}" },
            ) { substance ->
                SubstanceCard(
                    substanceModel = substance,
                    onTap = { onSubstanceTap(substance) },
                )
            }

            item(key = "global_add_custom_footer") {
                val addCustomSubstanceText = stringResource(R.string.drugs_add_custom_substance)
                TextButton(
                    onClick = navigateToAddCustomSubstanceScreen,
                    modifier = Modifier.semantics { contentDescription = addCustomSubstanceText },
                ) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.drugs_add),
                    )
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(text = addCustomSubstanceText)
                }
            }
        }
    }
}
