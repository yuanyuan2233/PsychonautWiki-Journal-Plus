package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutboxDao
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

data class OutboxStatusFeedback(
    @StringRes val messageRes: Int,
    val countArg: Int? = null,
    val isError: Boolean = false
)

data class AnonymousOutboxUiState(
    val items: List<AnonymousContributionOutbox> = emptyList(),
    val isBusy: Boolean = false,
    val statusFeedback: OutboxStatusFeedback? = null
)

@HiltViewModel
class AnonymousOutboxViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val outboxDao: AnonymousContributionOutboxDao
) : ViewModel() {

    private val opMutex = Mutex()
    private val json = Json { prettyPrint = true; encodeDefaults = true }
    private val busyFlow = MutableStateFlow(false)
    private val statusFlow = MutableStateFlow<OutboxStatusFeedback?>(null)

    val uiState: StateFlow<AnonymousOutboxUiState> = combine(
        outboxDao.getAllFlow(),
        busyFlow,
        statusFlow
    ) { items, busy, feedback ->
        AnonymousOutboxUiState(items = items, isBusy = busy, statusFeedback = feedback)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AnonymousOutboxUiState()
    )

    fun reportNoPickerError() {
        statusFlow.value = OutboxStatusFeedback(
            messageRes = R.string.settings_datapack_no_picker,
            isError = true
        )
    }

    fun deleteItem(id: Long) {
        viewModelScope.launch {
            opMutex.withLock {
                busyFlow.value = true
                try {
                    withContext(Dispatchers.IO) {
                        outboxDao.deleteById(id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "deleteItem($id) failed", e)
                } finally {
                    busyFlow.value = false
                }
            }
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            opMutex.withLock {
                busyFlow.value = true
                try {
                    withContext(Dispatchers.IO) {
                        outboxDao.deleteAll()
                    }
                    statusFlow.value = OutboxStatusFeedback(
                        messageRes = R.string.settings_outbox_cleared,
                        isError = false
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "clearAll failed", e)
                } finally {
                    busyFlow.value = false
                }
            }
        }
    }

    fun exportToUri(uri: Uri) {
        viewModelScope.launch {
            opMutex.withLock {
                busyFlow.value = true
                try {
                    val feedback = withContext(Dispatchers.IO) {
                        val current = outboxDao.getAll()
                        if (current.isEmpty()) {
                            return@withContext OutboxStatusFeedback(
                                messageRes = R.string.settings_outbox_export_empty,
                                isError = true
                            )
                        }
                        val sanitized = current.filter { item ->
                            val audit = OutboxPrivacyHelper.auditItemPrivacy(
                                targetKey = item.targetKey,
                                payloadJson = item.payloadJson
                            )
                            if (!audit.isClean) {
                                Log.w(TAG, "Blocked outbox item ${item.uid} with sensitive keys: ${audit.matchedSensitiveKeys}")
                            }
                            audit.isClean
                        }
                        if (sanitized.isEmpty()) {
                            return@withContext OutboxStatusFeedback(
                                messageRes = R.string.settings_outbox_export_empty,
                                isError = true
                            )
                        }
                        val payload = json.encodeToString(
                            sanitized.map {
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
                        appContext.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                            os.write(payload.toByteArray(Charsets.UTF_8))
                            os.flush()
                        } ?: error("Output stream unavailable")
                        OutboxStatusFeedback(
                            messageRes = R.string.settings_outbox_export_success,
                            countArg = sanitized.size,
                            isError = false
                        )
                    }
                    statusFlow.value = feedback
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "exportToUri failed", e)
                    statusFlow.value = OutboxStatusFeedback(
                        messageRes = R.string.settings_outbox_export_failed,
                        isError = true
                    )
                } finally {
                    busyFlow.value = false
                }
            }
        }
    }

    companion object {
        private const val TAG = "AnonymousOutboxVM"
    }
}
