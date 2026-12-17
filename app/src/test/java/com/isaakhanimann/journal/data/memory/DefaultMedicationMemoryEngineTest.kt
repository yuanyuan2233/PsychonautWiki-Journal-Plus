package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.TimeAnchorMode
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class DefaultMedicationMemoryEngineTest {

    @Test
    fun evaluateTransitionSupportsEightStatesAndSnoozeAndRevert() {
        val routineDao = FakeRoutineDao()
        val base = Instant.parse("2026-06-01T08:00:00Z")
        val engine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = Clock.fixed(base, ZoneOffset.UTC)
        )

        // DUE -> SNOOZED 合法
        val toSnooze = engine.evaluateTransition(
            fromState = MedicationMemoryState.DUE,
            targetState = MedicationMemoryState.SNOOZED,
            scheduledEpochMillis = base.toEpochMilli(),
            actionTime = base.plusSeconds(600)
        )
        assertTrue(toSnooze.allowed)
        assertNull(toSnooze.lateTakeReferenceHint)

        // SNOOZED -> DUE 回流合法
        val wakeUp = engine.evaluateTransition(
            fromState = MedicationMemoryState.SNOOZED,
            targetState = MedicationMemoryState.DUE,
            scheduledEpochMillis = base.toEpochMilli(),
            actionTime = base.plusSeconds(1800)
        )
        assertTrue(wakeUp.allowed)

        // TAKEN_CONFIRMED / LATE_TAKEN 合法冲销回退至 DUE / UNCERTAIN_MEMORY
        assertTrue(
            engine.evaluateTransition(
                fromState = MedicationMemoryState.TAKEN_CONFIRMED,
                targetState = MedicationMemoryState.DUE,
                scheduledEpochMillis = base.toEpochMilli(),
                actionTime = base.plusSeconds(900)
            ).allowed
        )
        assertTrue(
            engine.evaluateTransition(
                fromState = MedicationMemoryState.LATE_TAKEN,
                targetState = MedicationMemoryState.UNCERTAIN_MEMORY,
                scheduledEpochMillis = base.toEpochMilli(),
                actionTime = base.plusSeconds(3600)
            ).allowed
        )

        // 非法转移拒绝（例如 TAKEN_CONFIRMED -> SKIPPED / SNOOZED -> SNOOZED）
        val illegal1 = engine.evaluateTransition(
            fromState = MedicationMemoryState.TAKEN_CONFIRMED,
            targetState = MedicationMemoryState.SKIPPED,
            scheduledEpochMillis = base.toEpochMilli(),
            actionTime = base.plusSeconds(900)
        )
        assertFalse(illegal1.allowed)
        assertNotNull(illegal1.rejectionReason)

        val selfLoop = engine.evaluateTransition(
            fromState = MedicationMemoryState.SNOOZED,
            targetState = MedicationMemoryState.SNOOZED,
            scheduledEpochMillis = base.toEpochMilli(),
            actionTime = base.plusSeconds(900)
        )
        assertFalse(selfLoop.allowed)
    }

    @Test
    fun evaluateTransitionGeneratesNonDirectiveLateTakeHintWithoutBlockingUser() {
        val routineDao = FakeRoutineDao()
        val scheduled = Instant.parse("2026-06-01T08:00:00Z")
        val nextScheduled = Instant.parse("2026-06-01T14:00:00Z")
        val actionTime = Instant.parse("2026-06-01T11:30:00Z") // 已过 210m，距下次 150m，低于参考最短间隔 4h (240m)

        val engine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = Clock.fixed(actionTime, ZoneOffset.UTC)
        )

        val decision = engine.evaluateTransition(
            fromState = MedicationMemoryState.UNCERTAIN_MEMORY,
            targetState = MedicationMemoryState.LATE_TAKEN,
            scheduledEpochMillis = scheduled.toEpochMilli(),
            nextScheduledEpochMillis = nextScheduled.toEpochMilli(),
            minIntervalHoursRef = 4.0,
            actionTime = actionTime
        )

        // 即使低于 minIntervalHoursRef 且临近下次计划，也绝不阻断用户自主覆盖
        assertTrue(decision.allowed)
        val hint = decision.lateTakeReferenceHint
        assertNotNull(hint)
        assertEquals(210L, hint!!.minutesPastScheduled)
        assertEquals(150L, hint.minutesUntilNextScheduled)
        assertEquals(4.0, hint.minIntervalHoursRef!!, 1e-6)
        assertTrue(hint.isBelowMinIntervalRef)
        assertTrue(hint.isCloseToNextDose)
        assertTrue(hint.summaryMessage!!.contains("not a dosing instruction", ignoreCase = true))
    }

    @Test
    fun snoozedStateStaysSnoozedUntilDeadlineThenReturnsToDueThenUncertainThenMissed() {
        val routineDao = FakeRoutineDao()
        val scheduled = Instant.parse("2026-06-01T08:00:00Z")
        val nextScheduled = Instant.parse("2026-06-01T20:00:00Z")
        val snoozeUntil = Instant.parse("2026-06-01T08:30:00Z").toEpochMilli()
        val engine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = Clock.fixed(scheduled, ZoneOffset.UTC)
        )

        // 08:20：仍在推迟期内 -> 保持 SNOOZED
        assertEquals(
            MedicationMemoryState.SNOOZED,
            engine.evaluateTimeWindowState(
                currentState = MedicationMemoryState.SNOOZED,
                scheduledEpochMillis = scheduled.toEpochMilli(),
                nextScheduledEpochMillis = nextScheduled.toEpochMilli(),
                snoozeUntilEpochMillis = snoozeUntil,
                now = Instant.parse("2026-06-01T08:20:00Z")
            )
        )

        // 08:30：推迟到期 -> 自动回流 DUE
        assertEquals(
            MedicationMemoryState.DUE,
            engine.evaluateTimeWindowState(
                currentState = MedicationMemoryState.SNOOZED,
                scheduledEpochMillis = scheduled.toEpochMilli(),
                nextScheduledEpochMillis = nextScheduled.toEpochMilli(),
                snoozeUntilEpochMillis = snoozeUntil,
                now = Instant.parse("2026-06-01T08:30:00Z")
            )
        )

        // 10:05：超过 120 分钟未响应 -> 进入 UNCERTAIN_MEMORY
        assertEquals(
            MedicationMemoryState.UNCERTAIN_MEMORY,
            engine.evaluateTimeWindowState(
                currentState = MedicationMemoryState.SNOOZED,
                scheduledEpochMillis = scheduled.toEpochMilli(),
                nextScheduledEpochMillis = nextScheduled.toEpochMilli(),
                snoozeUntilEpochMillis = snoozeUntil,
                now = Instant.parse("2026-06-01T10:05:00Z")
            )
        )

        // 20:00：跨过下一次计划时间 -> 自然进入 MISSED_WINDOW
        assertEquals(
            MedicationMemoryState.MISSED_WINDOW,
            engine.evaluateTimeWindowState(
                currentState = MedicationMemoryState.SNOOZED,
                scheduledEpochMillis = scheduled.toEpochMilli(),
                nextScheduledEpochMillis = nextScheduled.toEpochMilli(),
                snoozeUntilEpochMillis = snoozeUntil,
                now = Instant.parse("2026-06-01T20:00:00Z")
            )
        )
    }

    @Test
    fun dstSpringForwardDistinguishesLocalWallClockAndFixedIntervalUtc() {
        // America/New_York 2026-03-08 02:00 跳至 03:00（23 小时日）
        val nyZone = ZoneId.of("America/New_York")
        val dayBeforeDst = ZonedDateTime.of(LocalDate.of(2026, 3, 7), LocalTime.of(8, 0), nyZone)
        val createdAt = dayBeforeDst.minusDays(2).toInstant()
        val slotsJson = ScheduleSlotCodec.encodeSlots(
            listOf(ScheduleTimeSlot(id = "morning", hour = 8, minute = 0, dose = 1.0, units = "片"))
        )

        val localWallSchedule = MedicationSchedule(
            id = 1,
            substanceName = "Metformin",
            administrationRoute = AdministrationRoute.ORAL,
            recurrenceType = RecurrenceType.DAILY,
            timeSlotsJson = slotsJson,
            createdAt = createdAt,
            updatedAt = createdAt,
            timeAnchorMode = TimeAnchorMode.LOCAL_WALL_CLOCK
        )
        val fixedUtcSchedule = localWallSchedule.copy(
            id = 2,
            timeAnchorMode = TimeAnchorMode.FIXED_INTERVAL_UTC
        )

        val engine = DefaultMedicationMemoryEngine(
            routineDao = FakeRoutineDao(),
            clock = Clock.fixed(dayBeforeDst.toInstant(), nyZone)
        )

        val nextLocalMillis = engine.resolveNextScheduledEpochMillis(
            schedule = localWallSchedule,
            scheduledEpochMillis = dayBeforeDst.toInstant().toEpochMilli(),
            zoneId = nyZone
        )
        val nextFixedMillis = engine.resolveNextScheduledEpochMillis(
            schedule = fixedUtcSchedule,
            scheduledEpochMillis = dayBeforeDst.toInstant().toEpochMilli(),
            zoneId = nyZone
        )

        assertNotNull(nextLocalMillis)
        assertNotNull(nextFixedMillis)
        // LOCAL_WALL_CLOCK：次日 08:00 EDT，实际间隔 23 小时
        assertEquals(
            23L,
            Duration.between(dayBeforeDst.toInstant(), Instant.ofEpochMilli(nextLocalMillis!!)).toHours()
        )
        // FIXED_INTERVAL_UTC：锁定 -05:00 固定偏移，实际间隔精确 24 小时
        assertEquals(
            24L,
            Duration.between(dayBeforeDst.toInstant(), Instant.ofEpochMilli(nextFixedMillis!!)).toHours()
        )
    }

    @Test
    fun observePendingMemoryItemsFiltersByProfileStateAndReflectsMuteChanges() = runBlocking {
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T10:30:00Z")
        val reminderController = DefaultMedicationReminderController(routineDao = routineDao)
        val engine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            reminderController = reminderController
        )

        val slotJson = ScheduleSlotCodec.encodeSlots(
            listOf(ScheduleTimeSlot(id = "s1", hour = 8, minute = 0, dose = 500.0, units = "mg"))
        )
        routineDao.seedSchedules(
            MedicationSchedule(
                id = 10,
                substanceName = "Acetaminophen",
                formulationId = "form_apap_500",
                administrationRoute = AdministrationRoute.ORAL,
                timeSlotsJson = slotJson,
                createdAt = Instant.parse("2026-05-01T00:00:00Z"),
                profileId = UserProfile.DEFAULT_ID
            ),
            MedicationSchedule(
                id = 20,
                substanceName = "Ibuprofen",
                administrationRoute = AdministrationRoute.ORAL,
                timeSlotsJson = slotJson,
                createdAt = Instant.parse("2026-05-01T00:00:00Z"),
                profileId = "family_member"
            )
        )

        routineDao.seedOccurrences(
            // 10:15 计划，当前 10:30 -> DUE
            RoutineOccurrence(
                id = 1,
                scheduleId = 10,
                slotId = "s1",
                scheduledEpochMillis = Instant.parse("2026-06-01T10:15:00Z").toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE
            ),
            // 09:30 计划，推迟至 11:00 -> SNOOZED
            RoutineOccurrence(
                id = 2,
                scheduleId = 10,
                slotId = "s1",
                scheduledEpochMillis = Instant.parse("2026-06-01T09:30:00Z").toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.SNOOZED,
                snoozeUntil = Instant.parse("2026-06-01T11:00:00Z").toEpochMilli()
            ),
            // 08:00 计划，已超时 150m -> UNCERTAIN_MEMORY
            RoutineOccurrence(
                id = 3,
                scheduleId = 10,
                slotId = "s1",
                scheduledEpochMillis = Instant.parse("2026-06-01T08:00:00Z").toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.SCHEDULED
            ),
            // 已服药 -> 不应出现在待核对列表
            RoutineOccurrence(
                id = 4,
                scheduleId = 10,
                slotId = "s1",
                scheduledEpochMillis = Instant.parse("2026-06-01T07:00:00Z").toEpochMilli(),
                status = RoutineOccurrenceStatus.CONFIRMED,
                memoryState = MedicationMemoryState.TAKEN_CONFIRMED
            ),
            // 其他成员的记录 -> 不应串入 self
            RoutineOccurrence(
                id = 5,
                scheduleId = 20,
                slotId = "s1",
                scheduledEpochMillis = Instant.parse("2026-06-01T10:00:00Z").toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE
            )
        )

        val initial = engine.observePendingMemoryItems(UserProfile.DEFAULT_ID).first()
        assertEquals(listOf(3, 2, 1), initial.map { it.occurrenceId })
        assertEquals(MedicationMemoryState.UNCERTAIN_MEMORY, initial[0].currentState)
        assertEquals(MedicationMemoryState.SNOOZED, initial[1].currentState)
        assertEquals(MedicationMemoryState.DUE, initial[2].currentState)
        assertFalse(initial[2].reminderMuted)

        // 单次静音后，列表实时更新 reminderMuted = true 且不篡改记忆状态
        reminderController.muteOccurrence(occurrenceId = 1, muted = true)
        val afterMute = engine.observePendingMemoryItems(UserProfile.DEFAULT_ID).first()
        val item1 = afterMute.first { it.occurrenceId == 1 }
        assertTrue(item1.reminderMuted)
        assertEquals(MedicationMemoryState.DUE, item1.currentState)
    }
}
