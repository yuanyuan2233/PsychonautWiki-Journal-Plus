package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.BuildConfig
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

data class DataPackStatusFeedback(
    @StringRes val messageRes: Int? = null,
    val formatArg: String? = null,
    val rawFallbackText: String? = null,
    val isError: Boolean = false
)

data class DataPackManageUiState(
    val isPureOfflineEnabled: Boolean = false,
    val isDiscreetNotificationEnabled: Boolean = false,
    val regionProfile: RegionProfile = RegionProfile.AUTO,
    val installedPacks: List<InstalledDataPackState> = emptyList(),
    val isBusy: Boolean = false,
    val allowUnsignedForDebug: Boolean = false,
    val statusFeedback: DataPackStatusFeedback? = null
)

@HiltViewModel
class DataPackManageViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val dataPackManager: DataPackManager,
    private val reminderController: MedicationReminderController
) : ViewModel() {

    private val opMutex = Mutex()
    private val busyFlow = MutableStateFlow(false)
    private val allowUnsignedDebugFlow = MutableStateFlow(false)
    private val statusFlow = MutableStateFlow<DataPackStatusFeedback?>(null)

    val uiState: StateFlow<DataPackManageUiState> = combine(
        dataPackManager.isPureOfflineEnabledFlow,
        reminderController.isDiscreetNotificationEnabledFlow,
        dataPackManager.regionProfileFlow,
        dataPackManager.installedPacksFlow,
        busyFlow,
        allowUnsignedDebugFlow,
        statusFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        DataPackManageUiState(
            isPureOfflineEnabled = values[0] as Boolean,
            isDiscreetNotificationEnabled = values[1] as Boolean,
            regionProfile = values[2] as RegionProfile,
            installedPacks = values[3] as List<InstalledDataPackState>,
            isBusy = values[4] as Boolean,
            allowUnsignedForDebug = values[5] as Boolean,
            statusFeedback = values[6] as DataPackStatusFeedback?
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DataPackManageUiState()
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            cleanupStaleCacheFiles()
            runCatching { dataPackManager.getActivePharmaPackPaths() }
        }
    }

    fun setPureOfflineEnabled(enabled: Boolean) {
        viewModelScope.launch {
            dataPackManager.setPureOfflineEnabled(enabled)
        }
    }

    fun setDiscreetNotificationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            reminderController.setDiscreetNotificationEnabled(enabled)
        }
    }

    fun setRegionProfile(profile: RegionProfile) {
        viewModelScope.launch {
            dataPackManager.setRegionProfile(profile)
        }
    }

    fun setAllowUnsignedForDebug(enabled: Boolean) {
        allowUnsignedDebugFlow.value = BuildConfig.DEBUG && enabled
    }

    fun reportNoPickerError() {
        statusFlow.value = DataPackStatusFeedback(
            messageRes = R.string.settings_datapack_no_picker,
            isError = true
        )
    }

    fun importPackFromUri(uri: Uri) {
        viewModelScope.launch {
            opMutex.withLock {
                busyFlow.value = true
                statusFlow.value = null
                try {
                    val result = dataPackManager.importLocalPackUri(
                        uriString = uri.toString(),
                        packTypeHint = null,
                        allowUnsignedForDebug = BuildConfig.DEBUG && allowUnsignedDebugFlow.value
                    )
                    statusFlow.value = when (result) {
                        is DataPackSyncResult.Success -> DataPackStatusFeedback(
                            messageRes = R.string.settings_datapack_import_success,
                            formatArg = result.updatedPackIds.joinToString(", "),
                            isError = false
                        )
                        DataPackSyncResult.BlockedPureOffline -> DataPackStatusFeedback(
                            messageRes = R.string.settings_datapack_import_offline,
                            isError = true
                        )
                        is DataPackSyncResult.Failed -> DataPackStatusFeedback(
                            messageRes = mapDataPackFailureRes(result.reason),
                            isError = true
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "importPackFromUri failed", e)
                    statusFlow.value = DataPackStatusFeedback(
                        messageRes = R.string.datapack_err_import_failed,
                        isError = true
                    )
                } finally {
                    busyFlow.value = false
                }
            }
        }
    }

    fun removePack(packId: String) {
        viewModelScope.launch {
            opMutex.withLock {
                busyFlow.value = true
                try {
                    val ok = dataPackManager.removePack(packId)
                    statusFlow.value = if (ok) {
                        DataPackStatusFeedback(
                            messageRes = R.string.settings_datapack_removed,
                            formatArg = packId,
                            isError = false
                        )
                    } else {
                        DataPackStatusFeedback(
                            messageRes = R.string.settings_datapack_remove_builtin_forbidden,
                            isError = true
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "removePack failed for $packId", e)
                    statusFlow.value = DataPackStatusFeedback(
                        messageRes = R.string.datapack_err_remove_failed,
                        isError = true
                    )
                } finally {
                    busyFlow.value = false
                }
            }
        }
    }

    @StringRes
    private fun mapDataPackFailureRes(reason: String): Int {
        return when {
            reason.contains("未签名") -> R.string.datapack_err_unsigned_rejected
            reason.contains("签名") -> R.string.datapack_err_signature_invalid
            reason.contains("SHA-256") || reason.contains("完整性") || reason.contains("体积") ->
                R.string.datapack_err_integrity_failed
            reason.contains("为空") || reason.contains("不存在") || reason.contains("无法打开") ->
                R.string.datapack_err_file_empty
            reason.contains("无法识别") || reason.contains("不受支持") || reason.contains("格式") ->
                R.string.datapack_err_format_unsupported
            else -> R.string.datapack_err_import_failed
        }
    }

    private fun cleanupStaleCacheFiles() {
        runCatching {
            appContext.cacheDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("saf_import_") && it.name.endsWith(".pack") }
                ?.forEach { it.delete() }
        }
    }

    companion object {
        private const val TAG = "DataPackManageVM"
    }
}
