package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class DefaultReplenishmentMemoryEngineTest {

    @Test
    fun lowPercentScale0To100ConvertsCorrectlyInObserveActiveAlerts() = runBlocking {
        val inventoryDao = FakeInventoryDao()
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        // lowPercent = 20.0 (百分数 20%，不是 20.0 倍！)
        inventoryDao.seedPolicies(
            InventoryReplenishmentPolicy(
                id = 1L,
                profileId = UserProfile.DEFAULT_ID,
                targetScope = ReplenishScope.GROUP,
                targetKey = "group_ok",
                lowPercent = 20.0
            ),
            InventoryReplenishmentPolicy(
                id = 2L,
                profileId = UserProfile.DEFAULT_ID,
                targetScope = ReplenishScope.GROUP,
                targetKey = "group_soon",
                lowPercent = 20.0
            ),
            InventoryReplenishmentPolicy(
                id = 3L,
                profileId = UserProfile.DEFAULT_ID,
                targetScope = ReplenishScope.GROUP,
                targetKey = "group_urgent",
                lowPercent = 20.0
            )
        )
        inventoryDao.seedBatches(
            // 25 / 100 = 25% > 20% -> OK（不产生告警）
            InventoryBatch(
                id = 1L,
                groupKey = "group_ok",
                legacyName = "Drug OK",
                initialQty = 100.0,
                currentQty = 25.0,
                qtyUnit = "片"
            ),
            // 18 / 100 = 18% <= 20% 且 > 10% -> LOW_SOON
            InventoryBatch(
                id = 2L,
                groupKey = "group_soon",
                legacyName = "Drug Soon",
                initialQty = 100.0,
                currentQty = 18.0,
                qtyUnit = "片"
            ),
            // 9 / 100 = 9% <= 10% (20% 的一半) -> LOW_URGENT
            InventoryBatch(
                id = 3L,
                groupKey = "group_urgent",
                legacyName = "Drug Urgent",
                initialQty = 100.0,
                currentQty = 9.0,
                qtyUnit = "片"
            )
        )

        val alerts = engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        assertEquals(2, alerts.size)
        assertEquals("group_urgent", alerts[0].targetKey)
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, alerts[0].alertLevel)
        assertEquals(0.09, alerts[0].remainingRatio, 1e-6)

        assertEquals("group_soon", alerts[1].targetKey)
        assertEquals(ReplenishmentAlertLevel.LOW_SOON, alerts[1].alertLevel)
        assertEquals(0.18, alerts[1].remainingRatio, 1e-6)
    }

    @Test
    fun evaluateSingleSupportsDualBaselineModes() {
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = FakeInventoryDao(),
            routineDao = FakeRoutineDao(),
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        // 模式 1：ACTIVE_BATCHES_INITIAL（15 / 30 = 50% > 25% -> OK）
        val activeBaselineDto = engine.evaluateSingle(
            ReplenishmentEvaluationInput(
                profileId = UserProfile.DEFAULT_ID,
                targetKey = "med_a",
                displayName = "Med A",
                unit = "片",
                baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                activeBatchesInitialQty = 30.0,
                userTargetStockQty = 100.0,
                currentRemainingQty = 15.0,
                lowThresholdRatio = 0.25
            ),
            now = now
        )
        assertEquals(30.0, activeBaselineDto.baselineQty, 1e-6)
        assertEquals(ReplenishmentAlertLevel.OK, activeBaselineDto.alertLevel)

        // 模式 2：USER_TARGET_STOCK（15 / 100 = 15% <= 25% -> LOW_SOON）
        val targetBaselineDto = engine.evaluateSingle(
            ReplenishmentEvaluationInput(
                profileId = UserProfile.DEFAULT_ID,
                targetKey = "med_a",
                displayName = "Med A",
                unit = "片",
                baselineMode = StockBaselineMode.USER_TARGET_STOCK,
                activeBatchesInitialQty = 30.0,
                userTargetStockQty = 100.0,
                currentRemainingQty = 15.0,
                lowThresholdRatio = 0.25
            ),
            now = now
        )
        assertEquals(100.0, targetBaselineDto.baselineQty, 1e-6)
        assertEquals(ReplenishmentAlertLevel.LOW_SOON, targetBaselineDto.alertLevel)
    }

    @Test
    fun prnRollingWindowLowDaysLowAbsQtyAndMutedUntilWorkTogether() = runBlocking {
        val inventoryDao = FakeInventoryDao()
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        inventoryDao.seedBatches(
            // PRN 药物：剩余 8 片，初始 100 片，近 10 天净消耗 20 片（2 片/天 -> 预计 4 天 <= lowDays 5 -> LOW_URGENT）
            InventoryBatch(
                id = 10L,
                groupKey = "prn_drug",
                legacyName = "PRN Drug",
                initialQty = 100.0,
                currentQty = 8.0,
                qtyUnit = "片"
            ),
            // 绝对余量触发：剩余 5 片 / 100 片（lowPercent 设为 1%，但 lowAbsQty = 6.0 -> LOW_SOON）
            InventoryBatch(
                id = 20L,
                groupKey = "abs_drug",
                legacyName = "Abs Drug",
                initialQty = 100.0,
                currentQty = 5.0,
                qtyUnit = "片"
            ),
            // 已静音至未来的缺药项 -> 应被过滤不出现在活跃告警流
            InventoryBatch(
                id = 30L,
                groupKey = "muted_drug",
                legacyName = "Muted Drug",
                initialQty = 30.0,
                currentQty = 0.0,
                qtyUnit = "片"
            )
        )

        inventoryDao.seedPolicies(
            InventoryReplenishmentPolicy(
                id = 1L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "prn_drug",
                lowPercent = 5.0,
                lowDays = 5,
                lookbackDays = 10
            ),
            InventoryReplenishmentPolicy(
                id = 2L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "abs_drug",
                lowPercent = 1.0,
                lowAbsQty = 6.0
            ),
            InventoryReplenishmentPolicy(
                id = 3L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "muted_drug",
                mutedUntil = now.plus(2, ChronoUnit.DAYS).toEpochMilli()
            )
        )

        // PRN 流水：消耗 22 片 - 冲销 2 片 = 净消耗 20 片；DISCARD 50 片不计入消耗
        inventoryDao.seedTransactions(
            InventoryTransaction(
                id = 1L,
                batchId = 10L,
                txType = InventoryTxType.CONSUME,
                deltaQty = -22.0,
                balanceAfter = 10.0,
                createdAt = now.minus(3, ChronoUnit.DAYS).toEpochMilli()
            ),
            InventoryTransaction(
                id = 2L,
                batchId = 10L,
                txType = InventoryTxType.REVERT,
                deltaQty = 2.0,
                balanceAfter = 12.0,
                createdAt = now.minus(2, ChronoUnit.DAYS).toEpochMilli()
            ),
            InventoryTransaction(
                id = 3L,
                batchId = 10L,
                txType = InventoryTxType.DISCARD,
                deltaQty = -50.0,
                balanceAfter = 8.0,
                createdAt = now.minus(1, ChronoUnit.DAYS).toEpochMilli()
            )
        )

        val alerts = engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        assertEquals(2, alerts.size)

        val prnAlert = alerts.first { it.targetKey == "prn_drug" }
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, prnAlert.alertLevel)
        assertNotNull(prnAlert.estimatedDailyConsumption)
        assertEquals(2.0, prnAlert.estimatedDailyConsumption!!, 1e-6)
        assertEquals(4.0, prnAlert.estimatedDaysRemaining!!, 1e-6)

        val absAlert = alerts.first { it.targetKey == "abs_drug" }
        assertEquals(ReplenishmentAlertLevel.LOW_SOON, absAlert.alertLevel)
        assertTrue(alerts.none { it.targetKey == "muted_drug" })
    }

    @Test
    fun distinctGroupKeysNeverMixSingleAndCompoundInventory() = runBlocking {
        val inventoryDao = FakeInventoryDao()
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        // 单方余量极低（2 / 20 = 10% -> LOW_URGENT），复方余量充足（20 / 20 = 100% -> OK）
        inventoryDao.seedBatches(
            InventoryBatch(
                id = 1L,
                groupKey = "group_apap_single",
                formulationId = "form_apap_single",
                legacyName = "对乙酰氨基酚片",
                initialQty = 20.0,
                currentQty = 2.0,
                qtyUnit = "片"
            ),
            InventoryBatch(
                id = 2L,
                groupKey = "group_compound_cold",
                formulationId = "form_compound_cold",
                legacyName = "复方氨酚烷胺片",
                initialQty = 20.0,
                currentQty = 20.0,
                qtyUnit = "片"
            )
        )
        routineDao.seedSchedules(
            MedicationSchedule(
                id = 1,
                substanceName = "对乙酰氨基酚片",
                formulationId = "form_apap_single",
                administrationRoute = AdministrationRoute.ORAL,
                recurrenceType = RecurrenceType.DAILY,
                timeSlotsJson = ScheduleSlotCodec.encodeSlots(
                    listOf(ScheduleTimeSlot(id = "d1", hour = 8, minute = 0, dose = 1.0, units = "片"))
                ),
                createdAt = now.minus(10, ChronoUnit.DAYS)
            )
        )

        val alerts = engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        assertEquals(1, alerts.size)
        assertEquals("group_apap_single", alerts[0].targetKey)
        assertEquals(2.0, alerts[0].remainingQty, 1e-6)
        assertEquals(20.0, alerts[0].baselineQty, 1e-6)
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, alerts[0].alertLevel)
    }

    @Test
    fun prescribedDailyQtyInPolicyMetaDrivesDaysRemainingAndLowAlerts() = runBlocking {
        val inventoryDao = FakeInventoryDao()
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        // 余量 10 片（占比 33.3% > 20%），但处方每日需吃 2 片 -> 仅剩 5 天 <= lowDays(7天) -> 必须触发 LOW_URGENT
        inventoryDao.seedBatches(
            InventoryBatch(
                id = 11L,
                groupKey = "rx_group",
                legacyName = "处方测试药",
                initialQty = 30.0,
                currentQty = 10.0,
                qtyUnit = "片"
            )
        )
        inventoryDao.seedPolicies(
            InventoryReplenishmentPolicy(
                id = 11L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "rx_group",
                lowPercent = 20.0,
                lowDays = 7,
                metaJson = PolicyMetaCodec.mergePrescribedDailyQty(
                    existingMetaJson = null,
                    dailyQty = 2.0,
                    unit = "片",
                    sigText = "每日2次，每次1片",
                    prescriptionUid = "rx-1"
                )
            )
        )

        val alerts = engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        assertEquals(1, alerts.size)
        val alert = alerts.first()
        assertEquals("rx_group", alert.targetKey)
        assertEquals(2.0, alert.estimatedDailyConsumption!!, 1e-6)
        assertEquals(5.0, alert.estimatedDaysRemaining!!, 1e-6)
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, alert.alertLevel)
    }
}
