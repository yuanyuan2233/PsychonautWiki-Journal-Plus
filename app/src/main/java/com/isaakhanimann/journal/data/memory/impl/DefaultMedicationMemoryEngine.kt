package com.isaakhanimann.journal.data.memory.impl

import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.memory.LateTakeReferenceHint
import com.isaakhanimann.journal.data.memory.MEDICATION_MEMORY_TRANSITION_MATRIX
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.MedicationMemoryTransitionDecision
import com.isaakhanimann.journal.data.memory.isValidMedicationMemoryTransition
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.TimeAnchorMode
import com.isaakhanimann.journal.data.routine.RecurrenceCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * 引擎 B：纯 Kotlin 服药记忆 8 态有限状态机与时间窗评估引擎真实实现。
 *
 * - 完整对齐冻结 8 态（含 SNOOZED）与 [MEDICATION_MEMORY_TRANSITION_MATRIX]；
 * - 支持 SNOOZED 到点自动回流 DUE，超时进入 UNCERTAIN_MEMORY / MISSED_WINDOW；
 * - 支持 TAKEN_CONFIRMED / LATE_TAKEN 合法冲销回退至 DUE / UNCERTAIN_MEMORY；
 * - 区分 [TimeAnchorMode.LOCAL_WALL_CLOCK] 与 [TimeAnchorMode.FIXED_INTERVAL_UTC]（夏令时与跨午夜安全）；
 * - 始终输出客观、非指令性 [LateTakeReferenceHint]，不阻断用户自主覆盖。
 */
@Singleton
class DefaultMedicationMemoryEngine private constructor(
    private val routineDao: RoutineDao,
    private val reminderController: DefaultMedicationReminderController,
    private val clock: Clock
) : MedicationMemoryEngine {

    @Inject
    constructor(
        routineDao: RoutineDao,
        reminderController: DefaultMedicationReminderController
    ) : this(routineDao, reminderController, Clock.systemDefaultZone())

    /**
     * 供纯 JVM 单元测试传入确定性 [Clock]（涵盖跨午夜、夏令时与固定 UTC 间隔用例）。
     */
    constructor(
        routineDao: RoutineDao,
        clock: Clock = Clock.systemDefaultZone(),
        reminderController: DefaultMedicationReminderController = DefaultMedicationReminderController(
            routineDao = routineDao
        )
    ) : this(routineDao, reminderController, clock)

    override fun evaluateTransition(
        fromState: MedicationMemoryState,
        targetState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long?,
        minIntervalHoursRef: Double?,
        actionTime: Instant
    ): MedicationMemoryTransitionDecision {
        val allowed = isValidMedicationMemoryTransition(fromState, targetState)
        if (!allowed) {
            val legalTargets = MEDICATION_MEMORY_TRANSITION_MATRIX[fromState].orEmpty()
            return MedicationMemoryTransitionDecision(
                allowed = false,
                fromState = fromState,
                targetState = targetState,
                rejectionReason = "Illegal transition: $fromState -> $targetState (allowed: $legalTargets)",
                lateTakeReferenceHint = null,
                rejectionCode = DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
            )
        }

        if (targetState == MedicationMemoryState.TAKEN_CONFIRMED &&
            fromState in ON_TIME_LIMITED_SOURCE_STATES &&
            !isWithinOnTimeGraceWindow(scheduledEpochMillis = scheduledEpochMillis, actionTime = actionTime)
        ) {
            return MedicationMemoryTransitionDecision(
                allowed = false,
                fromState = fromState,
                targetState = targetState,
                rejectionReason = "On-time grace window expired; please record as a late dose",
                lateTakeReferenceHint = null,
                rejectionCode = DomainMessageCode.MEMORY_GRACE_PERIOD_EXPIRED
            )
        }

        val hint = if (targetState == MedicationMemoryState.LATE_TAKEN) {
            buildNonDirectiveLateTakeHint(
                scheduledEpochMillis = scheduledEpochMillis,
                nextScheduledEpochMillis = nextScheduledEpochMillis,
                minIntervalHoursRef = minIntervalHoursRef,
                actionTime = actionTime
            )
        } else {
            null
        }

        // 所有合法转移（含高风险补服）始终 allowed = true，绝不阻断用户自主记录
        return MedicationMemoryTransitionDecision(
            allowed = true,
            fromState = fromState,
            targetState = targetState,
            rejectionReason = null,
            lateTakeReferenceHint = hint
        )
    }

    override fun evaluateTimeWindowState(
        currentState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long?,
        now: Instant
    ): MedicationMemoryState {
        return evaluateTimeWindowState(
            currentState = currentState,
            scheduledEpochMillis = scheduledEpochMillis,
            nextScheduledEpochMillis = nextScheduledEpochMillis,
            snoozeUntilEpochMillis = null,
            graceWindowEndEpochMillis = null,
            now = now
        )
    }

    /**
     * 完整时间窗状态评估（支持 [snoozeUntilEpochMillis] 与自定义 [graceWindowEndEpochMillis]）。
     */
    fun evaluateTimeWindowState(
        currentState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long? = null,
        snoozeUntilEpochMillis: Long? = null,
        graceWindowEndEpochMillis: Long? = null,
        now: Instant = clock.instant()
    ): MedicationMemoryState {
        return when (currentState) {
            MedicationMemoryState.TAKEN_CONFIRMED,
            MedicationMemoryState.LATE_TAKEN,
            MedicationMemoryState.SKIPPED,
            MedicationMemoryState.MISSED_WINDOW -> currentState

            MedicationMemoryState.SCHEDULED,
            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED,
            MedicationMemoryState.UNCERTAIN_MEMORY -> {
                val nowMillis = now.toEpochMilli()
                val expireAtMillis = resolveExpirationEpochMillis(
                    scheduledEpochMillis = scheduledEpochMillis,
                    nextScheduledEpochMillis = nextScheduledEpochMillis
                )
                if (nowMillis >= expireAtMillis) {
                    return MedicationMemoryState.MISSED_WINDOW
                }

                val uncertainAtMillis = graceWindowEndEpochMillis
                    ?.takeIf { it > scheduledEpochMillis && it <= expireAtMillis }
                    ?: resolveUncertainThresholdEpochMillis(
                        scheduledEpochMillis = scheduledEpochMillis,
                        nextScheduledEpochMillis = nextScheduledEpochMillis
                    )

                when (currentState) {
                    MedicationMemoryState.SCHEDULED -> {
                        when {
                            nowMillis >= uncertainAtMillis -> MedicationMemoryState.UNCERTAIN_MEMORY
                            nowMillis >= scheduledEpochMillis -> MedicationMemoryState.DUE
                            else -> MedicationMemoryState.SCHEDULED
                        }
                    }

                    MedicationMemoryState.DUE -> {
                        if (nowMillis >= uncertainAtMillis) {
                            MedicationMemoryState.UNCERTAIN_MEMORY
                        } else {
                            MedicationMemoryState.DUE
                        }
                    }

                    MedicationMemoryState.SNOOZED -> {
                        if (snoozeUntilEpochMillis != null) {
                            if (nowMillis < snoozeUntilEpochMillis) {
                                MedicationMemoryState.SNOOZED
                            } else {
                                val effectiveUncertainAt = maxOf(
                                    uncertainAtMillis,
                                    saturatingAdd(snoozeUntilEpochMillis, SNOOZE_WAKE_GRACE_MILLIS)
                                ).coerceAtMost(expireAtMillis)
                                if (nowMillis >= effectiveUncertainAt) {
                                    MedicationMemoryState.UNCERTAIN_MEMORY
                                } else {
                                    MedicationMemoryState.DUE
                                }
                            }
                        } else {
                            when {
                                nowMillis >= uncertainAtMillis -> MedicationMemoryState.UNCERTAIN_MEMORY
                                nowMillis >= scheduledEpochMillis -> MedicationMemoryState.DUE
                                else -> MedicationMemoryState.SNOOZED
                            }
                        }
                    }

                    MedicationMemoryState.UNCERTAIN_MEMORY -> MedicationMemoryState.UNCERTAIN_MEMORY
                    else -> currentState
                }
            }
        }
    }

    /**
     * 连续推进时间窗（用于将超时未处理的 SCHEDULED 一次性收敛至当前有效态）。
     */
    fun resolveEffectiveState(
        currentState: MedicationMemoryState,
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long? = null,
        snoozeUntilEpochMillis: Long? = null,
        graceWindowEndEpochMillis: Long? = null,
        now: Instant = clock.instant()
    ): MedicationMemoryState {
        val step1 = evaluateTimeWindowState(
            currentState = currentState,
            scheduledEpochMillis = scheduledEpochMillis,
            nextScheduledEpochMillis = nextScheduledEpochMillis,
            snoozeUntilEpochMillis = snoozeUntilEpochMillis,
            graceWindowEndEpochMillis = graceWindowEndEpochMillis,
            now = now
        )
        return if (currentState == MedicationMemoryState.SCHEDULED && step1 == MedicationMemoryState.DUE) {
            evaluateTimeWindowState(
                currentState = step1,
                scheduledEpochMillis = scheduledEpochMillis,
                nextScheduledEpochMillis = nextScheduledEpochMillis,
                snoozeUntilEpochMillis = snoozeUntilEpochMillis,
                graceWindowEndEpochMillis = graceWindowEndEpochMillis,
                now = now
            )
        } else {
            step1
        }
    }

    override fun observePendingMemoryItems(profileId: String): Flow<List<MedicationMemoryPendingItem>> {
        return combine(
            routineDao.getAllSchedulesFlow(),
            routineDao.getAllOccurrencesSortedFlow(),
            reminderController.stateVersion,
            reminderController.observeAllMutedSchedules(),
            reminderController.observeAllMutedProfiles()
        ) { schedules, occurrences, _, mutedSchedules, mutedProfiles ->
            val now = clock.instant()
            val nowMillis = now.toEpochMilli()
            val profileSchedulesById = schedules
                .filter { it.profileId == profileId }
                .associateBy { it.id }

            if (profileSchedulesById.isEmpty()) {
                return@combine emptyList()
            }

            val profileMutedUntil = mutedProfiles[profileId]

            occurrences.mapNotNull { occ ->
                val schedule = profileSchedulesById[occ.scheduleId] ?: return@mapNotNull null
                val nextScheduledMillis = resolveNextScheduledEpochMillis(
                    schedule = schedule,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    zoneId = clock.zone
                )
                val effectiveState = resolveEffectiveState(
                    currentState = occ.memoryState,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    snoozeUntilEpochMillis = occ.snoozeUntil,
                    graceWindowEndEpochMillis = occ.graceWindowEnd,
                    now = now
                )
                if (effectiveState !in PENDING_STATES) {
                    return@mapNotNull null
                }

                val isMuted = occ.reminderMuted ||
                    (mutedSchedules[schedule.id]?.let { it > nowMillis } == true) ||
                    (profileMutedUntil?.let { it > nowMillis } == true)

                val hint = if (
                    effectiveState == MedicationMemoryState.UNCERTAIN_MEMORY ||
                    nowMillis > saturatingAdd(occ.scheduledEpochMillis, ON_TIME_GRACE_MILLIS)
                ) {
                    buildNonDirectiveLateTakeHint(
                        scheduledEpochMillis = occ.scheduledEpochMillis,
                        nextScheduledEpochMillis = nextScheduledMillis,
                        minIntervalHoursRef = null,
                        actionTime = now
                    )
                } else {
                    null
                }

                MedicationMemoryPendingItem(
                    occurrenceId = occ.id,
                    scheduleId = occ.scheduleId,
                    profileId = schedule.profileId,
                    formulationId = schedule.formulationId,
                    substanceName = schedule.substanceName,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    currentState = effectiveState,
                    reminderMuted = isMuted,
                    lateTakeReferenceHint = hint
                )
            }.sortedWith(
                compareBy<MedicationMemoryPendingItem> { it.scheduledEpochMillis }
                    .thenBy { it.occurrenceId }
            )
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    /**
     * 按计划的 [TimeAnchorMode] 推算下一次计划时间戳：
     * - [TimeAnchorMode.LOCAL_WALL_CLOCK]：遵循本地时区墙上时钟（夏令时切换日为 23h 或 25h）；
     * - [TimeAnchorMode.FIXED_INTERVAL_UTC]：锁定固定 UTC 偏移量或精确毫秒间隔，不受夏令时跳变影响。
     */
    fun resolveNextScheduledEpochMillis(
        schedule: MedicationSchedule,
        scheduledEpochMillis: Long,
        zoneId: ZoneId = clock.zone
    ): Long? {
        val scheduledInstant = Instant.ofEpochMilli(scheduledEpochMillis)
        val effectiveZone: ZoneId = when (schedule.timeAnchorMode) {
            TimeAnchorMode.LOCAL_WALL_CLOCK -> zoneId
            TimeAnchorMode.FIXED_INTERVAL_UTC -> {
                if (schedule.recurrenceType == RecurrenceType.EVERY_N_MINUTES) {
                    ZoneOffset.UTC
                } else {
                    // 锁定创建时刻的固定 UTC 偏移量，避免跨越夏令时切换日后次日发生偏移漂移
                    zoneId.rules.getOffset(schedule.createdAt)
                }
            }
        }
        return RecurrenceCalculator.getNextOccurrenceAfter(
            schedule = schedule,
            afterExclusive = scheduledInstant,
            zoneId = effectiveZone
        )?.scheduledEpochMillis
    }

    /**
     * 判断操作时刻是否处于准点宽限窗（计划时间前后 30 分钟）内。
     */
    fun isWithinOnTimeGraceWindow(
        scheduledEpochMillis: Long,
        actionTime: Instant = clock.instant()
    ): Boolean {
        val deltaMillis = saturatingSub(actionTime.toEpochMilli(), scheduledEpochMillis)
        return deltaMillis in -ON_TIME_GRACE_MILLIS..ON_TIME_GRACE_MILLIS
    }

    /**
     * 生成客观、非指令性补服参考提示（严禁输出处方/剂量指令，绝不阻断用户操作）。
     */
    fun buildNonDirectiveLateTakeHint(
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long?,
        minIntervalHoursRef: Double? = null,
        actionTime: Instant = clock.instant()
    ): LateTakeReferenceHint {
        val actionMillis = actionTime.toEpochMilli()
        val minutesPast = (saturatingSub(actionMillis, scheduledEpochMillis) / MILLIS_PER_MINUTE).coerceAtLeast(0L)
        val minutesUntilNext = nextScheduledEpochMillis?.let {
            (saturatingSub(it, actionMillis) / MILLIS_PER_MINUTE).coerceAtLeast(0L)
        }
        val validMinInterval = minIntervalHoursRef?.takeIf { it.isFinite() && it > 0.0 }
        val minIntervalMinutes = validMinInterval?.let { (it * 60.0).roundToLong() }

        val isBelowMinInterval = minIntervalMinutes != null &&
            minutesUntilNext != null &&
            minutesUntilNext < minIntervalMinutes

        val isCloseToNext = minutesUntilNext != null &&
            (minutesUntilNext <= CLOSE_TO_NEXT_DOSE_THRESHOLD_MINUTES || isBelowMinInterval)

        val summary = buildString {
            append("Objective timing reference: ")
            append(minutesPast)
            append(" min past scheduled time")
            if (minutesUntilNext != null) {
                append(", ~")
                append(minutesUntilNext)
                append(" min until next scheduled time")
            }
            if (isBelowMinInterval && validMinInterval != null) {
                append(" (shorter than reference minimum interval ")
                append(formatCompactHours(validMinInterval))
                append(" h)")
            } else if (isCloseToNext) {
                append(" (close to next scheduled time)")
            }
            append(". For personal record reference only; not a dosing instruction. Follow medication labeling or clinician/pharmacist guidance.")
        }

        return LateTakeReferenceHint(
            minutesPastScheduled = minutesPast,
            minutesUntilNextScheduled = minutesUntilNext,
            minIntervalHoursRef = validMinInterval,
            isCloseToNextDose = isCloseToNext,
            isBelowMinIntervalRef = isBelowMinInterval,
            summaryMessage = summary
        )
    }

    private fun resolveExpirationEpochMillis(
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long?
    ): Long {
        return nextScheduledEpochMillis?.takeIf { it > scheduledEpochMillis }
            ?: saturatingAdd(scheduledEpochMillis, DEFAULT_EXPIRATION_MILLIS)
    }

    private fun resolveUncertainThresholdEpochMillis(
        scheduledEpochMillis: Long,
        nextScheduledEpochMillis: Long?
    ): Long {
        val validNext = nextScheduledEpochMillis?.takeIf { it > scheduledEpochMillis }
            ?: return saturatingAdd(scheduledEpochMillis, UNCERTAIN_TIMEOUT_MILLIS)
        val cycleSpan = saturatingSub(validNext, scheduledEpochMillis)
        val boundedOffset = minOf(
            UNCERTAIN_TIMEOUT_MILLIS,
            maxOf(ON_TIME_GRACE_MILLIS, cycleSpan / 2L)
        ).coerceAtMost(cycleSpan)
        return saturatingAdd(scheduledEpochMillis, boundedOffset)
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (b > 0L && a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        if (b < 0L && a < Long.MIN_VALUE - b) return Long.MIN_VALUE
        return a + b
    }

    private fun saturatingSub(a: Long, b: Long): Long {
        if (b < 0L && a > Long.MAX_VALUE + b) return Long.MAX_VALUE
        if (b > 0L && a < Long.MIN_VALUE + b) return Long.MIN_VALUE
        return a - b
    }

    private fun formatCompactHours(hours: Double): String {
        val asLong = hours.toLong()
        return if (hours == asLong.toDouble()) asLong.toString() else String.format(java.util.Locale.US, "%.1f", hours)
    }

    companion object {
        const val ON_TIME_GRACE_MINUTES: Long = 30L
        const val UNCERTAIN_TIMEOUT_MINUTES: Long = 120L
        const val SNOOZE_WAKE_GRACE_MINUTES: Long = 30L
        const val DEFAULT_EXPIRATION_HOURS: Long = 24L
        const val CLOSE_TO_NEXT_DOSE_THRESHOLD_MINUTES: Long = 120L

        private const val MILLIS_PER_MINUTE: Long = 60_000L
        private const val ON_TIME_GRACE_MILLIS: Long = ON_TIME_GRACE_MINUTES * MILLIS_PER_MINUTE
        private const val UNCERTAIN_TIMEOUT_MILLIS: Long = UNCERTAIN_TIMEOUT_MINUTES * MILLIS_PER_MINUTE
        private const val SNOOZE_WAKE_GRACE_MILLIS: Long = SNOOZE_WAKE_GRACE_MINUTES * MILLIS_PER_MINUTE
        private const val DEFAULT_EXPIRATION_MILLIS: Long = DEFAULT_EXPIRATION_HOURS * 3_600_000L

        private val ON_TIME_LIMITED_SOURCE_STATES = setOf(
            MedicationMemoryState.SCHEDULED,
            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED
        )

        private val PENDING_STATES = setOf(
            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED,
            MedicationMemoryState.UNCERTAIN_MEMORY
        )
    }
}
