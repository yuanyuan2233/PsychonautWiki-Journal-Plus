package com.isaakhanimann.journal.ui.tabs.medicinebox

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxBatchDetailScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupDetailScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxInboundScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxPolicyScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxViewModel
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryCheckDialogEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.prescription.PrescriptionDetailScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.prescription.PrescriptionInboundScreen
import com.isaakhanimann.journal.ui.tabs.medicinebox.prescription.PrescriptionVaultScreen

/**
 * 药箱主页冻结槽位（严禁修改函数签名）。
 * 两级清爽导航：一级主列表 + [rememberSaveable] 承接的二级 IR/ER 制剂子菜单与系统返回键拦截。
 */
@Composable
fun MedicineBoxEntry(
    onNavigateToInbound: (initialRawCode: String?) -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit,
    onNavigateToPolicy: (targetKey: String?) -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit,
    onNavigateToPrescriptionInbound: (sourcePrescriptionUid: String?) -> Unit = {},
    onNavigateToPrescriptionVault: () -> Unit = {}
) {
    val viewModel: MedicineBoxViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    var selectedGroupKey by rememberSaveable { mutableStateOf<String?>(null) }
    var activeCheckItem by remember { mutableStateOf<MedicationMemoryPendingItem?>(null) }

    val selectedGroup = selectedGroupKey?.let { key ->
        uiState.overview.allGroups.firstOrNull { it.groupKey == key }
    }

    if (selectedGroup != null) {
        BackHandler {
            selectedGroupKey = null
        }
        MedicineBoxGroupDetailScreen(
            group = selectedGroup,
            onNavigateBack = { selectedGroupKey = null },
            onNavigateToBatchDetail = onNavigateToBatchDetail,
            onNavigateToPolicy = { groupKey -> onNavigateToPolicy(groupKey) },
            onNavigateToInbound = { onNavigateToInbound(null) },
            onNavigateToDrugFinder = onNavigateToDrugFinder
        )
    } else {
        MedicineBoxScreen(
            uiState = uiState,
            onSelectFilter = viewModel::selectFilter,
            onToggleSearch = viewModel::toggleSearchExpanded,
            onSearchQueryChange = viewModel::updateSearchQuery,
            onSelectGroup = { key -> selectedGroupKey = key },
            onNavigateToInbound = onNavigateToInbound,
            onNavigateToDrugFinder = onNavigateToDrugFinder,
            onOpenCheckDialog = { item -> activeCheckItem = item },
            onNavigateToPrescriptionInbound = { onNavigateToPrescriptionInbound(null) },
            onNavigateToPrescriptionVault = onNavigateToPrescriptionVault
        )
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

@Composable
fun MedicineBoxInboundEntry(
    initialRawCode: String?,
    onNavigateBack: () -> Unit,
    onNavigateToPrescriptionInbound: () -> Unit = {}
) {
    MedicineBoxInboundScreen(
        initialRawCode = initialRawCode,
        onNavigateBack = onNavigateBack,
        onNavigateToPrescriptionInbound = onNavigateToPrescriptionInbound
    )
}

@Composable
fun PrescriptionInboundEntry(
    sourcePrescriptionUid: String?,
    onNavigateBack: () -> Unit
) {
    PrescriptionInboundScreen(
        sourcePrescriptionUid = sourcePrescriptionUid,
        onNavigateBack = onNavigateBack
    )
}

@Composable
fun PrescriptionVaultEntry(
    onNavigateBack: () -> Unit,
    onNavigateToInbound: () -> Unit,
    onNavigateToDetail: (prescriptionUid: String) -> Unit
) {
    PrescriptionVaultScreen(
        onNavigateBack = onNavigateBack,
        onNavigateToInbound = onNavigateToInbound,
        onNavigateToDetail = onNavigateToDetail
    )
}

@Composable
fun PrescriptionDetailEntry(
    prescriptionUid: String,
    onNavigateBack: () -> Unit,
    onNavigateToRefill: (prescriptionUid: String) -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit
) {
    PrescriptionDetailScreen(
        prescriptionUid = prescriptionUid,
        onNavigateBack = onNavigateBack,
        onNavigateToRefill = onNavigateToRefill,
        onNavigateToBatchDetail = onNavigateToBatchDetail
    )
}

@Composable
fun MedicineBoxBatchDetailEntry(
    batchId: Long,
    onNavigateBack: () -> Unit
) {
    MedicineBoxBatchDetailScreen(
        batchId = batchId,
        onNavigateBack = onNavigateBack
    )
}

@Composable
fun MedicineBoxPolicyEntry(
    targetKey: String?,
    onNavigateBack: () -> Unit
) {
    MedicineBoxPolicyScreen(
        targetKey = targetKey,
        onNavigateBack = onNavigateBack
    )
}
