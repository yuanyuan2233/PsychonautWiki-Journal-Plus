package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.LocalPharmacy
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R

/**
 * 药箱二级子菜单（药物分组明细）：
 * - 在同一活性成分下清晰区分 IR / ER / CR / EC / ODT / DEPOT 释药剂型分区；
 * - 复方药物顶部按各活性成分分别汇总总质量（如「含羟考酮 140 mg · 纳洛酮 70 mg」），绝不跨成分相加；
 * - 每个分区内严格按 FEFO（先到期先用）列出在库药盒，点击单盒进入批次详情；
 * - 顶部提供「补药策略」与「+ 补录新盒」快捷入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxGroupDetailScreen(
    group: MedicineBoxGroupSummary,
    onNavigateBack: () -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit,
    onNavigateToPolicy: (targetKey: String) -> Unit,
    onNavigateToInbound: () -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = group.displayName,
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
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.medicine_box_action_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onNavigateToDrugFinder(group.primaryFormulationId, group.displayName) }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LocalPharmacy,
                            contentDescription = stringResource(R.string.medicine_box_action_finder)
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 顶部汇总与快捷操作卡
            item(key = "group_header_card") {
                GroupDetailHeaderCard(
                    group = group,
                    onNavigateToPolicy = { onNavigateToPolicy(group.groupKey) },
                    onNavigateToInbound = onNavigateToInbound
                )
            }

            // 按释药工艺（IR/ER/CR/EC/ODT/DEPOT）分区展示各盒批次
            group.releaseSections.forEach { section ->
                item(key = "section_header_${section.releaseMechanism.name}") {
                    ReleaseSectionHeaderRow(
                        section = section,
                        isCompound = group.isCompound
                    )
                }

                items(
                    items = section.batches,
                    key = { "batch_${it.batch.id}" }
                ) { item ->
                    FefoBatchItemCard(
                        item = item,
                        onClick = { onNavigateToBatchDetail(item.batch.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupDetailHeaderCard(
    group: MedicineBoxGroupSummary,
    onNavigateToPolicy: () -> Unit,
    onNavigateToInbound: () -> Unit
) {
    val alert = group.replenishmentAlert
    val (statusBg, statusFg) = alertLevelColors(alert.alertLevel, alert.isSnoozed)

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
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
                        style = MaterialTheme.typography.headlineSmall
                    )

                    if (group.hasMixedUnits) {
                        Text(
                            text = stringResource(R.string.medicine_box_group_mixed_units_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    color = statusBg,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = alertLevelLabel(alert.alertLevel, alert.isSnoozed),
                        style = MaterialTheme.typography.labelMedium,
                        color = statusFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // 复方各活性成分分别汇总总质量（如「含羟考酮 140 mg · 纳洛酮 70 mg」）
            if (group.isCompound && group.compoundComponentMasses.isNotEmpty()) {
                val breakdown = group.compoundComponentMasses.joinToString(" · ") { comp ->
                    "${comp.displayName} ${comp.formatMass()}"
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.medicine_box_group_compound_components, breakdown),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onNavigateToPolicy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.medicine_box_group_action_policy))
                }

                FilledTonalButton(
                    onClick = onNavigateToInbound,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.medicine_box_group_action_add_box))
                }
            }
        }
    }
}

@Composable
private fun ReleaseSectionHeaderRow(
    section: ReleaseSectionSummary,
    isCompound: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp)
        ) {
            Text(
                text = releaseMechanismLabel(section.releaseMechanism),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        Text(
            text = if (isCompound) {
                stringResource(
                    R.string.medicine_box_qty_only,
                    MedicineBoxMassFormatter.formatQuantity(section.totalCurrentQty),
                    section.qtyUnit
                )
            } else {
                formatQtyAndMassLine(
                    qty = section.totalCurrentQty,
                    qtyUnit = section.qtyUnit,
                    massSummary = section.massSummary
                )
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun FefoBatchItemCard(
    item: BatchDisplayItem,
    onClick: () -> Unit
) {
    val batch = item.batch
    val (expBg, expFg) = expiryStatusColors(item.expiryStatus)

    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.medicine_box_batch_remaining_of_initial,
                        MedicineBoxMassFormatter.formatQuantity(batch.currentQty),
                        MedicineBoxMassFormatter.formatQuantity(batch.initialQty),
                        batch.qtyUnit
                    ),
                    style = MaterialTheme.typography.titleSmall
                )

                val expiryText = batch.expiryEpochDay?.let { epoch ->
                    "${MedicineBoxDateFormatter.formatEpochDay(epoch)} · ${
                        expiryStatusShortLabel(item.expiryStatus, item.daysUntilExpiry)
                    }"
                } ?: stringResource(R.string.medicine_box_expiry_unknown)

                Surface(
                    color = expBg,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = expiryText,
                        style = MaterialTheme.typography.labelSmall,
                        color = expFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            val metaParts = buildList {
                if (batch.strengthPerUnit != null && !batch.strengthUnit.isNullOrBlank()) {
                    add(
                        stringResource(
                            R.string.medicine_box_batch_strength_label,
                            MedicineBoxMassFormatter.formatQuantity(batch.strengthPerUnit),
                            batch.strengthUnit
                        )
                    )
                }
                batch.lotNumber?.takeIf { it.isNotBlank() }?.let { lot ->
                    add(stringResource(R.string.medicine_box_batch_lot_label, lot))
                }
                item.snapshot?.manufacturer?.takeIf { it.isNotBlank() }?.let { add(it) }
                batch.pharmacyName?.takeIf { it.isNotBlank() }?.let { add(it) }
            }

            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
