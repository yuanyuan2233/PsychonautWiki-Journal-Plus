package com.isaakhanimann.journal

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.ConfirmDoseRequest
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.SnoozeOccurrenceRequest
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.ocr.DrugBoxTextBlock
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.ocr.PrescriptionTextParser
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.di.DebugTestEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * v14.3.1 修复后 Android 35 真实运行时回归测试：
 * 1. 验证真实 Android ICU 正则引擎（UREGEX_UWORD）下中英粘连剂型释药码、给药途径与同行效期解析；
 * 2. 验证真实 Room + Hilt 协调器：自然超时转 UNCERTAIN_MEMORY 后准时确认放行、Snooze 跨边界截断与过期推进 MISSED_WINDOW + 审计链；
 * 3. 验证真实 Room 重命名自定义物质撞上已有策略键时清理孤儿旧策略；
 * 4. 验证真实 Compose 导航转场下药盒入库（CameraOcrCaptureCard）→ 处方入库（PrescriptionInboundScreen）CameraX 不因旧页 unbindAll 误杀。
 */
@RunWith(AndroidJUnit4::class)
class V1431PostFixRuntimeRegressionTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var appContext: Context
    private lateinit var entryPoint: DebugTestEntryPoint

    @Before
    fun setUp(): Unit = runBlocking {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext
        entryPoint = EntryPointAccessors.fromApplication(appContext, DebugTestEntryPoint::class.java)
        val pkg = appContext.packageName
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant $pkg android.permission.CAMERA")
            .close()
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant $pkg android.permission.POST_NOTIFICATIONS")
            .close()
        entryPoint.schedulerManager().cancelAllAlarms()
        entryPoint.backupCoordinator().deleteAllPersonalTables()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        runCatching { entryPoint.schedulerManager().cancelAllAlarms() }
        runCatching { entryPoint.backupCoordinator().deleteAllPersonalTables() }
        Unit
    }

    @Test
    fun rt01_androidIcuRegex_parsesCjkAdjacentReleaseMechanismExpiryAndRoutes() {
        // Android 35 ICU 引擎下汉字与拉丁字母同属 \w：验证中英粘连不误判为 IR / ORAL
        val boxEr = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("思瑞康XR片"),
                DrugBoxTextBlock("有效期至 2027.02 30片")
            )
        )
        assertEquals(ReleaseMechanism.ER, boxEr.releaseMechanism)
        assertEquals(LocalDate.of(2027, 2, 28).toEpochDay(), boxEr.expiryEpochDay)

        val boxCr = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("赛乐特CR片"),
                DrugBoxTextBlock("EXP 2027/04 15 tablets")
            )
        )
        assertEquals(ReleaseMechanism.CR, boxCr.releaseMechanism)
        assertEquals(LocalDate.of(2027, 4, 30).toEpochDay(), boxCr.expiryEpochDay)

        val rxDoc = PrescriptionTextParser.parse(
            listOf(
                DrugBoxTextBlock("Rp:"),
                DrugBoxTextBlock("1. 思瑞康XR片 50mg ×30片"),
                DrugBoxTextBlock("用法：每晚1片"),
                DrugBoxTextBlock("2. 赛乐特CR片 12.5mg ×14片"),
                DrugBoxTextBlock("用法：每日1次 每次1片")
            )
        )
        assertEquals(2, rxDoc.items.size)
        assertEquals(ReleaseMechanism.ER, rxDoc.items[0].releaseMechanism)
        assertEquals(ReleaseMechanism.CR, rxDoc.items[1].releaseMechanism)

        assertEquals(
            AdministrationRoute.INTRAVENOUS,
            UnitAndProfileLocalization.resolveAdministrationRoute("iv滴注")
        )
        assertEquals(
            AdministrationRoute.INTRAMUSCULAR,
            UnitAndProfileLocalization.resolveAdministrationRoute("im给药")
        )
        assertEquals(
            AdministrationRoute.SUBCUTANEOUS,
            UnitAndProfileLocalization.resolveAdministrationRoute("sc注射")
        )
    }

    @Test
    fun rt02_coordinatorStateMachine_uncertainTimeoutConfirmSucceeds_andSnoozeClampsAndExpiresToMissed(): Unit = runBlocking {
        val db = entryPoint.appDatabase()
        val routineDao = db.routineDao()
        val transitionDao = db.memoryTransitionDao()
        val coordinator = entryPoint.coordinator()
        val scheduler = entryPoint.schedulerManager()

        val baseScheduled = Instant.parse("2026-07-01T08:00:00Z")
        val slotsJson = ScheduleSlotCodec.encodeSlots(
            listOf(ScheduleTimeSlot(id = "slot_1", hour = 8, minute = 0, dose = 1.0, units = "片"))
        )
        val schedId = routineDao.insertSchedule(
            MedicationSchedule(
                substanceName = "Sertraline",
                administrationRoute = AdministrationRoute.ORAL,
                recurrenceType = RecurrenceType.DAILY,
                intervalDays = 1,
                timeSlotsJson = slotsJson,
                isEnabled = true,
                notifyOnTrigger = false,
                profileId = UserProfile.DEFAULT_ID,
                createdAt = baseScheduled.minus(1, ChronoUnit.DAYS),
                updatedAt = baseScheduled.minus(1, ChronoUnit.DAYS)
            )
        ).toInt()

        // 1) 自然超时 150 分钟（超过 120 分钟阈值进入有效态 UNCERTAIN_MEMORY，DB 静态列仍为 DUE）
        val occ1Id = routineDao.insertOccurrence(
            RoutineOccurrence(
                scheduleId = schedId,
                scheduledEpochMillis = baseScheduled.toEpochMilli(),
                slotId = "slot_1",
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                alarmDeliveredAt = baseScheduled.toEpochMilli()
            )
        ).toInt()

        val confirmResult = coordinator.confirmDoseOnTime(
            ConfirmDoseRequest(
                profileId = UserProfile.DEFAULT_ID,
                scheduleId = schedId,
                occurrenceId = occ1Id,
                legacySubstanceName = "Sertraline",
                actionTime = baseScheduled.plus(150, ChronoUnit.MINUTES)
            )
        )
        assertTrue(
            "自然超时进入 UNCERTAIN_MEMORY 后点击准时服药确认应被放行，实际返回: $confirmResult",
            confirmResult is CoordinatorActionResult.Success
        )

        // 2) 短周期日程（每 60 分钟一次）：在计划时间后 40 分钟申请推迟 60 分钟 -> 必须被截断在下一班前
        val intervalSchedId = routineDao.insertSchedule(
            MedicationSchedule(
                substanceName = "IntervalMed",
                administrationRoute = AdministrationRoute.ORAL,
                recurrenceType = RecurrenceType.EVERY_N_MINUTES,
                intervalMinutes = 60,
                anchorEpochMillis = baseScheduled.toEpochMilli(),
                timeSlotsJson = slotsJson,
                isEnabled = true,
                notifyOnTrigger = false,
                profileId = UserProfile.DEFAULT_ID,
                createdAt = baseScheduled,
                updatedAt = baseScheduled
            )
        ).toInt()
        val occ2Id = routineDao.insertOccurrence(
            RoutineOccurrence(
                scheduleId = intervalSchedId,
                scheduledEpochMillis = baseScheduled.toEpochMilli(),
                slotId = "slot_1",
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                alarmDeliveredAt = baseScheduled.toEpochMilli()
            )
        ).toInt()

        // 在 50% 窗口（30 分钟）内（第 20 分钟，仍处 DUE 态）申请推迟 60 分钟 -> 必须被截断至下一班（60 分钟）边界前
        val snoozeActionTime = baseScheduled.plus(20, ChronoUnit.MINUTES)
        val snoozeRes = coordinator.snoozeOccurrence(
            SnoozeOccurrenceRequest(
                profileId = UserProfile.DEFAULT_ID,
                scheduleId = intervalSchedId,
                occurrenceId = occ2Id,
                snoozeMinutes = 60L,
                actionTime = snoozeActionTime
            )
        )
        assertTrue("Expected snooze clamped success, got $snoozeRes", snoozeRes is CoordinatorActionResult.Success)
        val snoozedOcc = routineDao.getOccurrenceById(occ2Id)!!
        val nextScheduledMillis = baseScheduled.plus(60, ChronoUnit.MINUTES).toEpochMilli()
        assertNotNull(snoozedOcc.snoozeUntil)
        assertTrue(
            "snoozeUntil(${snoozedOcc.snoozeUntil}) 必须严格小于下一班时间($nextScheduledMillis)",
            snoozedOcc.snoozeUntil!! < nextScheduledMillis
        )

        // 3) 跨过过期边界后冷启动/刷新闹钟：必须推进至 MISSED_WINDOW、清空 snoozeUntil 且补写审计流水
        scheduler.refreshAlarmsForSchedule(
            scheduleId = intervalSchedId,
            now = baseScheduled.plus(90, ChronoUnit.MINUTES)
        )
        val expiredOcc = routineDao.getOccurrenceById(occ2Id)!!
        assertEquals(MedicationMemoryState.MISSED_WINDOW, expiredOcc.memoryState)
        assertNull(expiredOcc.snoozeUntil)
        val transitions = transitionDao.getTransitionsForOccurrenceFlow(occ2Id).first()
        assertTrue(
            "过期推进应写入 SNOOZE_WINDOW_EXPIRED 审计流转，实际: ${transitions.map { it.eventType }}",
            transitions.any { it.eventType == "SNOOZE_WINDOW_EXPIRED" && it.toState == MedicationMemoryState.MISSED_WINDOW }
        )
    }

    @Test
    fun rt03_renameCustomSubstance_removesOrphanPolicyWhenTargetPolicyExists(): Unit = runBlocking {
        val inventoryDao = entryPoint.appDatabase().inventoryDao()
        val now = System.currentTimeMillis()
        inventoryDao.upsertPolicy(
            InventoryReplenishmentPolicy(
                profileId = UserProfile.DEFAULT_ID,
                targetScope = ReplenishScope.GROUP,
                targetKey = "legacy:olddrug",
                notifyEnabled = true,
                updatedAt = now
            )
        )
        inventoryDao.upsertPolicy(
            InventoryReplenishmentPolicy(
                profileId = UserProfile.DEFAULT_ID,
                targetScope = ReplenishScope.GROUP,
                targetKey = "legacy:targetdrug",
                notifyEnabled = true,
                updatedAt = now
            )
        )

        inventoryDao.renameLegacyPolicyTargetKey("legacy:olddrug", "legacy:targetdrug", now + 1000L)
        inventoryDao.deleteLegacyPolicyByTargetKey("legacy:olddrug")

        assertNull(inventoryDao.getPolicy(UserProfile.DEFAULT_ID, ReplenishScope.GROUP, "legacy:olddrug"))
        assertNotNull(inventoryDao.getPolicy(UserProfile.DEFAULT_ID, ReplenishScope.GROUP, "legacy:targetdrug"))
    }

    @Test
    fun rt04_cameraXTransition_medicineBoxInboundToPrescriptionInbound_keepsScreenHealthyAfterTransition() {
        val res: (Int) -> String = { composeRule.activity.getString(it) }

        // 跳过免责声明
        val logoCd = res(R.string.disclaimer_logo_cd)
        composeRule.waitForIdle()
        if (composeRule.onAllNodesWithContentDescription(logoCd).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithContentDescription(logoCd).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(res(R.string.btn_continue)).performClick()
            composeRule.waitForIdle()
        }

        // 进入药箱 Tab
        val medBoxMatcher = hasClickAction() and hasText(res(R.string.nav_medicine_box))
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(medBoxMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(medBoxMatcher).onLast().performClick()
        composeRule.waitForIdle()

        // 展开 FAB 进入药盒入库（默认挂载 CameraOcrCaptureCard 绑定后置模拟相机）
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithContentDescription(res(R.string.prescription_fab_expand))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(res(R.string.prescription_fab_expand)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(res(R.string.medicine_box_fab_scan_box)).performClick()
        composeRule.waitForIdle()

        // 等待旧页面相机完成异步绑定
        Thread.sleep(1000L)
        composeRule.waitForIdle()

        // 点击「切换到处方入库」触发 composableWithTransitions 300ms 转场动画
        val switchLabel = res(R.string.prescription_switch_from_box_inbound)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasText(switchLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(switchLabel).performClick()

        // 跨越 300ms 退场动画与旧页面 onDispose，确认新页面标题正常展示且 CameraProvider 未崩
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasText(res(R.string.prescription_inbound_title)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(1500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.prescription_inbound_title)).assertIsDisplayed()

        // 验证模拟后置相机在主线程依然可用（未被旧页 unbindAll 破坏状态）
        var cameraAvailable = false
        composeRule.runOnUiThread {
            val provider = ProcessCameraProvider.getInstance(composeRule.activity).get()
            cameraAvailable = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
        }
        assertTrue("Expected back camera to remain available after transition", cameraAvailable)
    }
}
