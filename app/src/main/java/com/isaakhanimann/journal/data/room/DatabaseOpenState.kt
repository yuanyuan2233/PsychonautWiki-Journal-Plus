package com.isaakhanimann.journal.data.room

import kotlinx.coroutines.flow.StateFlow

/**
 * 本地主数据库健康状态（供主界面与独立救援页订阅）。
 */
sealed interface DatabaseOpenState {
    data object Healthy : DatabaseOpenState

    data class Failed(
        val reason: String,
        val bakFilePath: String? = null
    ) : DatabaseOpenState
}

/**
 * 数据库打开状态持有者契约。
 */
interface DatabaseOpenStateHolder {
    val state: StateFlow<DatabaseOpenState>

    fun reportHealthy()
    fun reportFailed(reason: String, bakFilePath: String? = null)
}
