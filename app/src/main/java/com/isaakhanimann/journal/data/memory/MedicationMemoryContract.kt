package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * 药物记忆 8 态有限状态机合法转移真值矩阵（Stage 0 冻结契约）。
 *
 * 8 态定义（复用 com.isaakhanimann.journal.data.room.v2.MedicationMemoryState）：
 * - SCHEDULED: 尚未到计划服药时间点
 * - DUE: 已触发到点提醒，等待用户响应
 * - SNOOZED: 用户延后提醒（未改服药事实）
 * - UNCERTAIN_MEMORY: 超时未响应或用户主动进入「记不清吃没吃」核对态
 * - TAKEN_CONFIRMED: 准时确认已服药（支持 REVERT 撤回至 DUE / UNCERTAIN_MEMORY）
 * - LATE_TAKEN: 补服确认已服药（支持 REVERT 撤回至 DUE / UNCERTAIN_MEMORY）
 * - MISSED_WINDOW: 跨过安全补服窗口，自然过期未服
 * - SKIPPED: 用户主动跳过本次计划（支持反悔改回 DUE / LATE_TAKEN）
 */
val MEDICATION_MEMORY_TRANSITION_MATRIX: Map<MedicationMemoryState, Set<MedicationMemoryState>> = mapOf(
    MedicationMemoryState.SCHEDULED to setOf(
        MedicationMemoryState.DUE,
        MedicationMemoryState.TAKEN_CONFIRMED,
        MedicationMemoryState.SKIPPED,
        MedicationMemoryState.MISSED_WINDOW
    ),
    MedicationMemoryState.DUE to setOf(
        MedicationMemoryState.SNOOZED,
        MedicationMemoryState.UNCERTAIN_MEMORY,
        MedicationMemoryState.TAKEN_CONFIRMED,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED,
        MedicationMemoryState.MISSED_WINDOW
    ),
    MedicationMemoryState.SNOOZED to setOf(
        MedicationMemoryState.DUE,
        MedicationMemoryState.UNCERTAIN_MEMORY,
        MedicationMemoryState.TAKEN_CONFIRMED,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED,
        MedicationMemoryState.MISSED_WINDOW
    ),
    MedicationMemoryState.UNCERTAIN_MEMORY to setOf(
        MedicationMemoryState.TAKEN_CONFIRMED,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED,
        MedicationMemoryState.MISSED_WINDOW
    ),
    MedicationMemoryState.TAKEN_CONFIRMED to setOf(
        MedicationMemoryState.DUE,
        MedicationMemoryState.UNCERTAIN_MEMORY
    ),
    MedicationMemoryState.LATE_TAKEN to setOf(
        MedicationMemoryState.DUE,
        MedicationMemoryState.UNCERTAIN_MEMORY
    ),
    MedicationMemoryState.MISSED_WINDOW to setOf(
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED
    ),
    MedicationMemoryState.SKIPPED to setOf(
        MedicationMemoryState.DUE,
        MedicationMemoryState.LATE_TAKEN
    )
)

fun isValidMedicationMemoryTransition(
    fromState: MedicationMemoryState,
    targetState: MedicationMemoryState
): Boolean {
    return MEDICATION_MEMORY_TRANSITION_MATRIX[fromState]?.contains(targetState) == true
}

/**
 * 补服（LATE_TAKEN）非指令性参考提示（严禁输出指令性剂量或医疗建议，始终允许用户自主覆盖）。
 */
@Serializable
data class LateTakeReferenceHint(
    val minutesPastScheduled: Long,
    val minutesUntilNextScheduled: Long? = null,
    val minIntervalHoursRef: Double? = null,
    val isCloseToNextDose: Boolean = false,
    val isBelowMinIntervalRef: Boolean = false,
    val summaryMessage: String? = null
)

@Serializable
data class MedicationMemoryTransitionDecision(
    val allowed: Boolean,
    val fromState: MedicationMemoryState,
    val targetState: MedicationMemoryState,
    val rejectionReason: String? = null,
    val lateTakeReferenceHint: LateTakeReferenceHint? = null,
    val rejectionCode: DomainMessageCode? = null
)

@Serializable
data class MedicationMemoryPendingItem(
    val occurrenceId: Int,
    val scheduleId: Int,
    val profileId: String,
    val formulationId: String? = null,
    val substanceName: String,
    val scheduledEpochMillis: Long,
    val nextScheduledEpochMillis: Long? = null,
    val currentState: MedicationMemoryState,
    val reminderMuted: Boolean = false,
    val lateTakeReferenceHint: LateTakeReferenceHint? = null
)

/**
 * 引擎 B：服药记忆 8 态引擎契约（零 Android UI 耦合，供纯 JVM 穷举测试与广播恢复复用）。
 */
interface MedicationMemoryEngine {
    fun evaluateTransition(
        fromState: MedicationMemoryState,
        targetState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long? = null,
        minIntervalHoursRef: Double? = null,
        actionTime: Instant = Instant.now()
    ): MedicationMemoryTransitionDecision

    fun evaluateTimeWindowState(
        currentState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long? = null,
        now: Instant = Instant.now()
    ): MedicationMemoryState

    fun observePendingMemoryItems(profileId: String): Flow<List<MedicationMemoryPendingItem>>
}

/**
 * 三级静音（本次/本计划/全局限时）与锁屏隐身通知文案控制契约：
 * 关闭提醒绝不篡改服药记忆状态，二者严格正交。
 */
interface MedicationReminderController {
    val isDiscreetNotificationEnabledFlow: Flow<Boolean>

    suspend fun setDiscreetNotificationEnabled(enabled: Boolean)
    suspend fun muteOccurrence(occurrenceId: Int, muted: Boolean)
    suspend fun muteScheduleUntil(scheduleId: Int, mutedUntilEpochMillis: Long?)
    suspend fun muteProfileGloballyUntil(profileId: String, mutedUntilEpochMillis: Long?)
    suspend fun isReminderMuted(
        occurrenceId: Int,
        scheduleId: Int,
        profileId: String,
        nowEpochMillis: Long
    ): Boolean
}
