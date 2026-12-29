package com.isaakhanimann.journal.ui.tabs.medicinebox.prescription

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import dagger.hilt.android.qualifiers.ApplicationContext
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.InboundBatchRequest
import com.isaakhanimann.journal.data.coordinator.InboundPrescriptionItemRequest
import com.isaakhanimann.journal.data.coordinator.InboundPrescriptionRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.ocr.DrugBoxTextBlock
import com.isaakhanimann.journal.data.ocr.OfflineOcrEngine
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import com.isaakhanimann.journal.data.ocr.PrescriptionParsedItem
import com.isaakhanimann.journal.data.ocr.PrescriptionTextParser
import com.isaakhanimann.journal.data.ocr.PrescriptionTimeSlotHint
import com.isaakhanimann.journal.data.prescription.PrescriptionPhotoVault
import com.isaakhanimann.journal.data.prescription.PrescriptionSnapshotCodec
import com.isaakhanimann.journal.data.prescription.SavedPrescriptionItemSnapshot
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionDao
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.BatchOcrSnapshot
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.FormulationCandidate
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.InventoryFormValidators
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxDateFormatter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupKeyResolver
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxMassFormatter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSelfLearningMatcher
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSnapshotCodec
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class CapturedPrescriptionPage(
    val pageId: String = UUID.randomUUID().toString(),
    val frame: OfflineOcrFrameInput,
    val blocks: List<DrugBoxTextBlock> = emptyList()
)

sealed interface PackConversionHint {
    data class Exact(val perBox: String, val unit: String, val boxes: String) : PackConversionHint
    data class Inferred(val boxes: String, val perBox: String, val unit: String) : PackConversionHint
}

data class PrescriptionUiError(
    @StringRes val messageRes: Int,
    val arg: String? = null,
    val useUnnamedArgFallback: Boolean = false
)

data class PrescriptionDraftItemUi(
    val localId: String = UUID.randomUUID().toString(),
    val isSelected: Boolean = true,
    val drugNameInput: String = "",
    val brandName: String? = null,
    val l2Candidates: List<FormulationCandidate> = emptyList(),
    val selectedFormulation: ClinicalFormulationDto? = null,
    val selectedFormulationDetail: ClinicalFormulationDetailDto? = null,
    val selectedVariantId: String? = null,
    val releaseMechanism: ReleaseMechanism? = null,
    val strengthPerUnitInput: String = "",
    val strengthUnitInput: String = "mg",
    val quantityInput: String = "",
    val qtyUnitInput: String = UnitAndProfileLocalization.localizeUnit("tablet", isZh = true),
    val packSizePerBox: Double? = null,
    val packCount: Double? = null,
    val packConversionHint: PackConversionHint? = null,
    val needsReview: Boolean = false,
    val sigTextInput: String = "",
    val dailyQtyInput: String = "",
    val suggestedTimeSlots: List<PrescriptionTimeSlotHint> = emptyList(),
    val hasExistingRoutine: Boolean = false,
    val createRoutineSchedule: Boolean = false
) {
    fun formattedTotalMass(): String? {
        val qty = quantityInput.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val strength = strengthPerUnitInput.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val converted = MedicineBoxMassFormatter.toBaseUnit(strength, strengthUnitInput) ?: return null
        return MedicineBoxMassFormatter.formatBaseAmount(qty * converted.first, converted.second)
    }

    fun isValidForInbound(): Boolean {
        val hasName = selectedFormulation != null || selectedFormulationDetail != null || drugNameInput.trim().isNotEmpty()
        val qty = quantityInput.trim().toDoubleOrNull()
        val hasQty = qty != null && qty.isFinite() && qty > 0.0
        val hasUnit = qtyUnitInput.trim().isNotEmpty()
        return hasName && hasQty && hasUnit
    }
}

data class PrescriptionInboundUiState(
    val sourcePrescriptionUid: String? = null,
    val isRefillMode: Boolean = false,
    val isCnRegion: Boolean = true,
    val isOcrModelReady: Boolean = false,
    val isRecognizing: Boolean = false,
    val pages: List<CapturedPrescriptionPage> = emptyList(),
    val titleInput: String = "",
    val hospitalNameInput: String = "",
    val dateInput: String = "",
    val noteInput: String = "",
    val isFavorite: Boolean = false,
    val contentFingerprint: String? = null,
    val duplicateWarningLabel: String? = null,
    val hasAttemptedRecognize: Boolean = false,
    val items: List<PrescriptionDraftItemUi> = emptyList(),
    val error: PrescriptionUiError? = null,
    val isSubmitting: Boolean = false,
    val submittedSuccessfully: Boolean = false,
    val submittedSummary: String? = null
) {
    val selectedValidItemsCount: Int
        get() = items.count { it.isSelected && it.isValidForInbound() }
}

@HiltViewModel
class PrescriptionInboundViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val offlineOcrEngine: OfflineOcrEngine,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val inventoryDao: InventoryDao,
    private val routineDao: RoutineDao,
    private val prescriptionDao: PrescriptionDao,
    private val photoVault: PrescriptionPhotoVault,
    private val coordinator: MedicationActionCoordinator,
    private val userPreferences: UserPreferences
) : ViewModel() {

    private val _uiState = MutableStateFlow(PrescriptionInboundUiState())
    val uiState: StateFlow<PrescriptionInboundUiState> = _uiState.asStateFlow()

    private var initialSourceHandled = false
    private var recognizeJob: Job? = null
    private val searchJobsByItemId = LinkedHashMap<String, Job>()
    private val submitInProgress = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            val ready = runCatching { offlineOcrEngine.isModelReady() }.getOrDefault(false)
            _uiState.update { it.copy(isOcrModelReady = ready) }
        }
        viewModelScope.launch {
            userPreferences.regionProfileFlow.collect { profile ->
                val isCn = MedicineBoxGroupKeyResolver.isEffectiveCnRegion(profile)
                _uiState.update { it.copy(isCnRegion = isCn) }
            }
        }
    }

    fun initFromSourcePrescription(sourcePrescriptionUid: String?) {
        if (initialSourceHandled) return
        initialSourceHandled = true
        val uid = sourcePrescriptionUid?.trim()?.takeIf { it.isNotEmpty() } ?: return

        viewModelScope.launch {
            val record = withContext(Dispatchers.IO) {
                runCatching { prescriptionDao.getPrescriptionByUid(uid) }.getOrNull()
            } ?: return@launch

            val savedItems = PrescriptionSnapshotCodec.decodeItems(record.itemsSnapshotJson)
            val enabledSchedules = withContext(Dispatchers.IO) {
                runCatching { routineDao.getEnabledSchedules() }.getOrDefault(emptyList())
                    .filter { it.profileId == UserProfile.DEFAULT_ID }
            }

            val draftItems = savedItems.map { saved ->
                val detail = saved.formulationId?.let { fId ->
                    withContext(Dispatchers.IO) {
                        runCatching { catalogReader.getFormulationDetail(fId) }.getOrNull()
                    }
                }
                val hasRoutine = hasActiveRoutineFor(
                    schedules = enabledSchedules,
                    formulationId = saved.formulationId,
                    drugName = saved.drugName
                )
                PrescriptionDraftItemUi(
                    isSelected = true,
                    drugNameInput = saved.drugName,
                    brandName = saved.brandName,
                    selectedFormulation = detail?.formulation,
                    selectedFormulationDetail = detail,
                    selectedVariantId = saved.variantId,
                    releaseMechanism = saved.releaseMechanism ?: detail?.formulation?.releaseMechanism,
                    strengthPerUnitInput = saved.strengthPerUnit
                        ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                        .orEmpty(),
                    strengthUnitInput = saved.strengthUnit ?: "mg",
                    quantityInput = MedicineBoxMassFormatter.formatQuantity(saved.totalQty),
                    qtyUnitInput = saved.qtyUnit.ifBlank {
                        if (_uiState.value.isCnRegion) UnitAndProfileLocalization.localizeUnit("tablet", isZh = true) else "tablets"
                    },
                    packSizePerBox = saved.packSizePerBox,
                    packCount = saved.packCount,
                    needsReview = false,
                    sigTextInput = saved.sigText.orEmpty(),
                    dailyQtyInput = saved.prescribedDailyQty
                        ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                        .orEmpty(),
                    suggestedTimeSlots = saved.suggestedTimeSlots,
                    hasExistingRoutine = hasRoutine,
                    createRoutineSchedule = false
                )
            }

            val dateText = record.prescriptionDateEpochDay?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty()
            _uiState.update {
                it.copy(
                    sourcePrescriptionUid = record.uid,
                    isRefillMode = true,
                    titleInput = record.title,
                    hospitalNameInput = record.hospitalName.orEmpty(),
                    dateInput = dateText,
                    noteInput = record.note.orEmpty(),
                    isFavorite = record.isFavorite,
                    items = draftItems,
                    error = null
                )
            }
        }
    }

    fun onPageCaptured(frame: OfflineOcrFrameInput) {
        if (frame.imageBytes.isEmpty()) return
        val newPage = CapturedPrescriptionPage(frame = frame)
        val updatedPages = _uiState.value.pages + newPage
        _uiState.update { it.copy(pages = updatedPages, error = null) }
        recognizePages(updatedPages)
    }

    fun removePage(pageId: String) {
        val remaining = _uiState.value.pages.filterNot { it.pageId == pageId }
        _uiState.update { it.copy(pages = remaining, error = null) }
        if (remaining.isEmpty()) {
            recognizeJob?.cancel()
            _uiState.update {
                it.copy(
                    isRecognizing = false,
                    hasAttemptedRecognize = false,
                    duplicateWarningLabel = null,
                    contentFingerprint = null,
                    items = emptyList()
                )
            }
        } else {
            reparseExistingPages(remaining)
        }
    }

    fun reparseAllPages() {
        val currentPages = _uiState.value.pages
        if (currentPages.isNotEmpty()) {
            recognizePages(currentPages, forceReocrAll = true)
        }
    }

    private fun recognizePages(
        pages: List<CapturedPrescriptionPage>,
        forceReocrAll: Boolean = false
    ) {
        recognizeJob?.cancel()
        recognizeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRecognizing = true,
                    error = null
                )
            }
            try {
                val processedPages = pages.map { page ->
                    if (!forceReocrAll && page.blocks.isNotEmpty()) {
                        page
                    } else {
                        val blocks = withContext(Dispatchers.Default) {
                            runCatching { offlineOcrEngine.recognizeTextBlocks(page.frame) }
                                .getOrDefault(emptyList())
                        }
                        page.copy(blocks = blocks)
                    }
                }
                _uiState.update { it.copy(pages = processedPages) }
                parseAndEnrichPages(processedPages)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isRecognizing = false,
                        hasAttemptedRecognize = true,
                        error = PrescriptionUiError(R.string.prescription_err_recognize_failed)
                    )
                }
            } finally {
                _uiState.update { it.copy(isRecognizing = false) }
            }
        }
    }

    private fun reparseExistingPages(pages: List<CapturedPrescriptionPage>) {
        recognizeJob?.cancel()
        recognizeJob = viewModelScope.launch {
            _uiState.update { it.copy(isRecognizing = true) }
            try {
                parseAndEnrichPages(pages)
            } finally {
                _uiState.update { it.copy(isRecognizing = false) }
            }
        }
    }

    private suspend fun parseAndEnrichPages(pages: List<CapturedPrescriptionPage>) {
        val document = withContext(Dispatchers.Default) {
            PrescriptionTextParser.parsePages(pages.map { it.blocks })
        }

        val allBatches = withContext(Dispatchers.IO) {
            runCatching { inventoryDao.getAllBatches() }.getOrDefault(emptyList())
        }
        val enabledSchedules = withContext(Dispatchers.IO) {
            runCatching { routineDao.getEnabledSchedules() }.getOrDefault(emptyList())
                .filter { it.profileId == UserProfile.DEFAULT_ID }
        }
        val duplicateRecord = if (document.contentFingerprint.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    prescriptionDao.findByFingerprint(
                        profileId = UserProfile.DEFAULT_ID,
                        fingerprint = document.contentFingerprint
                    ).firstOrNull()
                }.getOrNull()
            }
        } else {
            null
        }

        val enrichedItems = document.items.map { parsed ->
            enrichParsedItem(
                parsed = parsed,
                allHistoricalBatches = allBatches,
                enabledSchedules = enabledSchedules
            )
        }

        val defaultTitle = buildDefaultTitle(
            hospital = document.hospitalName,
            dateEpochDay = document.prescriptionDateEpochDay,
            items = enrichedItems
        )

        _uiState.update { state ->
            val resolvedDate = document.prescriptionDateEpochDay
                ?.let { LocalDate.ofEpochDay(it).toString() }
                ?: state.dateInput
            state.copy(
                hasAttemptedRecognize = true,
                titleInput = state.titleInput.ifBlank { defaultTitle },
                hospitalNameInput = document.hospitalName ?: state.hospitalNameInput,
                dateInput = resolvedDate,
                contentFingerprint = document.contentFingerprint.takeIf { it.isNotBlank() },
                duplicateWarningLabel = duplicateRecord?.let {
                    "${it.title} · ${MedicineBoxDateFormatter.formatEpochMillisDate(it.createdAt)}"
                },
                items = enrichedItems
            )
        }
    }

    private suspend fun enrichParsedItem(
        parsed: PrescriptionParsedItem,
        allHistoricalBatches: List<InventoryBatch>,
        enabledSchedules: List<MedicationSchedule>
    ): PrescriptionDraftItemUi {
        val matchResult = withContext(Dispatchers.IO) {
            MedicineBoxSelfLearningMatcher.matchThreeTiers(
                allHistoricalBatches = allHistoricalBatches,
                catalogReader = catalogReader,
                drugNameQuery = parsed.drugName,
                preferredReleaseMechanism = parsed.releaseMechanism,
                maxCandidates = 3
            )
        }

        val topCandidate = matchResult.l2Candidates.firstOrNull()
        val chosenFormulation = topCandidate?.formulation
        val chosenDetail = chosenFormulation?.let { frm ->
            withContext(Dispatchers.IO) {
                runCatching { catalogReader.getFormulationDetail(frm.formulationId) }.getOrNull()
            }
        }

        val preferEn = !_uiState.value.isCnRegion &&
            !Locale.getDefault().language.equals("zh", ignoreCase = true)
        val displayDrugName = chosenFormulation?.let { frm ->
            if (preferEn) frm.genericNameEn?.takeIf { it.isNotBlank() } ?: frm.genericNameZh
            else frm.genericNameZh
        } ?: parsed.drugName

        var strengthVal = parsed.strengthPerUnit
        var strengthUnit = parsed.strengthUnit ?: "mg"
        var totalQty = parsed.totalQuantity
        var qtyUnit = parsed.quantityUnit
        var packSize = parsed.packSizePerBox
        val packCount = parsed.packCount
        var needsReview = parsed.needsPackSizeReview
        var packConversionHint: PackConversionHint? = null

        // 若处方写明如“15片/盒 × 2盒 = 30片”，展示换算过程提示
        if (packSize != null && packCount != null && totalQty != null && !needsReview) {
            packConversionHint = PackConversionHint.Exact(
                perBox = MedicineBoxMassFormatter.formatQuantity(packSize),
                unit = qtyUnit,
                boxes = MedicineBoxMassFormatter.formatQuantity(packCount)
            )
        }

        // 兜底：若处方仅写出盒数但缺每盒片数，尝试匹配变体包装或本机同制剂历史批次规格
        if (needsReview && packCount != null && packSize == null) {
            val variantPack = findMatchingVariantPack(
                detail = chosenDetail,
                strengthVal = strengthVal,
                strengthUnit = strengthUnit
            )
            val historicalPack = findHistoricalPackFallback(
                batches = allHistoricalBatches,
                formulationId = chosenFormulation?.formulationId,
                drugName = parsed.drugName
            )
            val fallbackPerBox = variantPack?.first ?: historicalPack?.first
            val fallbackUnit = variantPack?.second ?: historicalPack?.second
            if (fallbackPerBox != null && fallbackPerBox > 0.0 && !fallbackUnit.isNullOrBlank()) {
                packSize = fallbackPerBox
                totalQty = packCount * fallbackPerBox
                qtyUnit = fallbackUnit
                packConversionHint = PackConversionHint.Inferred(
                    boxes = MedicineBoxMassFormatter.formatQuantity(packCount),
                    perBox = MedicineBoxMassFormatter.formatQuantity(fallbackPerBox),
                    unit = fallbackUnit
                )
            }
        }

        // 若规格缺失，尝试从 L2 单一成分制剂回填含量
        if (strengthVal == null && chosenDetail != null && !chosenDetail.formulation.isCompound && chosenDetail.components.size == 1) {
            val comp = chosenDetail.components.first()
            if (comp.strengthValue != null && comp.strengthValue > 0.0 && !comp.strengthUnit.isNullOrBlank()) {
                strengthVal = comp.strengthValue
                strengthUnit = comp.strengthUnit
            }
        }

        val hasRoutine = hasActiveRoutineFor(
            schedules = enabledSchedules,
            formulationId = chosenFormulation?.formulationId,
            drugName = displayDrugName
        )

        return PrescriptionDraftItemUi(
            isSelected = true,
            drugNameInput = displayDrugName,
            brandName = parsed.brandName,
            l2Candidates = matchResult.l2Candidates,
            selectedFormulation = chosenFormulation,
            selectedFormulationDetail = chosenDetail,
            releaseMechanism = parsed.releaseMechanism ?: chosenFormulation?.releaseMechanism,
            strengthPerUnitInput = strengthVal?.let { MedicineBoxMassFormatter.formatQuantity(it) }.orEmpty(),
            strengthUnitInput = strengthUnit,
            quantityInput = totalQty?.let { MedicineBoxMassFormatter.formatQuantity(it) }.orEmpty(),
            qtyUnitInput = qtyUnit,
            packSizePerBox = packSize,
            packCount = packCount,
            packConversionHint = packConversionHint,
            needsReview = needsReview || totalQty == null,
            sigTextInput = parsed.sig?.rawSigText.orEmpty(),
            dailyQtyInput = parsed.sig?.dailyQtyInBaseUnits
                ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                .orEmpty(),
            suggestedTimeSlots = parsed.sig?.suggestedTimeSlots.orEmpty(),
            hasExistingRoutine = hasRoutine,
            createRoutineSchedule = false
        )
    }

    private fun findMatchingVariantPack(
        detail: ClinicalFormulationDetailDto?,
        strengthVal: Double?,
        strengthUnit: String
    ): Pair<Double, String>? {
        val variants = detail?.variants.orEmpty()
        if (variants.isEmpty()) return null
        val matched = if (strengthVal != null) {
            variants.firstOrNull { v ->
                v.unitsPerPack != null && v.unitsPerPack > 0.0 &&
                    v.strengthPerUnit != null &&
                    kotlin.math.abs(v.strengthPerUnit - strengthVal) < 1e-4 &&
                    v.strengthUnit.equals(strengthUnit, ignoreCase = true)
            }
        } else {
            null
        } ?: variants.firstOrNull { it.unitsPerPack != null && it.unitsPerPack > 0.0 }
        val perPack = matched?.unitsPerPack ?: return null
        val isZh = SubstanceLocalizationHelper.isChinese()
        val unit = matched.localizedQuantityUnit(isZh).takeIf { it.isNotBlank() }
            ?: UnitAndProfileLocalization.localizeUnit("tablet", isZh)
        return perPack to unit
    }

    private fun findHistoricalPackFallback(
        batches: List<InventoryBatch>,
        formulationId: String?,
        drugName: String
    ): Pair<Double, String>? {
        val normName = drugName.trim().lowercase(Locale.ROOT)
        val matched = batches
            .sortedByDescending { it.updatedAt }
            .firstOrNull { batch ->
                val isBaseUnit = batch.qtyUnit.isNotBlank() &&
                    UnitAndProfileLocalization.normalizeUnitCode(batch.qtyUnit) !in BOX_UNIT_CODES
                val qty = batch.initialQty
                val plausibleSingleBox = qty.isFinite() && qty in 4.0..120.0
                val sameDrug = (!formulationId.isNullOrBlank() && batch.formulationId == formulationId) ||
                    batch.legacyName?.trim()?.lowercase(Locale.ROOT) == normName
                isBaseUnit && plausibleSingleBox && sameDrug
            } ?: return null
        return matched.initialQty to matched.qtyUnit
    }

    private fun hasActiveRoutineFor(
        schedules: List<MedicationSchedule>,
        formulationId: String?,
        drugName: String
    ): Boolean {
        val normName = drugName.trim().lowercase(Locale.ROOT)
        return schedules.any { s ->
            (!formulationId.isNullOrBlank() && s.formulationId == formulationId) ||
                (normName.isNotEmpty() && s.substanceName.trim().lowercase(Locale.ROOT) == normName)
        }
    }

    private fun localizedResContext(): Context {
        val config = Configuration(appContext.resources.configuration).apply {
            setLocale(Locale.getDefault())
        }
        return appContext.createConfigurationContext(config)
    }

    private fun buildDefaultTitle(
        hospital: String?,
        dateEpochDay: Long?,
        items: List<PrescriptionDraftItemUi>
    ): String {
        val ctx = localizedResContext()
        val datePart = dateEpochDay?.let { LocalDate.ofEpochDay(it).toString() }
        val drugPart = items.firstOrNull()?.drugNameInput?.takeIf { it.isNotBlank() }
        return listOfNotNull(
            hospital?.takeIf { it.isNotBlank() },
            datePart,
            drugPart?.let {
                if (items.size > 1) ctx.getString(R.string.prescription_default_title_multi, it, items.size)
                else it
            }
        ).joinToString(" · ").ifBlank { ctx.getString(R.string.prescription_default_title) }
    }

    fun updateTitle(value: String) = _uiState.update { it.copy(titleInput = value) }
    fun updateHospitalName(value: String) = _uiState.update { it.copy(hospitalNameInput = value) }
    fun updateDateInput(value: String) = _uiState.update { it.copy(dateInput = value, error = null) }
    fun updateNoteInput(value: String) = _uiState.update { it.copy(noteInput = value) }
    fun toggleFavorite() = _uiState.update { it.copy(isFavorite = !it.isFavorite) }

    fun addManualItem() {
        val defaultUnit = if (_uiState.value.isCnRegion) {
            UnitAndProfileLocalization.localizeUnit("tablet", isZh = true)
        } else {
            "tablets"
        }
        _uiState.update { state ->
            state.copy(
                items = state.items + PrescriptionDraftItemUi(
                    isSelected = true,
                    qtyUnitInput = defaultUnit,
                    needsReview = true
                )
            )
        }
    }

    fun removeItem(localId: String) {
        searchJobsByItemId.remove(localId)?.cancel()
        _uiState.update { state ->
            state.copy(items = state.items.filterNot { it.localId == localId })
        }
    }

    fun toggleItemSelected(localId: String) {
        updateItem(localId) { it.copy(isSelected = !it.isSelected) }
    }

    fun updateItemDrugName(localId: String, value: String) {
        updateItem(localId) {
            val changed = value != it.drugNameInput
            it.copy(
                drugNameInput = value,
                selectedFormulation = if (changed) null else it.selectedFormulation,
                selectedFormulationDetail = if (changed) null else it.selectedFormulationDetail,
                selectedVariantId = if (changed) null else it.selectedVariantId
            )
        }
        scheduleL2Search(localId, value)
    }

    fun selectItemCandidate(localId: String, candidate: FormulationCandidate) {
        viewModelScope.launch {
            val detail = withContext(Dispatchers.IO) {
                runCatching { catalogReader.getFormulationDetail(candidate.formulation.formulationId) }.getOrNull()
            }
            val preferEn = !_uiState.value.isCnRegion &&
                !Locale.getDefault().language.equals("zh", ignoreCase = true)
            val displayName = if (preferEn) {
                candidate.formulation.genericNameEn?.takeIf { it.isNotBlank() } ?: candidate.formulation.genericNameZh
            } else {
                candidate.formulation.genericNameZh
            }
            updateItem(localId) {
                it.copy(
                    drugNameInput = displayName,
                    selectedFormulation = detail?.formulation ?: candidate.formulation,
                    selectedFormulationDetail = detail,
                    releaseMechanism = candidate.formulation.releaseMechanism
                )
            }
        }
    }

    fun updateItemQuantity(localId: String, value: String) {
        updateItem(localId) {
            it.copy(quantityInput = value, needsReview = false)
        }
    }

    fun updateItemQtyUnit(localId: String, value: String) {
        updateItem(localId) { it.copy(qtyUnitInput = value) }
    }

    fun updateItemStrength(localId: String, value: String) {
        updateItem(localId) { it.copy(strengthPerUnitInput = value) }
    }

    fun updateItemStrengthUnit(localId: String, value: String) {
        updateItem(localId) { it.copy(strengthUnitInput = value) }
    }

    fun updateItemSigText(localId: String, value: String) {
        updateItem(localId) { it.copy(sigTextInput = value) }
    }

    fun updateItemDailyQty(localId: String, value: String) {
        updateItem(localId) { it.copy(dailyQtyInput = value) }
    }

    fun toggleItemCreateRoutine(localId: String) {
        updateItem(localId) { it.copy(createRoutineSchedule = !it.createRoutineSchedule) }
    }

    private fun updateItem(
        localId: String,
        transform: (PrescriptionDraftItemUi) -> PrescriptionDraftItemUi
    ) {
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId == localId) transform(item) else item
                },
                error = null
            )
        }
    }

    private fun scheduleL2Search(localId: String, query: String) {
        searchJobsByItemId.remove(localId)?.cancel()
        if (query.isBlank()) {
            updateItem(localId) { it.copy(l2Candidates = emptyList()) }
            return
        }
        searchJobsByItemId[localId] = viewModelScope.launch {
            delay(250L)
            val currentItem = _uiState.value.items.firstOrNull { it.localId == localId }
            val candidates = withContext(Dispatchers.IO) {
                MedicineBoxSelfLearningMatcher.searchL2Candidates(
                    catalogReader = catalogReader,
                    query = query,
                    preferredReleaseMechanism = currentItem?.releaseMechanism,
                    maxCandidates = 3
                )
            }
            updateItem(localId) { it.copy(l2Candidates = candidates) }
        }
    }

    fun submitBatchInbound() {
        if (!submitInProgress.compareAndSet(false, true)) return
        val state = _uiState.value
        val selectedItems = state.items.filter { it.isSelected }
        if (selectedItems.isEmpty()) {
            submitInProgress.set(false)
            _uiState.update { it.copy(error = PrescriptionUiError(R.string.prescription_err_select_one)) }
            return
        }

        val parsedDateEpochDay = state.dateInput.trim().takeIf { it.isNotEmpty() }?.let { raw ->
            InventoryFormValidators.parseIsoDateToEpochDay(raw) ?: run {
                submitInProgress.set(false)
                _uiState.update { it.copy(error = PrescriptionUiError(R.string.prescription_err_invalid_date)) }
                return
            }
        }

        val itemRequests = ArrayList<InboundPrescriptionItemRequest>(selectedItems.size)
        val itemSnapshots = ArrayList<SavedPrescriptionItemSnapshot>(selectedItems.size)
        val newPrescriptionUid = UUID.randomUUID().toString()
        val effectivePrescriptionUid = state.sourcePrescriptionUid ?: newPrescriptionUid

        for (item in selectedItems) {
            val sigNote = buildBatchNote(
                hospital = state.hospitalNameInput,
                sigText = item.sigTextInput,
                rxNote = state.noteInput
            )
            val validated = InventoryFormValidators.validateInboundForm(
                selectedFormulationDetail = item.selectedFormulationDetail,
                selectedFormulation = item.selectedFormulation,
                selectedVariantId = item.selectedVariantId,
                drugNameInput = item.drugNameInput,
                quantityText = item.quantityInput,
                qtyUnit = item.qtyUnitInput,
                strengthPerUnitText = item.strengthPerUnitInput,
                strengthUnit = item.strengthUnitInput,
                expiryEpochDay = null,
                expirySource = ExpirySource.MANUAL,
                codeType = BatchCodeType.OCR_PRESCRIPTION,
                releaseMechanism = item.releaseMechanism,
                originType = ProductOriginType.UNKNOWN,
                pharmacyName = state.hospitalNameInput,
                note = sigNote
            )
            if (validated.error != null || validated.request == null) {
                submitInProgress.set(false)
                val trimmedDrugName = item.drugNameInput.trim()
                _uiState.update {
                    it.copy(
                        error = PrescriptionUiError(
                            messageRes = R.string.prescription_err_item_incomplete,
                            arg = trimmedDrugName.takeIf { n -> n.isNotEmpty() },
                            useUnnamedArgFallback = trimmedDrugName.isEmpty()
                        )
                    )
                }
                return
            }

            val dailyQty = item.dailyQtyInput.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val req = validated.request.copy(
                codeType = BatchCodeType.OCR_PRESCRIPTION,
                metaJson = """{"sourcePrescriptionUid":"$effectivePrescriptionUid"}"""
            )

            val slots = buildRoutineSlotsForItem(item)
            val route = resolveAdministrationRoute(item.selectedFormulation?.route)

            itemRequests += InboundPrescriptionItemRequest(
                inboundRequest = req,
                prescribedDailyQty = dailyQty,
                prescribedSigText = item.sigTextInput.trim().takeIf { it.isNotEmpty() },
                createRoutineSchedule = item.createRoutineSchedule,
                routineTimeSlots = slots,
                routineRoute = route
            )

            itemSnapshots += SavedPrescriptionItemSnapshot(
                drugName = item.drugNameInput.trim().ifEmpty {
                    item.selectedFormulation?.genericNameZh.orEmpty()
                },
                brandName = item.brandName,
                groupKey = req.groupKey,
                formulationId = req.formulationId,
                variantId = req.variantId,
                releaseMechanism = item.releaseMechanism ?: item.selectedFormulation?.releaseMechanism,
                strengthPerUnit = req.strengthPerUnit,
                strengthUnit = req.strengthUnit,
                totalQty = req.initialQty,
                qtyUnit = req.qtyUnit,
                packSizePerBox = item.packSizePerBox,
                packCount = item.packCount,
                sigText = item.sigTextInput.trim().takeIf { it.isNotEmpty() },
                prescribedDailyQty = dailyQty,
                suggestedTimeSlots = item.suggestedTimeSlots
            )
        }

        _uiState.update { it.copy(isSubmitting = true, error = null) }
        viewModelScope.launch {
            val savedPhotoFiles = ArrayList<String>()
            try {
                if (!state.isRefillMode && state.pages.isNotEmpty()) {
                    for ((index, page) in state.pages.withIndex()) {
                        val fileName = photoVault.saveEncryptedPhoto(
                            prescriptionUid = effectivePrescriptionUid,
                            pageIndex = index,
                            rawBytes = page.frame.imageBytes,
                            rotationDegrees = page.frame.rotationDegrees
                        )
                        savedPhotoFiles += fileName
                    }
                }

                val request = InboundPrescriptionRequest(
                    profileId = UserProfile.DEFAULT_ID,
                    prescriptionUid = effectivePrescriptionUid,
                    existingPrescriptionUid = state.sourcePrescriptionUid,
                    title = state.titleInput.trim().ifEmpty {
                        buildDefaultTitle(state.hospitalNameInput, parsedDateEpochDay, selectedItems)
                    },
                    hospitalName = state.hospitalNameInput.trim().takeIf { it.isNotEmpty() },
                    prescriptionDateEpochDay = parsedDateEpochDay,
                    isFavorite = state.isFavorite,
                    photoFileNames = savedPhotoFiles,
                    itemsSnapshotJson = PrescriptionSnapshotCodec.encodeItems(itemSnapshots),
                    contentFingerprint = state.contentFingerprint,
                    note = state.noteInput.trim().takeIf { it.isNotEmpty() },
                    items = itemRequests
                )

                val result = withContext(Dispatchers.IO) {
                    coordinator.inboundPrescriptionBatch(request)
                }

                when (result) {
                    is CoordinatorActionResult.Success -> {
                        _uiState.update {
                            it.copy(
                                submittedSuccessfully = true,
                                submittedSummary = result.summary
                            )
                        }
                    }
                    is CoordinatorActionResult.Rejected -> {
                        if (savedPhotoFiles.isNotEmpty()) {
                            photoVault.deletePhotoFiles(savedPhotoFiles)
                        }
                        val errRes = if (
                            result.code == DomainMessageCode.COORDINATOR_DUPLICATE_TRACE_CODE ||
                            result.reason.contains("trace code", ignoreCase = true)
                        ) {
                            R.string.medicine_box_err_duplicate_trace
                        } else {
                            R.string.prescription_err_batch_save_failed
                        }
                        _uiState.update { it.copy(error = PrescriptionUiError(errRes)) }
                    }
                }
            } catch (e: CancellationException) {
                if (savedPhotoFiles.isNotEmpty()) {
                    withContext(NonCancellable) {
                        runCatching { photoVault.deletePhotoFiles(savedPhotoFiles) }
                    }
                }
                throw e
            } catch (_: Exception) {
                if (savedPhotoFiles.isNotEmpty()) {
                    runCatching { photoVault.deletePhotoFiles(savedPhotoFiles) }
                }
                _uiState.update {
                    it.copy(error = PrescriptionUiError(R.string.prescription_err_batch_save_failed))
                }
            } finally {
                submitInProgress.set(false)
                _uiState.update { it.copy(isSubmitting = false) }
            }
        }
    }

    private fun buildBatchNote(hospital: String, sigText: String, rxNote: String): String? {
        val ctx = localizedResContext()
        val parts = listOfNotNull(
            hospital.trim().takeIf { it.isNotEmpty() }?.let { ctx.getString(R.string.prescription_note_hospital_prefix, it) },
            sigText.trim().takeIf { it.isNotEmpty() }?.let { ctx.getString(R.string.prescription_note_sig_prefix, it) },
            rxNote.trim().takeIf { it.isNotEmpty() }
        )
        return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    private fun buildRoutineSlotsForItem(item: PrescriptionDraftItemUi): List<ScheduleTimeSlot> {
        val daily = item.dailyQtyInput.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
        val hints = item.suggestedTimeSlots.ifEmpty { listOf(PrescriptionTimeSlotHint(8, 0)) }
        val perSlotDose = if (daily != null && hints.isNotEmpty()) {
            (daily / hints.size.toDouble()).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        } else {
            1.0
        }
        val unit = item.qtyUnitInput.trim().ifEmpty {
            if (_uiState.value.isCnRegion) UnitAndProfileLocalization.localizeUnit("tablet", isZh = true) else "tablets"
        }
        return hints.mapIndexed { idx, hint ->
            ScheduleTimeSlot(
                id = "rx_slot_${idx}_${hint.hour}_${hint.minute}",
                hour = hint.hour,
                minute = hint.minute,
                dose = perSlotDose,
                units = unit,
                notes = item.sigTextInput.trim().takeIf { it.isNotEmpty() }
            )
        }
    }

    internal fun resolveAdministrationRoute(routeRaw: String?): AdministrationRoute {
        val norm = routeRaw?.trim()?.lowercase(Locale.ROOT) ?: return AdministrationRoute.ORAL
        return when {
            norm.contains("sublingual") || norm.contains("舌下") -> AdministrationRoute.SUBLINGUAL
            norm.contains("buccal") || norm.contains("颊") -> AdministrationRoute.BUCCAL
            norm.contains("transdermal") || norm.contains("patch") || norm.contains("透皮") || norm.contains("贴") -> AdministrationRoute.TRANSDERMAL
            ROUTE_IM_REGEX.containsMatchIn(norm) || norm.contains("肌注") || norm.contains("肌内") -> AdministrationRoute.INTRAMUSCULAR
            ROUTE_IV_REGEX.containsMatchIn(norm) || norm.contains("静脉") -> AdministrationRoute.INTRAVENOUS
            ROUTE_SC_REGEX.containsMatchIn(norm) || norm.contains("皮下") -> AdministrationRoute.SUBCUTANEOUS
            norm.contains("nasal") || norm.contains("insufflat") || norm.contains("滴鼻") || norm.contains("鼻喷") -> AdministrationRoute.INSUFFLATED
            norm.contains("inhal") || norm.contains("吸入") -> AdministrationRoute.INHALED
            norm.contains("smok") || norm.contains("抽吸") -> AdministrationRoute.SMOKED
            norm.contains("rectal") || norm.contains("直肠") || norm.contains("肛") -> AdministrationRoute.RECTAL
            else -> AdministrationRoute.ORAL
        }
    }

    private companion object {
        val BOX_UNIT_CODES = setOf("box", "bottle", "blister", "pack")
        val ROUTE_IM_REGEX = Regex("""\b(?:im|intramuscular)\b""")
        val ROUTE_IV_REGEX = Regex("""\b(?:iv|intravenous)\b""")
        val ROUTE_SC_REGEX = Regex("""\b(?:sc|subcutaneous)\b""")
    }
}
