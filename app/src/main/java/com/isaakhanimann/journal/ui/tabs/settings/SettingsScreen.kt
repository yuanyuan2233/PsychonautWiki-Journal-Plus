/*
 * Copyright (c) 2022-2023. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.ui.tabs.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ContactSupport
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.VERSION_NAME
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.datapack.DataPackSettingsSectionSlot
import com.isaakhanimann.journal.ui.tabs.settings.safer.SaferSettingsCardSlot
import com.isaakhanimann.journal.ui.theme.horizontalPadding
import com.isaakhanimann.journal.ui.utils.getStringOfPattern
import kotlinx.coroutines.launch
import java.time.Instant

@Preview
@Composable
fun SettingsPreview() {
    SettingsScreen(
        deleteEverything = {},
        navigateToFAQ = {},
        navigateToComboSettings = {},
        navigateToSubstanceColors = {},
        navigateToCustomUnits = {},
        importFile = {},
        exportFile = { _, _, _ -> },
        snackbarHostState = remember { SnackbarHostState() },
        areDosageDotsHidden = false,
        saveDosageDotsAreHidden = {},
        isTimelineHidden = false,
        saveIsTimelineHidden = {},
        areSubstanceHeightsIndependent = false,
        saveAreSubstanceHeightsIndependent = {},
        appLanguage = AppLanguage.FOLLOW_SYSTEM,
        saveAppLanguage = {},
    )
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    navigateToFAQ: () -> Unit,
    navigateToComboSettings: () -> Unit,
    navigateToSubstanceColors: () -> Unit,
    navigateToCustomUnits: () -> Unit,
    navigateToRoutineSchedules: () -> Unit = {},
    navigateToSaferUse: () -> Unit = {},
    navigateToDataPackManage: () -> Unit = {},
) {
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.snackbarEvents.collect { event ->
            viewModel.snackbarHostState.currentSnackbarData?.dismiss()
            viewModel.snackbarHostState.showSnackbar(
                message = context.getString(event.messageRes),
                duration = event.duration
            )
        }
    }
    SettingsScreen(
        navigateToFAQ = navigateToFAQ,
        navigateToComboSettings = navigateToComboSettings,
        navigateToSubstanceColors = navigateToSubstanceColors,
        navigateToCustomUnits = navigateToCustomUnits,
        navigateToRoutineSchedules = navigateToRoutineSchedules,
        navigateToSaferUse = navigateToSaferUse,
        navigateToDataPackManage = navigateToDataPackManage,
        deleteEverything = viewModel::deleteEverything,
        importFile = viewModel::importFile,
        exportFile = { uri, passphrase, includePrescriptions ->
            viewModel.exportFile(uri, passphrase, includePrescriptions)
        },
        importPassphrasePrompt = viewModel.importPassphrasePromptFlow.collectAsStateWithLifecycle().value,
        onSubmitImportPassphrase = viewModel::submitImportPassphrase,
        onDismissImportPassphrasePrompt = viewModel::dismissImportPassphrasePrompt,
        snackbarHostState = viewModel.snackbarHostState,
        areDosageDotsHidden = viewModel.areDosageDotsHiddenFlow.collectAsStateWithLifecycle().value,
        saveDosageDotsAreHidden = viewModel::saveDosageDotsAreHidden,
        isTimelineHidden = viewModel.isTimelineHiddenFlow.collectAsStateWithLifecycle().value,
        saveIsTimelineHidden = viewModel::saveIsTimelineHidden,
        areSubstanceHeightsIndependent = viewModel.areSubstanceHeightsIndependentFlow.collectAsStateWithLifecycle().value,
        saveAreSubstanceHeightsIndependent = viewModel::saveAreSubstanceHeightsIndependent,
        appLanguage = viewModel.appLanguageFlow.collectAsStateWithLifecycle().value,
        saveAppLanguage = viewModel::saveAppLanguage,
        isPureOfflineModeEnabled = viewModel.isPureOfflineModeEnabledFlow.collectAsStateWithLifecycle().value,
        updateCheckState = viewModel.updateCheckStateFlow.collectAsStateWithLifecycle().value,
        onCheckForUpdates = { viewModel.checkForUpdates() },
        onDismissUpdateDialog = viewModel::dismissUpdateDialog,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navigateToFAQ: () -> Unit,
    navigateToComboSettings: () -> Unit,
    navigateToSubstanceColors: () -> Unit,
    navigateToCustomUnits: () -> Unit,
    deleteEverything: () -> Unit,
    importFile: (uri: Uri) -> Unit,
    exportFile: (uri: Uri, passphrase: String?, includePrescriptions: Boolean) -> Unit,
    snackbarHostState: SnackbarHostState,
    areDosageDotsHidden: Boolean,
    saveDosageDotsAreHidden: (Boolean) -> Unit,
    isTimelineHidden: Boolean,
    saveIsTimelineHidden: (Boolean) -> Unit,
    areSubstanceHeightsIndependent: Boolean,
    saveAreSubstanceHeightsIndependent: (Boolean) -> Unit,
    appLanguage: AppLanguage,
    saveAppLanguage: (AppLanguage) -> Unit,
    navigateToRoutineSchedules: () -> Unit = {},
    navigateToSaferUse: () -> Unit = {},
    navigateToDataPackManage: () -> Unit = {},
    isPureOfflineModeEnabled: Boolean = false,
    updateCheckState: UpdateCheckUiState = UpdateCheckUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
    onDismissUpdateDialog: () -> Unit = {},
    importPassphrasePrompt: ImportPassphrasePromptState? = null,
    onSubmitImportPassphrase: (String) -> Unit = {},
    onDismissImportPassphrasePrompt: () -> Unit = {},
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val showSnackbarMessage: (Int) -> Unit = { messageRes ->
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = context.getString(messageRes),
                    duration = SnackbarDuration.Short
                )
            }
        }
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = horizontalPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            CardWithTitle(title = stringResource(R.string.settings_section_ui), innerPaddingHorizontal = 0.dp) {
                var isShowingLanguageDialog by remember { mutableStateOf(false) }
                SettingsButton(
                    imageVector = Icons.Outlined.Language,
                    text = "${stringResource(R.string.settings_language)}: ${stringResource(appLanguage.labelRes)}"
                ) {
                    isShowingLanguageDialog = true
                }
                if (isShowingLanguageDialog) {
                    AlertDialog(
                        onDismissRequest = { isShowingLanguageDialog = false },
                        title = { Text(stringResource(R.string.settings_language)) },
                        text = {
                            Column {
                                AppLanguage.entries.forEach { lang ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                saveAppLanguage(lang)
                                                isShowingLanguageDialog = false
                                            }
                                            .padding(vertical = 12.dp, horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = (lang == appLanguage),
                                            onClick = {
                                                saveAppLanguage(lang)
                                                isShowingLanguageDialog = false
                                            }
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(lang.labelRes),
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { isShowingLanguageDialog = false }) {
                                Text(stringResource(R.string.settings_cancel))
                            }
                        }
                    )
                }
                HorizontalDivider()
                SettingsButton(
                    imageVector = Icons.Outlined.Medication,
                    text = stringResource(R.string.settings_custom_units)
                ) {
                    navigateToCustomUnits()
                }
                HorizontalDivider()
                SettingsButton(
                    imageVector = Icons.Outlined.Alarm,
                    text = stringResource(R.string.routine_settings_item_title)
                ) {
                    navigateToRoutineSchedules()
                }
                HorizontalDivider()
                SettingsButton(
                    imageVector = Icons.Outlined.Palette,
                    text = stringResource(R.string.settings_substance_colors)
                ) {
                    navigateToSubstanceColors()
                }
                HorizontalDivider()
                SettingsButton(
                    imageVector = Icons.Outlined.WarningAmber,
                    text = stringResource(R.string.settings_interaction_settings)
                ) {
                    navigateToComboSettings()
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = stringResource(R.string.settings_hide_dosage_dots))
                    Switch(
                        checked = areDosageDotsHidden,
                        onCheckedChange = saveDosageDotsAreHidden
                    )
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = stringResource(R.string.settings_hide_timeline))
                    Switch(
                        checked = isTimelineHidden,
                        onCheckedChange = saveIsTimelineHidden
                    )
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    var showBottomSheet by remember { mutableStateOf(false) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .clickable {
                                showBottomSheet = true
                            }
                            .padding(end = ButtonDefaults.IconSpacing)
                    ) {
                        Text(text = stringResource(R.string.settings_independent_substance_heights))
                        if (showBottomSheet) {
                            ModalBottomSheet(
                                onDismissRequest = {
                                    showBottomSheet = false
                                },
                                sheetState = sheetState
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_independent_substance_heights_desc),
                                    modifier = Modifier
                                        .padding(horizontal = horizontalPadding)
                                        .padding(bottom = 15.dp)
                                        .verticalScroll(state = rememberScrollState())
                                )
                            }
                        }
                        Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.settings_show_more_info))
                    }
                    Switch(
                        checked = areSubstanceHeightsIndependent,
                        onCheckedChange = saveAreSubstanceHeightsIndependent
                    )
                }
            }
            SaferSettingsCardSlot(onNavigateToSaferUse = navigateToSaferUse)
            DataPackSettingsSectionSlot(
                onNavigateToDataPackManage = navigateToDataPackManage
            )
            CardWithTitle(title = stringResource(R.string.settings_section_app_data), innerPaddingHorizontal = 0.dp) {
                var isShowingExportDialog by remember { mutableStateOf(false) }
                var exportPassphrase by remember { mutableStateOf("") }
                var exportPassphraseConfirm by remember { mutableStateOf("") }
                var includePrescriptionsInExport by remember { mutableStateOf(false) }
                var pendingExportPassphrase by remember { mutableStateOf<String?>(null) }
                var pendingIncludePrescriptions by remember { mutableStateOf(false) }
                SettingsButton(imageVector = Icons.Outlined.FileUpload, text = stringResource(R.string.settings_export_file)) {
                    exportPassphrase = ""
                    exportPassphraseConfirm = ""
                    includePrescriptionsInExport = false
                    isShowingExportDialog = true
                }
                val jsonMIMEType = "application/json"
                val launcherExport =
                    rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument(
                            mimeType = jsonMIMEType
                        )
                    ) { uri ->
                        val passphraseToUse = pendingExportPassphrase
                        val includeRxToUse = pendingIncludePrescriptions
                        pendingExportPassphrase = null
                        pendingIncludePrescriptions = false
                        if (uri != null) {
                            exportFile(uri, passphraseToUse, includeRxToUse)
                        }
                    }
                AnimatedVisibility(visible = isShowingExportDialog) {
                    val passphraseMismatch = exportPassphrase.isNotEmpty() && exportPassphrase != exportPassphraseConfirm
                    val missingRequiredRxPassphrase = includePrescriptionsInExport && exportPassphrase.isEmpty()
                    val confirmEnabled = !passphraseMismatch && !missingRequiredRxPassphrase
                    AlertDialog(
                        onDismissRequest = {
                            exportPassphrase = ""
                            exportPassphraseConfirm = ""
                            isShowingExportDialog = false
                        },
                        title = {
                            Text(text = stringResource(R.string.settings_export_dialog_title))
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.settings_export_dialog_text))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { includePrescriptionsInExport = false }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = !includePrescriptionsInExport,
                                        onClick = { includePrescriptionsInExport = false }
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_export_mode_data_only),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { includePrescriptionsInExport = true }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = includePrescriptionsInExport,
                                        onClick = { includePrescriptionsInExport = true }
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_export_mode_with_rx),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                OutlinedTextField(
                                    value = exportPassphrase,
                                    onValueChange = { exportPassphrase = it },
                                    label = { Text(stringResource(R.string.settings_export_passphrase_label)) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    isError = missingRequiredRxPassphrase,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (exportPassphrase.isNotEmpty()) {
                                    OutlinedTextField(
                                        value = exportPassphraseConfirm,
                                        onValueChange = { exportPassphraseConfirm = it },
                                        label = { Text(stringResource(R.string.settings_export_passphrase_confirm_label)) },
                                        visualTransformation = PasswordVisualTransformation(),
                                        isError = passphraseMismatch,
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                when {
                                    passphraseMismatch -> {
                                        Text(
                                            text = stringResource(R.string.settings_export_passphrase_mismatch),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    missingRequiredRxPassphrase -> {
                                        Text(
                                            text = stringResource(R.string.settings_export_rx_passphrase_required),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    exportPassphrase.isEmpty() -> {
                                        Text(
                                            text = stringResource(R.string.settings_export_plaintext_warning),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = confirmEnabled,
                                onClick = {
                                    pendingExportPassphrase = exportPassphrase.takeIf { it.isNotEmpty() }
                                    pendingIncludePrescriptions = includePrescriptionsInExport
                                    exportPassphrase = ""
                                    exportPassphraseConfirm = ""
                                    isShowingExportDialog = false
                                    try {
                                        launcherExport.launch(
                                            "Journal+ ${
                                                Instant.now().getStringOfPattern("dd MMM yyyy")
                                            }.json"
                                        )
                                    } catch (_: ActivityNotFoundException) {
                                        pendingExportPassphrase = null
                                        pendingIncludePrescriptions = false
                                        showSnackbarMessage(R.string.settings_no_file_picker)
                                    }
                                }
                            ) {
                                Text(stringResource(R.string.settings_export_btn))
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    exportPassphrase = ""
                                    exportPassphraseConfirm = ""
                                    isShowingExportDialog = false
                                }
                            ) {
                                Text(stringResource(R.string.settings_cancel))
                            }
                        }
                    )
                }
                if (importPassphrasePrompt != null) {
                    var decryptPassphrase by remember(importPassphrasePrompt) { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = {
                            decryptPassphrase = ""
                            onDismissImportPassphrasePrompt()
                        },
                        title = {
                            Text(text = stringResource(R.string.settings_import_passphrase_title))
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.settings_import_passphrase_desc))
                                OutlinedTextField(
                                    value = decryptPassphrase,
                                    onValueChange = { decryptPassphrase = it },
                                    label = { Text(stringResource(R.string.settings_import_passphrase_label)) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    isError = importPassphrasePrompt.isWrongPassphrase,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (importPassphrasePrompt.isWrongPassphrase) {
                                    Text(
                                        text = stringResource(R.string.settings_import_passphrase_wrong),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = decryptPassphrase.isNotEmpty(),
                                onClick = {
                                    val candidate = decryptPassphrase
                                    decryptPassphrase = ""
                                    onSubmitImportPassphrase(candidate)
                                }
                            ) {
                                Text(stringResource(R.string.settings_import_passphrase_unlock))
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    decryptPassphrase = ""
                                    onDismissImportPassphrasePrompt()
                                }
                            ) {
                                Text(stringResource(R.string.settings_cancel))
                            }
                        }
                    )
                }
                HorizontalDivider()
                var isShowingImportDialog by remember { mutableStateOf(false) }
                SettingsButton(imageVector = Icons.Outlined.FileDownload, text = stringResource(R.string.settings_import_file)) {
                    isShowingImportDialog = true
                }
                val launcherImport =
                    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) { uri ->
                        if (uri != null) {
                            importFile(uri)
                        }
                    }
                AnimatedVisibility(visible = isShowingImportDialog) {
                    AlertDialog(
                        onDismissRequest = { isShowingImportDialog = false },
                        title = {
                            Text(text = stringResource(R.string.settings_import_dialog_title))
                        },
                        text = {
                            Text(stringResource(R.string.settings_import_dialog_text))
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    isShowingImportDialog = false
                                    try {
                                        launcherImport.launch(
                                            arrayOf(
                                                "application/json",
                                                "text/plain",
                                                "application/octet-stream",
                                                "*/*"
                                            )
                                        )
                                    } catch (_: ActivityNotFoundException) {
                                        showSnackbarMessage(R.string.settings_no_file_picker)
                                    }
                                }
                            ) {
                                Text(stringResource(R.string.settings_import_btn))
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { isShowingImportDialog = false }
                            ) {
                                Text(stringResource(R.string.settings_cancel))
                            }
                        }
                    )
                }
                HorizontalDivider()
                var isShowingDeleteDialog by remember { mutableStateOf(false) }
                SettingsButton(
                    imageVector = Icons.Outlined.DeleteForever,
                    text = stringResource(R.string.settings_delete_everything)
                ) {
                    isShowingDeleteDialog = true
                }
                AnimatedVisibility(visible = isShowingDeleteDialog) {
                    AlertDialog(
                        onDismissRequest = { isShowingDeleteDialog = false },
                        title = {
                            Text(text = stringResource(R.string.settings_delete_everything_dialog_title))
                        },
                        text = {
                            Text(stringResource(R.string.settings_delete_everything_dialog_text))
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    isShowingDeleteDialog = false
                                    deleteEverything()
                                }
                            ) {
                                Text(stringResource(R.string.settings_delete_btn))
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { isShowingDeleteDialog = false }
                            ) {
                                Text(stringResource(R.string.settings_cancel))
                            }
                        }
                    )
                }
            }
            val uriHandler = LocalUriHandler.current
            CardWithTitle(title = stringResource(R.string.settings_section_feedback), innerPaddingHorizontal = 0.dp) {
                SettingsButton(imageVector = Icons.Outlined.QuestionAnswer, text = stringResource(R.string.settings_faq)) {
                    navigateToFAQ()
                }
                HorizontalDivider()
                SettingsButton(
                    imageVector = Icons.AutoMirrored.Outlined.ContactSupport,
                    text = stringResource(R.string.settings_question_bug_report)
                ) {
                    openUriSafely(
                        uriHandler = uriHandler,
                        uri = GITHUB_ISSUES_URL,
                        onFailure = { showSnackbarMessage(R.string.settings_no_app_to_open_link) }
                    )
                }
            }
            CardWithTitle(title = stringResource(R.string.settings_section_app), innerPaddingHorizontal = 0.dp) {
                SettingsButton(imageVector = Icons.Outlined.Code, text = stringResource(R.string.settings_source_code)) {
                    openUriSafely(
                        uriHandler = uriHandler,
                        uri = GITHUB_REPO_URL,
                        onFailure = { showSnackbarMessage(R.string.settings_no_app_to_open_link) }
                    )
                }
                HorizontalDivider()
                val shareAppText = stringResource(
                    R.string.settings_share_app_text,
                    VERSION_NAME,
                    GITHUB_RELEASES_LATEST_URL
                )
                val sendIntent: Intent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, shareAppText)
                    type = "text/plain"
                }
                val shareIntent = Intent.createChooser(sendIntent, null)
                SettingsButton(imageVector = Icons.Outlined.Share, text = stringResource(R.string.settings_share)) {
                    try {
                        context.startActivity(shareIntent)
                    } catch (_: ActivityNotFoundException) {
                        showSnackbarMessage(R.string.settings_no_app_to_share)
                    } catch (_: IllegalArgumentException) {
                        showSnackbarMessage(R.string.settings_no_app_to_share)
                    }
                }
                HorizontalDivider()
                val isCheckingUpdates = updateCheckState is UpdateCheckUiState.Checking
                TextButton(
                    onClick = {
                        if (isPureOfflineModeEnabled) {
                            showSnackbarMessage(R.string.settings_datapack_import_offline)
                        } else if (!isCheckingUpdates) {
                            onCheckForUpdates()
                        }
                    },
                    enabled = !isCheckingUpdates && !isPureOfflineModeEnabled,
                    modifier = Modifier.padding(horizontal = 2.dp)
                ) {
                    if (isCheckingUpdates) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.SystemUpdate,
                            contentDescription = Icons.Outlined.SystemUpdate.name,
                            modifier = Modifier.size(ButtonDefaults.IconSize)
                        )
                    }
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        text = when {
                            isCheckingUpdates -> stringResource(R.string.settings_checking_updates)
                            isPureOfflineModeEnabled -> stringResource(R.string.settings_datapack_import_offline)
                            else -> stringResource(R.string.settings_check_updates)
                        }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                }
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .padding(horizontal = 15.dp)
                        .padding(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_version, VERSION_NAME),
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = stringResource(R.string.settings_update_privacy_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            UpdateStatusDialog(
                state = updateCheckState,
                uriHandler = uriHandler,
                onDismiss = onDismissUpdateDialog,
                onOpenLinkFailure = { showSnackbarMessage(R.string.settings_no_app_to_open_link) }
            )
        }
    }
}

@Composable
private fun UpdateStatusDialog(
    state: UpdateCheckUiState,
    uriHandler: UriHandler,
    onDismiss: () -> Unit,
    onOpenLinkFailure: () -> Unit
) {
    when (state) {
        UpdateCheckUiState.Idle,
        UpdateCheckUiState.Checking -> Unit

        is UpdateCheckUiState.UpdateAvailable -> {
            val primaryUrl = state.latest.apkDownloadUrl ?: state.latest.htmlUrl
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(
                            R.string.settings_update_available_title,
                            state.latest.releaseName
                        )
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(
                                R.string.settings_update_current_and_latest,
                                state.currentVersion,
                                state.latest.tagName
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = state.latest.body.ifBlank {
                                stringResource(R.string.settings_update_release_notes_empty)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState())
                        )
                        if (state.latest.apkDownloadUrl != null) {
                            TextButton(
                                onClick = {
                                    onDismiss()
                                    openUriSafely(
                                        uriHandler = uriHandler,
                                        uri = state.latest.htmlUrl,
                                        onFailure = onOpenLinkFailure
                                    )
                                }
                            ) {
                                Text(stringResource(R.string.settings_update_open_release_page))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onDismiss()
                            openUriSafely(
                                uriHandler = uriHandler,
                                uri = primaryUrl,
                                onFailure = onOpenLinkFailure
                            )
                        }
                    ) {
                        Text(
                            text = if (state.latest.apkDownloadUrl != null) {
                                stringResource(R.string.settings_update_download_apk)
                            } else {
                                stringResource(R.string.settings_update_open_release_page)
                            }
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.settings_cancel))
                    }
                }
            )
        }

        is UpdateCheckUiState.UpToDate -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(stringResource(R.string.settings_update_up_to_date_title))
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.settings_update_up_to_date_desc,
                            state.currentVersion,
                            state.latest.tagName
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.settings_update_ok))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            onDismiss()
                            openUriSafely(
                                uriHandler = uriHandler,
                                uri = state.latest.htmlUrl,
                                onFailure = onOpenLinkFailure
                            )
                        }
                    ) {
                        Text(stringResource(R.string.settings_update_open_release_page))
                    }
                }
            )
        }

        is UpdateCheckUiState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(stringResource(R.string.settings_update_error_title))
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.settings_update_error_desc,
                            state.reason
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onDismiss()
                            openUriSafely(
                                uriHandler = uriHandler,
                                uri = GITHUB_RELEASES_LATEST_URL,
                                onFailure = onOpenLinkFailure
                            )
                        }
                    ) {
                        Text(stringResource(R.string.settings_update_open_release_page))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.settings_cancel))
                    }
                }
            )
        }
    }
}



@Composable
fun SettingsButton(imageVector: ImageVector, text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 2.dp)
    ) {
        Icon(
            imageVector,
            contentDescription = imageVector.name,
            modifier = Modifier.size(ButtonDefaults.IconSize)
        )
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(text)
        Spacer(modifier = Modifier.weight(1f))
    }
}

private fun openUriSafely(
    uriHandler: UriHandler,
    uri: String,
    onFailure: () -> Unit
) {
    if (uri.isBlank() || Uri.parse(uri).scheme.isNullOrBlank()) {
        onFailure()
        return
    }
    try {
        uriHandler.openUri(uri)
    } catch (_: ActivityNotFoundException) {
        onFailure()
    } catch (_: IllegalArgumentException) {
        onFailure()
    }
}