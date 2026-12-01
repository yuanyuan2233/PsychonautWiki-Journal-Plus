package com.isaakhanimann.journal.data.memory

import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * 8 态服药记忆合法转移矩阵（Stage 0 冻结常量）。
 */
val MEDICATION_MEMORY_TRANSITION_MATRIX: Map<MedicationMemoryState, Set<MedicationMemoryState>> = mapOf(
    MedicationMemoryState.SCHEDULED to setOf(
        MedicationMemoryState.DUE_NOTIFIED,
        MedicationMemoryState.TAKEN_ON_TIME,
        MedicationMemoryState.SKIPPED_INTENTIONAL,
        MedicationMemoryState.MISSED_EXPIRED
    ),
    MedicationMemoryState.DUE_NOTIFIED to setOf(
        MedicationMemoryState.TAKEN_ON_TIME,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.UNCERTAIN_MEMORY,
        MedicationMemoryState.SKIPPED_INTENTIONAL,
        MedicationMemoryState.MISSED_EXPIRED
    ),
    MedicationMemoryState.UNCERTAIN_MEMORY to setOf(
        MedicationMemoryState.TAKEN_ON_TIME,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED_INTENTIONAL,
        MedicationMemoryState.MISSED_EXPIRED
    ),
    MedicationMemoryState.TAKEN_ON_TIME to setOf(
        MedicationMemoryState.REVERTED
    ),
    MedicationMemoryState.LATE_TAKEN to setOf(
        MedicationMemoryState.REVERTED
    ),
    MedicationMemoryState.SKIPPED_INTENTIONAL to setOf(
        MedicationMemoryState.TAKEN_ON_TIME,
        MedicationMemoryState.LATE_TAKEN
    ),
    MedicationMemoryState.MISSED_EXPIRED to setOf(
        MedicationMemoryState.LATE_TAKEN
    ),
    MedicationMemoryState.REVERTED to setOf(
        MedicationMemoryState.DUE_NOTIFIED,
        MedicationMemoryState.UNCERTAIN_MEMORY,
        MedicationMemoryState.TAKEN_ON_TIME,
        MedicationMemoryState.LATE_TAKEN,
        MedicationMemoryState.SKIPPED_INTENTIONAL
    )
)

fun isValidMedicationMemoryTransition(
    from: MedicationMemoryState,
    to: MedicationMemoryState
): Boolean = MEDICATION_MEMORY_TRANSITION_MATRIX[from]?.contains(to) == true

/**
 * 超时补服间隔的非指令性参考提示（严禁给出替代医师处方的指令性结论）。
 */
data class LateTakeReferenceHint(
    val elapsedMinutesSinceScheduled: Long,
    val remainingMinutesUntilNextDose: Long? = null,
    val referenceSummaryZh: String
)

data class MedicationMemoryTransitionDecision(
    val allowed: Boolean,
    val fromState: MedicationMemoryState,
    val targetState: MedicationMemoryState,
    val rejectionReason: String? = null,
    val lateTakeHint: LateTakeReferenceHint? = null
)

data class MedicationMemoryPendingItem(
    val occurrenceId: Int,
    val scheduleId: Int,
    val profileId: String,
    val substanceName: String,
    val conceptId: String? = null,
    val scheduledEpochMillis: Long,
    val currentState: MedicationMemoryState,
    val isMuted: Boolean = false
)

/**
 * 服药记忆纯函数状态机与时间窗评估引擎契约。
 */
interface MedicationMemoryEngine {
    fun evaluateTransition(
        fromState: MedicationMemoryState,
        targetState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long? = null,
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
 * 三级静音控制接口（单次发生、计划级限时静音、成员级全局限时静音）。
 */
interface MedicationReminderController {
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
