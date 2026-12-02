package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.memory.impl.MemoryMutePreferencesStore
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.UserProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DefaultMedicationReminderControllerTest {

    @Test
    fun threeMuteLevelsAreOrthogonalAndNeverMutateMemoryState() = runBlocking {
        val routineDao = FakeRoutineDao()
        val muteStore = MemoryMutePreferencesStore.inMemory()
        val controller = DefaultMedicationReminderController(
            routineDao = routineDao,
            muteStore = muteStore,
            initialDiscreetEnabled = false
        )

        val nowMillis = Instant.parse("2026-06-01T10:00:00Z").toEpochMilli()
        routineDao.seedOccurrences(
            RoutineOccurrence(
                id = 101,
                scheduleId = 10,
                slotId = "slot_am",
                scheduledEpochMillis = nowMillis,
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                reminderMuted = false
            ),
            RoutineOccurrence(
                id = 102,
                scheduleId = 10,
                slotId = "slot_pm",
                scheduledEpochMillis = nowMillis + 3_600_000L,
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                reminderMuted = false
            ),
            RoutineOccurrence(
                id = 201,
                scheduleId = 20,
                slotId = "slot_other",
                scheduledEpochMillis = nowMillis,
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.UNCERTAIN_MEMORY,
                reminderMuted = false
            )
        )

        // 初始三级均未静音
        assertFalse(controller.isReminderMuted(101, 10, UserProfile.DEFAULT_ID, nowMillis))
        assertFalse(controller.isReminderMuted(102, 10, UserProfile.DEFAULT_ID, nowMillis))
        assertFalse(controller.isReminderMuted(201, 20, UserProfile.DEFAULT_ID, nowMillis))

        // Level 1：仅静音单次 occurrence #101，不影响同计划 #102 或其他计划 #201
        controller.muteOccurrence(101, true)
        assertTrue(controller.isReminderMuted(101, 10, UserProfile.DEFAULT_ID, nowMillis))
        assertFalse(controller.isReminderMuted(102, 10, UserProfile.DEFAULT_ID, nowMillis))
        assertFalse(controller.isReminderMuted(201, 20, UserProfile.DEFAULT_ID, nowMillis))
        // 记忆状态严格保持不变
        assertEquals(
            MedicationMemoryState.DUE,
            routineDao.getOccurrencesForSchedule(10).first { it.id == 101 }.memoryState
        )

        // 取消单次静音
        controller.muteOccurrence(101, false)
        assertFalse(controller.isReminderMuted(101, 10, UserProfile.DEFAULT_ID, nowMillis))

        // Level 2：计划 #10 限时静音 2 小时 -> 影响 #101/#102，不影响计划 #20
        val twoHoursLater = nowMillis + 2L * 3_600_000L
        controller.muteScheduleUntil(10, twoHoursLater)
        assertTrue(controller.isReminderMuted(101, 10, UserProfile.DEFAULT_ID, nowMillis + 60_000L))
        assertTrue(controller.isReminderMuted(102, 10, UserProfile.DEFAULT_ID, nowMillis + 60_000L))
        assertFalse(controller.isReminderMuted(201, 20, UserProfile.DEFAULT_ID, nowMillis + 60_000L))
        // 过期时刻边界：now == mutedUntil 时自动失效
        assertFalse(controller.isReminderMuted(101, 10, UserProfile.DEFAULT_ID, twoHoursLater))

        // Level 3：成员全局限时静音 -> 覆盖该成员全部计划（#10 与 #20），不影响其他成员
        val fourHoursLater = nowMillis + 4L * 3_600_000L
        controller.muteProfileGloballyUntil(UserProfile.DEFAULT_ID, fourHoursLater)
        assertTrue(controller.isReminderMuted(201, 20, UserProfile.DEFAULT_ID, nowMillis + 60_000L))
        assertFalse(controller.isReminderMuted(201, 20, "other_member", nowMillis + 60_000L))
        assertEquals(
            MedicationMemoryState.UNCERTAIN_MEMORY,
            routineDao.getOccurrencesForSchedule(20).first { it.id == 201 }.memoryState
        )

        // 清除全局静音
        controller.muteProfileGloballyUntil(UserProfile.DEFAULT_ID, null)
        assertFalse(controller.isReminderMuted(201, 20, UserProfile.DEFAULT_ID, nowMillis + 60_000L))
    }

    @Test
    fun discreetNotificationToggleHidesDrugNameAndDoseInFormattedText() = runBlocking {
        val controller = DefaultMedicationReminderController(
            routineDao = FakeRoutineDao(),
            muteStore = MemoryMutePreferencesStore.inMemory(),
            initialDiscreetEnabled = false
        )

        assertFalse(controller.isDiscreetNotificationEnabledFlow.first())

        // 关闭隐身模式：展示药名与剂量参考
        val normalZh = controller.formatNotificationTextForCurrentMode(
            substanceName = "舍曲林片",
            doseSummary = "50 mg",
            isZh = true
        )
        assertFalse(normalZh.isDiscreet)
        assertTrue(normalZh.title.contains("舍曲林片"))
        assertTrue(normalZh.body.contains("50 mg"))

        // 开启隐身模式：中英文均严格隐藏药名与剂量
        controller.setDiscreetNotificationEnabled(true)
        assertTrue(controller.isDiscreetNotificationEnabledFlow.first())

        val discreetZh = controller.formatNotificationTextForCurrentMode(
            substanceName = "舍曲林片",
            doseSummary = "50 mg",
            isZh = true
        )
        assertTrue(discreetZh.isDiscreet)
        assertFalse(discreetZh.title.contains("舍曲林"))
        assertFalse(discreetZh.body.contains("舍曲林"))
        assertFalse(discreetZh.body.contains("50"))

        val discreetEn = controller.formatNotificationText(
            substanceName = "Sertraline",
            doseSummary = "50 mg",
            discreetEnabled = true,
            isZh = false
        )
        assertTrue(discreetEn.isDiscreet)
        assertFalse(discreetEn.title.contains("Sertraline", ignoreCase = true))
        assertFalse(discreetEn.body.contains("Sertraline", ignoreCase = true))
        assertFalse(discreetEn.body.contains("50"))
    }
}
