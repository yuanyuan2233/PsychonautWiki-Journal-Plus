package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import kotlin.math.roundToInt

/**
 * 补药策略配置页：
 * - 顶部通过 [ReplenishmentMemoryEngine.evaluateSingle] 展示实时预警预览卡；
 * - 严格对齐 InventoryReplenishmentPolicy v2 字段（baselineMode / targetQty / lowPercent 0..100 /
 *   lowDays / lookbackDays / lowAbsQty / expiryWarnDays / notifyEnabled / mutedUntil）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxPolicyScreen(
    targetKey: String?,
    onNavigateBack: () -> Unit,
    viewModel: MedicineBoxPolicyViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(targetKey) {
        viewModel.loadTarget(targetKey)
    }

    LaunchedEffect(uiState.savedSuccessfully) {
        if (uiState.savedSuccessfully) {
            onNavigateBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_policy_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.medicine_box_action_back)
                        )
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
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 顶部实时补药预警预览卡
                uiState.previewAlert?.let { preview ->
                    item(key = "live_preview_card") {
                        PolicyLivePreviewCard(
                            preview = preview,
                            mutedUntil = uiState.mutedUntil
                        )
                    }
                }

                // 若未指定固定 targetKey 或存在多个分组，允许切换目标分组
                if (uiState.availableGroups.size > 1 || targetKey.isNullOrBlank()) {
                    item(key = "group_picker") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.medicine_box_policy_select_group),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(
                                    items = uiState.availableGroups,
                                    key = { it.targetKey }
                                ) { option ->
                                    FilterChip(
                                        selected = uiState.targetKey == option.targetKey,
                                        onClick = { viewModel.selectGroup(option) },
                                        label = { Text(option.displayName) }
                                    )
                                }
                            }
                        }
                    }
                }

                // 百分比分母基准
                item(key = "baseline_mode") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.medicine_box_policy_baseline_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val modes = listOf(
                            StockBaselineMode.ACTIVE_BATCHES_INITIAL to stringResource(
                                R.string.medicine_box_policy_baseline_active
                            ),
                            StockBaselineMode.USER_TARGET_STOCK to stringResource(
                                R.string.medicine_box_policy_baseline_target
                            )
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { index, (mode, label) ->
                                SegmentedButton(
                                    selected = uiState.baselineMode == mode,
                                    onClick = { viewModel.updateBaselineMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(index, modes.size)
                                ) {
                                    Text(text = label, maxLines = 1)
                                }
                            }
                        }

                        if (uiState.baselineMode == StockBaselineMode.USER_TARGET_STOCK) {
                            OutlinedTextField(
                                value = uiState.targetQtyText,
                                onValueChange = viewModel::updateTargetQtyText,
                                label = { Text(stringResource(R.string.medicine_box_policy_target_qty)) },
                                singleLine = true,
                                isError = uiState.validationError == PolicyValidationError.INVALID_TARGET_QTY,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // 低库存阈值与时间参数
                item(key = "threshold_inputs") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.lowPercentText,
                                onValueChange = viewModel::updateLowPercentText,
                                label = { Text(stringResource(R.string.medicine_box_policy_low_percent)) },
                                singleLine = true,
                                isError = uiState.validationError == PolicyValidationError.INVALID_LOW_PERCENT,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = uiState.lowDaysText,
                                onValueChange = viewModel::updateLowDaysText,
                                label = { Text(stringResource(R.string.medicine_box_policy_low_days)) },
                                singleLine = true,
                                isError = uiState.validationError == PolicyValidationError.INVALID_LOW_DAYS,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.lookbackDaysText,
                                onValueChange = viewModel::updateLookbackDaysText,
                                label = { Text(stringResource(R.string.medicine_box_policy_lookback_days)) },
                                singleLine = true,
                                isError = uiState.validationError == PolicyValidationError.INVALID_LOOKBACK_DAYS,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = uiState.expiryWarnDaysText,
                                onValueChange = viewModel::updateExpiryWarnDaysText,
                                label = { Text(stringResource(R.string.medicine_box_policy_expiry_warn_days)) },
                                singleLine = true,
                                isError = uiState.validationError == PolicyValidationError.INVALID_EXPIRY_WARN_DAYS,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        OutlinedTextField(
                            value = uiState.lowAbsQtyText,
                            onValueChange = viewModel::updateLowAbsQtyText,
                            label = { Text(stringResource(R.string.medicine_box_policy_low_abs_qty)) },
                            singleLine = true,
                            isError = uiState.validationError == PolicyValidationError.INVALID_LOW_ABS_QTY,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 提醒开关与静默快捷项
                item(key = "notify_and_mute") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.medicine_box_policy_notify_enabled),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Switch(
                                checked = uiState.notifyEnabled,
                                onCheckedChange = viewModel::updateNotifyEnabled
                            )
                        }

                        Text(
                            text = stringResource(R.string.medicine_box_policy_mute_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = uiState.mutedUntil == null,
                                    onClick = { viewModel.setMuteDurationDays(null) },
                                    label = { Text(stringResource(R.string.medicine_box_policy_mute_none)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = false,
                                    onClick = { viewModel.setMuteDurationDays(3L) },
                                    label = { Text(stringResource(R.string.medicine_box_policy_mute_3d)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = false,
                                    onClick = { viewModel.setMuteDurationDays(7L) },
                                    label = { Text(stringResource(R.string.medicine_box_policy_mute_7d)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = false,
                                    onClick = { viewModel.setMuteDurationDays(14L) },
                                    label = { Text(stringResource(R.string.medicine_box_policy_mute_14d)) }
                                )
                            }
                        }

                        uiState.mutedUntil?.let { until ->
                            Text(
                                text = stringResource(
                                    R.string.medicine_box_policy_muted_until,
                                    MedicineBoxDateFormatter.formatEpochMillisDate(until)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // 校验错误与保存按钮
                item(key = "save_policy") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        uiState.validationError?.let { error ->
                            Text(
                                text = policyValidationErrorText(error),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Button(
                            onClick = viewModel::savePolicy,
                            enabled = !uiState.isSaving && uiState.targetKey.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(stringResource(R.string.medicine_box_policy_save))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyLivePreviewCard(
    preview: ReplenishmentAlertDto,
    mutedUntil: Long?
) {
    val (bg, fg) = alertLevelColors(preview.alertLevel, preview.isSnoozed)
    val progress = preview.remainingRatio.toFloat().coerceIn(0f, 1f)
    val pct = (preview.remainingRatio * 100.0).roundToInt().coerceIn(0, 999)
    val progressColor = when {
        preview.isSnoozed -> MaterialTheme.colorScheme.outline
        preview.alertLevel == ReplenishmentAlertLevel.EMPTY ||
            preview.alertLevel == ReplenishmentAlertLevel.LOW_URGENT -> MaterialTheme.colorScheme.error
        preview.alertLevel == ReplenishmentAlertLevel.LOW_SOON -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${stringResource(R.string.medicine_box_policy_preview_title)} · ${preview.displayName}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = bg,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = alertLevelLabel(preview.alertLevel, preview.isSnoozed),
                        style = MaterialTheme.typography.labelSmall,
                        color = fg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                text = stringResource(
                    R.string.medicine_box_policy_preview_ratio,
                    MedicineBoxMassFormatter.formatQuantity(preview.remainingQty),
                    MedicineBoxMassFormatter.formatQuantity(preview.baselineQty),
                    preview.unit,
                    pct
                ),
                style = MaterialTheme.typography.bodyMedium
            )

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = progressColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            preview.estimatedDaysRemaining?.takeIf { it.isFinite() }?.let { days ->
                Text(
                    text = stringResource(
                        R.string.medicine_box_days_left_approx,
                        days.roundToInt().coerceAtLeast(0)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (mutedUntil != null && preview.isSnoozed) {
                Text(
                    text = stringResource(
                        R.string.medicine_box_policy_muted_until,
                        MedicineBoxDateFormatter.formatEpochMillisDate(mutedUntil)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
