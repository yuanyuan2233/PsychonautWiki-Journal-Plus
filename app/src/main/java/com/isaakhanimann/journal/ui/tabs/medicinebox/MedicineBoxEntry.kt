package com.isaakhanimann.journal.ui.tabs.medicinebox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.LocalPharmacy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryCheckDialogEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryPendingBannerSlot

/**
 * 药箱主页冻结槽位（Stage 1-B 填充真实大表单、OCR/扫码入库与批次管理 UI，严禁修改函数签名）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxEntry(
    onNavigateToInbound: (initialRawCode: String?) -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit,
    onNavigateToPolicy: (targetKey: String?) -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit
) {
    var activeCheckItem by remember { mutableStateOf<MedicationMemoryPendingItem?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_title)) },
                actions = {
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
            FloatingActionButton(onClick = { onNavigateToInbound(null) }) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.medicine_box_action_add)
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MemoryPendingBannerSlot(
                onOpenCheckDialog = { item -> activeCheckItem = item },
                onNavigateToDrugFinder = onNavigateToDrugFinder
            )
            Text(
                text = stringResource(R.string.medicine_box_placeholder_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    activeCheckItem?.let { pending ->
        MemoryCheckDialogEntry(
            pendingItem = pending,
            onDismiss = { activeCheckItem = null },
            onRequestBatchAdjust = { batchId ->
                activeCheckItem = null
                onNavigateToBatchDetail(batchId)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxInboundEntry(
    initialRawCode: String?,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_inbound_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = initialRawCode ?: stringResource(R.string.medicine_box_placeholder_hint),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxBatchDetailEntry(
    batchId: Long,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_batch_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(text = "#$batchId", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxPolicyEntry(
    targetKey: String?,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_policy_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = targetKey ?: stringResource(R.string.medicine_box_placeholder_hint),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
