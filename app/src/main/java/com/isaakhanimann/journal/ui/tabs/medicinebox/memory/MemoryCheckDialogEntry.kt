package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.substance.roa.toReadableString

/**
 * 「记不清吃没吃」服药记忆核对抽屉槽位（Stage 1-C 升级为 ModalBottomSheet，严禁修改函数签名）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryCheckDialogEntry(
    pendingItem: MedicationMemoryPendingItem,
    onDismiss: () -> Unit,
    onRequestBatchAdjust: (batchId: Long) -> Unit
) {
    val viewModel: MemoryCheckDialogViewModel = hiltViewModel()
    val stateFlow = remember(pendingItem, viewModel) {
        viewModel.observeDialogState(pendingItem)
    }
    val uiState by stateFlow.collectAsStateWithLifecycle(initialValue = MemoryCheckDialogUiState())
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()

    DisposableEffect(pendingItem.occurrenceId) {
        viewModel.clearFeedback()
        onDispose { viewModel.clearFeedback() }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val displayName = SubstanceLocalizationHelper.getSubstanceDisplayName(
        uiState.schedule?.substanceName ?: pendingItem.substanceName
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 顶部：药名 + 8 态语义胶囊 + 本地化计划/下次时间
            HeaderSection(
                displayName = displayName,
                uiState = uiState
            )

            if (uiState.isLoading) {
                Text(
                    text = stringResource(R.string.memory_dialog_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                // 2. 药盒实盘核对卡（活跃批次余量 + 批号 + 最近 2 条 CONSUME 流水 + 校准入口）
                BookStockReferenceCard(
                    uiState = uiState,
                    onRequestBatchAdjust = onRequestBatchAdjust
                )

                // 3. 非指令临床安全与间隔参考条（直连 MemorySafetyGuardHelper，仅在触发提醒时展示，绝不阻断）
                if (uiState.shouldShowSafetyReference) {
                    ClinicalSafetyReferenceCard(uiState = uiState)
                }

                // 反馈提示条（如 Stage 0 Stub 友好提示或状态冲突反馈）
                FeedbackBanner(feedback = feedback)

                // 4. 主 CTA 按钮（单手优先满宽：准点窗显示「确认已服」，迟服窗显示「记录为补服」）
                PrimaryConfirmAction(
                    uiState = uiState,
                    onConfirmOnTime = { viewModel.confirmOnTime(pendingItem, onDismiss) },
                    onConfirmLate = { viewModel.confirmLateTake(pendingItem, onDismiss) }
                )

                // 5. medTimer 风格推迟快捷胶囊（+15分 / +30分 / +1小时）
                if (uiState.canSnooze) {
                    SnoozeQuickCapsulesRow(
                        onSnooze = { minutes ->
                            viewModel.snooze(pendingItem, minutes, onDismiss)
                        }
                    )
                }

                // 6. 次要按钮行（记不清吃没吃 / 跳过）
                SecondaryActionsRow(
                    uiState = uiState,
                    onMarkUncertain = { viewModel.markUncertain(pendingItem) },
                    onSkip = { viewModel.skipDose(pendingItem, onDismiss) }
                )

                HorizontalDivider()

                // 7. 底部低频操作：本次静音开关 + 撤销已服（仅已确认/补服态可见）+ 关闭
                FooterLowFrequencyRow(
                    uiState = uiState,
                    onToggleSingleMute = { muted ->
                        viewModel.toggleSingleMute(pendingItem.occurrenceId, muted)
                    },
                    onRevert = { viewModel.revertDose(pendingItem, onDismiss) },
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun HeaderSection(
    displayName: String,
    uiState: MemoryCheckDialogUiState
) {
    val (stateBg, stateFg) = MemoryUiFormatters.memoryStateColors(uiState.effectiveState)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = stateBg
            ) {
                Text(
                    text = stringResource(MemoryUiFormatters.memoryStateLabelRes(uiState.effectiveState)),
                    style = MaterialTheme.typography.labelMedium,
                    color = stateFg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        if (uiState.scheduledEpochMillis > 0L) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Alarm,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.memory_dialog_scheduled_time,
                        MemoryUiFormatters.formatEpochMillis(uiState.scheduledEpochMillis)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        uiState.nextScheduledEpochMillis?.let { nextMillis ->
            Text(
                text = stringResource(
                    R.string.memory_dialog_next_scheduled_time,
                    MemoryUiFormatters.formatEpochMillis(nextMillis)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (uiState.effectiveState == MedicationMemoryState.SNOOZED && uiState.snoozeUntilEpochMillis != null) {
            Text(
                text = stringResource(
                    R.string.memory_dialog_snoozed_until,
                    MemoryUiFormatters.formatTimeOnly(uiState.snoozeUntilEpochMillis)
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

@Composable
private fun BookStockReferenceCard(
    uiState: MemoryCheckDialogUiState,
    onRequestBatchAdjust: (batchId: Long) -> Unit
) {
    val primaryBatch = uiState.primaryBatch
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (primaryBatch != null) {
                    Modifier.clickable { onRequestBatchAdjust(primaryBatch.id) }
                } else {
                    Modifier
                }
            )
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
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Inventory2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.memory_dialog_book_stock_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (primaryBatch != null) {
                    TextButton(onClick = { onRequestBatchAdjust(primaryBatch.id) }) {
                        Text(text = stringResource(R.string.memory_dialog_action_adjust_stock))
                    }
                }
            }

            if (primaryBatch != null) {
                Text(
                    text = stringResource(
                        R.string.memory_dialog_book_stock_summary,
                        uiState.matchingBatches.size,
                        uiState.totalRemainingQuantity.toReadableString(),
                        uiState.primaryUnit
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val lotLabel = primaryBatch.lotNumber?.takeIf(String::isNotBlank)
                    ?: stringResource(R.string.memory_dialog_book_stock_no_lot)
                Text(
                    text = stringResource(
                        R.string.memory_dialog_book_stock_batch_detail,
                        primaryBatch.currentQty.toReadableString(),
                        primaryBatch.qtyUnit,
                        lotLabel
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (uiState.recentConsumeTransactions.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    Text(
                        text = stringResource(R.string.memory_dialog_recent_consume_title),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    for (tx in uiState.recentConsumeTransactions) {
                        val deltaDisplay = if (tx.deltaQty < 0.0) {
                            "-${kotlin.math.abs(tx.deltaQty).toReadableString()}"
                        } else {
                            tx.deltaQty.toReadableString()
                        }
                        Text(
                            text = stringResource(
                                R.string.memory_dialog_recent_consume_item,
                                MemoryUiFormatters.formatEpochMillis(tx.createdAt),
                                deltaDisplay,
                                uiState.primaryUnit,
                                tx.balanceAfter.toReadableString()
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.memory_dialog_book_stock_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ClinicalSafetyReferenceCard(
    uiState: MemoryCheckDialogUiState
) {
    val safety = uiState.safetyGuardSummary
    val hint = uiState.lateTakeHint

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f),
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.memory_dialog_safety_ref_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (safety != null) {
                for (summary in safety.moietySummaries) {
                    val line = if (summary.maxDailyDoseMgRef != null) {
                        stringResource(
                            R.string.memory_dialog_safety_24h_item_with_limit,
                            summary.moietyNameZh,
                            summary.cumulative24hMg.toReadableString(),
                            summary.maxDailyDoseMgRef.toReadableString()
                        )
                    } else {
                        stringResource(
                            R.string.memory_dialog_safety_24h_item,
                            summary.moietyNameZh,
                            summary.cumulative24hMg.toReadableString()
                        )
                    }
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (summary.exceedsDailyLimit) FontWeight.SemiBold else FontWeight.Normal
                    )
                }

                safety.minIntervalHoursRef?.let { minHours ->
                    Text(
                        text = stringResource(
                            R.string.memory_dialog_safety_min_interval_hint,
                            minHours.toReadableString()
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                for (alert in safety.safetyReport.alerts) {
                    Text(
                        text = "• ${alert.messageZh}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                for (finding in safety.interactionReport.findings.take(3)) {
                    Text(
                        text = "• ${finding.summaryZh}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (hint != null) {
                val hintLine = if (hint.minutesUntilNextScheduled != null) {
                    stringResource(
                        R.string.memory_dialog_late_hint_with_next,
                        hint.minutesPastScheduled,
                        hint.minutesUntilNextScheduled
                    )
                } else {
                    stringResource(
                        R.string.memory_dialog_late_hint_fallback,
                        hint.minutesPastScheduled
                    )
                }
                Text(
                    text = hintLine,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Text(
                text = stringResource(R.string.memory_non_directive_disclaimer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
            )
        }
    }
}

@Composable
private fun FeedbackBanner(feedback: MemoryCheckActionFeedback) {
    when (feedback) {
        MemoryCheckActionFeedback.None -> Unit
        is MemoryCheckActionFeedback.StubCoordinatorNotice -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.memory_dialog_coordinator_stub_notice, feedback.rawReason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        is MemoryCheckActionFeedback.Rejected -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.memory_dialog_action_rejected, feedback.reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

@Composable
private fun PrimaryConfirmAction(
    uiState: MemoryCheckDialogUiState,
    onConfirmOnTime: () -> Unit,
    onConfirmLate: () -> Unit
) {
    val canOnTime = MedicationMemoryState.TAKEN_CONFIRMED in uiState.allowedTargets
    val canLate = MedicationMemoryState.LATE_TAKEN in uiState.allowedTargets
    val preferLate = (!uiState.isWithinOnTimeWindow || uiState.effectiveState == MedicationMemoryState.MISSED_WINDOW) && canLate

    when {
        preferLate -> {
            Button(
                onClick = onConfirmLate,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(text = stringResource(R.string.memory_dialog_action_confirm_late))
            }
        }

        canOnTime -> {
            Button(
                onClick = onConfirmOnTime,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(text = stringResource(R.string.memory_dialog_action_confirm_on_time))
            }
        }

        canLate -> {
            Button(
                onClick = onConfirmLate,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(text = stringResource(R.string.memory_dialog_action_confirm_late))
            }
        }
    }
}

@Composable
private fun SnoozeQuickCapsulesRow(
    onSnooze: (Long) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Snooze,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.memory_dialog_snooze_section_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = { onSnooze(MemoryCheckDialogViewModel.SNOOZE_15_MIN) },
                label = { Text(stringResource(R.string.memory_dialog_snooze_15m)) },
                modifier = Modifier.weight(1f)
            )
            AssistChip(
                onClick = { onSnooze(MemoryCheckDialogViewModel.SNOOZE_30_MIN) },
                label = { Text(stringResource(R.string.memory_dialog_snooze_30m)) },
                modifier = Modifier.weight(1f)
            )
            AssistChip(
                onClick = { onSnooze(MemoryCheckDialogViewModel.SNOOZE_60_MIN) },
                label = { Text(stringResource(R.string.memory_dialog_snooze_60m)) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SecondaryActionsRow(
    uiState: MemoryCheckDialogUiState,
    onMarkUncertain: () -> Unit,
    onSkip: () -> Unit
) {
    val canUncertain = MedicationMemoryState.UNCERTAIN_MEMORY in uiState.allowedTargets &&
        uiState.effectiveState != MedicationMemoryState.TAKEN_CONFIRMED &&
        uiState.effectiveState != MedicationMemoryState.LATE_TAKEN
    val canSkip = MedicationMemoryState.SKIPPED in uiState.allowedTargets

    if (!canUncertain && !canSkip) return

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (canUncertain) {
            FilledTonalButton(
                onClick = onMarkUncertain,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(R.string.memory_dialog_action_mark_uncertain),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (canSkip) {
            OutlinedButton(
                onClick = onSkip,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(R.string.memory_dialog_action_skip),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FooterLowFrequencyRow(
    uiState: MemoryCheckDialogUiState,
    onToggleSingleMute: (Boolean) -> Unit,
    onRevert: () -> Unit,
    onDismiss: () -> Unit
) {
    val canRevert = uiState.effectiveState == MedicationMemoryState.TAKEN_CONFIRMED ||
        uiState.effectiveState == MedicationMemoryState.LATE_TAKEN

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.NotificationsOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.memory_dialog_mute_single_label),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Switch(
                checked = uiState.isSingleMuted,
                onCheckedChange = onToggleSingleMute
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canRevert) {
                TextButton(onClick = onRevert) {
                    Icon(
                        imageVector = Icons.Outlined.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(text = stringResource(R.string.memory_dialog_action_revert))
                }
            } else {
                Spacer(modifier = Modifier.size(1.dp))
            }
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.memory_action_close))
            }
        }
    }
}
