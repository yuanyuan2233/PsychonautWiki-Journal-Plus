package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction

/**
 * 单盒批次详情页：
 * - 展示当前余量、初始数量、剩余活性总量、效期状态、批号、入库来源与快照信息；
 * - 支持校准余量（coordinator.adjustBatchQuantity）与过期废弃（coordinator.discardExpiredBatch）；
 * - 下方完整呈现不可变库存账本流水（InventoryTransaction）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxBatchDetailScreen(
    batchId: Long,
    onNavigateBack: () -> Unit,
    viewModel: MedicineBoxBatchDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    var showAdjustDialog by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    LaunchedEffect(batchId) {
        viewModel.loadBatch(batchId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_batch_detail_title)) },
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
        when {
            uiState.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            uiState.batch == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.medicine_box_batch_not_found),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> {
                val batch = uiState.batch!!
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "batch_hero") {
                        BatchHeroCard(
                            batch = batch,
                            uiState = uiState
                        )
                    }

                    uiState.actionErrorRes?.let { errorRes ->
                        item(key = "action_error") {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(errorRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }

                    item(key = "batch_actions") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    viewModel.clearActionError()
                                    showAdjustDialog = true
                                },
                                enabled = !uiState.isWorking && !batch.isArchived,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.medicine_box_batch_action_adjust))
                            }

                            OutlinedButton(
                                onClick = {
                                    viewModel.clearActionError()
                                    showDiscardDialog = true
                                },
                                enabled = !uiState.isWorking && !batch.isArchived,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.medicine_box_batch_action_discard))
                            }
                        }
                    }

                    item(key = "ledger_header") {
                        Text(
                            text = stringResource(R.string.medicine_box_batch_ledger_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    if (uiState.transactions.isEmpty()) {
                        item(key = "ledger_empty") {
                            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = stringResource(R.string.medicine_box_batch_ledger_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    } else {
                        items(
                            items = uiState.transactions,
                            key = { "tx_${it.id}" }
                        ) { tx ->
                            LedgerTransactionRow(tx = tx, qtyUnit = batch.qtyUnit)
                        }
                    }
                }
            }
        }
    }

    val currentBatch = uiState.batch
    if (showAdjustDialog && currentBatch != null) {
        AdjustQuantityDialog(
            currentQty = currentBatch.currentQty,
            qtyUnit = currentBatch.qtyUnit,
            onDismiss = { showAdjustDialog = false },
            onConfirm = { newQtyText, reason ->
                viewModel.adjustBatchQuantity(newQtyText, reason) {
                    showAdjustDialog = false
                }
            }
        )
    }

    if (showDiscardDialog && currentBatch != null) {
        DiscardBatchDialog(
            onDismiss = { showDiscardDialog = false },
            onConfirm = { reason ->
                viewModel.discardExpiredBatch(reason) {
                    showDiscardDialog = false
                }
            }
        )
    }
}

@Composable
private fun BatchHeroCard(
    batch: InventoryBatch,
    uiState: MedicineBoxBatchDetailUiState
) {
    val (expBg, expFg) = expiryStatusColors(uiState.expiryStatus)

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = uiState.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                if (batch.isArchived) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.medicine_box_batch_archived_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = releaseMechanismLabel(uiState.releaseMechanism),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                Surface(
                    color = expBg,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    val expiryText = batch.expiryEpochDay?.let { epoch ->
                        "${MedicineBoxDateFormatter.formatEpochDay(epoch)} · ${
                            expiryStatusShortLabel(uiState.expiryStatus, uiState.daysUntilExpiry)
                        }"
                    } ?: stringResource(R.string.medicine_box_expiry_unknown)
                    Text(
                        text = expiryText,
                        style = MaterialTheme.typography.labelMedium,
                        color = expFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                DetailMetricColumn(
                    label = stringResource(R.string.medicine_box_batch_current_qty),
                    value = "${MedicineBoxMassFormatter.formatQuantity(batch.currentQty)} ${batch.qtyUnit}"
                )
                DetailMetricColumn(
                    label = stringResource(R.string.medicine_box_batch_initial_qty),
                    value = "${MedicineBoxMassFormatter.formatQuantity(batch.initialQty)} ${batch.qtyUnit}"
                )
                uiState.formattedRemainingMass?.let { mass ->
                    DetailMetricColumn(
                        label = stringResource(R.string.medicine_box_batch_total_mass),
                        value = mass
                    )
                }
            }

            batch.lotNumber?.takeIf { it.isNotBlank() }?.let { lot ->
                DetailKeyValueRow(
                    label = stringResource(R.string.medicine_box_field_lot),
                    value = lot
                )
            }
            uiState.snapshot?.approvalOrNdcRaw?.takeIf { it.isNotBlank() }?.let { approval ->
                DetailKeyValueRow(
                    label = stringResource(R.string.medicine_box_field_approval_cn),
                    value = approval
                )
            }
            uiState.snapshot?.manufacturer?.takeIf { it.isNotBlank() }?.let { mfg ->
                DetailKeyValueRow(
                    label = stringResource(R.string.medicine_box_field_manufacturer),
                    value = mfg
                )
            }
            batch.pharmacyName?.takeIf { it.isNotBlank() }?.let { pharmacy ->
                DetailKeyValueRow(
                    label = stringResource(R.string.medicine_box_field_pharmacy),
                    value = pharmacy
                )
            }
            DetailKeyValueRow(
                label = stringResource(R.string.medicine_box_batch_code_type),
                value = batch.codeType.name
            )
            batch.traceCode?.takeIf { it.isNotBlank() }?.let { trace ->
                DetailKeyValueRow(
                    label = stringResource(R.string.medicine_box_batch_trace_code),
                    value = trace
                )
            }
        }
    }
}

@Composable
private fun DetailMetricColumn(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium
        )
    }
}

@Composable
private fun DetailKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun LedgerTransactionRow(
    tx: InventoryTransaction,
    qtyUnit: String
) {
    val deltaPrefix = if (tx.deltaQty > 0.0) "+" else ""
    val deltaText = "$deltaPrefix${MedicineBoxMassFormatter.formatQuantity(tx.deltaQty)} $qtyUnit"
    val deltaColor = when {
        tx.deltaQty > 0.0 -> MaterialTheme.colorScheme.primary
        tx.deltaQty < 0.0 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = txTypeLabel(tx.txType),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = deltaText,
                    style = MaterialTheme.typography.titleSmall,
                    color = deltaColor
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = MedicineBoxDateFormatter.formatEpochMillisDateTime(tx.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.medicine_box_batch_ledger_balance,
                        "${MedicineBoxMassFormatter.formatQuantity(tx.balanceAfter)} $qtyUnit"
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val detailNote = tx.note?.takeIf { it.isNotBlank() } ?: tx.reasonCode?.takeIf { it.isNotBlank() }
            if (detailNote != null) {
                Text(
                    text = detailNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AdjustQuantityDialog(
    currentQty: Double,
    qtyUnit: String,
    onDismiss: () -> Unit,
    onConfirm: (newQtyText: String, reason: String?) -> Unit
) {
    var qtyText by remember(currentQty) {
        mutableStateOf(MedicineBoxMassFormatter.formatQuantity(currentQty))
    }
    var reasonText by remember { mutableStateOf("") }
    val isValid = InventoryFormValidators.validateBatchAdjustment(qtyText) != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.medicine_box_batch_adjust_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("${stringResource(R.string.medicine_box_batch_adjust_new_qty)} ($qtyUnit)") },
                    singleLine = true,
                    isError = !isValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isValid) {
                    Text(
                        text = stringResource(R.string.medicine_box_err_invalid_adjust_qty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = reasonText,
                    onValueChange = { reasonText = it },
                    label = { Text(stringResource(R.string.medicine_box_batch_adjust_reason)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isValid,
                onClick = { onConfirm(qtyText, reasonText.trim().takeIf { it.isNotEmpty() }) }
            ) {
                Text(stringResource(R.string.medicine_box_expiry_picker_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.medicine_box_expiry_picker_cancel))
            }
        }
    )
}

@Composable
private fun DiscardBatchDialog(
    onDismiss: () -> Unit,
    onConfirm: (reason: String?) -> Unit
) {
    var reasonText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.medicine_box_batch_discard_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.medicine_box_batch_discard_message),
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = reasonText,
                    onValueChange = { reasonText = it },
                    label = { Text(stringResource(R.string.medicine_box_batch_adjust_reason)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(reasonText.trim().takeIf { it.isNotEmpty() }) }
            ) {
                Text(
                    text = stringResource(R.string.medicine_box_batch_action_discard),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.medicine_box_expiry_picker_cancel))
            }
        }
    )
}
