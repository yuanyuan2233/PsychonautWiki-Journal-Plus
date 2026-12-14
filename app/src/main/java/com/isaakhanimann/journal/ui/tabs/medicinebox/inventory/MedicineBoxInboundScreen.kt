package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism

/**
 * 药盒入库大表单：
 * - 顶部 3 模式切换：拍药盒 OCR（默认）｜ 扫条码 / GS1 ｜ 直接手填；
 * - OCR 主面 + 补拍效期面双面累积，三层零 L3 黑洞匹配（本机历史自学习 -> L2 释药候选 -> 兜底手填）；
 * - 遵循 RegionProfile (CN / GLOBAL) 优先展示对应字段，低频字段折叠收起；
 * - 年月网格快捷效期选择器（默认该月最后一天 + 可选精确到日）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicineBoxInboundScreen(
    initialRawCode: String?,
    onNavigateBack: () -> Unit,
    onNavigateToPrescriptionInbound: () -> Unit = {},
    viewModel: MedicineBoxInboundViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    var showExpiryPicker by remember { mutableStateOf(false) }

    LaunchedEffect(initialRawCode) {
        viewModel.applyInitialRawCode(initialRawCode)
    }

    LaunchedEffect(uiState.submittedSuccessfully) {
        if (uiState.submittedSuccessfully) {
            onNavigateBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.medicine_box_inbound_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.medicine_box_action_back)
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 顶部 3 模式切换条
            item(key = "mode_selector") {
                val modes = listOf(
                    InboundEntryMode.OCR to stringResource(R.string.medicine_box_inbound_mode_ocr),
                    InboundEntryMode.BARCODE to stringResource(R.string.medicine_box_inbound_mode_barcode),
                    InboundEntryMode.MANUAL to stringResource(R.string.medicine_box_inbound_mode_manual)
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = uiState.mode == mode,
                            onClick = { viewModel.selectMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
                        ) {
                            Text(text = label, maxLines = 1)
                        }
                    }
                }
            }

            item(key = "switch_to_prescription_inbound") {
                OutlinedButton(
                    onClick = onNavigateToPrescriptionInbound,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.prescription_switch_from_box_inbound))
                }
            }

            // 模式 1：拍药盒 OCR 主入口
            if (uiState.mode == InboundEntryMode.OCR) {
                item(key = "ocr_capture_card") {
                    val statusText = when (uiState.ocrBannerStatus) {
                        OcrBannerStatus.PRIMARY_CAPTURED -> stringResource(R.string.medicine_box_ocr_primary_done)
                        OcrBannerStatus.EXPIRY_MERGED -> stringResource(R.string.medicine_box_ocr_expiry_done)
                        OcrBannerStatus.NO_TEXT_FOUND -> stringResource(R.string.medicine_box_ocr_no_text)
                        OcrBannerStatus.NONE -> null
                    }
                    CameraOcrCaptureCard(
                        activeFaceRole = uiState.activeFaceRole,
                        isRecognizing = uiState.isRecognizingOcr,
                        isOcrModelReady = uiState.isOcrModelReady,
                        statusMessage = statusText,
                        recognizedLines = uiState.captureSession.merged().rawLines,
                        onSelectFaceRole = viewModel::selectFaceRole,
                        onFrameCaptured = viewModel::onOcrFrameCaptured,
                        onSelectRawLineAsDrugName = viewModel::applyRawOcrLineAsDrugName,
                        onResetCapture = viewModel::resetOcrCapture
                    )
                }
            }

            // 模式 2：辅助扫码 / GS1
            if (uiState.mode == InboundEntryMode.BARCODE) {
                item(key = "barcode_scanner") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CameraBarcodeScannerSection(
                            isPaused = uiState.isBarcodeScannerPaused,
                            onResumeScan = viewModel::resumeBarcodeScan,
                            onCodeScanned = viewModel::onBarcodeScanned
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = uiState.rawCodeInput,
                                onValueChange = viewModel::updateRawCodeInput,
                                label = { Text(stringResource(R.string.medicine_box_barcode_raw_label)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = { viewModel.resolveBarcode() },
                                enabled = uiState.rawCodeInput.isNotBlank() && !uiState.isSubmitting
                            ) {
                                Text(stringResource(R.string.medicine_box_barcode_resolve))
                            }
                        }
                        uiState.barcodeResolvedLabel?.let { label ->
                            Text(
                                text = stringResource(R.string.medicine_box_barcode_resolved_hint, label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // 本机自学习命中提示胶囊
            if (uiState.selfLearningHit) {
                item(key = "self_learning_badge") {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.medicine_box_self_learning_badge),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            // 核心表单字段：药品名称 + L2 横向 Top-3 剂型候选
            item(key = "drug_name_and_l2") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.drugNameInput,
                        onValueChange = viewModel::updateDrugName,
                        label = {
                            Text(
                                if (uiState.isCnRegion) {
                                    stringResource(R.string.medicine_box_field_drug_name_cn)
                                } else {
                                    stringResource(R.string.medicine_box_field_drug_name_global)
                                }
                            )
                        },
                        singleLine = true,
                        isError = uiState.validationError == InboundValidationError.EMPTY_DRUG_NAME,
                        modifier = Modifier.fillMaxWidth()
                    )

                    uiState.selectedFormulation?.let { bound ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.medicine_box_l2_bound_hint,
                                    "${localizedFormulationName(bound)} (${releaseMechanismLabel(bound.releaseMechanism)})"
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::clearSelectedFormulation) {
                                Text(stringResource(R.string.medicine_box_l2_clear_selection))
                            }
                        }
                    }

                    if (uiState.l2Candidates.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.medicine_box_l2_candidates_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(
                                items = uiState.l2Candidates,
                                key = { it.formulation.formulationId }
                            ) { candidate ->
                                val isSelected = uiState.selectedFormulation?.formulationId ==
                                    candidate.formulation.formulationId
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { viewModel.selectL2Candidate(candidate) },
                                    leadingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = {
                                        Text(
                                            text = "${localizedFormulationName(candidate.formulation)} · ${releaseMechanismLabel(candidate.formulation.releaseMechanism)}"
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 区域专属主字段：CN 优先国药准字+国产/进口；GLOBAL 优先 NDC
            item(key = "region_approval_field") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.approvalOrNdcInput,
                        onValueChange = viewModel::updateApprovalOrNdc,
                        label = {
                            Text(
                                if (uiState.isCnRegion) {
                                    stringResource(R.string.medicine_box_field_approval_cn)
                                } else {
                                    stringResource(R.string.medicine_box_field_ndc_global)
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (uiState.isCnRegion) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.medicine_box_field_origin),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val originOptions = listOf(
                                ProductOriginType.DOMESTIC to stringResource(R.string.medicine_box_origin_domestic),
                                ProductOriginType.IMPORTED to stringResource(R.string.medicine_box_origin_imported),
                                ProductOriginType.UNKNOWN to stringResource(R.string.medicine_box_origin_unknown)
                            )
                            originOptions.forEach { (origin, label) ->
                                FilterChip(
                                    selected = uiState.originType == origin,
                                    onClick = { viewModel.selectOriginType(origin) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }

            // 数量与单位 + 单片含量与单位
            item(key = "quantity_and_strength") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = uiState.quantityInput,
                            onValueChange = viewModel::updateQuantity,
                            label = { Text(stringResource(R.string.medicine_box_field_quantity)) },
                            singleLine = true,
                            isError = uiState.validationError == InboundValidationError.INVALID_QUANTITY,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1.2f)
                        )
                        OutlinedTextField(
                            value = uiState.qtyUnitInput,
                            onValueChange = viewModel::updateQtyUnit,
                            label = { Text(stringResource(R.string.medicine_box_field_qty_unit)) },
                            singleLine = true,
                            isError = uiState.validationError == InboundValidationError.EMPTY_QTY_UNIT,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    val quickQtyUnits = if (uiState.isCnRegion) {
                        listOf("tablet", "capsule", "sachet", "ampoule")
                            .map { UnitAndProfileLocalization.localizeUnit(it, isZh = true) } +
                            listOf("mL", UnitAndProfileLocalization.localizeUnit("patch", isZh = true))
                    } else {
                        listOf("tablets", "capsules", "mL", "patches", "vials")
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(quickQtyUnits) { unit ->
                            FilterChip(
                                selected = uiState.qtyUnitInput == unit,
                                onClick = { viewModel.updateQtyUnit(unit) },
                                label = { Text(unit) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = uiState.strengthPerUnitInput,
                            onValueChange = viewModel::updateStrengthPerUnit,
                            label = { Text(stringResource(R.string.medicine_box_field_strength)) },
                            singleLine = true,
                            isError = uiState.validationError == InboundValidationError.INVALID_STRENGTH,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1.2f)
                        )
                        OutlinedTextField(
                            value = uiState.strengthUnitInput,
                            onValueChange = viewModel::updateStrengthUnit,
                            label = { Text(stringResource(R.string.medicine_box_field_strength_unit)) },
                            singleLine = true,
                            isError = uiState.validationError == InboundValidationError.EMPTY_STRENGTH_UNIT,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    val quickStrengthUnits = listOf("mg", "mcg", "g", "mL", "IU")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(quickStrengthUnits) { unit ->
                            FilterChip(
                                selected = uiState.strengthUnitInput == unit,
                                onClick = { viewModel.updateStrengthUnit(unit) },
                                label = { Text(unit) }
                            )
                        }
                    }

                    val strengthStatus = uiState.strengthCheckStatus
                    when (strengthStatus.kind) {
                        StrengthReconciliationKind.CALIBRATED_FROM_OCR -> {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.medicine_box_strength_calibrated_hint,
                                        strengthStatus.ocrValue
                                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                            ?: uiState.strengthPerUnitInput,
                                        strengthStatus.ocrUnit ?: uiState.strengthUnitInput,
                                        strengthStatus.suggestedValue
                                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                            ?: uiState.strengthPerUnitInput,
                                        strengthStatus.suggestedUnit ?: uiState.strengthUnitInput
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        StrengthReconciliationKind.MISMATCH_WITH_CATALOG -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.medicine_box_strength_mismatch_hint,
                                        strengthStatus.ocrValue
                                            ?.let { MedicineBoxMassFormatter.formatQuantity(it) }
                                            ?: uiState.strengthPerUnitInput,
                                        strengthStatus.ocrUnit ?: uiState.strengthUnitInput
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        StrengthReconciliationKind.NEEDS_SELECTION -> {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.medicine_box_strength_select_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        else -> Unit
                    }

                    if (uiState.knownStrengthOptions.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.medicine_box_catalog_strengths_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(
                                items = uiState.knownStrengthOptions,
                                key = { it.formulation.formulationId }
                            ) { option ->
                                val selected =
                                    uiState.selectedFormulation?.formulationId == option.formulation.formulationId
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.selectCatalogStrengthOption(option) },
                                    leadingIcon = if (selected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = {
                                        Text(
                                            "${MedicineBoxMassFormatter.formatQuantity(option.strengthValue)} ${option.strengthUnit}"
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 有效期快捷选择 + 批号
            item(key = "expiry_and_lot") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedCard(
                        onClick = { showExpiryPicker = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.medicine_box_field_expiry),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = uiState.expiryEpochDay?.let {
                                        MedicineBoxDateFormatter.formatEpochDay(it)
                                    } ?: stringResource(R.string.medicine_box_expiry_unknown),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CalendarMonth,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(R.string.medicine_box_field_expiry_pick),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = uiState.lotNumberInput,
                        onValueChange = viewModel::updateLotNumber,
                        label = { Text(stringResource(R.string.medicine_box_field_lot)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 低频可选字段折叠区
            item(key = "more_optional_section") {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.medicine_box_field_more_section),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = viewModel::toggleMoreSection) {
                                Icon(
                                    imageVector = if (uiState.isMoreSectionExpanded) {
                                        Icons.Outlined.ExpandLess
                                    } else {
                                        Icons.Outlined.ExpandMore
                                    },
                                    contentDescription = null
                                )
                            }
                        }

                        AnimatedVisibility(visible = uiState.isMoreSectionExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.medicine_box_field_release_mechanism),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(ReleaseMechanism.entries) { release ->
                                        FilterChip(
                                            selected = uiState.releaseMechanism == release,
                                            onClick = {
                                                val next = if (uiState.releaseMechanism == release) null else release
                                                viewModel.selectReleaseMechanism(next)
                                            },
                                            label = { Text(releaseMechanismLabel(release)) }
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = uiState.manufacturerInput,
                                    onValueChange = viewModel::updateManufacturer,
                                    label = { Text(stringResource(R.string.medicine_box_field_manufacturer)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = uiState.brandNameInput,
                                    onValueChange = viewModel::updateBrandName,
                                    label = { Text(stringResource(R.string.medicine_box_field_brand_name)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = uiState.pharmacyNameInput,
                                    onValueChange = viewModel::updatePharmacyName,
                                    label = { Text(stringResource(R.string.medicine_box_field_pharmacy)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = uiState.noteInput,
                                    onValueChange = viewModel::updateNote,
                                    label = { Text(stringResource(R.string.medicine_box_field_note)) },
                                    minLines = 2,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            // 错误提示与提交按钮
            item(key = "submit_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.validationError?.let { error ->
                        Text(
                            text = inboundValidationErrorText(error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    uiState.submitErrorRes?.let { errorRes ->
                        Text(
                            text = stringResource(errorRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Button(
                        onClick = viewModel::submitInbound,
                        enabled = !uiState.isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        if (uiState.isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.medicine_box_inbound_saving))
                        } else {
                            Text(stringResource(R.string.medicine_box_action_save_inbound))
                        }
                    }
                }
            }
        }
    }

    if (showExpiryPicker) {
        ExpiryYearMonthPickerDialog(
            initialEpochDay = uiState.expiryEpochDay,
            onDismiss = { showExpiryPicker = false },
            onClear = {
                viewModel.updateExpiryEpochDay(null)
                showExpiryPicker = false
            },
            onConfirm = { epochDay ->
                viewModel.updateExpiryEpochDay(epochDay)
                showExpiryPicker = false
            }
        )
    }
}
