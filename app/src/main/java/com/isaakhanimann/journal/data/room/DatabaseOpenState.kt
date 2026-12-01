package com.isaakhanimann.journal.data.room

import kotlinx.coroutines.flow.StateFlow

/**
 * Room 数据库打开与迁移健康态（独立于 AppDatabase 生命周期，支撑零 Room 故障救援页）。
 */
sealed interface DatabaseOpenState {
    data object Healthy : DatabaseOpenState
    data class Failed(
        val reason: String,
        val bakFilePath: String? = null
    ) : DatabaseOpenState
}

interface DatabaseOpenStateHolder {
    val state: StateFlow<DatabaseOpenState>
    fun reportHealthy()
    fun reportFailed(reason: String, bakFilePath: String? = null)
}
