package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

data class MedicineBoxUiState(
    val overview: MedicineBoxOverview = MedicineBoxOverview(
        allGroups = emptyList(),
        filteredGroups = emptyList(),
        totalCount = 0,
        needsRefillCount = 0,
        expiringOrExpiredCount = 0
    ),
    val selectedFilter: MedicineBoxFilter = MedicineBoxFilter.ALL,
    val searchQuery: String = "",
    val isSearchExpanded: Boolean = false,
    val isCnRegion: Boolean = true,
    val isLoading: Boolean = true
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MedicineBoxViewModel @Inject constructor(
    private val inventoryDao: InventoryDao,
    private val userProfileDao: UserProfileDao,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val replenishmentMemoryEngine: ReplenishmentMemoryEngine,
    private val userPreferences: UserPreferences
) : ViewModel() {

    private val selectedFilterFlow = MutableStateFlow(MedicineBoxFilter.ALL)
    private val searchQueryFlow = MutableStateFlow("")
    private val isSearchExpandedFlow = MutableStateFlow(false)
    private val formulationDetailsCache = MutableStateFlow<Map<String, ClinicalFormulationDetailDto>>(emptyMap())

    private val activeProfileIdFlow: Flow<String> = userProfileDao.getActiveProfilesFlow()
        .map { profiles ->
            profiles.firstOrNull { it.isDefault }?.id
                ?: profiles.firstOrNull()?.id
                ?: UserProfile.DEFAULT_ID
        }
        .distinctUntilChanged()

    private val activeBatchesFlow = activeProfileIdFlow.flatMapLatest { profileId ->
        inventoryDao.getActiveBatchesFlow(profileId)
    }
    private val policiesFlow = activeProfileIdFlow.flatMapLatest { profileId ->
        inventoryDao.getPoliciesFlow(profileId)
    }

    init {
        viewModelScope.launch {
            activeBatchesFlow.collect { batches ->
                preloadFormulationDetails(batches)
            }
        }
    }

    private data class FilterSearchState(
        val filter: MedicineBoxFilter,
        val query: String,
        val isSearchExpanded: Boolean,
        val regionProfile: RegionProfile
    )

    private val uiControlFlow = combine(
        selectedFilterFlow,
        searchQueryFlow,
        isSearchExpandedFlow,
        userPreferences.regionProfileFlow
    ) { filter, query, expanded, region ->
        FilterSearchState(filter, query, expanded, region)
    }

    val uiState: StateFlow<MedicineBoxUiState> = combine(
        activeBatchesFlow,
        policiesFlow,
        formulationDetailsCache,
        uiControlFlow
    ) { batches: List<InventoryBatch>,
        policies: List<InventoryReplenishmentPolicy>,
        detailsMap: Map<String, ClinicalFormulationDetailDto>,
        control: FilterSearchState ->
        val isCn = MedicineBoxGroupKeyResolver.isEffectiveCnRegion(control.regionProfile)
        val preferEnglish = !isCn && !Locale.getDefault().language.equals("zh", ignoreCase = true)
        val overview = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = policies,
            detailsByFormulationId = detailsMap,
            replenishmentEngine = replenishmentMemoryEngine,
            filter = control.filter,
            searchQuery = control.query,
            preferEnglish = preferEnglish
        )
        MedicineBoxUiState(
            overview = overview,
            selectedFilter = control.filter,
            searchQuery = control.query,
            isSearchExpanded = control.isSearchExpanded,
            isCnRegion = isCn,
            isLoading = false
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = MedicineBoxUiState()
        )

    fun selectFilter(filter: MedicineBoxFilter) {
        selectedFilterFlow.value = filter
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun toggleSearchExpanded() {
        val next = !isSearchExpandedFlow.value
        isSearchExpandedFlow.value = next
        if (!next) {
            searchQueryFlow.value = ""
        }
    }

    private suspend fun preloadFormulationDetails(batches: List<InventoryBatch>) {
        val currentCache = formulationDetailsCache.value
        val neededIds = batches
            .mapNotNull { it.formulationId?.takeIf(String::isNotBlank) }
            .distinct()
            .filterNot { currentCache.containsKey(it) }
        if (neededIds.isEmpty()) return

        val fetchedEntries = withContext(Dispatchers.IO) {
            val map = LinkedHashMap<String, ClinicalFormulationDetailDto>(neededIds.size)
            for (id in neededIds) {
                runCatching { catalogReader.getFormulationDetail(id) }.getOrNull()?.let { detail ->
                    map[id] = detail
                }
            }
            map
        }
        if (fetchedEntries.isNotEmpty()) {
            formulationDetailsCache.value = formulationDetailsCache.value + fetchedEntries
        }
    }
}
