package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.AdjustBatchRequest
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.DiscardBatchRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject

data class MedicineBoxBatchDetailUiState(
    val isLoading: Boolean = true,
    val batch: InventoryBatch? = null,
    val displayName: String = "",
    val releaseMechanism: ReleaseMechanism = ReleaseMechanism.OTHER,
    val expiryStatus: BatchExpiryStatus = BatchExpiryStatus.UNKNOWN,
    val daysUntilExpiry: Long? = null,
    val formattedRemainingMass: String? = null,
    val snapshot: BatchOcrSnapshot? = null,
    val transactions: List<InventoryTransaction> = emptyList(),
    val isWorking: Boolean = false,
    @StringRes val actionErrorRes: Int? = null
)

@HiltViewModel
class MedicineBoxBatchDetailViewModel @Inject constructor(
    private val inventoryDao: InventoryDao,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val coordinator: MedicationActionCoordinator
) : ViewModel() {

    private val _uiState = MutableStateFlow(MedicineBoxBatchDetailUiState())
    val uiState: StateFlow<MedicineBoxBatchDetailUiState> = _uiState.asStateFlow()

    private var loadedBatchId: Long? = null
    private var txCollectJob: Job? = null

    fun loadBatch(batchId: Long) {
        if (loadedBatchId == batchId && !_uiState.value.isLoading) return
        loadedBatchId = batchId
        refreshBatchInternal(batchId)
        txCollectJob?.cancel()
        txCollectJob = viewModelScope.launch {
            inventoryDao.getTransactionsForBatchFlow(batchId).collect { txs ->
                _uiState.update { it.copy(transactions = txs) }
            }
        }
    }

    fun adjustBatchQuantity(newQtyText: String, reason: String?, onSuccess: () -> Unit) {
        val batch = _uiState.value.batch ?: return
        val parsed = InventoryFormValidators.validateBatchAdjustment(newQtyText) ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true, actionErrorRes = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    coordinator.adjustBatchQuantity(
                        AdjustBatchRequest(
                            profileId = batch.profileId,
                            batchId = batch.id,
                            targetCurrentQty = parsed,
                            reason = reason?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )
                }.getOrElse {
                    CoordinatorActionResult.Rejected("ADJUST_FAILED")
                }
            }
            when (result) {
                is CoordinatorActionResult.Success -> {
                    refreshBatchInternal(batch.id)
                    onSuccess()
                }
                is CoordinatorActionResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            isWorking = false,
                            actionErrorRes = mapBatchErrorRes(result, R.string.medicine_box_err_adjust_failed)
                        )
                    }
                }
            }
        }
    }

    fun discardExpiredBatch(reason: String?, onSuccess: () -> Unit) {
        val batch = _uiState.value.batch ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true, actionErrorRes = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    coordinator.discardExpiredBatch(
                        DiscardBatchRequest(
                            profileId = batch.profileId,
                            batchId = batch.id,
                            reason = reason?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )
                }.getOrElse {
                    CoordinatorActionResult.Rejected("DISCARD_FAILED")
                }
            }
            when (result) {
                is CoordinatorActionResult.Success -> {
                    refreshBatchInternal(batch.id)
                    onSuccess()
                }
                is CoordinatorActionResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            isWorking = false,
                            actionErrorRes = mapBatchErrorRes(result, R.string.medicine_box_err_discard_failed)
                        )
                    }
                }
            }
        }
    }

    fun clearActionError() {
        _uiState.update { it.copy(actionErrorRes = null) }
    }

    @StringRes
    private fun mapBatchErrorRes(result: CoordinatorActionResult.Rejected, fallbackRes: Int): Int {
        return when {
            result.code == DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND ||
                result.reason.contains("not found", ignoreCase = true) -> R.string.medicine_box_err_batch_not_found
            result.code == DomainMessageCode.COORDINATOR_NEGATIVE_QTY ||
                result.reason.contains("negative", ignoreCase = true) -> R.string.medicine_box_err_negative_qty
            else -> fallbackRes
        }
    }

    private fun refreshBatchInternal(batchId: Long) {
        viewModelScope.launch {
            val batch = withContext(Dispatchers.IO) {
                runCatching { inventoryDao.getBatchById(batchId) }.getOrNull()
            }
            if (batch == null) {
                _uiState.update { it.copy(isLoading = false, isWorking = false, batch = null) }
                return@launch
            }
            val detail: ClinicalFormulationDetailDto? = batch.formulationId?.let { id ->
                withContext(Dispatchers.IO) {
                    runCatching { catalogReader.getFormulationDetail(id) }.getOrNull()
                }
            }
            val snapshot = MedicineBoxSnapshotCodec.decode(batch.snapshotJson)
            val release = detail?.formulation?.releaseMechanism
                ?: snapshot?.releaseMechanism?.let { name ->
                    ReleaseMechanism.entries.firstOrNull { it.name == name }
                }
                ?: ReleaseMechanism.OTHER
            val (expiryStatus, daysLeft) = MedicineBoxAggregator.evaluateExpiryStatus(
                expiryEpochDay = batch.expiryEpochDay,
                todayEpochDay = LocalDate.now().toEpochDay()
            )
            val displayName = detail?.formulation?.let { localizedFormulationName(it) }?.takeIf { it.isNotBlank() }
                ?: snapshot?.genericName?.takeIf { it.isNotBlank() }
                ?: batch.legacyName?.takeIf { it.isNotBlank() }
                ?: batch.groupKey

            _uiState.update {
                it.copy(
                    isLoading = false,
                    isWorking = false,
                    batch = batch,
                    displayName = displayName,
                    releaseMechanism = release,
                    expiryStatus = expiryStatus,
                    daysUntilExpiry = daysLeft,
                    formattedRemainingMass = MedicineBoxMassFormatter.formatBatchTotalMass(batch),
                    snapshot = snapshot
                )
            }
        }
    }
}
