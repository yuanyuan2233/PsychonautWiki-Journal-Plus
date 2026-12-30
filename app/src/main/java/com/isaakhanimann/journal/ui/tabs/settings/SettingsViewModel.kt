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

import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.v2.JournalBackupCoordinator
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.data.substances.PkCustomizationStore
import com.isaakhanimann.journal.data.substances.SubstancePkCustomization
import com.isaakhanimann.journal.ui.VERSION_NAME
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import com.isaakhanimann.journal.ui.tabs.stats.tolerance.SubstanceToleranceCustomization
import com.isaakhanimann.journal.ui.tabs.stats.tolerance.ToleranceCustomizationStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject

data class SettingsSnackbarEvent(
    @StringRes val messageRes: Int,
    val duration: SnackbarDuration = SnackbarDuration.Short
)

data class ImportPassphrasePromptState(
    val encryptedEnvelopeText: String,
    val isWrongPassphrase: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val experienceRepository: ExperienceRepository,
    private val backupCoordinator: JournalBackupCoordinator,
    private val routineSchedulerManager: RoutineSchedulerManager,
    private val fileSystemConnection: FileSystemConnection,
    private val userPreferences: UserPreferences,
    private val toleranceCustomizationStore: ToleranceCustomizationStore,
    private val pkCustomizationStore: PkCustomizationStore,
) : ViewModel() {

    fun saveDosageDotsAreHidden(value: Boolean) = viewModelScope.launch {
        userPreferences.saveDosageDotsAreHidden(value)
    }

    fun saveAreSubstanceHeightsIndependent(value: Boolean) = viewModelScope.launch {
        userPreferences.saveAreSubstanceHeightsIndependent(value)
    }

    fun saveIsTimelineHidden(value: Boolean) = viewModelScope.launch {
        userPreferences.saveIsTimelineHidden(value)
    }

    val isTimelineHiddenFlow = userPreferences.isTimelineHiddenFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val areSubstanceHeightsIndependentFlow = userPreferences.areSubstanceHeightsIndependentFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val areDosageDotsHiddenFlow = userPreferences.areDosageDotsHiddenFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val appLanguageFlow = userPreferences.appLanguageFlow.stateIn(
        initialValue = AppLanguage.FOLLOW_SYSTEM,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val isPureOfflineModeEnabledFlow = userPreferences.isPureOfflineModeEnabledFlow.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun saveAppLanguage(value: AppLanguage) = viewModelScope.launch {
        userPreferences.saveAppLanguage(value)
    }

    private val _updateCheckState = MutableStateFlow<UpdateCheckUiState>(UpdateCheckUiState.Idle)
    val updateCheckStateFlow = _updateCheckState.asStateFlow()
    private var updateCheckJob: Job? = null

    fun checkForUpdates(currentVersionName: String = VERSION_NAME) {
        if (updateCheckJob?.isActive == true) return
        updateCheckJob = viewModelScope.launch {
            if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
                emitSnackbar(R.string.settings_datapack_import_offline)
                return@launch
            }
            _updateCheckState.value = UpdateCheckUiState.Checking
            _updateCheckState.value = AppUpdateChecker.checkLatestRelease(currentVersionName)
        }
    }

    fun dismissUpdateDialog() {
        updateCheckJob?.cancel()
        updateCheckJob = null
        _updateCheckState.value = UpdateCheckUiState.Idle
    }

    val snackbarHostState = SnackbarHostState()

    private val _snackbarEvents = Channel<SettingsSnackbarEvent>(Channel.BUFFERED)
    val snackbarEvents = _snackbarEvents.receiveAsFlow()

    private val dataOperationMutex = Mutex()

    private val _importPassphrasePrompt = MutableStateFlow<ImportPassphrasePromptState?>(null)
    val importPassphrasePromptFlow = _importPassphrasePrompt.asStateFlow()

    private suspend fun emitSnackbar(
        @StringRes messageRes: Int,
        duration: SnackbarDuration = SnackbarDuration.Short
    ) {
        _snackbarEvents.send(SettingsSnackbarEvent(messageRes = messageRes, duration = duration))
    }

    fun dismissImportPassphrasePrompt() {
        _importPassphrasePrompt.value = null
    }

    fun submitImportPassphrase(passphrase: String) {
        val pending = _importPassphrasePrompt.value ?: return
        viewModelScope.launch {
            dataOperationMutex.withLock {
                val decryptedText = try {
                    withContext(Dispatchers.Default) {
                        JournalBackupCrypto.decrypt(
                            envelopeJson = pending.encryptedEnvelopeText,
                            passphrase = passphrase.toCharArray()
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: InvalidBackupPassphraseException) {
                    _importPassphrasePrompt.value = pending.copy(isWrongPassphrase = true)
                    return@withLock
                } catch (e: Exception) {
                    Log.e(TAG, "Error when decrypting backup container", e)
                    _importPassphrasePrompt.value = null
                    emitSnackbar(R.string.settings_decoding_file_failed)
                    return@withLock
                }

                _importPassphrasePrompt.value = null
                importDecodedJsonTextLocked(decryptedText.removePrefix("\uFEFF"))
            }
        }
    }

    fun importFile(uri: Uri) {
        viewModelScope.launch {
            dataOperationMutex.withLock {
                val rawText = try {
                    withContext(Dispatchers.IO) {
                        fileSystemConnection.getTextFromUri(uri)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    Log.w(TAG, "Failed to read import URI: $uri", e)
                    emitSnackbar(R.string.settings_import_permission_denied)
                    return@withLock
                } catch (e: FileNotFoundException) {
                    Log.w(TAG, "Failed to read import URI: $uri", e)
                    emitSnackbar(R.string.settings_file_not_found)
                    return@withLock
                } catch (e: IOException) {
                    Log.w(TAG, "Failed to read import URI: $uri", e)
                    emitSnackbar(R.string.settings_import_read_failed)
                    return@withLock
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to read import URI: $uri", e)
                    emitSnackbar(R.string.settings_import_read_failed)
                    return@withLock
                }

                val text = rawText.removePrefix("\uFEFF")
                if (text.isBlank()) {
                    emitSnackbar(R.string.settings_import_empty_backup)
                    return@withLock
                }

                if (JournalBackupCrypto.isEncryptedBackupEnvelope(text)) {
                    _importPassphrasePrompt.value = ImportPassphrasePromptState(
                        encryptedEnvelopeText = text,
                        isWrongPassphrase = false
                    )
                    return@withLock
                }

                importDecodedJsonTextLocked(text)
            }
        }
    }

    private suspend fun importDecodedJsonTextLocked(text: String) {
        if (text.isBlank()) {
            emitSnackbar(R.string.settings_import_empty_backup)
            return
        }

        val journalExport = try {
            withContext(Dispatchers.Default) {
                val json = Json {
                    ignoreUnknownKeys = true
                    coerceInputValues = true
                }
                json.decodeFromString<JournalExport>(text)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error when decoding backup JSON", e)
            emitSnackbar(R.string.settings_decoding_file_failed)
            return
        }

        try {
            journalExport.assertCompatibleImport()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Incompatible backup version: ${e.message}")
            emitSnackbar(R.string.settings_decoding_file_failed)
            return
        }

        if (journalExport.isEmpty()) {
            emitSnackbar(R.string.settings_import_empty_backup)
            return
        }

        try {
            withContext(Dispatchers.IO) {
                routineSchedulerManager.runWithSyncLock(
                    cancelAlarmsFirst = true,
                    reconcileAfter = true
                ) {
                    backupCoordinator.replaceEverythingV2(journalExport)
                    val customizations = journalExport.toleranceCustomizations
                        .filter { it.substanceName.isNotBlank() }
                        .map { exportItem ->
                            SubstanceToleranceCustomization(
                                substanceName = exportItem.substanceName,
                                customFullDays = exportItem.customFullDays?.takeIf { it.isFinite() && it >= 0.0 },
                                customZeroDays = exportItem.customZeroDays?.takeIf { it.isFinite() && it >= 0.0 },
                                manualResetInstant = exportItem.manualResetInstant
                            )
                        }
                    if (!toleranceCustomizationStore.replaceAllCustomizations(customizations)) {
                        throw IOException("Failed to restore tolerance customizations")
                    }
                    val pkCustomizations = journalExport.pkCustomizations
                        .filter { it.substanceName.isNotBlank() }
                        .map { it.toDomain() }
                    if (!pkCustomizationStore.replaceAllCustomizations(pkCustomizations)) {
                        throw IOException("Failed to restore PK customizations")
                    }
                }
            }
            emitSnackbar(R.string.settings_import_successful)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error when importing backup JSON", e)
            emitSnackbar(R.string.settings_import_failed)
        }
    }

    fun exportFile(uri: Uri, passphrase: String? = null, includePrescriptions: Boolean = false) {
        viewModelScope.launch {
            if (includePrescriptions && passphrase.isNullOrEmpty()) {
                emitSnackbar(R.string.settings_export_rx_passphrase_required)
                return@launch
            }
            dataOperationMutex.withLock {
                try {
                    val exportSnapshot = withContext(Dispatchers.IO) {
                        routineSchedulerManager.runWithSyncLock {
                            val toleranceCustomizationsSerializable = toleranceCustomizationStore
                                .getAllCustomizationsForExport()
                                .map { customization ->
                                    ToleranceCustomizationExport(
                                        substanceName = customization.substanceName,
                                        customFullDays = customization.customFullDays?.takeIf { it.isFinite() && it >= 0.0 },
                                        customZeroDays = customization.customZeroDays?.takeIf { it.isFinite() && it >= 0.0 },
                                        manualResetInstant = customization.manualResetInstant
                                    )
                                }
                            val pkCustomizationsSerializable = pkCustomizationStore
                                .getAllCustomizationsForExport()
                                .map { it.toExport() }
                            backupCoordinator.captureExportSnapshot(
                                toleranceCustomizations = toleranceCustomizationsSerializable,
                                pkCustomizations = pkCustomizationsSerializable,
                                includePrescriptions = includePrescriptions
                            )
                        }
                    }
                    // 处方原图解密与 Base64 编码在 syncMutex 之外执行，避免持锁超 8s 阻塞闹钟广播
                    val journalExport = withContext(Dispatchers.IO) {
                        backupCoordinator.attachPrescriptionPhotos(
                            snapshot = exportSnapshot,
                            includePrescriptions = includePrescriptions
                        )
                    }
                    val outputText = withContext(Dispatchers.Default) {
                        val jsonText = Json.encodeToString(journalExport)
                        if (!passphrase.isNullOrEmpty()) {
                            JournalBackupCrypto.encrypt(
                                plaintextUtf8 = jsonText,
                                passphrase = passphrase.toCharArray()
                            )
                        } else {
                            jsonText
                        }
                    }
                    withContext(Dispatchers.IO) {
                        fileSystemConnection.saveTextInUri(uri, text = outputText)
                    }
                    emitSnackbar(R.string.settings_export_successful)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error when exporting backup JSON", e)
                    emitSnackbar(R.string.settings_export_failed)
                }
            }
        }
    }

    fun deleteEverything() {
        viewModelScope.launch {
            dataOperationMutex.withLock {
                try {
                    withContext(Dispatchers.IO) {
                        routineSchedulerManager.runWithSyncLock(
                            cancelAlarmsFirst = true,
                            reconcileAfter = false
                        ) {
                            backupCoordinator.deleteAllPersonalTables()
                            if (!toleranceCustomizationStore.clearAllCustomizations()) {
                                throw IOException("Failed to clear tolerance customizations")
                            }
                            if (!pkCustomizationStore.clearAllCustomizations()) {
                                throw IOException("Failed to clear PK customizations")
                            }
                        }
                    }
                    emitSnackbar(R.string.settings_deleted_everything_snackbar)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error when deleting everything", e)
                    emitSnackbar(R.string.settings_delete_everything_failed)
                }
            }
        }
    }

    companion object {
        private const val TAG = "SettingsViewModel"
    }
}

private fun Double?.positiveFiniteOrNull(): Double? =
    this?.takeIf { it.isFinite() && it > 0.0 }

private fun Double?.fractionOrNull(): Double? =
    this?.takeIf { it.isFinite() && it > 0.0 && it <= 1.0 }

private fun String?.nonBlankOrNull(): String? =
    this?.trim()?.takeIf { it.isNotEmpty() }

private fun PkCustomizationExport.toDomain(): SubstancePkCustomization {
    return SubstancePkCustomization(
        substanceName = substanceName.trim(),
        customHalfLifeHours = customHalfLifeHours.positiveFiniteOrNull(),
        customTMaxHours = customTMaxHours.positiveFiniteOrNull(),
        customWashoutHours = customWashoutHours.positiveFiniteOrNull(),
        customPkRole = customPkRole.nonBlankOrNull(),
        customBioavailabilityFraction = customBioavailabilityFraction.fractionOrNull(),
    )
}

private fun SubstancePkCustomization.toExport(): PkCustomizationExport {
    return PkCustomizationExport(
        substanceName = substanceName,
        customHalfLifeHours = customHalfLifeHours.positiveFiniteOrNull(),
        customTMaxHours = customTMaxHours.positiveFiniteOrNull(),
        customWashoutHours = customWashoutHours.positiveFiniteOrNull(),
        customPkRole = customPkRole.nonBlankOrNull(),
        customBioavailabilityFraction = customBioavailabilityFraction.fractionOrNull(),
    )
}