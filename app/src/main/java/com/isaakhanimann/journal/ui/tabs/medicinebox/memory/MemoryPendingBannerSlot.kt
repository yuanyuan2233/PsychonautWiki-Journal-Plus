package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.substance.roa.toReadableString
import kotlin.math.roundToInt

/**
 * 药箱顶部动态待核对服药与补药预警槽位（Stage 1-C 填充，严禁修改函数签名）。
 * 无待确认服药且无活跃补药预警时完全不占位（0dp）。
 */
@Composable
fun MemoryPendingBannerSlot(
    onOpenCheckDialog: (MedicationMemoryPendingItem) -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit
) {
    val viewModel: MemoryPendingBannerViewModel = hiltViewModel()
    val bannerFlow = remember(viewModel) {
        viewModel.observeDefaultProfileBannerState()
    }
    val uiState by bannerFlow.collectAsStateWithLifecycle(initialValue = MemoryPendingBannerUiState())

    if (!uiState.hasAnyContent) {
        return
    }

    var expanded by remember { mutableStateOf(true) }
    var showMutedItems by remember { mutableStateOf(false) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 紧凑折叠顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (uiState.activePendingItems.isNotEmpty()) {
                            Icons.Outlined.Alarm
                        } else {
                            Icons.Outlined.WarningAmber
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.memory_pending_section_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                R.string.memory_banner_summary_counts,
                                uiState.totalPendingCount,
                                uiState.replenishmentAlerts.size
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = stringResource(
                            if (expanded) R.string.memory_banner_collapse else R.string.memory_banner_expand
                        )
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.activePendingItems.isNotEmpty() || uiState.mutedPendingItems.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.memory_banner_pending_header,
                                    uiState.activePendingItems.size
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium
                            )
                            if (uiState.mutedPendingItems.isNotEmpty()) {
                                TextButton(onClick = { showMutedItems = !showMutedItems }) {
                                    Icon(
                                        imageVector = Icons.Outlined.NotificationsOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.memory_banner_muted_summary,
                                            uiState.mutedPendingItems.size
                                        ),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }

                        uiState.activePendingItems.forEachIndexed { index, item ->
                            if (index > 0) {
                                HorizontalDivider()
                            }
                            PendingMemoryItemRow(
                                item = item,
                                onClick = { onOpenCheckDialog(item) }
                            )
                        }

                        if (showMutedItems && uiState.mutedPendingItems.isNotEmpty()) {
                            if (uiState.activePendingItems.isNotEmpty()) {
                                HorizontalDivider()
                            }
                            uiState.mutedPendingItems.forEachIndexed { index, item ->
                                if (index > 0) {
                                    HorizontalDivider()
                                }
                                PendingMemoryItemRow(
                                    item = item,
                                    onClick = { onOpenCheckDialog(item) }
                                )
                            }
                        }
                    }

                    if (
                        (uiState.activePendingItems.isNotEmpty() || uiState.mutedPendingItems.isNotEmpty()) &&
                        uiState.replenishmentAlerts.isNotEmpty()
                    ) {
                        HorizontalDivider()
                    }

                    if (uiState.replenishmentAlerts.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.memory_banner_replenish_header,
                                uiState.replenishmentAlerts.size
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.Medium
                        )

                        uiState.replenishmentAlerts.forEachIndexed { index, alert ->
                            if (index > 0) {
                                HorizontalDivider()
                            }
                            ReplenishmentAlertRow(
                                alert = alert,
                                onNavigateToDrugFinder = onNavigateToDrugFinder
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingMemoryItemRow(
    item: MedicationMemoryPendingItem,
    onClick: () -> Unit
) {
    val (containerColor, contentColor) = MemoryUiFormatters.memoryStateColors(item.currentState)
    val displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(item.substanceName)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = containerColor
                ) {
                    Text(
                        text = stringResource(MemoryUiFormatters.memoryStateLabelRes(item.currentState)),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.memory_banner_scheduled_at,
                    MemoryUiFormatters.formatEpochMillis(item.scheduledEpochMillis)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = onClick) {
            Text(text = stringResource(R.string.memory_banner_action_check))
        }
    }
}

@Composable
private fun ReplenishmentAlertRow(
    alert: ReplenishmentAlertDto,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit
) {
    val (containerColor, contentColor) = MemoryUiFormatters.replenishmentLevelColors(alert.alertLevel)
    val displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(alert.displayName)
    val percent = (alert.remainingRatio * 100.0).roundToInt().coerceIn(0, 999)
    val unitSuffix = alert.unit.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = containerColor
                ) {
                    Text(
                        text = stringResource(MemoryUiFormatters.replenishmentLevelLabelRes(alert.alertLevel)),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.memory_banner_stock_ratio,
                    alert.remainingQty.toReadableString(),
                    "${alert.baselineQty.toReadableString()}$unitSuffix",
                    percent
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            alert.estimatedDaysRemaining?.let { days ->
                Text(
                    text = stringResource(
                        R.string.memory_banner_days_remaining,
                        days.toReadableString()
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        FilledTonalButton(
            onClick = { onNavigateToDrugFinder(alert.formulationId, alert.displayName) }
        ) {
            Icon(
                imageVector = Icons.Outlined.Place,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.size(4.dp))
            Text(text = stringResource(R.string.memory_banner_find_pharmacy))
        }
    }
}
