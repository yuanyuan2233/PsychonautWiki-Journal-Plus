package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.map.CloudMapStyleConfig
import com.isaakhanimann.journal.data.map.GeoCoordinate
import com.isaakhanimann.journal.data.map.MapCameraBounds
import com.isaakhanimann.journal.data.map.PharmacyCatalogHintDto
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.data.map.PharmacyQueryFilter
import com.isaakhanimann.journal.data.map.cloud.DefaultCloudMapStyleProvider
import com.isaakhanimann.journal.data.map.local.LocalSqliteDrugMapRepository
import com.isaakhanimann.journal.data.map.local.ShanghaiExampleDataset
import com.isaakhanimann.journal.data.room.v2.SavedPharmacy
import com.isaakhanimann.journal.data.room.v2.SavedPharmacyDao
import com.isaakhanimann.journal.data.room.v2.UserProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DrugMapPharmacyDetailUiState(
    val pharmacy: PharmacyPoiDto,
    val hints: List<PharmacyCatalogHintDto>,
    val isSaved: Boolean,
    val dispensingNoteZh: String? = null,
    val copyGenericNameZh: String,
    val copyApprovalNumber: String? = null
)

data class DrugMapUiState(
    val selectedRegionCode: String = ShanghaiExampleDataset.DEFAULT_REGION_CODE,
    val availableRegions: List<String> = listOf(ShanghaiExampleDataset.DEFAULT_REGION_CODE),
    val isPureOfflineEnabled: Boolean = true,
    val hasInstalledRegionPack: Boolean = false,
    val isShowcaseModeActive: Boolean = true,
    val showCityGuideCard: Boolean = true,
    val isListViewMode: Boolean = false,
    val query: String = "",
    val conceptIdFilter: String? = null,
    val medicalInsuranceOnly: Boolean = false,
    val open24hOnly: Boolean = false,
    val styleConfig: CloudMapStyleConfig = CloudMapStyleConfig(
        styleId = DefaultCloudMapStyleProvider.STYLE_ID_LIGHT,
        styleUrl = null,
        styleJsonFallback = DefaultCloudMapStyleProvider.FALLBACK_LIGHT_STYLE_JSON
    ),
    val cameraBounds: MapCameraBounds? = ShanghaiExampleDataset.SHANGHAI_DEFAULT_BOUNDS,
    val focusCoordinate: GeoCoordinate? = null,
    val pharmacies: List<PharmacyPoiDto> = emptyList(),
    val savedPharmacyIds: Set<String> = emptySet(),
    val selectedDetail: DrugMapPharmacyDetailUiState? = null,
    val statusBannerMessage: String? = null,
    val isDownloadingCityPack: Boolean = false
)

@HiltViewModel
class DrugMapViewModel @Inject constructor(
    private val styleProvider: DefaultCloudMapStyleProvider,
    private val repository: LocalSqliteDrugMapRepository,
    private val dataPackManager: DataPackManager,
    private val savedPharmacyDao: SavedPharmacyDao,
    private val catalogReader: ClinicalDrugCatalogReader
) : ViewModel() {

    private val _uiState = MutableStateFlow(DrugMapUiState())
    val uiState: StateFlow<DrugMapUiState> = _uiState.asStateFlow()

    private var initializedFromArgs = false
    private var lastDarkTheme = false

    init {
        viewModelScope.launch {
            dataPackManager.isPureOfflineEnabledFlow.collectLatest { pureOffline ->
                _uiState.update { it.copy(isPureOfflineEnabled = pureOffline) }
                refreshStyle(lastDarkTheme)
            }
        }
        viewModelScope.launch {
            repository.availableRegionsFlow.collectLatest { regions ->
                _uiState.update {
                    it.copy(availableRegions = regions.ifEmpty { listOf(ShanghaiExampleDataset.DEFAULT_REGION_CODE) })
                }
            }
        }
        viewModelScope.launch {
            savedPharmacyDao.getSavedPharmaciesFlow(UserProfile.DEFAULT_PROFILE_ID).collectLatest { saved ->
                val savedIds = saved.map { it.pharmacyId }.toSet()
                _uiState.update { state ->
                    val updatedDetail = state.selectedDetail?.let { detail ->
                        detail.copy(isSaved = detail.pharmacy.pharmacyId in savedIds)
                    }
                    state.copy(savedPharmacyIds = savedIds, selectedDetail = updatedDetail)
                }
            }
        }
    }

    fun initialize(initialConceptId: String?, initialQuery: String?, isDarkTheme: Boolean) {
        lastDarkTheme = isDarkTheme
        if (!initializedFromArgs) {
            initializedFromArgs = true
            _uiState.update {
                it.copy(
                    conceptIdFilter = initialConceptId?.trim()?.takeIf { c -> c.isNotEmpty() },
                    query = initialQuery?.trim().orEmpty()
                )
            }
        }
        viewModelScope.launch {
            refreshStyle(isDarkTheme)
            refreshPharmacies()
        }
    }

    fun onDarkThemeChanged(isDarkTheme: Boolean) {
        if (lastDarkTheme == isDarkTheme) return
        lastDarkTheme = isDarkTheme
        viewModelScope.launch {
            refreshStyle(isDarkTheme)
        }
    }

    fun onQueryChanged(query: String) {
        _uiState.update { it.copy(query = query) }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onClearConceptFilter() {
        _uiState.update { it.copy(conceptIdFilter = null) }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onToggleMedicalInsuranceOnly() {
        _uiState.update { it.copy(medicalInsuranceOnly = !it.medicalInsuranceOnly) }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onToggleOpen24hOnly() {
        _uiState.update { it.copy(open24hOnly = !it.open24hOnly) }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onToggleViewMode() {
        _uiState.update { it.copy(isListViewMode = !it.isListViewMode) }
    }

    fun onSelectRegion(regionCode: String) {
        _uiState.update {
            it.copy(
                selectedRegionCode = regionCode,
                showCityGuideCard = false,
                focusCoordinate = null
            )
        }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onUseShanghaiShowcase() {
        _uiState.update {
            it.copy(
                selectedRegionCode = ShanghaiExampleDataset.DEFAULT_REGION_CODE,
                isShowcaseModeActive = true,
                showCityGuideCard = false,
                focusCoordinate = null,
                statusBannerMessage = null
            )
        }
        viewModelScope.launch { refreshPharmacies() }
    }

    fun onTriggerDownloadCityPack() {
        val state = _uiState.value
        if (state.isPureOfflineEnabled) {
            _uiState.update {
                it.copy(statusBannerMessage = "纯离线模式已开启，已硬阻断云端城市包下载。")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isDownloadingCityPack = true, statusBannerMessage = null) }
            val packId = "region-${state.selectedRegionCode}"
            val result = dataPackManager.installOrUpdatePack(packId)
            val message = when (result) {
                is DataPackSyncResult.Success -> "城市分片包已更新（版本 ${result.manifestVersion}）"
                DataPackSyncResult.SkippedPureOffline -> "纯离线模式已开启，已跳过云端拉包。"
                is DataPackSyncResult.Failure -> "城市包同步失败：${result.reason}"
            }
            _uiState.update {
                it.copy(
                    isDownloadingCityPack = false,
                    showCityGuideCard = false,
                    statusBannerMessage = message
                )
            }
            refreshPharmacies()
        }
    }

    fun onPerformCoarseLocation(context: Context) {
        viewModelScope.launch {
            when (val result = LocationLookupHelper.fetchSingleCoarseLocation(context)) {
                is CoarseLocationResult.Success -> {
                    _uiState.update {
                        it.copy(
                            focusCoordinate = result.coordinate,
                            showCityGuideCard = false,
                            statusBannerMessage = "已定位到当前粗略位置（${"%.4f".format(result.coordinate.latitude)}, ${"%.4f".format(result.coordinate.longitude)}）"
                        )
                    }
                }
                CoarseLocationResult.PermissionDenied -> {
                    _uiState.update {
                        it.copy(statusBannerMessage = "未授予粗略定位权限，已保持上海市默认视野。")
                    }
                }
                CoarseLocationResult.HardwareOrProviderUnavailable -> {
                    _uiState.update {
                        it.copy(statusBannerMessage = "设备未开启定位或无可用定位硬件，已降级保持上海市例图视野。")
                    }
                }
                is CoarseLocationResult.Failed -> {
                    _uiState.update { it.copy(statusBannerMessage = result.reason) }
                }
            }
        }
    }

    fun onDismissStatusMessage() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    fun onSelectPharmacy(pharmacy: PharmacyPoiDto) {
        viewModelScope.launch {
            val dbHints = repository.getCatalogHintsForPharmacy(pharmacy.pharmacyId)
            val hints = if (dbHints.isNotEmpty()) {
                dbHints
            } else {
                ShanghaiExampleDataset.CONFIRMED_CATALOG_HINTS[pharmacy.pharmacyId].orEmpty()
            }
            val primaryConceptId = _uiState.value.conceptIdFilter
                ?: hints.firstOrNull()?.conceptId
                ?: ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID
            val detail = runCatching { catalogReader.getConceptDetail(primaryConceptId) }.getOrNull()
            val copyGeneric = detail?.concept?.genericNameZh
                ?: _uiState.value.query.trim().takeIf { it.isNotEmpty() }
                ?: ShanghaiExampleDataset.MIDAZOLAM_GENERIC_NAME_ZH
            val copyApproval = detail?.variants?.firstOrNull { !it.approvalNumber.isNullOrBlank() }?.approvalNumber
                ?: if (primaryConceptId == ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID) {
                    ShanghaiExampleDataset.MIDAZOLAM_APPROVAL_NUMBER
                } else {
                    null
                }
            _uiState.update { state ->
                state.copy(
                    focusCoordinate = pharmacy.coordinate,
                    selectedDetail = DrugMapPharmacyDetailUiState(
                        pharmacy = pharmacy,
                        hints = hints,
                        isSaved = pharmacy.pharmacyId in state.savedPharmacyIds,
                        dispensingNoteZh = ShanghaiExampleDataset.HOSPITAL_DISPENSING_NOTES_ZH[pharmacy.pharmacyId],
                        copyGenericNameZh = copyGeneric,
                        copyApprovalNumber = copyApproval
                    )
                )
            }
        }
    }

    fun onDismissPharmacyDetail() {
        _uiState.update { it.copy(selectedDetail = null) }
    }

    fun onToggleSaveSelectedPharmacy() {
        val detail = _uiState.value.selectedDetail ?: return
        val poi = detail.pharmacy
        viewModelScope.launch {
            if (detail.isSaved) {
                savedPharmacyDao.deleteSavedPharmacy(
                    profileId = UserProfile.DEFAULT_PROFILE_ID,
                    pharmacyId = poi.pharmacyId
                )
            } else {
                savedPharmacyDao.upsertSavedPharmacy(
                    SavedPharmacy(
                        profileId = UserProfile.DEFAULT_PROFILE_ID,
                        pharmacyId = poi.pharmacyId,
                        regionCode = poi.regionCode,
                        nameSnapshotZh = poi.nameZh,
                        addressSnapshotZh = poi.addressZh,
                        latitude = poi.coordinate.latitude,
                        longitude = poi.coordinate.longitude,
                        coordinateCrs = poi.coordinate.crs.name,
                        isMedicalInsurance = poi.isMedicalInsurance
                    )
                )
            }
        }
    }

    private suspend fun refreshStyle(isDarkTheme: Boolean) {
        val style = styleProvider.getStyleConfig(isDarkTheme)
        _uiState.update { it.copy(styleConfig = style) }
    }

    private suspend fun refreshPharmacies() {
        val state = _uiState.value
        val filter = PharmacyQueryFilter(
            regionCode = state.selectedRegionCode,
            query = state.query.trim().takeIf { it.isNotEmpty() },
            conceptId = state.conceptIdFilter,
            medicalInsuranceOnly = state.medicalInsuranceOnly,
            open24hOnly = state.open24hOnly
        )
        val hasRegionPack = repository.hasInstalledRegionPack(state.selectedRegionCode)
        val sqliteResults = repository.queryPharmacies(filter)
        val bounds = repository.getRegionDefaultBounds(state.selectedRegionCode)
        val useShowcase = !hasRegionPack &&
            state.selectedRegionCode == ShanghaiExampleDataset.DEFAULT_REGION_CODE &&
            state.isShowcaseModeActive
        val finalList = if (sqliteResults.isNotEmpty()) {
            sqliteResults
        } else if (useShowcase) {
            ShanghaiExampleDataset.filterShowcasePois(filter)
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                hasInstalledRegionPack = hasRegionPack,
                cameraBounds = bounds,
                pharmacies = finalList
            )
        }
    }
}
