package com.isaakhanimann.journal.ui.tabs.medicinebox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.LocalPharmacy
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.BatchExpiryStatus
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxDateFormatter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxFilter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupSummary
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxMassFormatter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxUiState
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.alertLevelColors
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.alertLevelLabel
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.expiryStatusColors
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.expiryStatusShortLabel
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.formatQtyAndMassLine
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryPendingBannerSlot
import kotlin.math.roundToInt

/**
 * 药箱一级主列表：
 * - 砍掉旧版冗余汇总大卡，将统计计数直接嵌入 FilterChip（全部 N / 需补药 N / 临期/过期 N）；
 * - 顶部挂载 [MemoryPendingBannerSlot]；
 * - 每条主卡片清晰呈现药物名（复方带轻胶囊）、总数量 + 总质量双显、进度条/预计可用天数/最近效期；
 * - 点击主卡片进入二级子菜单区分 IR/ER/CR/EC/ODT/DEPOT 制剂分区。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxScreen(
    uiState: MedicineBoxUiState,
    onSelectFilter: (MedicineBoxFilter) -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectGroup: (groupKey: String) -> Unit,
    onNavigateToInbound: (initialRawCode: String?) -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit,
    onOpenCheckDialog: (MedicationMemoryPendingItem) -> Unit,
    onNavigateToPrescriptionInbound: () -> Unit = {},
    onNavigateToPrescriptionVault: () -> Unit = {}
) {
    var isFabExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_title)) },
                actions = {
                    IconButton(onClick = onToggleSearch) {
                        Icon(
                            imageVector = if (uiState.isSearchExpanded) {
                                Icons.Outlined.Close
                            } else {
                                Icons.Outlined.Search
                            },
                            contentDescription = stringResource(R.string.medicine_box_action_search)
                        )
                    }
                    IconButton(onClick = onNavigateToPrescriptionVault) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
                            contentDescription = stringResource(R.string.prescription_vault_title)
                        )
                    }
                    IconButton(onClick = { onNavigateToDrugFinder(null, null) }) {
                        Icon(
                            imageVector = Icons.Outlined.LocalPharmacy,
                            contentDescription = stringResource(R.string.medicine_box_action_finder)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AnimatedVisibility(visible = isFabExpanded) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                shadowElevation = 2.dp
                            ) {
                                Text(
                                    text = stringResource(R.string.prescription_fab_scan_rx),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                            SmallFloatingActionButton(
                                onClick = {
                                    isFabExpanded = false
                                    onNavigateToPrescriptionInbound()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = stringResource(R.string.prescription_fab_scan_rx)
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                shadowElevation = 2.dp
                            ) {
                                Text(
                                    text = stringResource(R.string.medicine_box_fab_scan_box),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                            SmallFloatingActionButton(
                                onClick = {
                                    isFabExpanded = false
                                    onNavigateToInbound(null)
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CameraAlt,
                                    contentDescription = stringResource(R.string.medicine_box_fab_scan_box)
                                )
                            }
                        }
                    }
                }

                FloatingActionButton(
                    onClick = { isFabExpanded = !isFabExpanded }
                ) {
                    Icon(
                        imageVector = if (isFabExpanded) Icons.Outlined.Close else Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.prescription_fab_expand)
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "memory_pending_banner") {
                MemoryPendingBannerSlot(
                    onOpenCheckDialog = onOpenCheckDialog,
                    onNavigateToDrugFinder = onNavigateToDrugFinder
                )
            }

            if (uiState.isSearchExpanded) {
                item(key = "search_bar") {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text(stringResource(R.string.medicine_box_search_placeholder)) },
                        singleLine = true,
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChange("") }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.medicine_box_action_clear)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            item(key = "filter_chips") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = uiState.selectedFilter == MedicineBoxFilter.ALL,
                            onClick = { onSelectFilter(MedicineBoxFilter.ALL) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.medicine_box_filter_all,
                                        uiState.overview.totalCount
                                    )
                                )
                            }
                        )
                    }
                    item {
                        FilterChip(
                            selected = uiState.selectedFilter == MedicineBoxFilter.NEEDS_REFILL,
                            onClick = { onSelectFilter(MedicineBoxFilter.NEEDS_REFILL) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.medicine_box_filter_needs_refill,
                                        uiState.overview.needsRefillCount
                                    )
                                )
                            }
                        )
                    }
                    item {
                        FilterChip(
                            selected = uiState.selectedFilter == MedicineBoxFilter.EXPIRING_OR_EXPIRED,
                            onClick = { onSelectFilter(MedicineBoxFilter.EXPIRING_OR_EXPIRED) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.medicine_box_filter_expiring,
                                        uiState.overview.expiringOrExpiredCount
                                    )
                                )
                            }
                        )
                    }
                }
            }

            if (uiState.overview.allGroups.isEmpty() && !uiState.isLoading) {
                item(key = "empty_box") {
                    EmptyMedicineBoxCard(onAddBox = { onNavigateToInbound(null) })
                }
            } else if (uiState.overview.filteredGroups.isEmpty() && !uiState.isLoading) {
                item(key = "empty_filter") {
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.medicine_box_empty_filter),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp)
                        )
                    }
                }
            } else {
                items(
                    items = uiState.overview.filteredGroups,
                    key = { it.groupKey }
                ) { group ->
                    MedicineBoxGroupCard(
                        group = group,
                        onClick = { onSelectGroup(group.groupKey) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MedicineBoxGroupCard(
    group: MedicineBoxGroupSummary,
    onClick: () -> Unit
) {
    val alert = group.replenishmentAlert
    val (statusBg, statusFg) = alertLevelColors(alert.alertLevel, alert.isSnoozed)
    val progress = alert.remainingRatio.toFloat().coerceIn(0f, 1f)
    val progressColor = when {
        alert.isSnoozed -> MaterialTheme.colorScheme.outline
        alert.alertLevel == ReplenishmentAlertLevel.EMPTY ||
            alert.alertLevel == ReplenishmentAlertLevel.LOW_URGENT -> MaterialTheme.colorScheme.error
        alert.alertLevel == ReplenishmentAlertLevel.LOW_SOON -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 第一行：药物名 + [复方] 轻胶囊 + 状态标签
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (group.isCompound) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.medicine_box_compound_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                if (group.needsRefill || alert.isSnoozed) {
                    Surface(
                        color = statusBg,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = alertLevelLabel(alert.alertLevel, alert.isSnoozed),
                            style = MaterialTheme.typography.labelSmall,
                            color = statusFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // 第二行：总片数 + 总质量双显（复方仅显示数量，不将多成分质量相加）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (group.isCompound) {
                        stringResource(
                            R.string.medicine_box_qty_only,
                            MedicineBoxMassFormatter.formatQuantity(group.totalCurrentQty),
                            group.qtyUnit
                        )
                    } else {
                        formatQtyAndMassLine(
                            qty = group.totalCurrentQty,
                            qtyUnit = group.qtyUnit,
                            massSummary = group.massSummary
                        )
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = stringResource(R.string.medicine_box_batch_count, group.activeBatchCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 第三行：库存余量进度条
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = progressColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            // 第四行：预计可用天数 + 最近效期
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val daysRemaining = alert.estimatedDaysRemaining
                Text(
                    text = if (daysRemaining != null && daysRemaining.isFinite()) {
                        stringResource(
                            R.string.medicine_box_days_left_approx,
                            daysRemaining.roundToInt().coerceAtLeast(0)
                        )
                    } else {
                        val pct = (alert.remainingRatio * 100.0).roundToInt().coerceIn(0, 100)
                        "$pct%"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val nearestEpoch = group.nearestExpiryEpochDay
                if (nearestEpoch != null) {
                    val isExpiryWarn = group.worstExpiryStatus == BatchExpiryStatus.EXPIRED ||
                        group.worstExpiryStatus == BatchExpiryStatus.EXPIRING_SOON
                    if (isExpiryWarn) {
                        val (expBg, expFg) = expiryStatusColors(group.worstExpiryStatus)
                        Surface(
                            color = expBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "${MedicineBoxDateFormatter.formatEpochDay(nearestEpoch)} · ${
                                    expiryStatusShortLabel(group.worstExpiryStatus, group.nearestDaysUntilExpiry)
                                }",
                                style = MaterialTheme.typography.labelSmall,
                                color = expFg,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(
                                R.string.medicine_box_nearest_expiry,
                                MedicineBoxDateFormatter.formatEpochDay(nearestEpoch)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.medicine_box_expiry_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyMedicineBoxCard(
    onAddBox: () -> Unit
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Medication,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.medicine_box_empty_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.medicine_box_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Button(onClick = onAddBox) {
                Text(stringResource(R.string.medicine_box_fab_scan_box))
            }
        }
    }
}
