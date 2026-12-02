package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

data class DataPackManageUiState(
    val isPureOfflineEnabled: Boolean = false,
    val isDiscreetNotificationEnabled: Boolean = false,
    val regionProfile: RegionProfile = RegionProfile.AUTO,
    val installedPacks: List<InstalledDataPackState> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null
)

@HiltViewModel
class DataPackManageViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val dataPackManager: DataPackManager,
    private val reminderController: MedicationReminderController
) : ViewModel() {

    private val busyFlow = MutableStateFlow(false)
    private val statusFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DataPackManageUiState> = combine(
        dataPackManager.isPureOfflineEnabledFlow,
        reminderController.isDiscreetNotificationEnabledFlow,
        dataPackManager.regionProfileFlow,
        dataPackManager.installedPacksFlow,
        busyFlow,
        statusFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        DataPackManageUiState(
            isPureOfflineEnabled = values[0] as Boolean,
            isDiscreetNotificationEnabled = values[1] as Boolean,
            regionProfile = values[2] as RegionProfile,
            installedPacks = values[3] as List<InstalledDataPackState>,
            isBusy = values[4] as Boolean,
            statusMessage = values[5] as String?
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DataPackManageUiState()
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // 确保进入页面时内置分片包已完成冷启动释放并刷新列表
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

    fun importPackFromUri(uri: Uri) {
        viewModelScope.launch {
            busyFlow.value = true
            statusFlow.value = null
            val result = withContext(Dispatchers.IO) {
                val tempFile = File(appContext.cacheDir, "saf_import_${System.currentTimeMillis()}.pack")
                try {
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: return@withContext DataPackSyncResult.Failed("无法打开所选文件")
                    input.use { src ->
                        FileOutputStream(tempFile).use { dst ->
                            src.copyTo(dst)
                        }
                    }
                    dataPackManager.importLocalPackFile(tempFile.absolutePath, packTypeHint = null)
                } catch (e: Exception) {
                    DataPackSyncResult.Failed(e.message ?: e::class.java.simpleName)
                } finally {
                    tempFile.delete()
                }
            }
            busyFlow.value = false
            statusFlow.value = when (result) {
                is DataPackSyncResult.Success -> "已成功导入并激活：${result.updatedPackIds.joinToString(", ")}"
                DataPackSyncResult.BlockedPureOffline -> "当前处于纯离线模式"
                is DataPackSyncResult.Failed -> result.reason
            }
        }
    }

    fun removePack(packId: String) {
        viewModelScope.launch {
            busyFlow.value = true
            val ok = dataPackManager.removePack(packId)
            busyFlow.value = false
            statusFlow.value = if (ok) "已移除数据包：$packId" else "内置兜底包不可删除"
        }
    }
}
