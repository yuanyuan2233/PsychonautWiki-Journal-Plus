package com.isaakhanimann.journal.data.routine

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.InboundBatchRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.JournalBackupCoordinator
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.di.DebugTestEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * L4 系统级真实闹钟与通知栏动作端到端测试（Android 35 模拟器改系统时钟实测）：
 * 1. 通过真实 Hilt 生产单例创建常规服药日程，并经 `dumpsys alarm` 验证系统 AlarmManager 真实注册了 RTC_WAKEUP 精确闹钟；
 * 2. 通过 `cmd alarm set-time` 拨快模拟器系统时钟跨过触发时间，验证 Android 系统真实广播唤醒 [RoutineAlarmReceiver]；
 * 3. 验证系统通知栏真实弹出提醒通知，并直接触发通知栏中的「确认服药 / 跳过」真实 PendingIntent，验证库存扣减、状态推进、通知自动消除与隐身模式隐私保护；
 * 4. 每次用例结束后精确还原系统时钟并重新开启自动对时。
 */
@RunWith(AndroidJUnit4::class)
class RoutineAlarmEndToEndTest {

    private lateinit var appContext: Context
    private lateinit var entryPoint: DebugTestEntryPoint
    private lateinit var notificationManager: NotificationManager

    private var savedWallClockMillis: Long = 0L
    private var savedElapsedRealtimeMillis: Long = 0L

    @Before
    fun setUp(): Unit = runBlocking {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext
        entryPoint = EntryPointAccessors.fromApplication(appContext, DebugTestEntryPoint::class.java)
        notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        savedWallClockMillis = System.currentTimeMillis()
        savedElapsedRealtimeMillis = SystemClock.elapsedRealtime()

        val pkg = appContext.packageName
        execShell("/system/xbin/su 0 cmd time_detector set_auto_detection_enabled false")
        execShell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        execShell("appops set $pkg SCHEDULE_EXACT_ALARM allow")

        entryPoint.schedulerManager().cancelAllAlarms()
        notificationManager.cancelAll()
        entryPoint.backupCoordinator().deleteAllPersonalTables()
        entryPoint.userPreferences().saveDiscreetNotificationsEnabled(false)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        runCatching { entryPoint.schedulerManager().cancelAllAlarms() }
        runCatching { notificationManager.cancelAll() }
        runCatching { entryPoint.userPreferences().saveDiscreetNotificationsEnabled(false) }
        runCatching { entryPoint.backupCoordinator().deleteAllPersonalTables() }

        // 精确还原系统时间（原时间 + 实际经过的单调时钟耗时）并恢复自动对时
        val elapsedSinceStart = (SystemClock.elapsedRealtime() - savedElapsedRealtimeMillis).coerceAtLeast(0L)
        execShell("/system/xbin/su 0 cmd alarm set-time ${savedWallClockMillis + elapsedSinceStart}")
        execShell("/system/xbin/su 0 cmd time_detector set_auto_detection_enabled true")
        Unit
    }

    @Test
    fun l4_alarm_01_clockJumpTriggersRealAlarm_showsNotification_andConfirmActionDeductsInventory(): Unit = runBlocking {
        val db = entryPoint.appDatabase()
        val coordinator = entryPoint.coordinator()
        val scheduler = entryPoint.schedulerManager()

        // 1. 药箱入库 10 片盐酸舍曲林片（50 mg/片）
        val inbound = coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:盐酸舍曲林片",
                legacyName = "盐酸舍曲林片",
                initialQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg",
                expiryEpochDay = ZonedDateTime.now().toLocalDate().plusDays(180).toEpochDay()
            )
        )
        assertTrue(inbound is CoordinatorActionResult.Success)
        val batchId = (inbound as CoordinatorActionResult.Success).affectedRecordId!!

        // 2. 创建距当前时间 3 分钟后的日常服药日程并调度系统 AlarmManager
        val nowInstant = Instant.now()
        val targetTime = ZonedDateTime.now(ZoneId.systemDefault())
            .plusMinutes(3)
            .truncatedTo(ChronoUnit.MINUTES)
        val slotId = "alarm_confirm_slot"
        val scheduleId = scheduler.saveScheduleAndReschedule(
            MedicationSchedule(
                substanceName = "Sertraline",
                administrationRoute = AdministrationRoute.ORAL,
                isEnabled = true,
                notifyOnTrigger = true,
                recurrenceType = RecurrenceType.DAILY,
                daysOfWeekMask = MedicationSchedule.ALL_DAYS_MASK,
                timeSlotsJson = ScheduleSlotCodec.encodeSlots(
                    listOf(
                        ScheduleTimeSlot(
                            id = slotId,
                            hour = targetTime.hour,
                            minute = targetTime.minute,
                            dose = 50.0,
                            units = "mg"
                        )
                    )
                ),
                anchorEpochMillis = nowInstant.toEpochMilli(),
                startEpochDay = targetTime.toLocalDate().toEpochDay(),
                createdAt = nowInstant,
                updatedAt = nowInstant
            )
        )

        // 3. 验证 Android 系统 AlarmManager 中真实登记了该精确闹钟
        val alarmDump = execShell("dumpsys alarm")
        assertTrue(
            "Expected AlarmManager dump to include ${appContext.packageName}",
            alarmDump.contains(appContext.packageName)
        )

        // 4. 拨快模拟器系统时钟跨过闹钟点（+5 秒余量），触发真实系统 RTC_WAKEUP 闹钟广播
        val triggerMillis = targetTime.toInstant().toEpochMilli()
        val expectedNotificationId = RoutineNotificationHelper.notificationIdFor(
            scheduleId = scheduleId,
            scheduledEpochMillis = triggerMillis,
            slotId = slotId
        )
        advanceClockTo(triggerMillis - 2_000L)

        // 5. 等待真实 RoutineAlarmReceiver 唤醒、落库并弹出系统通知
        val activeNotif = waitForNotNull(timeoutMillis = 15_000L) {
            notificationManager.activeNotifications.firstOrNull { it.id == expectedNotificationId }
        }
        assertNotNull("Expected system reminder notification to appear after clock jump", activeNotif)

        val occBeforeConfirm = waitForNotNull(timeoutMillis = 10_000L) {
            db.routineDao().getOccurrencesForSchedule(scheduleId).firstOrNull()
        }!!
        val ingestionId = occBeforeConfirm.ingestionId!!
        val ingBefore = db.routineDao().getIngestionById(ingestionId)!!
        assertFalse("Dose must stay unconfirmed until user taps Confirm", ingBefore.isConfirmed)
        assertEquals("Stock must NOT be deducted before confirmation", 10.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        val actions = activeNotif!!.notification.actions
        assertNotNull("Non-discreet reminder notification should expose actions", actions)
        assertEquals("Expected Confirm + Skip actions on notification", 2, actions.size)

        // 6. 直接触发通知栏中「确认服药」真实 PendingIntent（走系统广播回到 RoutineAlarmReceiver）
        actions[0].actionIntent.send()

        // 7. 验证通知自动消除、记录确认、记忆状态推进、库存真实从 10 片扣减为 9 片
        val confirmed = waitForCondition(timeoutMillis = 15_000L) {
            val ing = db.routineDao().getIngestionById(ingestionId)
            val batch = db.inventoryDao().getBatchById(batchId)
            val notifGone = notificationManager.activeNotifications.none { it.id == expectedNotificationId }
            ing?.isConfirmed == true && batch != null && kotlin.math.abs(batch.currentQty - 9.0) < 1e-6 && notifGone
        }
        assertTrue("Expected notification confirm action to confirm dose, cancel notification, and deduct 1 tablet", confirmed)

        val occAfter = db.routineDao().getOccurrenceById(occBeforeConfirm.id)!!
        assertEquals(RoutineOccurrenceStatus.CONFIRMED, occAfter.status)
        assertEquals(MedicationMemoryState.TAKEN_CONFIRMED, occAfter.memoryState)

        val txs = db.inventoryDao().getTransactionsForIngestion(ingestionId)
        assertEquals(1, txs.size)
        assertEquals(InventoryTxType.CONSUME, txs.first().txType)
        assertEquals(-1.0, txs.first().deltaQty, 1e-6)
        assertEquals(9.0, txs.first().balanceAfter, 1e-6)
    }

    @Test
    fun l4_alarm_02_clockJumpTriggersRealAlarm_andSkipActionLeavesInventoryUntouched(): Unit = runBlocking {
        val db = entryPoint.appDatabase()
        val coordinator = entryPoint.coordinator()
        val scheduler = entryPoint.schedulerManager()

        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:ibuprofen",
                legacyName = "Ibuprofen",
                initialQty = 12.0,
                qtyUnit = "粒",
                strengthPerUnit = 200.0,
                strengthUnit = "mg",
                expiryEpochDay = ZonedDateTime.now().toLocalDate().plusDays(180).toEpochDay()
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val nowInstant = Instant.now()
        val targetTime = ZonedDateTime.now(ZoneId.systemDefault())
            .plusMinutes(3)
            .truncatedTo(ChronoUnit.MINUTES)
        val slotId = "alarm_skip_slot"
        val scheduleId = scheduler.saveScheduleAndReschedule(
            MedicationSchedule(
                substanceName = "Ibuprofen",
                administrationRoute = AdministrationRoute.ORAL,
                isEnabled = true,
                notifyOnTrigger = true,
                recurrenceType = RecurrenceType.DAILY,
                daysOfWeekMask = MedicationSchedule.ALL_DAYS_MASK,
                timeSlotsJson = ScheduleSlotCodec.encodeSlots(
                    listOf(
                        ScheduleTimeSlot(
                            id = slotId,
                            hour = targetTime.hour,
                            minute = targetTime.minute,
                            dose = 200.0,
                            units = "mg"
                        )
                    )
                ),
                anchorEpochMillis = nowInstant.toEpochMilli(),
                startEpochDay = targetTime.toLocalDate().toEpochDay(),
                createdAt = nowInstant,
                updatedAt = nowInstant
            )
        )

        val triggerMillis = targetTime.toInstant().toEpochMilli()
        val expectedNotificationId = RoutineNotificationHelper.notificationIdFor(
            scheduleId = scheduleId,
            scheduledEpochMillis = triggerMillis,
            slotId = slotId
        )
        advanceClockTo(triggerMillis - 2_000L)

        val activeNotif = waitForNotNull(timeoutMillis = 15_000L) {
            notificationManager.activeNotifications.firstOrNull { it.id == expectedNotificationId }
        }
        assertNotNull("Expected system reminder notification before skip", activeNotif)

        val occBefore = waitForNotNull(timeoutMillis = 10_000L) {
            db.routineDao().getOccurrencesForSchedule(scheduleId).firstOrNull()
        }!!
        val ingestionId = occBefore.ingestionId!!

        // 触发通知栏第 2 个按钮「跳过」真实 PendingIntent
        activeNotif!!.notification.actions[1].actionIntent.send()

        val skipped = waitForCondition(timeoutMillis = 15_000L) {
            val occ = db.routineDao().getOccurrenceById(occBefore.id)
            val ing = db.routineDao().getIngestionById(ingestionId)
            val notifGone = notificationManager.activeNotifications.none { it.id == expectedNotificationId }
            occ?.memoryState == MedicationMemoryState.SKIPPED && ing == null && notifGone
        }
        assertTrue("Expected Skip action to delete unconfirmed ingestion, mark SKIPPED, and dismiss notification", skipped)
        assertNull(db.routineDao().getIngestionById(ingestionId))
        assertEquals(12.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
    }

    @Test
    fun l4_alarm_03_discreetModeHidesSubstanceNameAndActionsOnRealNotification(): Unit = runBlocking {
        entryPoint.userPreferences().saveDiscreetNotificationsEnabled(true)

        val scheduler = entryPoint.schedulerManager()
        val nowInstant = Instant.now()
        val targetTime = ZonedDateTime.now(ZoneId.systemDefault())
            .plusMinutes(3)
            .truncatedTo(ChronoUnit.MINUTES)
        val slotId = "alarm_discreet_slot"
        val scheduleId = scheduler.saveScheduleAndReschedule(
            MedicationSchedule(
                substanceName = "Sertraline",
                administrationRoute = AdministrationRoute.ORAL,
                isEnabled = true,
                notifyOnTrigger = true,
                recurrenceType = RecurrenceType.DAILY,
                daysOfWeekMask = MedicationSchedule.ALL_DAYS_MASK,
                timeSlotsJson = ScheduleSlotCodec.encodeSlots(
                    listOf(
                        ScheduleTimeSlot(
                            id = slotId,
                            hour = targetTime.hour,
                            minute = targetTime.minute,
                            dose = 50.0,
                            units = "mg"
                        )
                    )
                ),
                anchorEpochMillis = nowInstant.toEpochMilli(),
                startEpochDay = targetTime.toLocalDate().toEpochDay(),
                createdAt = nowInstant,
                updatedAt = nowInstant
            )
        )

        val triggerMillis = targetTime.toInstant().toEpochMilli()
        val expectedNotificationId = RoutineNotificationHelper.notificationIdFor(
            scheduleId = scheduleId,
            scheduledEpochMillis = triggerMillis,
            slotId = slotId
        )
        advanceClockTo(triggerMillis - 2_000L)

        val activeNotif = waitForNotNull(timeoutMillis = 15_000L) {
            notificationManager.activeNotifications.firstOrNull { it.id == expectedNotificationId }
        }
        assertNotNull("Expected discreet reminder notification to appear", activeNotif)

        val extras = activeNotif!!.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Discreet title must not leak substance name: $title", title.contains("Sertraline", ignoreCase = true) || title.contains("舍曲林"))
        assertFalse("Discreet body must not leak substance name or dose: $text", text.contains("Sertraline", ignoreCase = true) || text.contains("50 mg", ignoreCase = true))
        assertTrue("Discreet notification must not expose quick action buttons", activeNotif.notification.actions.isNullOrEmpty())
    }

    private fun advanceClockTo(targetEpochMillis: Long) {
        val out = execShell("/system/xbin/su 0 cmd alarm set-time $targetEpochMillis")
        val actualNow = System.currentTimeMillis()
        assertTrue(
            "Expected system clock to jump near $targetEpochMillis, actual=$actualNow, shellOut=$out",
            kotlin.math.abs(actualNow - targetEpochMillis) < 5_000L
        )
    }

    private fun execShell(command: String): String {
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val pfd: ParcelFileDescriptor = uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            BufferedReader(InputStreamReader(input)).readText()
        }
    }

    private suspend fun <T> waitForNotNull(
        timeoutMillis: Long,
        pollIntervalMillis: Long = 200L,
        block: suspend () -> T?
    ): T? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            block()?.let { return it }
            kotlinx.coroutines.delay(pollIntervalMillis)
        }
        return block()
    }

    private suspend fun waitForCondition(
        timeoutMillis: Long,
        pollIntervalMillis: Long = 200L,
        predicate: suspend () -> Boolean
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return true
            kotlinx.coroutines.delay(pollIntervalMillis)
        }
        return predicate()
    }
}
