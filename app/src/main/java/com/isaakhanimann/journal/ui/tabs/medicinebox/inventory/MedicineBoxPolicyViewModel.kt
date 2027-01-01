package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.memory.ConsumptionRateMode
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

data class PolicyGroupOption(
    val targetKey: String,
    val displayName: String,
    val activeBatchesInitialQty: Double,
    val currentRemainingQty: Double,
    val unit: String,
    val primaryFormulationId: String?
)

data class MedicineBoxPolicyUiState(
    val isLoading: Boolean = true,
    val availableGroups: List<PolicyGroupOption> = emptyList(),
    val existingPolicyId: Long = 0L,
    val existingPolicyUid: String? = null,
    val existingMetaJson: String? = null,
    val targetKey: String = "",
    val displayName: String = "",
    val unit: String = "",
    val primaryFormulationId: String? = null,
    val activeBatchesInitialQty: Double = 0.0,
    val currentRemainingQty: Double = 0.0,
    val baselineMode: StockBaselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
    val targetQtyText: String = "",
    val lowPercentText: String = "20",
    val lowDaysText: String = "7",
    val lookbackDaysText: String = "30",
    val lowAbsQtyText: String = "",
    val expiryWarnDaysText: String = "30",
    val notifyEnabled: Boolean = true,
    val mutedUntil: Long? = null,
    val previewAlert: ReplenishmentAlertDto? = null,
    val validationError: PolicyValidationError? = null,
    val isSaving: Boolean = false,
    val savedSuccessfully: Boolean = false
)

@HiltViewModel
class MedicineBoxPolicyViewModel @Inject constructor(
    private val inventoryDao: InventoryDao,
    private val userProfileDao: UserProfileDao,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val replenishmentMemoryEngine: ReplenishmentMemoryEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(MedicineBoxPolicyUiState())
    val uiState: StateFlow<MedicineBoxPolicyUiState> = _uiState.asStateFlow()

    private var activeProfileId: String = UserProfile.DEFAULT_ID
    private var initializedKey: String? = null
    private var hasInitialized = false

    private suspend fun resolveActiveProfileId(): String = withContext(Dispatchers.IO) {
        val profiles = runCatching { userProfileDao.getActiveProfilesFlow().first() }
            .getOrDefault(emptyList())
        profiles.firstOrNull { it.isDefault }?.id
            ?: profiles.firstOrNull()?.id
            ?: UserProfile.DEFAULT_ID
    }

    fun loadTarget(targetKey: String?) {
        if (hasInitialized && initializedKey == targetKey) return
        hasInitialized = true
        initializedKey = targetKey

        viewModelScope.launch {
            activeProfileId = resolveActiveProfileId()
            val activeBatches = withContext(Dispatchers.IO) {
                runCatching { inventoryDao.getActiveBatchesFlow(activeProfileId).first() }
                    .getOrDefault(emptyList())
            }
            val detailsMap = buildDetailsMap(activeBatches)
            val overview = MedicineBoxAggregator.aggregate(
                batches = activeBatches,
                policies = emptyList(),
                detailsByFormulationId = detailsMap,
                replenishmentEngine = replenishmentMemoryEngine
            )
            val options = overview.allGroups.map { g ->
                PolicyGroupOption(
                    targetKey = g.groupKey,
                    displayName = g.displayName,
                    activeBatchesInitialQty = g.totalInitialQty,
                    currentRemainingQty = g.totalCurrentQty,
                    unit = g.qtyUnit,
                    primaryFormulationId = g.primaryFormulationId
                )
            }
            val resolvedKey = targetKey?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull()?.targetKey
                ?: ""

            _uiState.update { it.copy(availableGroups = options) }
            if (resolvedKey.isNotEmpty()) {
                selectTargetKey(resolvedKey, options)
            } else {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun selectGroup(option: PolicyGroupOption) {
        viewModelScope.launch {
            selectTargetKey(option.targetKey, _uiState.value.availableGroups)
        }
    }

    fun updateBaselineMode(mode: StockBaselineMode) {
        _uiState.update { it.copy(baselineMode = mode, validationError = null).withRefreshedPreview() }
    }

    fun updateTargetQtyText(value: String) {
        _uiState.update { it.copy(targetQtyText = value, validationError = null).withRefreshedPreview() }
    }

    fun updateLowPercentText(value: String) {
        _uiState.update { it.copy(lowPercentText = value, validationError = null).withRefreshedPreview() }
    }

    fun updateLowDaysText(value: String) {
        _uiState.update { it.copy(lowDaysText = value, validationError = null).withRefreshedPreview() }
    }

    fun updateLookbackDaysText(value: String) {
        _uiState.update { it.copy(lookbackDaysText = value, validationError = null).withRefreshedPreview() }
    }

    fun updateLowAbsQtyText(value: String) {
        _uiState.update { it.copy(lowAbsQtyText = value, validationError = null).withRefreshedPreview() }
    }

    fun updateExpiryWarnDaysText(value: String) {
        _uiState.update { it.copy(expiryWarnDaysText = value, validationError = null) }
    }

    fun updateNotifyEnabled(enabled: Boolean) {
        _uiState.update { it.copy(notifyEnabled = enabled).withRefreshedPreview() }
    }

    fun setMuteDurationDays(days: Long?) {
        val mutedUntil = days?.let { Instant.now().plus(Duration.ofDays(it)).toEpochMilli() }
        _uiState.update { it.copy(mutedUntil = mutedUntil).withRefreshedPreview() }
    }

    fun savePolicy() {
        val state = _uiState.value
        if (state.isSaving) return
        val result = InventoryFormValidators.validatePolicyForm(
            existingId = state.existingPolicyId,
            existingUid = state.existingPolicyUid,
            profileId = activeProfileId,
            targetScope = ReplenishScope.GROUP,
            targetKey = state.targetKey,
            baselineMode = state.baselineMode,
            targetQtyText = state.targetQtyText,
            lowPercentText = state.lowPercentText,
            lowDaysText = state.lowDaysText,
            lookbackDaysText = state.lookbackDaysText,
            lowAbsQtyText = state.lowAbsQtyText,
            expiryWarnDaysText = state.expiryWarnDaysText,
            notifyEnabled = state.notifyEnabled,
            mutedUntil = state.mutedUntil,
            existingMetaJson = state.existingMetaJson
        )
        if (result.error != null || result.policy == null) {
            _uiState.update { it.copy(validationError = result.error) }
            return
        }

        _uiState.update { it.copy(isSaving = true, validationError = null) }
        viewModelScope.launch {
            var saved = false
            try {
                withContext(Dispatchers.IO) {
                    inventoryDao.upsertPolicy(result.policy)
                }
                saved = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                saved = false
            } finally {
                _uiState.update { it.copy(isSaving = false, savedSuccessfully = saved) }
            }
        }
    }

    private suspend fun selectTargetKey(
        targetKey: String,
        options: List<PolicyGroupOption>
    ) {
        val existing = withContext(Dispatchers.IO) {
            runCatching {
                inventoryDao.getPolicy(
                    profileId = activeProfileId,
                    scope = ReplenishScope.GROUP,
                    targetKey = targetKey
                )
            }.getOrNull()
        }
        val groupOption = options.firstOrNull { it.targetKey == targetKey }
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                existingPolicyId = existing?.id ?: 0L,
                existingPolicyUid = existing?.uid,
                existingMetaJson = existing?.metaJson,
                targetKey = targetKey,
                displayName = groupOption?.displayName ?: targetKey,
                unit = groupOption?.unit.orEmpty(),
                primaryFormulationId = groupOption?.primaryFormulationId,
                activeBatchesInitialQty = groupOption?.activeBatchesInitialQty ?: 0.0,
                currentRemainingQty = groupOption?.currentRemainingQty ?: 0.0,
                baselineMode = existing?.baselineMode ?: StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                targetQtyText = existing?.targetQty
                    ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                    .orEmpty(),
                lowPercentText = MedicineBoxMassFormatter.formatQuantity(existing?.lowPercent ?: 20.0),
                lowDaysText = (existing?.lowDays ?: 7).toString(),
                lookbackDaysText = (existing?.lookbackDays ?: 30).toString(),
                lowAbsQtyText = existing?.lowAbsQty
                    ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                    .orEmpty(),
                expiryWarnDaysText = (existing?.expiryWarnDays ?: 30).toString(),
                notifyEnabled = existing?.notifyEnabled ?: true,
                mutedUntil = existing?.mutedUntil,
                validationError = null
            ).withRefreshedPreview()
        }
    }

    private fun MedicineBoxPolicyUiState.withRefreshedPreview(): MedicineBoxPolicyUiState {
        if (targetKey.isBlank()) return copy(previewAlert = null)
        val parsedLowPct = lowPercentText.trim().toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 20.0
        val parsedLowDays = lowDaysText.trim().toIntOrNull()?.coerceIn(0, 365) ?: 7
        val parsedLookback = lookbackDaysText.trim().toIntOrNull()?.coerceIn(1, 365) ?: 30
        val parsedTargetQty = targetQtyText.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
        val input = ReplenishmentEvaluationInput(
            profileId = activeProfileId,
            scope = ReplenishScope.GROUP,
            targetKey = targetKey,
            displayName = displayName.ifBlank { targetKey },
            formulationId = primaryFormulationId,
            unit = unit,
            baselineMode = baselineMode,
            activeBatchesInitialQty = activeBatchesInitialQty,
            userTargetStockQty = if (baselineMode == StockBaselineMode.USER_TARGET_STOCK) parsedTargetQty else null,
            currentRemainingQty = currentRemainingQty,
            lowThresholdRatio = parsedLowPct / 100.0,
            leadTimeDays = parsedLowDays,
            rateMode = ConsumptionRateMode.AUTO_HYBRID,
            recentPrnWindowDays = parsedLookback,
            snoozedUntilEpochMillis = mutedUntil
        )
        val rawPreview = replenishmentMemoryEngine.evaluateSingle(input, Instant.now())
        val preview = if (!notifyEnabled) {
            rawPreview.copy(alertLevel = com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel.OK)
        } else {
            rawPreview
        }
        return copy(previewAlert = preview)
    }

    private suspend fun buildDetailsMap(
        batches: List<InventoryBatch>
    ): Map<String, ClinicalFormulationDetailDto> {
        val ids = batches.mapNotNull { it.formulationId?.takeIf(String::isNotBlank) }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            val map = LinkedHashMap<String, ClinicalFormulationDetailDto>()
            for (id in ids) {
                runCatching { catalogReader.getFormulationDetail(id) }.getOrNull()?.let { map[id] = it }
            }
            map
        }
    }
}
