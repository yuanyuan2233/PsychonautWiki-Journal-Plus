package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.inventory.TraceCodeResolver
import com.isaakhanimann.journal.data.ocr.DrugBoxCaptureSession
import com.isaakhanimann.journal.data.ocr.DrugBoxFaceRole
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.ocr.OfflineOcrEngine
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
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
    val knownStrengthOptions: List<CatalogStrengthOption> = emptyList(),
    val strengthCheckStatus: StrengthCheckStatus = StrengthCheckStatus(),
    val selectedFormulationDetail: ClinicalFormulationDetailDto? = null,
    val selectedFormulation: ClinicalFormulationDto? = null,
    val selectedVariantId: String? = null,
    val drugNameInput: String = "",
    val approvalOrNdcInput: String = "",
    val originType: ProductOriginType = ProductOriginType.UNKNOWN,
    val releaseMechanism: ReleaseMechanism? = null,
    val quantityInput: String = "",
    val qtyUnitInput: String = UnitAndProfileLocalization.localizeUnit("tablet", isZh = true),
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
    @StringRes val submitErrorRes: Int? = null,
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
                    val defaultUnit = if (UnitAndProfileLocalization.normalizeUnitCode(state.qtyUnitInput) == "tablet") {
                        if (isCn) UnitAndProfileLocalization.localizeUnit("tablet", isZh = true) else "tablets"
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
                submitErrorRes = null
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
                    submitErrorRes = null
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
                    // 主面识别：提取 OCR 全部文本与候选剂量，结合本地药典（L2）多规格联动对账
                    val parsedName = parsed.genericOrDrugName?.takeIf { DrugBoxTextParser.isPlausibleDrugName(it) }
                    val mergedName = merged.genericOrDrugName?.takeIf { DrugBoxTextParser.isPlausibleDrugName(it) }
                    val candidateDetails = withContext(Dispatchers.IO) {
                        findCatalogFormulationDetailsFromRawLines(
                            rawLines = parsed.rawLines,
                            parsedDrugName = parsedName
                        )
                    }
                    val strengthCandidates = DrugBoxTextParser.extractStrengthCandidates(parsed.rawLines)
                    val preferEn = isPreferEn()
                    val reconciled = MedicineBoxCatalogStrengthReconciler.reconcile(
                        candidateDetails = candidateDetails,
                        preferredRelease = parsed.releaseMechanism,
                        ocrStrengthCandidates = strengthCandidates,
                        preferEn = preferEn
                    )
                    val resolvedDrugName = reconciled.cleanDrugName
                        ?: parsedName
                        ?: mergedName

                    val originGuess = guessOriginType(parsed.approvalOrNdcNumber ?: merged.approvalOrNdcRawOrNorm())
                    _uiState.update { state ->
                        val shouldResetPrevSelection = resolvedDrugName != null &&
                            !resolvedDrugName.equals(state.drugNameInput, ignoreCase = true)
                        val nextFormulation = if (candidateDetails.isNotEmpty()) {
                            reconciled.selectedOption?.formulation ?: reconciled.fallbackFormulation
                        } else if (shouldResetPrevSelection) {
                            null
                        } else {
                            state.selectedFormulation
                        }
                        val nextDetail = if (candidateDetails.isNotEmpty()) {
                            reconciled.selectedOption?.detail ?: reconciled.fallbackDetail
                        } else if (shouldResetPrevSelection) {
                            null
                        } else {
                            state.selectedFormulationDetail
                        }
                        val nextVariantId = if (nextFormulation?.formulationId == state.selectedFormulation?.formulationId) {
                            state.selectedVariantId
                        } else {
                            null
                        }
                        val nextStrengthPerUnit = when {
                            reconciled.resolvedStrengthValue != null ->
                                MedicineBoxMassFormatter.formatQuantity(reconciled.resolvedStrengthValue)
                            candidateDetails.isNotEmpty() &&
                                reconciled.status.kind == StrengthReconciliationKind.NEEDS_SELECTION -> ""
                            else -> parsed.strengthPerUnit
                                ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                ?: state.strengthPerUnitInput
                        }
                        val nextStrengthUnit = reconciled.resolvedStrengthUnit
                            ?: parsed.strengthUnit
                            ?: state.strengthUnitInput

                        state.copy(
                            captureSession = updatedSession,
                            ocrBannerStatus = OcrBannerStatus.PRIMARY_CAPTURED,
                            resolvedCodeType = BatchCodeType.OCR_BOX,
                            knownStrengthOptions = reconciled.knownStrengthOptions,
                            strengthCheckStatus = reconciled.status,
                            selectedFormulation = nextFormulation,
                            selectedFormulationDetail = nextDetail,
                            selectedVariantId = nextVariantId,
                            drugNameInput = resolvedDrugName ?: state.drugNameInput,
                            approvalOrNdcInput = parsed.approvalOrNdcNumber ?: state.approvalOrNdcInput,
                            manufacturerInput = parsed.manufacturer ?: state.manufacturerInput,
                            releaseMechanism = parsed.releaseMechanism
                                ?: reconciled.selectedOption?.formulation?.releaseMechanism
                                ?: reconciled.fallbackFormulation?.releaseMechanism
                                ?: state.releaseMechanism,
                            originType = if (originGuess != ProductOriginType.UNKNOWN) originGuess else state.originType,
                            strengthPerUnitInput = nextStrengthPerUnit,
                            strengthUnitInput = nextStrengthUnit,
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
                    val l2SearchName = (reconciled.cleanDrugName ?: resolvedDrugName)
                        ?.let { MedicineBoxCatalogStrengthReconciler.stripStrengthSuffixFromName(it) }
                        ?.takeIf { it.isNotBlank() }
                        ?: _uiState.value.drugNameInput
                    runThreeTierMatching(
                        drugName = l2SearchName,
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
                        submitErrorRes = R.string.medicine_box_err_ocr_failed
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
                knownStrengthOptions = emptyList(),
                strengthCheckStatus = StrengthCheckStatus(),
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
                submitErrorRes = null
            )
        }
    }

    fun applyRawOcrLineAsDrugName(rawLine: String) {
        val cleaned = rawLine.trim()
        if (cleaned.isEmpty()) return
        _uiState.update {
            it.copy(
                drugNameInput = cleaned,
                knownStrengthOptions = emptyList(),
                strengthCheckStatus = StrengthCheckStatus(),
                selectedFormulation = null,
                selectedFormulationDetail = null,
                selectedVariantId = null,
                validationError = null
            )
        }
        scheduleL2Search(cleaned, _uiState.value.releaseMechanism)
    }

    private suspend fun findCatalogFormulationDetailsFromRawLines(
        rawLines: List<String>,
        parsedDrugName: String?
    ): List<ClinicalFormulationDetailDto> {
        val queries = linkedSetOf<String>()
        if (!parsedDrugName.isNullOrBlank()) {
            val trimmedParsed = parsedDrugName.trim()
            if (DrugBoxTextParser.isPlausibleDrugName(trimmedParsed)) {
                queries += trimmedParsed
            }
            val strippedParsed = MedicineBoxCatalogStrengthReconciler
                .stripStrengthSuffixFromName(trimmedParsed)
            if (DrugBoxTextParser.isPlausibleDrugName(strippedParsed)) {
                queries += strippedParsed
            }
        }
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
        val formulations = linkedMapOf<String, ClinicalFormulationDto>()
        for (q in queries.take(16)) {
            val hits = runCatching {
                catalogReader.searchFormulations(q, limit = 10)
            }.getOrDefault(emptyList())
            for (hit in hits) {
                formulations.putIfAbsent(hit.formulationId, hit)
            }
        }
        if (formulations.isEmpty()) return emptyList()
        return formulations.values
            .take(12)
            .mapNotNull { frm ->
                runCatching { catalogReader.getFormulationDetail(frm.formulationId) }.getOrNull()
            }
    }

    fun onBarcodeScanned(rawCode: String) {
        val trimmed = rawCode.trim()
        if (trimmed.isEmpty()) return
        _uiState.update {
            it.copy(
                rawCodeInput = trimmed,
                isBarcodeScannerPaused = true,
                submitErrorRes = null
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
                    knownStrengthOptions = emptyList(),
                    strengthCheckStatus = StrengthCheckStatus(),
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
                    submitErrorRes = null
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
                    val isZh = SubstanceLocalizationHelper.isChinese()
                    state.copy(
                        resolvedCodeType = parsed.codeType,
                        barcodeResolvedLabel = parsed.codeType.name,
                        lotNumberInput = parsed.lotNumber.orEmpty(),
                        expiryEpochDay = resolvedExpiry,
                        expirySource = resolvedExpirySource,
                        selectedFormulationDetail = detail,
                        selectedFormulation = matchedForm,
                        selectedVariantId = matchedVariant?.variantId,
                        drugNameInput = matchedForm?.localizedGenericName(isZh).orEmpty(),
                        releaseMechanism = matchedForm?.releaseMechanism,
                        approvalOrNdcInput = matchedVariant?.approvalNumber
                            ?: if (parsed.codeType == BatchCodeType.NDC) parsed.rawCode else "",
                        manufacturerInput = matchedVariant?.localizedManufacturer(isZh).orEmpty(),
                        brandNameInput = matchedVariant?.localizedBrandName(isZh).orEmpty(),
                        originType = matchedVariant?.originType ?: ProductOriginType.UNKNOWN,
                        quantityInput = matchedVariant?.unitsPerPack
                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                            .orEmpty(),
                        qtyUnitInput = matchedVariant?.localizedQuantityUnit(isZh) ?: state.qtyUnitInput,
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
                        submitErrorRes = R.string.medicine_box_err_barcode_failed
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
                knownStrengthOptions = if (changed) emptyList() else state.knownStrengthOptions,
                strengthCheckStatus = if (changed) StrengthCheckStatus() else state.strengthCheckStatus,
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
            val displayName = MedicineBoxCatalogStrengthReconciler.localizedFormulationName(
                candidate.formulation,
                isPreferEn()
            )
            val singleStrength = MedicineBoxCatalogStrengthReconciler.extractSingleComponentStrength(detail)
            val currentCandidates = _uiState.value.l2Candidates
            val updatedKnownOptions = if (detail != null) {
                val candidateDetails = withContext(Dispatchers.IO) {
                    currentCandidates
                        .map { it.formulation.formulationId }
                        .distinct()
                        .take(6)
                        .mapNotNull { id ->
                            if (id == detail.formulation.formulationId) {
                                detail
                            } else {
                                runCatching { catalogReader.getFormulationDetail(id) }.getOrNull()
                            }
                        }
                }
                MedicineBoxCatalogStrengthReconciler.buildKnownStrengthOptions(
                    candidateDetails = (listOf(detail) + candidateDetails),
                    anchor = detail,
                    preferredRelease = candidate.formulation.releaseMechanism
                )
            } else {
                emptyList()
            }

            _uiState.update { state ->
                state.copy(
                    selectedFormulationDetail = detail,
                    selectedFormulation = detail?.formulation ?: candidate.formulation,
                    selectedVariantId = null,
                    releaseMechanism = candidate.formulation.releaseMechanism,
                    drugNameInput = displayName,
                    strengthPerUnitInput = singleStrength
                        ?.let { MedicineBoxMassFormatter.formatQuantity(it.first) }
                        ?: state.strengthPerUnitInput,
                    strengthUnitInput = singleStrength?.second ?: state.strengthUnitInput,
                    knownStrengthOptions = if (updatedKnownOptions.isNotEmpty()) {
                        updatedKnownOptions
                    } else if (state.knownStrengthOptions.any {
                            it.formulation.formulationId == candidate.formulation.formulationId
                        }
                    ) {
                        state.knownStrengthOptions
                    } else {
                        emptyList()
                    },
                    strengthCheckStatus = if (singleStrength != null) {
                        StrengthCheckStatus(kind = StrengthReconciliationKind.MATCHED)
                    } else {
                        StrengthCheckStatus()
                    },
                    validationError = null
                )
            }
        }
    }

    fun selectCatalogStrengthOption(option: CatalogStrengthOption) {
        val displayName = MedicineBoxCatalogStrengthReconciler.localizedFormulationName(
            option.formulation,
            isPreferEn()
        )
        _uiState.update { state ->
            state.copy(
                selectedFormulationDetail = option.detail,
                selectedFormulation = option.formulation,
                selectedVariantId = null,
                releaseMechanism = option.formulation.releaseMechanism,
                drugNameInput = displayName,
                strengthPerUnitInput = MedicineBoxMassFormatter.formatQuantity(option.strengthValue),
                strengthUnitInput = option.strengthUnit,
                strengthCheckStatus = StrengthCheckStatus(kind = StrengthReconciliationKind.MATCHED),
                validationError = null
            )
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
        _uiState.update { state ->
            reconcileManualStrengthInput(state.copy(strengthPerUnitInput = value, validationError = null))
        }
    }

    fun updateStrengthUnit(value: String) {
        _uiState.update { state ->
            reconcileManualStrengthInput(state.copy(strengthUnitInput = value, validationError = null))
        }
    }

    private fun reconcileManualStrengthInput(nextState: MedicineBoxInboundUiState): MedicineBoxInboundUiState {
        if (nextState.knownStrengthOptions.isEmpty()) {
            return nextState.copy(strengthCheckStatus = StrengthCheckStatus())
        }
        val (matchedOption, status) = MedicineBoxCatalogStrengthReconciler.evaluateManualStrength(
            strengthText = nextState.strengthPerUnitInput,
            strengthUnit = nextState.strengthUnitInput,
            knownStrengthOptions = nextState.knownStrengthOptions
        )
        return if (matchedOption != null) {
            nextState.copy(
                selectedFormulationDetail = matchedOption.detail,
                selectedFormulation = matchedOption.formulation,
                selectedVariantId = if (matchedOption.formulation.formulationId == nextState.selectedFormulation?.formulationId) {
                    nextState.selectedVariantId
                } else {
                    null
                },
                releaseMechanism = matchedOption.formulation.releaseMechanism,
                drugNameInput = MedicineBoxCatalogStrengthReconciler.localizedFormulationName(
                    matchedOption.formulation,
                    isPreferEn()
                ),
                strengthCheckStatus = status
            )
        } else {
            val cleanName = if (nextState.drugNameInput.isNotBlank()) {
                MedicineBoxCatalogStrengthReconciler.stripStrengthSuffixFromName(nextState.drugNameInput)
                    .ifBlank { nextState.drugNameInput }
            } else {
                nextState.drugNameInput
            }
            nextState.copy(
                selectedFormulationDetail = null,
                selectedFormulation = null,
                selectedVariantId = null,
                drugNameInput = cleanName,
                strengthCheckStatus = status
            )
        }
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
            it.copy(isSubmitting = true, validationError = null, submitErrorRes = null)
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
                    } catch (_: Exception) {
                        CoordinatorActionResult.Rejected("SAVE_FAILED")
                    }
                }
                when (result) {
                    is CoordinatorActionResult.Success -> {
                        _uiState.update {
                            it.copy(submittedSuccessfully = true)
                        }
                    }
                    is CoordinatorActionResult.Rejected -> {
                        val errRes = if (
                            result.code == DomainMessageCode.COORDINATOR_DUPLICATE_TRACE_CODE ||
                            result.reason.contains("trace code", ignoreCase = true)
                        ) {
                            R.string.medicine_box_err_duplicate_trace
                        } else {
                            R.string.medicine_box_err_save_failed
                        }
                        _uiState.update {
                            it.copy(submitErrorRes = errRes)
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
                    maxCandidates = 6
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
                maxCandidates = 6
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
                val hasPreResolvedStrength = state.strengthPerUnitInput.isNotBlank()
                state.copy(
                    selfLearningHit = true,
                    l2Candidates = matchResult.l2Candidates,
                    selectedFormulationDetail = state.selectedFormulationDetail ?: learnedDetail,
                    selectedFormulation = state.selectedFormulation ?: learnedDetail?.formulation,
                    selectedVariantId = src.variantId ?: state.selectedVariantId,
                    drugNameInput = state.drugNameInput.ifBlank {
                        learnedDetail?.formulation?.genericNameZh ?: src.legacyName.orEmpty()
                    },
                    strengthPerUnitInput = state.strengthPerUnitInput.ifBlank {
                        src.strengthPerUnit?.let { MedicineBoxMassFormatter.formatQuantity(it) }.orEmpty()
                    },
                    strengthUnitInput = if (hasPreResolvedStrength) {
                        state.strengthUnitInput
                    } else {
                        src.strengthUnit?.takeIf { it.isNotBlank() } ?: state.strengthUnitInput
                    },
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

    private fun isPreferEn(): Boolean {
        return !_uiState.value.isCnRegion &&
            !Locale.getDefault().language.equals("zh", ignoreCase = true)
    }

    private fun com.isaakhanimann.journal.data.ocr.DrugBoxParsedDraft.approvalOrNdcRawOrNorm(): String? {
        return approvalOrNdcNumber ?: approvalOrNdcNormalized
    }

    private fun guessOriginType(approvalText: String?): ProductOriginType =
        DrugBoxTextParser.guessOriginType(approvalText)

    private companion object {
        const val L2_SEARCH_DEBOUNCE_MS = 250L
        val RAW_LINE_SPLIT_REGEX = Regex("""[\s()（）/，,、:：]+""")
    }
}
