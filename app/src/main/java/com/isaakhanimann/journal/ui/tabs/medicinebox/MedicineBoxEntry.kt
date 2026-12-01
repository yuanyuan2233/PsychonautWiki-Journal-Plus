package com.isaakhanimann.journal.ui.tabs.medicinebox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryCheckDialogEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryPendingBannerSlot
import com.isaakhanimann.journal.ui.theme.horizontalPadding

/**
 * 分支 B 专属入口：药箱主页。
 * Stage 0 冻结函数签名，内部串联分支 C 的 MemoryPendingBannerSlot 与 MemoryCheckDialogEntry。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxEntry(
    onNavigateToInbound: (initialRawCode: String?) -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit,
    onNavigateToPolicy: (targetKey: String?) -> Unit,
    onNavigateToDrugMap: (conceptId: String?, query: String?) -> Unit
) {
    var activeCheckOccurrenceId by remember { mutableStateOf<Int?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.medicinebox_title)) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MemoryPendingBannerSlot(
                profileId = UserProfile.DEFAULT_PROFILE_ID,
                onOpenCheckDialog = { occurrenceId -> activeCheckOccurrenceId = occurrenceId },
                onNavigateToDrugMap = onNavigateToDrugMap,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = stringResource(R.string.medicinebox_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { onNavigateToInbound(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = stringResource(R.string.medicinebox_inbound_title))
            }
            OutlinedButton(
                onClick = { onNavigateToPolicy(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = stringResource(R.string.medicinebox_policy_title))
            }
            OutlinedButton(
                onClick = { onNavigateToDrugMap(null, null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = stringResource(R.string.drugmap_title))
            }
        }
    }

    val pendingOccurrenceId = activeCheckOccurrenceId
    if (pendingOccurrenceId != null) {
        MemoryCheckDialogEntry(
            occurrenceId = pendingOccurrenceId,
            onDismiss = { activeCheckOccurrenceId = null },
            onRequestBatchAdjust = { batchId ->
                activeCheckOccurrenceId = null
                if (batchId != null) {
                    onNavigateToBatchDetail(batchId)
                }
            },
            onResolved = { activeCheckOccurrenceId = null }
        )
    }
}

/**
 * 分支 B 专属入口：多码入库与扫码建批页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxInboundEntry(
    initialRawCode: String? = null,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.medicinebox_inbound_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.medicinebox_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/**
 * 分支 B 专属入口：库存批次明细与盘点校准页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxBatchDetailEntry(
    batchId: Long,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.medicinebox_batch_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.medicinebox_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/**
 * 分支 B 专属入口：补药预警策略配置页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxPolicyEntry(
    targetKey: String? = null,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.medicinebox_policy_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.medicinebox_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
