package com.isaakhanimann.journal.ui.tabs.medicinebox.prescription

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.prescription.PrescriptionPhotoVault
import com.isaakhanimann.journal.data.prescription.PrescriptionSnapshotCodec
import com.isaakhanimann.journal.data.prescription.SavedPrescriptionItemSnapshot
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionRecord
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.InventoryFormValidators
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

enum class PrescriptionVaultFilter {
    ALL,
    FAVORITES
}

data class PrescriptionVaultSummaryItem(
    val record: PrescriptionRecord,
    val photoFiles: List<String>,
    val items: List<SavedPrescriptionItemSnapshot>,
    val linkedBatchUids: List<String>
)

data class PrescriptionVaultUiState(
    val allItems: List<PrescriptionVaultSummaryItem> = emptyList(),
    val filteredItems: List<PrescriptionVaultSummaryItem> = emptyList(),
    val selectedFilter: PrescriptionVaultFilter = PrescriptionVaultFilter.ALL,
    val searchQuery: String = "",
    val totalCount: Int = 0,
    val favoriteCount: Int = 0,
    val isLoading: Boolean = true
)

data class PrescriptionDetailUiState(
    val record: PrescriptionRecord? = null,
    val photoFiles: List<String> = emptyList(),
    val items: List<SavedPrescriptionItemSnapshot> = emptyList(),
    val linkedBatches: List<InventoryBatch> = emptyList(),
    val isLoading: Boolean = true,
    val isDeleted: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PrescriptionVaultViewModel @Inject constructor(
    private val prescriptionDao: PrescriptionDao,
    private val inventoryDao: InventoryDao,
    private val userProfileDao: UserProfileDao,
    private val photoVault: PrescriptionPhotoVault,
    private val routineSchedulerManager: RoutineSchedulerManager
) : ViewModel() {

    private val filterFlow = MutableStateFlow(PrescriptionVaultFilter.ALL)
    private val searchQueryFlow = MutableStateFlow("")

    private val activeProfileIdFlow: Flow<String> = userProfileDao.getActiveProfilesFlow()
        .map { profiles ->
            profiles.firstOrNull { it.isDefault }?.id
                ?: profiles.firstOrNull()?.id
                ?: UserProfile.DEFAULT_ID
        }
        .distinctUntilChanged()

    private val activePrescriptionsFlow: Flow<List<PrescriptionRecord>> =
        activeProfileIdFlow.flatMapLatest { profileId ->
            prescriptionDao.getPrescriptionsFlow(profileId)
        }

    val vaultUiState: StateFlow<PrescriptionVaultUiState> = combine(
        activePrescriptionsFlow,
        filterFlow,
        searchQueryFlow
    ) { records, filter, query ->
        val mapped = records.map { record ->
            PrescriptionVaultSummaryItem(
                record = record,
                photoFiles = PrescriptionSnapshotCodec.decodeStringList(record.photoFilesJson),
                items = PrescriptionSnapshotCodec.decodeItems(record.itemsSnapshotJson),
                linkedBatchUids = PrescriptionSnapshotCodec.decodeStringList(record.linkedBatchUidsJson)
            )
        }
        val trimmed = query.trim().lowercase(Locale.ROOT)
        val searched = if (trimmed.isEmpty()) {
            mapped
        } else {
            mapped.filter { entry ->
                entry.record.title.lowercase(Locale.ROOT).contains(trimmed) ||
                    (entry.record.hospitalName?.lowercase(Locale.ROOT)?.contains(trimmed) == true) ||
                    (entry.record.note?.lowercase(Locale.ROOT)?.contains(trimmed) == true) ||
                    entry.items.any { item ->
                        item.drugName.lowercase(Locale.ROOT).contains(trimmed) ||
                            (item.brandName?.lowercase(Locale.ROOT)?.contains(trimmed) == true)
                    }
            }
        }
        val filtered = when (filter) {
            PrescriptionVaultFilter.ALL -> searched
            PrescriptionVaultFilter.FAVORITES -> searched.filter { it.record.isFavorite }
        }
        PrescriptionVaultUiState(
            allItems = mapped,
            filteredItems = filtered,
            selectedFilter = filter,
            searchQuery = query,
            totalCount = searched.size,
            favoriteCount = searched.count { it.record.isFavorite },
            isLoading = false
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PrescriptionVaultUiState()
    )

    fun selectFilter(filter: PrescriptionVaultFilter) {
        filterFlow.value = filter
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun observeDetail(prescriptionUid: String): Flow<PrescriptionDetailUiState> {
        return prescriptionDao.getPrescriptionByUidFlow(prescriptionUid).flatMapLatest { record ->
            if (record == null) {
                kotlinx.coroutines.flow.flowOf(
                    PrescriptionDetailUiState(
                        record = null,
                        isLoading = false,
                        isDeleted = false
                    )
                )
            } else {
                inventoryDao.getActiveBatchesFlow(record.profileId).map { activeBatches ->
                    val linkedUids = PrescriptionSnapshotCodec.decodeStringList(record.linkedBatchUidsJson).toSet()
                    val matchedBatches = activeBatches.filter { it.uid in linkedUids }
                    PrescriptionDetailUiState(
                        record = record,
                        photoFiles = PrescriptionSnapshotCodec.decodeStringList(record.photoFilesJson),
                        items = PrescriptionSnapshotCodec.decodeItems(record.itemsSnapshotJson),
                        linkedBatches = matchedBatches,
                        isLoading = false,
                        isDeleted = false
                    )
                }
            }
        }
    }

    fun toggleFavorite(uid: String, targetFavorite: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            prescriptionDao.setFavorite(
                uid = uid,
                isFavorite = targetFavorite,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    fun updateRecordMeta(
        record: PrescriptionRecord,
        title: String,
        hospitalName: String,
        dateText: String,
        note: String
    ): Boolean {
        val trimmedDate = dateText.trim()
        val parsedEpochDay: Long? = if (trimmedDate.isEmpty()) {
            null
        } else {
            InventoryFormValidators.parseIsoDateToEpochDay(trimmedDate) ?: return false
        }
        viewModelScope.launch(Dispatchers.IO) {
            routineSchedulerManager.runWithSyncLock(reconcileAfter = false) {
                prescriptionDao.updatePrescription(
                    record.copy(
                        title = title.trim().ifEmpty { record.title },
                        hospitalName = hospitalName.trim().takeIf { it.isNotEmpty() },
                        prescriptionDateEpochDay = parsedEpochDay,
                        note = note.trim().takeIf { it.isNotEmpty() },
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return true
    }

    fun deletePrescription(record: PrescriptionRecord, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                routineSchedulerManager.runWithSyncLock(reconcileAfter = false) {
                    val files = PrescriptionSnapshotCodec.decodeStringList(record.photoFilesJson)
                    prescriptionDao.deleteByUid(record.uid)
                    photoVault.deletePhotoFiles(files)
                }
            }
            onDeleted()
        }
    }

    suspend fun loadDecryptedBitmap(fileName: String, maxSidePx: Int = 1600): Bitmap? =
        withContext(Dispatchers.IO) {
            val bytes = photoVault.readDecryptedPhotoBytes(fileName) ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxSidePx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
}
