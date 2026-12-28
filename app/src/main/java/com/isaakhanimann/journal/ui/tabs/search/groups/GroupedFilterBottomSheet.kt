package com.isaakhanimann.journal.ui.tabs.search.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.search.CategoryChipModel
import com.isaakhanimann.journal.ui.tabs.search.getCategoryDisplayName

/**
 * 按 18 大类 + 属性来源分组的全局筛选底部面板（替代旧版 75 项平铺 DropdownMenu）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GroupedFilterBottomSheet(
    categories: List<CategoryChipModel>,
    onFilterTapped: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val chipByNormKey = remember(categories) {
        categories.associateBy { SubstanceCategoryGroups.normalizeCategoryKey(it.chipName) }
    }

    val attributeChips = remember(categories, chipByNormKey) {
        buildList {
            chipByNormKey["custom"]?.let { add(it) }
            for (attr in SubstanceCategoryGroups.ATTRIBUTE_CATEGORY_ORDER) {
                chipByNormKey[attr]?.let { add(it) }
            }
        }
    }

    val groupedCategoryChips = remember(categories, chipByNormKey) {
        val claimedKeys = HashSet<String>().apply {
            add("custom")
            addAll(SubstanceCategoryGroups.ATTRIBUTE_CATEGORY_KEYS)
        }
        val sections = ArrayList<Pair<SubstanceGroupDefinition, List<CategoryChipModel>>>()
        for (group in SubstanceCategoryGroups.ALL_GROUPS) {
            val chips = if (group.isFallbackGroup) {
                val explicit = group.memberCategoryKeys.mapNotNull { chipByNormKey[it] }
                val unclaimed = categories.filter { chip ->
                    val norm = SubstanceCategoryGroups.normalizeCategoryKey(chip.chipName)
                    norm !in claimedKeys && SubstanceCategoryGroups.ALL_GROUPS.none { g ->
                        !g.isFallbackGroup && norm in g.memberCategoryKeys
                    }
                }
                (explicit + unclaimed).distinctBy {
                    SubstanceCategoryGroups.normalizeCategoryKey(it.chipName)
                }
            } else {
                group.memberCategoryKeys.mapNotNull { chipByNormKey[it] }
            }
            if (chips.isNotEmpty()) {
                chips.forEach { claimedKeys.add(SubstanceCategoryGroups.normalizeCategoryKey(it.chipName)) }
                sections.add(group to chips)
            }
        }
        sections
    }

    val activeCount = remember(categories) { categories.count { it.isActive } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.substance_groups_filter_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (activeCount > 0) {
                        TextButton(onClick = onClearAll) {
                            Text(text = stringResource(R.string.substance_groups_filter_clear))
                        }
                    }
                    Button(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Text(text = stringResource(R.string.substance_groups_filter_apply))
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (attributeChips.isNotEmpty()) {
                    item(key = "filter_sec_attributes") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.substance_groups_filter_attributes),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                attributeChips.forEach { chip ->
                                    SelectableCategoryChip(
                                        chip = chip,
                                        onClick = { onFilterTapped(chip.chipName) },
                                    )
                                }
                            }
                        }
                    }
                }

                groupedCategoryChips.forEach { (groupDef, chips) ->
                    item(key = "filter_sec_${groupDef.id}") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(groupDef.accentColor)
                                )
                                Text(
                                    text = stringResource(groupDef.titleRes),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                chips.forEach { chip ->
                                    SelectableCategoryChip(
                                        chip = chip,
                                        onClick = { onFilterTapped(chip.chipName) },
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "filter_bottom_spacer") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SelectableCategoryChip(
    chip: CategoryChipModel,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = chip.isActive,
        onClick = onClick,
        label = {
            Text(
                text = getCategoryDisplayName(chip.chipName),
                style = MaterialTheme.typography.labelMedium,
            )
        },
        leadingIcon = if (chip.isActive) {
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
