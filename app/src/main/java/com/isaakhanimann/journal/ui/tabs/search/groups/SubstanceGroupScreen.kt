package com.isaakhanimann.journal.ui.tabs.search.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.search.CategoryModel
import com.isaakhanimann.journal.ui.tabs.search.SearchField
import com.isaakhanimann.journal.ui.tabs.search.SubstanceModel
import com.isaakhanimann.journal.ui.tabs.search.customColor
import com.isaakhanimann.journal.ui.tabs.search.getCategoryDisplayName
import com.isaakhanimann.journal.ui.tabs.search.substancerow.SubstanceCard
import com.isaakhanimann.journal.ui.theme.horizontalPadding

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubstanceGroupScreen(
    onSubstanceTap: (SubstanceModel) -> Unit,
    onCustomSubstanceTap: (Int) -> Unit,
    navigateToAddCustomSubstanceScreen: () -> Unit,
    navigateBack: () -> Unit,
    viewModel: SubstanceGroupViewModel = hiltViewModel(),
) {
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    var isSortMenuExpanded by remember { mutableStateOf(false) }

    val searchText by viewModel.searchTextFlow.collectAsStateWithLifecycle()
    val selectedSubcategories by viewModel.selectedSubcategoriesFlow.collectAsStateWithLifecycle()
    val selectedAttributes by viewModel.selectedAttributesFlow.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortModeFlow.collectAsStateWithLifecycle()
    val availableSubcategories by viewModel.availableSubcategoriesFlow.collectAsStateWithLifecycle()
    val availableAttributes by viewModel.availableAttributesFlow.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalCountFlow.collectAsStateWithLifecycle()
    val filteredSubstances by viewModel.filteredSubstancesFlow.collectAsStateWithLifecycle()
    val filteredCustomSubstances by viewModel.filteredCustomSubstancesFlow.collectAsStateWithLifecycle()

    val titleText = when {
        viewModel.isCustomOnlyView -> stringResource(R.string.substance_group_custom_title)
        viewModel.isAllView -> stringResource(R.string.substance_group_all_title)
        viewModel.groupDefinition != null -> stringResource(viewModel.groupDefinition.titleRes)
        else -> stringResource(R.string.substance_groups_title)
    }

    val visibleCount = filteredSubstances.size + filteredCustomSubstances.size
    val hasActiveFilter = selectedSubcategories.isNotEmpty() || selectedAttributes.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (hasActiveFilter || searchText.isNotBlank()) {
                                "${stringResource(R.string.substance_groups_filter_active_summary, visibleCount)} / $totalCount"
                            } else {
                                stringResource(R.string.substance_groups_item_count, totalCount)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = navigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.journal_action_back),
                        )
                    }
                },
                actions = {
                    if (viewModel.isCustomOnlyView) {
                        IconButton(onClick = navigateToAddCustomSubstanceScreen) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = stringResource(R.string.substance_groups_action_add_custom),
                            )
                        }
                    } else {
                        Box {
                            IconButton(onClick = { isSortMenuExpanded = true }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Sort,
                                    contentDescription = stringResource(R.string.substance_groups_action_sort),
                                )
                            }
                            DropdownMenu(
                                expanded = isSortMenuExpanded,
                                onDismissRequest = { isSortMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.substance_groups_sort_recommended)) },
                                    leadingIcon = {
                                        if (sortMode == SubstanceSortMode.RECOMMENDED) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.setSortMode(SubstanceSortMode.RECOMMENDED)
                                        isSortMenuExpanded = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.substance_groups_sort_alphabetical)) },
                                    leadingIcon = {
                                        if (sortMode == SubstanceSortMode.ALPHABETICAL) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.setSortMode(SubstanceSortMode.ALPHABETICAL)
                                        isSortMenuExpanded = false
                                    },
                                )
                            }
                        }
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
                        imageVector = Icons.Default.Keyboard,
                        contentDescription = stringResource(R.string.drugs_keyboard),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SearchField(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 6.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { isFocused = it.isFocused },
                searchText = searchText,
                onChange = viewModel::updateSearchText,
                categories = emptyList(),
                onFilterTapped = {},
                isShowingFilter = false,
                placeholderText = stringResource(R.string.substance_groups_search_in_group, titleText),
            )

            // 二级子类横向 FilterChip 条（存在 2 个及以上子类时展示）
            if (!viewModel.isCustomOnlyView && availableSubcategories.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                ) {
                    item(key = "chip_filter_all") {
                        FilterChip(
                            selected = selectedSubcategories.isEmpty(),
                            onClick = viewModel::clearSubcategories,
                            label = { Text(stringResource(R.string.substance_groups_filter_all_sub)) },
                        )
                    }
                    items(
                        items = availableSubcategories,
                        key = { "sub_$it" },
                    ) { catName ->
                        val norm = SubstanceCategoryGroups.normalizeCategoryKey(catName)
                        val isSelected = norm in selectedSubcategories
                        FilterChip(
                            selected = isSelected,
                            onClick = { viewModel.toggleSubcategory(catName) },
                            label = { Text(getCategoryDisplayName(catName)) },
                            leadingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }

            // 属性快捷筛选条（常见 / 易成瘾 / 研究化学品 / 待定 / 临床）
            if (!viewModel.isCustomOnlyView && availableAttributes.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 4.dp),
                ) {
                    items(
                        items = availableAttributes,
                        key = { "attr_$it" },
                    ) { attrKey ->
                        val isSelected = attrKey in selectedAttributes
                        FilterChip(
                            selected = isSelected,
                            onClick = { viewModel.toggleAttribute(attrKey) },
                            label = {
                                Text(
                                    text = getCategoryDisplayName(attrKey),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            leadingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                    if (hasActiveFilter) {
                        item(key = "attr_reset") {
                            TextButton(
                                onClick = viewModel::clearAllFilters,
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
            }

            if (visibleCount == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (viewModel.isCustomOnlyView && searchText.isBlank()) {
                            stringResource(R.string.substance_groups_empty_custom)
                        } else {
                            stringResource(R.string.substance_groups_empty_in_group)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasActiveFilter) {
                            TextButton(onClick = viewModel::clearAllFilters) {
                                Text(stringResource(R.string.substance_groups_filter_clear))
                            }
                        }
                        if (viewModel.isCustomOnlyView || viewModel.isAllView) {
                            TextButton(onClick = navigateToAddCustomSubstanceScreen) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = stringResource(R.string.drugs_add),
                                )
                                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.drugs_add_custom_substance))
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = horizontalPadding,
                        end = horizontalPadding,
                        top = 6.dp,
                        bottom = 88.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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
                }
            }
        }
    }
}
