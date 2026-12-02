package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.inventory.TraceCodeResolver
import com.isaakhanimann.journal.data.ocr.DrugBoxCaptureSession
import com.isaakhanimann.journal.data.ocr.DrugBoxFaceRole
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.ocr.OfflineOcrEngine
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

enum class InboundEntryMode {
    OCR,
    BARCODE,
    MANUAL
}

enum class OcrBannerStatus {
    NONE,
    PRIMARY_CAPTURED,
    EXPIRY_MERGED,
    NO_TEXT_FOUND
}

data class MedicineBoxInboundUiState(
    val mode: InboundEntryMode = InboundEntryMode.OCR,
    val isCnRegion: Boolean = true,
    val isOcrModelReady: Boolean = false,
    val activeFaceRole: DrugBoxFaceRole = DrugBoxFaceRole.PRIMARY_INFO_FACE,
    val isRecognizingOcr: Boolean = false,
    val ocrBannerStatus: OcrBannerStatus = OcrBannerStatus.NONE,
    val captureSession: DrugBoxCaptureSession = DrugBoxCaptureSession(),
    val isBarcodeScannerPaused: Boolean = false,
    val rawCodeInput: String = "",
    val resolvedCodeType: BatchCodeType = BatchCodeType.OCR_BOX,
    val barcodeResolvedLabel: String? = null,
    val selfLearningHit: Boolean = false,
    val l2Candidates: List<FormulationCandidate> = emptyList(),
    val selectedFormulationDetail: ClinicalFormulationDetailDto? = null,
    val selectedFormulation: ClinicalFormulationDto? = null,
    val selectedVariantId: String? = null,
    val drugNameInput: String = "",
    val approvalOrNdcInput: String = "",
    val originType: ProductOriginType = ProductOriginType.UNKNOWN,
    val releaseMechanism: ReleaseMechanism? = null,
    val quantityInput: String = "",
    val qtyUnitInput: String = "片",
    val strengthPerUnitInput: String = "",
    val strengthUnitInput: String = "mg",
    val expiryEpochDay: Long? = null,
    val expirySource: ExpirySource = ExpirySource.MANUAL,
    val lotNumberInput: String = "",
    val manufacturerInput: String = "",
    val brandNameInput: String = "",
    val pharmacyNameInput: String = "",
    val noteInput: String = "",
    val isMoreSectionExpanded: Boolean = false,
    val validationError: InboundValidationError? = null,
    val submitErrorMessage: String? = null,
    val isSubmitting: Boolean = false,
    val submittedSuccessfully: Boolean = false
)

@HiltViewModel
class MedicineBoxInboundViewModel @Inject constructor(
    private val offlineOcrEngine: OfflineOcrEngine,
    private val catalogReader: ClinicalDrugCatalogReader,
    private val traceCodeResolver: TraceCodeResolver,
    private val inventoryDao: InventoryDao,
    private val coordinator: MedicationActionCoordinator,
    private val userPreferences: UserPreferences
) : ViewModel() {

    private val _uiState = MutableStateFlow(MedicineBoxInboundUiState())
    val uiState: StateFlow<MedicineBoxInboundUiState> = _uiState.asStateFlow()

    private var initialCodeHandled = false
    private var l2SearchJob: Job? = null
    private var barcodeResolveJob: Job? = null
    private var ocrJob: Job? = null
    private val submitInProgress = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            val ready = runCatching { offlineOcrEngine.isModelReady() }.getOrDefault(false)
            _uiState.update { it.copy(isOcrModelReady = ready) }
        }
        viewModelScope.launch {
            userPreferences.regionProfileFlow.collect { profile ->
                val isCn = MedicineBoxGroupKeyResolver.isEffectiveCnRegion(profile)
                _uiState.update { state ->
                    val defaultUnit = if (state.qtyUnitInput == "片" || state.qtyUnitInput == "tablets") {
                        if (isCn) "片" else "tablets"
                    } else {
                        state.qtyUnitInput
                    }
                    state.copy(isCnRegion = isCn, qtyUnitInput = defaultUnit)
                }
            }
        }
    }

    fun applyInitialRawCode(initialRawCode: String?) {
        if (initialCodeHandled) return
        initialCodeHandled = true
        val trimmed = initialRawCode?.trim()
        if (!trimmed.isNullOrEmpty()) {
            _uiState.update {
                it.copy(
                    mode = InboundEntryMode.BARCODE,
                    rawCodeInput = trimmed,
                    isBarcodeScannerPaused = true
                )
            }
            resolveBarcode(trimmed)
        }
    }

    fun selectMode(mode: InboundEntryMode) {
        if (mode != InboundEntryMode.OCR) {
            ocrJob?.cancel()
            ocrJob = null
        }
        _uiState.update { state ->
            val nextCodeType = when (mode) {
                InboundEntryMode.OCR -> BatchCodeType.OCR_BOX
                InboundEntryMode.MANUAL -> BatchCodeType.MANUAL
                InboundEntryMode.BARCODE -> state.resolvedCodeType
            }
            state.copy(
                mode = mode,
                resolvedCodeType = nextCodeType,
                isRecognizingOcr = if (mode == InboundEntryMode.OCR) state.isRecognizingOcr else false,
                validationError = null,
                submitErrorMessage = null
            )
        }
    }

    fun selectFaceRole(role: DrugBoxFaceRole) {
        _uiState.update { it.copy(activeFaceRole = role) }
    }

    fun onOcrFrameCaptured(faceRole: DrugBoxFaceRole, frame: OfflineOcrFrameInput) {
        ocrJob?.cancel()
        ocrJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeFaceRole = faceRole,
                    isRecognizingOcr = true,
                    ocrBannerStatus = OcrBannerStatus.NONE,
                    submitErrorMessage = null
                )
            }
            try {
                val blocks = withContext(Dispatchers.Default) {
                    try {
                        offlineOcrEngine.recognizeTextBlocks(frame)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                if (blocks.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            ocrBannerStatus = OcrBannerStatus.NO_TEXT_FOUND
                        )
                    }
                    return@launch
                }

                val parsed = DrugBoxTextParser.parse(blocks, faceRole)
                val updatedSession = MedicineBoxSelfLearningMatcher.applyFaceCapture(
                    currentSession = _uiState.value.captureSession,
                    faceRole = faceRole,
                    newDraft = parsed
                )
                val merged = updatedSession.merged()

                if (faceRole == DrugBoxFaceRole.EXPIRY_LOT_FACE) {
                    // 补拍效期面：严格只更新批号与有效期，绝不覆盖药名/规格/剂型/批文
                    _uiState.update { state ->
                        state.copy(
                            captureSession = updatedSession,
                            ocrBannerStatus = OcrBannerStatus.EXPIRY_MERGED,
                            lotNumberInput = parsed.lotNumber ?: merged.lotNumber ?: state.lotNumberInput,
                            expiryEpochDay = parsed.expiryEpochDay ?: merged.expiryEpochDay ?: state.expiryEpochDay,
                            expirySource = if (parsed.expiryEpochDay != null || merged.expiryEpochDay != null) {
                                ExpirySource.OCR
                            } else {
                                state.expirySource
                            }
                        )
                    }
                } else {
                    // 主面识别：优先用全部 OCR 原文行反查本地临床药理库（解决“哌甲酯/专注达/Concerta”无后缀或大号剂量干扰问题）
                    val catalogMatchFromLines = withContext(Dispatchers.IO) {
                        findBestCatalogFormulationFromRawLines(
                            rawLines = parsed.rawLines,
                            preferredRelease = parsed.releaseMechanism
                        )
                    }
                    val preferEn = !_uiState.value.isCnRegion &&
                        !Locale.getDefault().language.equals("zh", ignoreCase = true)
                    val catalogDisplayName = catalogMatchFromLines?.let { frm ->
                        if (preferEn) {
                            frm.genericNameEn?.takeIf { it.isNotBlank() } ?: frm.genericNameZh
                        } else {
                            frm.genericNameZh
                        }
                    }
                    val resolvedDrugName = catalogDisplayName
                        ?: parsed.genericOrDrugName?.takeIf { DrugBoxTextParser.isPlausibleDrugName(it) }
                        ?: merged.genericOrDrugName?.takeIf { DrugBoxTextParser.isPlausibleDrugName(it) }

                    val originGuess = guessOriginType(parsed.approvalOrNdcNumber ?: merged.approvalOrNdcRawOrNorm())
                    _uiState.update { state ->
                        // 若本次重拍识别到了新的有效药名，清空上次残留的已选 L2 制剂，避免卡死在第一次结果
                        val shouldResetPrevSelection = resolvedDrugName != null &&
                            !resolvedDrugName.equals(state.drugNameInput, ignoreCase = true)
                        state.copy(
                            captureSession = updatedSession,
                            ocrBannerStatus = OcrBannerStatus.PRIMARY_CAPTURED,
                            resolvedCodeType = BatchCodeType.OCR_BOX,
                            selectedFormulation = if (shouldResetPrevSelection) null else state.selectedFormulation,
                            selectedFormulationDetail = if (shouldResetPrevSelection) null else state.selectedFormulationDetail,
                            selectedVariantId = if (shouldResetPrevSelection) null else state.selectedVariantId,
                            drugNameInput = resolvedDrugName ?: state.drugNameInput,
                            approvalOrNdcInput = parsed.approvalOrNdcNumber ?: state.approvalOrNdcInput,
                            manufacturerInput = parsed.manufacturer ?: state.manufacturerInput,
                            releaseMechanism = parsed.releaseMechanism
                                ?: catalogMatchFromLines?.releaseMechanism
                                ?: state.releaseMechanism,
                            originType = if (originGuess != ProductOriginType.UNKNOWN) originGuess else state.originType,
                            strengthPerUnitInput = parsed.strengthPerUnit
                                ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                ?: state.strengthPerUnitInput,
                            strengthUnitInput = parsed.strengthUnit ?: state.strengthUnitInput,
                            quantityInput = parsed.packQuantity
                                ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                ?: state.quantityInput,
                            qtyUnitInput = parsed.quantityUnit ?: state.qtyUnitInput,
                            lotNumberInput = parsed.lotNumber ?: merged.lotNumber ?: state.lotNumberInput,
                            expiryEpochDay = parsed.expiryEpochDay ?: merged.expiryEpochDay ?: state.expiryEpochDay,
                            expirySource = if (parsed.expiryEpochDay != null || merged.expiryEpochDay != null) {
                                ExpirySource.OCR
                            } else {
                                state.expirySource
                            }
                        )
                    }
                    runThreeTierMatching(
                        drugName = resolvedDrugName ?: _uiState.value.drugNameInput,
                        approvalRaw = parsed.approvalOrNdcNumber ?: _uiState.value.approvalOrNdcInput,
                        approvalNorm = parsed.approvalOrNdcNormalized ?: merged.approvalOrNdcNormalized,
                        traceCode = _uiState.value.rawCodeInput.takeIf { it.isNotBlank() },
                        preferredRelease = _uiState.value.releaseMechanism
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        ocrBannerStatus = OcrBannerStatus.NO_TEXT_FOUND,
                        submitErrorMessage = "药盒文字识别失败，请重试或手动输入"
                    )
                }
            } finally {
                _uiState.update { it.copy(isRecognizingOcr = false) }
            }
        }
    }

    fun resetOcrCapture() {
        ocrJob?.cancel()
        ocrJob = null
        _uiState.update { state ->
            state.copy(
                activeFaceRole = DrugBoxFaceRole.PRIMARY_INFO_FACE,
                isRecognizingOcr = false,
                ocrBannerStatus = OcrBannerStatus.NONE,
                captureSession = DrugBoxCaptureSession(),
                selfLearningHit = false,
                l2Candidates = emptyList(),
                selectedFormulationDetail = null,
                selectedFormulation = null,
                selectedVariantId = null,
                drugNameInput = "",
                approvalOrNdcInput = "",
                originType = ProductOriginType.UNKNOWN,
                releaseMechanism = null,
                quantityInput = "",
                strengthPerUnitInput = "",
                expiryEpochDay = null,
                expirySource = ExpirySource.MANUAL,
                lotNumberInput = "",
                manufacturerInput = "",
                brandNameInput = "",
                validationError = null,
                submitErrorMessage = null
            )
        }
    }

    fun applyRawOcrLineAsDrugName(rawLine: String) {
        val cleaned = rawLine.trim()
        if (cleaned.isEmpty()) return
        _uiState.update {
            it.copy(
                drugNameInput = cleaned,
                selectedFormulation = null,
                selectedFormulationDetail = null,
                selectedVariantId = null,
                validationError = null
            )
        }
        scheduleL2Search(cleaned, _uiState.value.releaseMechanism)
    }

    private suspend fun findBestCatalogFormulationFromRawLines(
        rawLines: List<String>,
        preferredRelease: ReleaseMechanism?
    ): ClinicalFormulationDto? {
        val candidates = ArrayList<ClinicalFormulationDto>()
        val queries = linkedSetOf<String>()
        for (line in rawLines) {
            val trimmed = line.trim()
            if (DrugBoxTextParser.isPlausibleDrugName(trimmed)) {
                queries += trimmed
            }
            // 拆分常见空格/括号片段（例如 "CONCERTA 18mg" → "CONCERTA"）
            trimmed.split(RAW_LINE_SPLIT_REGEX)
                .map { it.trim() }
                .filter { DrugBoxTextParser.isPlausibleDrugName(it) && it.length >= 2 }
                .forEach { queries += it }
        }
        for (q in queries.take(16)) {
            val hits = runCatching { catalogReader.searchFormulations(q, limit = 5) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) {
                candidates += hits
            }
        }
        if (candidates.isEmpty()) return null
        val preferred = preferredRelease?.let { pref ->
            candidates.firstOrNull { it.releaseMechanism == pref }
        }
        return preferred ?: candidates.first()
    }

    fun onBarcodeScanned(rawCode: String) {
        val trimmed = rawCode.trim()
        if (trimmed.isEmpty()) return
        _uiState.update {
            it.copy(
                rawCodeInput = trimmed,
                isBarcodeScannerPaused = true,
                submitErrorMessage = null
            )
        }
        resolveBarcode(trimmed)
    }

    fun resumeBarcodeScan() {
        _uiState.update { it.copy(isBarcodeScannerPaused = false) }
    }

    fun updateRawCodeInput(value: String) {
        _uiState.update { it.copy(rawCodeInput = value) }
    }

    fun resolveBarcode(rawCode: String = _uiState.value.rawCodeInput) {
        val trimmed = rawCode.trim()
        if (trimmed.isEmpty()) return
        barcodeResolveJob?.cancel()
        barcodeResolveJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    barcodeResolvedLabel = null,
                    selfLearningHit = false,
                    l2Candidates = emptyList(),
                    selectedFormulationDetail = null,
                    selectedFormulation = null,
                    selectedVariantId = null,
                    drugNameInput = "",
                    approvalOrNdcInput = "",
                    originType = ProductOriginType.UNKNOWN,
                    releaseMechanism = null,
                    quantityInput = "",
                    strengthPerUnitInput = "",
                    expiryEpochDay = null,
                    expirySource = ExpirySource.MANUAL,
                    lotNumberInput = "",
                    manufacturerInput = "",
                    brandNameInput = "",
                    validationError = null,
                    submitErrorMessage = null
                )
            }
            try {
                val resolved = withContext(Dispatchers.IO) {
                    traceCodeResolver.resolve(trimmed)
                }

                val parsed = resolved.parsedCode
                val matchedForm = resolved.matchedFormulation
                val matchedVariant = resolved.matchedVariant
                val detail = matchedForm?.let {
                    withContext(Dispatchers.IO) {
                        runCatching { catalogReader.getFormulationDetail(it.formulationId) }.getOrNull()
                    }
                }

                _uiState.update { state ->
                    val resolvedExpiry = parsed.expiryEpochDay
                    val resolvedExpirySource = when {
                        parsed.expiryEpochDay != null && parsed.codeType == BatchCodeType.GS1_DM -> ExpirySource.GS1_LOCAL
                        parsed.expiryEpochDay != null -> ExpirySource.TRACE_API
                        else -> ExpirySource.MANUAL
                    }
                    state.copy(
                        resolvedCodeType = parsed.codeType,
                        barcodeResolvedLabel = parsed.codeType.name,
                        lotNumberInput = parsed.lotNumber.orEmpty(),
                        expiryEpochDay = resolvedExpiry,
                        expirySource = resolvedExpirySource,
                        selectedFormulationDetail = detail,
                        selectedFormulation = matchedForm,
                        selectedVariantId = matchedVariant?.variantId,
                        drugNameInput = matchedForm?.genericNameZh.orEmpty(),
                        releaseMechanism = matchedForm?.releaseMechanism,
                        approvalOrNdcInput = matchedVariant?.approvalNumber
                            ?: if (parsed.codeType == BatchCodeType.NDC) parsed.rawCode else "",
                        manufacturerInput = matchedVariant?.manufacturerZh.orEmpty(),
                        brandNameInput = matchedVariant?.brandNameZh.orEmpty(),
                        originType = matchedVariant?.originType ?: ProductOriginType.UNKNOWN,
                        quantityInput = matchedVariant?.unitsPerPack
                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                            .orEmpty(),
                        qtyUnitInput = matchedVariant?.quantityUnitZh ?: state.qtyUnitInput,
                        strengthPerUnitInput = matchedVariant?.strengthPerUnit
                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                            .orEmpty(),
                        strengthUnitInput = matchedVariant?.strengthUnit ?: state.strengthUnitInput
                    )
                }

                runThreeTierMatching(
                    drugName = _uiState.value.drugNameInput,
                    approvalRaw = _uiState.value.approvalOrNdcInput.takeIf { it.isNotBlank() },
                    approvalNorm = null,
                    traceCode = parsed.rawCode,
                    preferredRelease = _uiState.value.releaseMechanism
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        submitErrorMessage = "条码解析失败，请核对或手动输入"
                    )
                }
            }
        }
    }

    fun updateDrugName(value: String) {
        _uiState.update { state ->
            val changed = value != state.drugNameInput
            state.copy(
                drugNameInput = value,
                selectedFormulation = if (changed) null else state.selectedFormulation,
                selectedFormulationDetail = if (changed) null else state.selectedFormulationDetail,
                selectedVariantId = if (changed) null else state.selectedVariantId,
                selfLearningHit = if (changed) false else state.selfLearningHit,
                validationError = null
            )
        }
        scheduleL2Search(value, _uiState.value.releaseMechanism)
    }

    fun selectL2Candidate(candidate: FormulationCandidate) {
        viewModelScope.launch {
            val detail = withContext(Dispatchers.IO) {
                runCatching { catalogReader.getFormulationDetail(candidate.formulation.formulationId) }.getOrNull()
            }
            val preferEn = !_uiState.value.isCnRegion &&
                !Locale.getDefault().language.equals("zh", ignoreCase = true)
            val displayName = if (preferEn) {
                candidate.formulation.genericNameEn?.takeIf { it.isNotBlank() }
                    ?: candidate.formulation.genericNameZh
            } else {
                candidate.formulation.genericNameZh
            }
            _uiState.update { state ->
                state.copy(
                    selectedFormulationDetail = detail,
                    selectedFormulation = detail?.formulation ?: candidate.formulation,
                    releaseMechanism = candidate.formulation.releaseMechanism,
                    drugNameInput = displayName,
                    validationError = null
                )
            }
        }
    }

    fun clearSelectedFormulation() {
        _uiState.update {
            it.copy(
                selectedFormulationDetail = null,
                selectedFormulation = null,
                selectedVariantId = null
            )
        }
    }

    fun updateApprovalOrNdc(value: String) {
        _uiState.update { it.copy(approvalOrNdcInput = value) }
    }

    fun selectOriginType(originType: ProductOriginType) {
        _uiState.update { it.copy(originType = originType) }
    }

    fun selectReleaseMechanism(releaseMechanism: ReleaseMechanism?) {
        _uiState.update { it.copy(releaseMechanism = releaseMechanism) }
        scheduleL2Search(_uiState.value.drugNameInput, releaseMechanism)
    }

    fun updateQuantity(value: String) {
        _uiState.update { it.copy(quantityInput = value, validationError = null) }
    }

    fun updateQtyUnit(value: String) {
        _uiState.update { it.copy(qtyUnitInput = value, validationError = null) }
    }

    fun updateStrengthPerUnit(value: String) {
        _uiState.update { it.copy(strengthPerUnitInput = value, validationError = null) }
    }

    fun updateStrengthUnit(value: String) {
        _uiState.update { it.copy(strengthUnitInput = value, validationError = null) }
    }

    fun updateExpiryEpochDay(epochDay: Long?) {
        _uiState.update {
            it.copy(
                expiryEpochDay = epochDay,
                expirySource = ExpirySource.MANUAL,
                validationError = null
            )
        }
    }

    fun updateLotNumber(value: String) {
        _uiState.update { it.copy(lotNumberInput = value) }
    }

    fun updateManufacturer(value: String) {
        _uiState.update { it.copy(manufacturerInput = value) }
    }

    fun updateBrandName(value: String) {
        _uiState.update { it.copy(brandNameInput = value) }
    }

    fun updatePharmacyName(value: String) {
        _uiState.update { it.copy(pharmacyNameInput = value) }
    }

    fun updateNote(value: String) {
        _uiState.update { it.copy(noteInput = value) }
    }

    fun toggleMoreSection() {
        _uiState.update { it.copy(isMoreSectionExpanded = !it.isMoreSectionExpanded) }
    }

    fun submitInbound() {
        if (!submitInProgress.compareAndSet(false, true)) return
        val state = _uiState.value
        val validated = InventoryFormValidators.validateInboundForm(
            selectedFormulationDetail = state.selectedFormulationDetail,
            selectedFormulation = state.selectedFormulation,
            selectedVariantId = state.selectedVariantId,
            drugNameInput = state.drugNameInput,
            quantityText = state.quantityInput,
            qtyUnit = state.qtyUnitInput,
            strengthPerUnitText = state.strengthPerUnitInput,
            strengthUnit = state.strengthUnitInput,
            expiryEpochDay = state.expiryEpochDay,
            expirySource = state.expirySource,
            codeType = state.resolvedCodeType,
            traceCode = state.rawCodeInput.takeIf { it.isNotBlank() },
            lotNumber = state.lotNumberInput,
            approvalOrNdcRaw = state.approvalOrNdcInput,
            manufacturer = state.manufacturerInput,
            brandName = state.brandNameInput,
            releaseMechanism = state.releaseMechanism,
            originType = state.originType,
            pharmacyName = state.pharmacyNameInput,
            note = state.noteInput
        )
        if (validated.error != null || validated.request == null) {
            submitInProgress.set(false)
            _uiState.update { it.copy(validationError = validated.error) }
            return
        }

        _uiState.update {
            it.copy(isSubmitting = true, validationError = null, submitErrorMessage = null)
        }
        viewModelScope.launch {
            try {
                val baseRequest = validated.request
                val finalRequest = if (state.selectedFormulation != null && state.selectedFormulationDetail == null) {
                    val fetchedDetail = withContext(Dispatchers.IO) {
                        runCatching {
                            catalogReader.getFormulationDetail(state.selectedFormulation.formulationId)
                        }.getOrNull()
                    }
                    if (fetchedDetail != null) {
                        val recomputedGroupKey = MedicineBoxGroupKeyResolver.resolveGroupKey(
                            detail = fetchedDetail,
                            fallbackFormulation = fetchedDetail.formulation,
                            fallbackName = state.drugNameInput.trim()
                        )
                        baseRequest.copy(
                            groupKey = recomputedGroupKey,
                            formulationId = fetchedDetail.formulation.formulationId
                        )
                    } else {
                        baseRequest
                    }
                } else {
                    baseRequest
                }

                val result = withContext(Dispatchers.IO) {
                    try {
                        coordinator.inboundBatch(finalRequest)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (err: Exception) {
                        CoordinatorActionResult.Rejected(err.localizedMessage ?: "入库保存失败")
                    }
                }
                when (result) {
                    is CoordinatorActionResult.Success -> {
                        _uiState.update {
                            it.copy(submittedSuccessfully = true)
                        }
                    }
                    is CoordinatorActionResult.Rejected -> {
                        _uiState.update {
                            it.copy(submitErrorMessage = result.reason)
                        }
                    }
                }
            } finally {
                submitInProgress.set(false)
                _uiState.update { it.copy(isSubmitting = false) }
            }
        }
    }

    private fun scheduleL2Search(query: String, preferredRelease: ReleaseMechanism?) {
        l2SearchJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(l2Candidates = emptyList()) }
            return
        }
        l2SearchJob = viewModelScope.launch {
            delay(L2_SEARCH_DEBOUNCE_MS)
            val candidates = withContext(Dispatchers.IO) {
                MedicineBoxSelfLearningMatcher.searchL2Candidates(
                    catalogReader = catalogReader,
                    query = query,
                    preferredReleaseMechanism = preferredRelease,
                    maxCandidates = 3
                )
            }
            _uiState.update { it.copy(l2Candidates = candidates) }
        }
    }

    private suspend fun runThreeTierMatching(
        drugName: String?,
        approvalRaw: String?,
        approvalNorm: String?,
        traceCode: String?,
        preferredRelease: ReleaseMechanism?
    ) {
        val allBatches = withContext(Dispatchers.IO) {
            runCatching { inventoryDao.getAllBatches() }.getOrDefault(emptyList())
        }
        val matchResult = withContext(Dispatchers.IO) {
            MedicineBoxSelfLearningMatcher.matchThreeTiers(
                allHistoricalBatches = allBatches,
                catalogReader = catalogReader,
                drugNameQuery = drugName,
                approvalOrNdcRaw = approvalRaw,
                approvalOrNdcNormalized = approvalNorm,
                traceCode = traceCode,
                preferredReleaseMechanism = preferredRelease,
                maxCandidates = 3
            )
        }

        val localHit = matchResult.selfLearningMatch
        val learnedDetail = localHit?.sourceBatch?.formulationId?.let { fId ->
            withContext(Dispatchers.IO) {
                runCatching { catalogReader.getFormulationDetail(fId) }.getOrNull()
            }
        }

        _uiState.update { state ->
            if (localHit != null) {
                val src = localHit.sourceBatch
                val snap = localHit.snapshot
                val parsedOrigin = ProductOriginType.entries
                    .firstOrNull { it.name.equals(src.originType, ignoreCase = true) }
                    ?: state.originType
                state.copy(
                    selfLearningHit = true,
                    l2Candidates = matchResult.l2Candidates,
                    selectedFormulationDetail = learnedDetail ?: state.selectedFormulationDetail,
                    selectedFormulation = learnedDetail?.formulation ?: state.selectedFormulation,
                    selectedVariantId = src.variantId ?: state.selectedVariantId,
                    drugNameInput = state.drugNameInput.ifBlank {
                        learnedDetail?.formulation?.genericNameZh ?: src.legacyName.orEmpty()
                    },
                    strengthPerUnitInput = state.strengthPerUnitInput.ifBlank {
                        src.strengthPerUnit?.let { MedicineBoxMassFormatter.formatQuantity(it) }.orEmpty()
                    },
                    strengthUnitInput = src.strengthUnit?.takeIf { it.isNotBlank() } ?: state.strengthUnitInput,
                    qtyUnitInput = src.qtyUnit.takeIf { it.isNotBlank() } ?: state.qtyUnitInput,
                    quantityInput = state.quantityInput.ifBlank {
                        MedicineBoxMassFormatter.formatQuantity(src.initialQty)
                    },
                    pharmacyNameInput = state.pharmacyNameInput.ifBlank { src.pharmacyName.orEmpty() },
                    manufacturerInput = state.manufacturerInput.ifBlank { snap?.manufacturer.orEmpty() },
                    brandNameInput = state.brandNameInput.ifBlank { snap?.brandName.orEmpty() },
                    originType = parsedOrigin,
                    releaseMechanism = learnedDetail?.formulation?.releaseMechanism
                        ?: snap?.releaseMechanism?.let { name ->
                            ReleaseMechanism.entries.firstOrNull { it.name == name }
                        }
                        ?: state.releaseMechanism
                )
            } else {
                state.copy(l2Candidates = matchResult.l2Candidates)
            }
        }
    }

    private fun com.isaakhanimann.journal.data.ocr.DrugBoxParsedDraft.approvalOrNdcRawOrNorm(): String? {
        return approvalOrNdcNumber ?: approvalOrNdcNormalized
    }

    private fun guessOriginType(approvalText: String?): ProductOriginType {
        val raw = approvalText?.trim() ?: return ProductOriginType.UNKNOWN
        return when {
            raw.contains("国药准字") -> ProductOriginType.DOMESTIC
            raw.contains("进口") || raw.contains("注册证号") -> ProductOriginType.IMPORTED
            else -> ProductOriginType.UNKNOWN
        }
    }

    private companion object {
        const val L2_SEARCH_DEBOUNCE_MS = 250L
        val RAW_LINE_SPLIT_REGEX = Regex("""[\s()（）/，,、:：]+""")
    }
}
