package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutboxDao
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject

@Serializable
private data class OutboxExportItem(
    val uid: String,
    val reportType: String,
    val targetKey: String?,
    val payloadJson: String,
    val status: String,
    val createdAt: Long
)

data class AnonymousOutboxUiState(
    val items: List<AnonymousContributionOutbox> = emptyList(),
    val statusMessage: String? = null
)

@HiltViewModel
class AnonymousOutboxViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val outboxDao: AnonymousContributionOutboxDao
) : ViewModel() {

    private val json = Json { prettyPrint = true; encodeDefaults = true }
    private val statusFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<AnonymousOutboxUiState> = combine(
        outboxDao.getAllFlow(),
        statusFlow
    ) { items, msg ->
        AnonymousOutboxUiState(items = items, statusMessage = msg)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AnonymousOutboxUiState()
    )

    fun deleteItem(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            outboxDao.deleteById(id)
        }
    }

    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            outboxDao.deleteAll()
            statusFlow.value = "已清空本地脱敏草稿箱"
        }
    }

    fun exportToUri(uri: Uri) {
        viewModelScope.launch {
            val current = uiState.value.items
            if (current.isEmpty()) {
                statusFlow.value = "当前没有可导出的脱敏草稿"
                return@launch
            }
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = json.encodeToString(
                        current.map {
                            OutboxExportItem(
                                uid = it.uid,
                                reportType = it.reportType.name,
                                targetKey = it.targetKey,
                                payloadJson = it.payloadJson,
                                status = it.status.name,
                                createdAt = it.createdAt
                            )
                        }
                    )
                    appContext.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(payload.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入导出文件")
                    "已导出 ${current.size} 条脱敏草稿（不含任何个人用药与账号信息）"
                }.getOrElse { "导出失败：${it.message}" }
            }
            statusFlow.value = msg
        }
    }
}
