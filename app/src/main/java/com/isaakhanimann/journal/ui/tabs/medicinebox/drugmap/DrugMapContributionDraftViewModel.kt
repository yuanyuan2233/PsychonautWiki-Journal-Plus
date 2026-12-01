package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.map.local.LocalSqliteDrugMapRepository
import com.isaakhanimann.journal.data.map.local.ShanghaiExampleDataset
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutboxDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DrugMapContributionUiState(
    val contributionType: DrugMapContributionType = DrugMapContributionType.PHARMACY_STOCK_SIGHTING,
    val regionCode: String = ShanghaiExampleDataset.DEFAULT_REGION_CODE,
    val pharmacyId: String = "",
    val pharmacyNameZh: String = "",
    val conceptId: String = "",
    val genericNameZh: String = "",
    val approvalNumber: String = "",
    val specLabelZh: String = "",
    val availabilityTag: AvailabilitySightingTag = AvailabilitySightingTag.IN_STOCK,
    val noteZh: String = "",
    val isPureOfflineEnabled: Boolean = true,
    val outboxCount: Int = 0,
    val lastSavedDraft: AnonymousContributionOutbox? = null,
    val validationError: String? = null
)

@HiltViewModel
class DrugMapContributionDraftViewModel @Inject constructor(
    private val repository: LocalSqliteDrugMapRepository,
    private val dataPackManager: DataPackManager,
    private val outboxDao: AnonymousContributionOutboxDao
) : ViewModel() {

    private val _uiState = MutableStateFlow(DrugMapContributionUiState())
    val uiState: StateFlow<DrugMapContributionUiState> = _uiState.asStateFlow()

    private var prefilled = false

    init {
        viewModelScope.launch {
            dataPackManager.isPureOfflineEnabledFlow.collectLatest { pureOffline ->
                _uiState.update { it.copy(isPureOfflineEnabled = pureOffline) }
            }
        }
        viewModelScope.launch {
            outboxDao.getAllOutboxItemsFlow().collectLatest { items ->
                _uiState.update { it.copy(outboxCount = items.size) }
            }
        }
    }

    fun initialize(pharmacyId: String?, conceptId: String?) {
        if (prefilled) return
        prefilled = true
        val cleanPharmacyId = pharmacyId?.trim().orEmpty()
        val cleanConceptId = conceptId?.trim().orEmpty()
        viewModelScope.launch {
            val poi = if (cleanPharmacyId.isNotEmpty()) {
                repository.getPharmacyById(cleanPharmacyId)
                    ?: ShanghaiExampleDataset.CONFIRMED_HOSPITALS.firstOrNull { it.pharmacyId == cleanPharmacyId }
            } else {
                null
            }
            val defaultGenericName = if (cleanConceptId == ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID) {
                ShanghaiExampleDataset.MIDAZOLAM_GENERIC_NAME_ZH
            } else {
                ""
            }
            _uiState.update {
                it.copy(
                    pharmacyId = cleanPharmacyId,
                    pharmacyNameZh = poi?.nameZh.orEmpty(),
                    regionCode = poi?.regionCode ?: ShanghaiExampleDataset.DEFAULT_REGION_CODE,
                    conceptId = cleanConceptId,
                    genericNameZh = defaultGenericName
                )
            }
        }
    }

    fun onTypeChanged(type: DrugMapContributionType) {
        _uiState.update { it.copy(contributionType = type, validationError = null) }
    }

    fun onPharmacyNameChanged(value: String) {
        _uiState.update { it.copy(pharmacyNameZh = value, validationError = null) }
    }

    fun onGenericNameChanged(value: String) {
        _uiState.update { it.copy(genericNameZh = value, validationError = null) }
    }

    fun onApprovalNumberChanged(value: String) {
        _uiState.update { it.copy(approvalNumber = value, validationError = null) }
    }

    fun onSpecLabelChanged(value: String) {
        _uiState.update { it.copy(specLabelZh = value, validationError = null) }
    }

    fun onAvailabilityTagChanged(tag: AvailabilitySightingTag) {
        _uiState.update { it.copy(availabilityTag = tag) }
    }

    fun onNoteChanged(value: String) {
        _uiState.update { it.copy(noteZh = value, validationError = null) }
    }

    fun onSubmit(saveAsDraftOnly: Boolean) {
        val current = _uiState.value
        val hasTarget = current.pharmacyId.isNotBlank() ||
            current.pharmacyNameZh.isNotBlank() ||
            current.genericNameZh.isNotBlank() ||
            current.specLabelZh.isNotBlank()
        if (!hasTarget) {
            _uiState.update { it.copy(validationError = "请至少填写机构名称或药品通用名/规格。") }
            return
        }

        viewModelScope.launch {
            val draft = DrugMapContributionSanitizer.buildSanitizedOutboxDraft(
                input = DrugMapContributionFormInput(
                    contributionType = current.contributionType,
                    regionCode = current.regionCode,
                    pharmacyId = current.pharmacyId.takeIf { it.isNotBlank() },
                    pharmacyNameZh = current.pharmacyNameZh.takeIf { it.isNotBlank() },
                    conceptId = current.conceptId.takeIf { it.isNotBlank() },
                    genericNameZh = current.genericNameZh.takeIf { it.isNotBlank() },
                    approvalNumber = current.approvalNumber.takeIf { it.isNotBlank() },
                    specLabelZh = current.specLabelZh.takeIf { it.isNotBlank() },
                    availabilityTag = current.availabilityTag,
                    noteZh = current.noteZh.takeIf { it.isNotBlank() },
                    saveAsDraftOnly = saveAsDraftOnly
                ),
                isPureOfflineEnabled = current.isPureOfflineEnabled
            )
            outboxDao.upsert(draft)
            _uiState.update { it.copy(lastSavedDraft = draft, validationError = null) }
        }
    }
}
