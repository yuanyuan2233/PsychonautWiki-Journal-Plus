package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.ui.theme.horizontalPadding

/**
 * 分支 D 专属入口：MapLibre 云端药物地图页。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实实现。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DrugMapEntry(
    initialConceptId: String? = null,
    initialQuery: String? = null,
    onNavigateBack: () -> Unit,
    onNavigateToContributionDraft: (pharmacyId: String?, conceptId: String?) -> Unit = { _, _ -> }
) {
    val viewModel: DrugMapViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isDarkTheme = isSystemInDarkTheme()
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.onPerformCoarseLocation(context)
        } else {
            viewModel.onPerformCoarseLocation(context)
        }
    }

    LaunchedEffect(initialConceptId, initialQuery) {
        viewModel.initialize(initialConceptId, initialQuery, isDarkTheme)
    }

    LaunchedEffect(isDarkTheme) {
        viewModel.onDarkThemeChanged(isDarkTheme)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.drugmap_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::onToggleViewMode) {
                        Icon(
                            imageVector = if (uiState.isListViewMode) Icons.Default.Map else Icons.Default.List,
                            contentDescription = stringResource(
                                if (uiState.isListViewMode) R.string.drugmap_toggle_map_view else R.string.drugmap_toggle_list_view
                            )
                        )
                    }
                    IconButton(
                        onClick = {
                            if (LocationLookupHelper.hasCoarseLocationPermission(context)) {
                                viewModel.onPerformCoarseLocation(context)
                            } else {
                                locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.MyLocation,
                            contentDescription = stringResource(R.string.drugmap_action_coarse_location)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (uiState.isPureOfflineEnabled) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPadding, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WifiOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = stringResource(R.string.drugmap_offline_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            if (!uiState.hasInstalledRegionPack && uiState.isShowcaseModeActive) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.drugmap_showcase_banner),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp)
                    )
                }
            }

            uiState.statusBannerMessage?.let { statusMsg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPadding, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = viewModel::onDismissStatusMessage) {
                            Icon(imageVector = Icons.Default.Close, contentDescription = null)
                        }
                    }
                }
            }

            if (uiState.showCityGuideCard) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.drugmap_city_guide_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.availableRegions.forEach { regionCode ->
                                FilterChip(
                                    selected = uiState.selectedRegionCode == regionCode,
                                    onClick = { viewModel.onSelectRegion(regionCode) },
                                    label = {
                                        Text(
                                            text = if (regionCode == "cn-shanghai") {
                                                stringResource(R.string.drugmap_city_shanghai)
                                            } else {
                                                regionCode
                                            }
                                        )
                                    }
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = viewModel::onUseShanghaiShowcase) {
                                Text(text = stringResource(R.string.drugmap_action_use_shanghai_example))
                            }
                            OutlinedButton(
                                onClick = viewModel::onTriggerDownloadCityPack,
                                enabled = !uiState.isDownloadingCityPack
                            ) {
                                Icon(imageVector = Icons.Default.Download, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = stringResource(R.string.drugmap_action_download_city_pack))
                            }
                            OutlinedButton(
                                onClick = {
                                    if (LocationLookupHelper.hasCoarseLocationPermission(context)) {
                                        viewModel.onPerformCoarseLocation(context)
                                    } else {
                                        locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    }
                                }
                            ) {
                                Icon(imageVector = Icons.Default.MyLocation, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = stringResource(R.string.drugmap_action_coarse_location))
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = uiState.query,
                    onValueChange = viewModel::onQueryChanged,
                    placeholder = { Text(text = stringResource(R.string.drugmap_search_placeholder)) },
                    leadingIcon = { Icon(imageVector = Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = uiState.medicalInsuranceOnly,
                        onClick = viewModel::onToggleMedicalInsuranceOnly,
                        label = { Text(text = stringResource(R.string.drugmap_filter_insurance)) }
                    )
                    FilterChip(
                        selected = uiState.open24hOnly,
                        onClick = viewModel::onToggleOpen24hOnly,
                        label = { Text(text = stringResource(R.string.drugmap_filter_24h)) }
                    )
                    if (!uiState.conceptIdFilter.isNullOrBlank()) {
                        AssistChip(
                            onClick = viewModel::onClearConceptFilter,
                            label = { Text(text = stringResource(R.string.drugmap_filter_concept_clear)) },
                            trailingIcon = { Icon(imageVector = Icons.Default.Close, contentDescription = null) }
                        )
                    }
                    OutlinedButton(
                        onClick = { onNavigateToContributionDraft(null, uiState.conceptIdFilter) }
                    ) {
                        Text(text = stringResource(R.string.drugmap_contribution_title))
                    }
                }
            }

            if (uiState.isListViewMode) {
                PharmacyListContent(
                    pharmacies = uiState.pharmacies,
                    savedIds = uiState.savedPharmacyIds,
                    onSelectPharmacy = viewModel::onSelectPharmacy,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Column(modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.55f)
                    ) {
                        DrugMapViewport(
                            styleConfig = uiState.styleConfig,
                            isPureOfflineEnabled = uiState.isPureOfflineEnabled,
                            pharmacies = uiState.pharmacies,
                            cameraBounds = uiState.cameraBounds,
                            focusCoordinate = uiState.focusCoordinate,
                            onSelectPharmacy = viewModel::onSelectPharmacy,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    HorizontalDivider()
                    PharmacyListContent(
                        pharmacies = uiState.pharmacies,
                        savedIds = uiState.savedPharmacyIds,
                        onSelectPharmacy = viewModel::onSelectPharmacy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.45f)
                    )
                }
            }
        }
    }

    uiState.selectedDetail?.let { detail ->
        val poi = detail.pharmacy
        ModalBottomSheet(onDismissRequest = viewModel::onDismissPharmacyDetail) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = poi.nameZh,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.drugmap_detail_snapshot_date, poi.snapshotDate),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = viewModel::onToggleSaveSelectedPharmacy) {
                        Icon(
                            imageVector = if (detail.isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = stringResource(
                                if (detail.isSaved) R.string.drugmap_action_unsave_pharmacy else R.string.drugmap_action_save_pharmacy
                            ),
                            tint = if (detail.isSaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.drugmap_detail_address, poi.addressZh),
                    style = MaterialTheme.typography.bodyMedium
                )
                poi.phone?.let { phone ->
                    Text(
                        text = stringResource(R.string.drugmap_detail_phone, phone),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                poi.openingHoursZh?.let { hours ->
                    Text(
                        text = stringResource(R.string.drugmap_detail_hours, hours),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                detail.dispensingNoteZh?.let { note ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                HorizontalDivider()
                Text(
                    text = stringResource(R.string.drugmap_detail_hints_title),
                    style = MaterialTheme.typography.titleSmall
                )
                if (detail.hints.isEmpty()) {
                    Text(
                        text = stringResource(R.string.drugmap_detail_no_hints),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    detail.hints.forEach { hint ->
                        Text(
                            text = "• ${hint.conceptId} · ${hint.availabilityTag} (${hint.sourceType})",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                val copiedToast = stringResource(R.string.drugmap_copied_toast)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = viewModel::onToggleSaveSelectedPharmacy) {
                        Text(
                            text = stringResource(
                                if (detail.isSaved) R.string.drugmap_action_unsave_pharmacy else R.string.drugmap_action_save_pharmacy
                            )
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val textToCopy = MedicalInsuranceQueryIntentHelper.buildCopyText(
                                genericNameZh = detail.copyGenericNameZh,
                                approvalNumber = detail.copyApprovalNumber
                            )
                            clipboardManager.setText(AnnotatedString(textToCopy))
                            Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(imageVector = Icons.Default.ContentCopy, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = stringResource(R.string.drugmap_action_copy_drug_info))
                    }
                    OutlinedButton(
                        onClick = {
                            MedicalInsuranceQueryIntentHelper.openSafeBrowserLookup(
                                context = context,
                                query = detail.copyGenericNameZh
                            )
                        }
                    ) {
                        Icon(imageVector = Icons.Default.OpenInBrowser, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = stringResource(R.string.drugmap_action_open_nhsa))
                    }
                    Button(
                        onClick = {
                            val targetConcept = uiState.conceptIdFilter ?: detail.hints.firstOrNull()?.conceptId
                            viewModel.onDismissPharmacyDetail()
                            onNavigateToContributionDraft(poi.pharmacyId, targetConcept)
                        }
                    ) {
                        Text(text = stringResource(R.string.drugmap_action_report_supply))
                    }
                }
            }
        }
    }
}

@Composable
private fun PharmacyListContent(
    pharmacies: List<PharmacyPoiDto>,
    savedIds: Set<String>,
    onSelectPharmacy: (PharmacyPoiDto) -> Unit,
    modifier: Modifier = Modifier
) {
    if (pharmacies.isEmpty()) {
        Box(
            modifier = modifier.padding(horizontal = horizontalPadding, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.drugmap_empty_result),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier.padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(pharmacies, key = { it.pharmacyId }) { poi ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectPharmacy(poi) }
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = poi.nameZh,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (poi.pharmacyId in savedIds) {
                            Text(
                                text = stringResource(R.string.drugmap_badge_saved),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Text(
                        text = poi.addressZh,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        poi.districtZh?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (poi.isMedicalInsurance) {
                            Text(
                                text = stringResource(R.string.drugmap_badge_insurance),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (poi.is24h) {
                            Text(
                                text = stringResource(R.string.drugmap_badge_24h),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 分支 D 专属入口：药房供给脱敏上报草稿页。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DrugMapContributionDraftEntry(
    pharmacyId: String? = null,
    conceptId: String? = null,
    onNavigateBack: () -> Unit
) {
    val viewModel: DrugMapContributionDraftViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(pharmacyId, conceptId) {
        viewModel.initialize(pharmacyId, conceptId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.drugmap_contribution_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = horizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PrivacyTip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = stringResource(R.string.drugmap_privacy_zero_pii_banner),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val options = listOf(
                    DrugMapContributionType.PHARMACY_STOCK_SIGHTING to stringResource(R.string.drugmap_contribution_type_sighting),
                    DrugMapContributionType.DRUG_SPEC_CORRECTION to stringResource(R.string.drugmap_contribution_type_correction)
                )
                options.forEachIndexed { index, (type, label) ->
                    SegmentedButton(
                        selected = uiState.contributionType == type,
                        onClick = { viewModel.onTypeChanged(type) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size)
                    ) {
                        Text(text = label)
                    }
                }
            }

            OutlinedTextField(
                value = uiState.pharmacyNameZh,
                onValueChange = viewModel::onPharmacyNameChanged,
                label = { Text(text = stringResource(R.string.drugmap_field_pharmacy_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = uiState.genericNameZh,
                onValueChange = viewModel::onGenericNameChanged,
                label = { Text(text = stringResource(R.string.drugmap_field_generic_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = uiState.approvalNumber,
                onValueChange = viewModel::onApprovalNumberChanged,
                label = { Text(text = stringResource(R.string.drugmap_field_approval_number)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (uiState.contributionType == DrugMapContributionType.DRUG_SPEC_CORRECTION) {
                OutlinedTextField(
                    value = uiState.specLabelZh,
                    onValueChange = viewModel::onSpecLabelChanged,
                    label = { Text(text = stringResource(R.string.drugmap_field_spec_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tags = listOf(
                        AvailabilitySightingTag.IN_STOCK to R.string.drugmap_availability_in_stock,
                        AvailabilitySightingTag.PRESCRIPTION_REQUIRED to R.string.drugmap_availability_rx,
                        AvailabilitySightingTag.CONTROLLED_PSYCH_II to R.string.drugmap_availability_psych_ii,
                        AvailabilitySightingTag.OUT_OF_STOCK to R.string.drugmap_availability_out_of_stock
                    )
                    tags.forEach { (tag, labelRes) ->
                        FilterChip(
                            selected = uiState.availabilityTag == tag,
                            onClick = { viewModel.onAvailabilityTagChanged(tag) },
                            label = { Text(text = stringResource(labelRes)) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = uiState.noteZh,
                onValueChange = viewModel::onNoteChanged,
                label = { Text(text = stringResource(R.string.drugmap_field_note)) },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            uiState.validationError?.let { errorMsg ->
                Text(
                    text = errorMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.onSubmit(saveAsDraftOnly = true) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(text = stringResource(R.string.drugmap_action_save_draft))
                }
                Button(
                    onClick = { viewModel.onSubmit(saveAsDraftOnly = false) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(text = stringResource(R.string.drugmap_action_submit_queue))
                }
            }

            Text(
                text = stringResource(R.string.drugmap_outbox_status_summary, uiState.outboxCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            uiState.lastSavedDraft?.let { saved ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.drugmap_draft_saved_notice,
                                saved.clientDraftUuid,
                                saved.status,
                                saved.createdAtEpochDay
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = saved.payloadJson,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }
    }
}
