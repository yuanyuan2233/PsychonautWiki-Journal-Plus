package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.OutboxReportType
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnonymousOutboxEntry(
    onNavigateBack: () -> Unit,
    viewModel: AnonymousOutboxViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingDeleteItem by remember { mutableStateOf<AnonymousContributionOutbox?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportToUri(uri)
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.settings_outbox_clear_confirm_title)) },
            text = { Text(stringResource(R.string.settings_outbox_clear_confirm_desc)) },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isBusy,
                    onClick = {
                        showClearConfirm = false
                        viewModel.clearAll()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.settings_outbox_delete_btn),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.settings_outbox_cancel_btn))
                }
            }
        )
    }

    pendingDeleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDeleteItem = null },
            title = { Text(stringResource(R.string.settings_outbox_delete_confirm_title)) },
            text = { Text(stringResource(R.string.settings_outbox_delete_confirm_desc)) },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isBusy,
                    onClick = {
                        pendingDeleteItem = null
                        viewModel.deleteItem(item.id)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.settings_outbox_delete_btn),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null }) {
                    Text(stringResource(R.string.settings_outbox_cancel_btn))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_datapack_outbox_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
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
            item(key = "outbox_notice") {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_outbox_privacy_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    try {
                                        exportLauncher.launch("journal_anonymous_drafts.json")
                                    } catch (_: ActivityNotFoundException) {
                                        viewModel.reportNoPickerError()
                                    }
                                },
                                enabled = uiState.items.isNotEmpty() && !uiState.isBusy
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FileDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_outbox_export_json))
                            }
                            OutlinedButton(
                                onClick = { showClearConfirm = true },
                                enabled = uiState.items.isNotEmpty() && !uiState.isBusy
                            ) {
                                Text(stringResource(R.string.settings_outbox_clear_all))
                            }
                        }
                        uiState.statusFeedback?.let { fb ->
                            val msg = if (fb.countArg != null) {
                                stringResource(fb.messageRes, fb.countArg)
                            } else {
                                stringResource(fb.messageRes)
                            }
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (fb.isError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    }
                }
            }

            if (uiState.items.isEmpty()) {
                item(key = "outbox_empty") {
                    Text(
                        text = stringResource(R.string.settings_outbox_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            } else {
                items(uiState.items, key = { it.id }) { item ->
                    val summaryFallback = stringResource(R.string.settings_outbox_payload_invalid)
                    val formattedSummary = remember(item.payloadJson, summaryFallback) {
                        formatOutboxSummary(item.payloadJson) ?: summaryFallback
                    }
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                val reportTypeLabel = when (item.reportType) {
                                    OutboxReportType.PHARMACY_STOCK_SIGHTING ->
                                        stringResource(R.string.settings_outbox_type_pharmacy_stock)
                                    OutboxReportType.DRUG_SPEC_CORRECTION ->
                                        stringResource(R.string.settings_outbox_type_drug_spec)
                                }
                                Text(
                                    text = "$reportTypeLabel${item.targetKey?.let { " · $it" }.orEmpty()}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = formattedSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3
                                )
                            }
                            IconButton(
                                onClick = { pendingDeleteItem = item },
                                enabled = !uiState.isBusy
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatOutboxSummary(payloadJson: String): String? {
    return runCatching {
        val obj = JSONObject(payloadJson.trim())
        val keys = obj.keys()
        val parts = ArrayList<String>()
        while (keys.hasNext() && parts.size < 4) {
            val k = keys.next()
            val v = obj.opt(k)?.toString()?.take(48).orEmpty()
            if (v.isNotBlank()) {
                parts += "$k: $v"
            }
        }
        if (parts.isEmpty()) null else parts.joinToString(" · ")
    }.getOrNull()
}
