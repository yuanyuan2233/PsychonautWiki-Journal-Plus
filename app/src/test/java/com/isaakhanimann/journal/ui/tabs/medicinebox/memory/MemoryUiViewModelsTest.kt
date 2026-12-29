package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.memory.FakeClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.memory.FakeInventoryDao
import com.isaakhanimann.journal.data.memory.FakeMedicationActionCoordinator
import com.isaakhanimann.journal.data.memory.FakeMemoryTransitionDao
import com.isaakhanimann.journal.data.memory.FakeRoutineDao
import com.isaakhanimann.journal.data.memory.FakeUserProfileDao
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.MemoryMutePreferencesStore
import com.isaakhanimann.journal.data.memory.impl.MemorySafetyGuardHelper
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.ui.tabs.journal.routine.memory.MemoryTimelineFilter
import com.isaakhanimann.journal.ui.tabs.journal.routine.memory.RoutineMemoryTimelineViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class MemoryUiViewModelsTest {

    @Test
    fun checkDialogViewModelSupportsSnoozeUncertainSkipSafetyGuardAndStubNotice() = runBlocking {
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val routineDao = FakeRoutineDao()
        val inventoryDao = FakeInventoryDao()
        val transitionDao = FakeMemoryTransitionDao()
        val reminderController = DefaultMedicationReminderController(
            routineDao = routineDao,
            muteStore = MemoryMutePreferencesStore.inMemory()
        )
        val memoryEngine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = clock,
            reminderController = reminderController
        )

        val apapDetail = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_apap_500",
                genericNameZh = "对乙酰氨基酚片",
                dosageForm = "片剂",
                route = "ORAL",
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_apap_500",
                    moietyId = "moiety_apap",
                    strengthMgEquivalent = 500.0,
                    sortOrder = 0
                )
            ),
            moieties = listOf(ActiveMoietyDto(moietyId = "moiety_apap", canonicalNameZh = "对乙酰氨基酚"))
        )
        val safetyHelper = MemorySafetyGuardHelper(
            routineDao = routineDao,
            catalogReader = FakeClinicalDrugCatalogReader(
                detailsByFormulationId = mapOf("form_apap_500" to apapDetail)
            ),
            experienceDao = null,
            clock = clock
        )
        val coordinator = FakeMedicationActionCoordinator(
            nextResult = CoordinatorActionResult.Rejected("Stage 0 Stub"),
            routineDao = routineDao,
            transitionDao = transitionDao
        )

        val slotJson = ScheduleSlotCodec.encodeSlots(
            listOf(ScheduleTimeSlot(id = "slot_1", hour = 9, minute = 45, dose = 500.0, units = "mg"))
        )
        routineDao.seedSchedules(
            MedicationSchedule(
                id = 10,
                substanceName = "对乙酰氨基酚片",
                formulationId = "form_apap_500",
                administrationRoute = AdministrationRoute.ORAL,
                recurrenceType = RecurrenceType.DAILY,
                timeSlotsJson = slotJson,
                createdAt = now.minus(5, ChronoUnit.DAYS),
                profileId = UserProfile.DEFAULT_ID
            )
        )
        val scheduledMillis = now.minus(15, ChronoUnit.MINUTES).toEpochMilli()
        routineDao.seedOccurrences(
            RoutineOccurrence(
                id = 100,
                scheduleId = 10,
                slotId = "slot_1",
                scheduledEpochMillis = scheduledMillis,
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                stateVersion = 0
            )
        )
        routineDao.seedIngestions(
            Ingestion(
                id = 1,
                substanceName = "对乙酰氨基酚片",
                time = now.minus(2, ChronoUnit.HOURS),
                administrationRoute = AdministrationRoute.ORAL,
                dose = 500.0,
                isDoseAnEstimate = false,
                estimatedDoseStandardDeviation = null,
                units = "mg",
                experienceId = 1,
                notes = null,
                stomachFullness = null,
                consumerName = null,
                customUnitId = null,
                isConfirmed = true,
                routineScheduleId = 10,
                profileId = UserProfile.DEFAULT_ID,
                formulationId = "form_apap_500"
            )
        )
        inventoryDao.seedBatches(
            InventoryBatch(
                id = 50L,
                groupKey = "group_apap",
                formulationId = "form_apap_500",
                legacyName = "对乙酰氨基酚片",
                lotNumber = "LOT2026A",
                initialQty = 20.0,
                currentQty = 14.0,
                qtyUnit = "片"
            )
        )
        inventoryDao.seedTransactions(
            InventoryTransaction(
                id = 1L,
                batchId = 50L,
                txType = InventoryTxType.CONSUME,
                deltaQty = -1.0,
                balanceAfter = 16.0,
                createdAt = now.minus(3, ChronoUnit.DAYS).toEpochMilli()
            ),
            InventoryTransaction(
                id = 2L,
                batchId = 50L,
                txType = InventoryTxType.CONSUME,
                deltaQty = -1.0,
                balanceAfter = 15.0,
                createdAt = now.minus(2, ChronoUnit.DAYS).toEpochMilli()
            ),
            InventoryTransaction(
                id = 3L,
                batchId = 50L,
                txType = InventoryTxType.CONSUME,
                deltaQty = -1.0,
                balanceAfter = 14.0,
                createdAt = now.minus(1, ChronoUnit.DAYS).toEpochMilli()
            )
        )

        val viewModel = MemoryCheckDialogViewModel(
            routineDao = routineDao,
            inventoryDao = inventoryDao,
            memoryTransitionDao = transitionDao,
            memoryEngine = memoryEngine,
            reminderController = reminderController,
            safetyGuardHelper = safetyHelper,
            actionCoordinator = coordinator,
            clock = clock,
            forTest = true
        )

        val pendingItem = MedicationMemoryPendingItem(
            occurrenceId = 100,
            scheduleId = 10,
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_apap_500",
            substanceName = "对乙酰氨基酚片",
            scheduledEpochMillis = scheduledMillis,
            currentState = MedicationMemoryState.DUE
        )

        // 1. 观测初始状态：匹配药盒 + 最近 2 条 CONSUME 流水 + 临床安全守卫触发 minInterval 告警
        val uiState = viewModel.observeDialogState(pendingItem).first()
        assertFalse(uiState.isLoading)
        assertEquals(MedicationMemoryState.DUE, uiState.effectiveState)
        assertEquals(14.0, uiState.totalRemainingQuantity, 1e-6)
        assertEquals(2, uiState.recentConsumeTransactions.size)
        assertEquals(3L, uiState.recentConsumeTransactions[0].id)
        assertEquals(2L, uiState.recentConsumeTransactions[1].id)
        assertNotNull(uiState.safetyGuardSummary)
        assertTrue(uiState.safetyGuardSummary!!.hasAnyWarning)
        assertTrue(uiState.shouldShowSafetyReference)
        assertTrue(uiState.canSnooze)

        // 2. 协调器拒绝请求时 -> 友好映射为 Rejected 反馈不崩溃
        var resolved = false
        viewModel.executeConfirmOnTime(pendingItem) { resolved = true }
        assertFalse(resolved)
        assertEquals(
            MemoryCheckActionFeedback.Rejected("Stage 0 Stub"),
            viewModel.feedback.value
        )
        assertEquals(1, coordinator.confirmOnTimeRequests.size)

        // 3. 推迟 +30m -> 经协调器 CAS 更新 SNOOZED + snoozeUntil + 写入 MemoryStateTransition
        var snoozeResolved = false
        viewModel.executeSnooze(pendingItem, MemoryCheckDialogViewModel.SNOOZE_30_MIN) { snoozeResolved = true }
        assertTrue(snoozeResolved)
        assertEquals(1, coordinator.snoozeRequests.size)
        val afterSnooze = routineDao.getOccurrencesForSchedule(10).first { it.id == 100 }
        assertEquals(MedicationMemoryState.SNOOZED, afterSnooze.memoryState)
        assertEquals(now.plusSeconds(30L * 60L).toEpochMilli(), afterSnooze.snoozeUntil)
        assertEquals(1, afterSnooze.stateVersion)
        assertEquals(1, transitionDao.currentTransitions().size)
        assertEquals("USER_SNOOZE_30M", transitionDao.currentTransitions().last().eventType)

        // 4. 记不清吃没吃（SNOOZED -> UNCERTAIN_MEMORY）
        viewModel.executeMarkUncertain(pendingItem)
        assertEquals(1, coordinator.markUncertainRequests.size)
        val afterUncertain = routineDao.getOccurrencesForSchedule(10).first { it.id == 100 }
        assertEquals(MedicationMemoryState.UNCERTAIN_MEMORY, afterUncertain.memoryState)
        assertEquals(2, afterUncertain.stateVersion)
        assertEquals("USER_MARK_UNCERTAIN", transitionDao.currentTransitions().last().eventType)

        // 5. 跳过（UNCERTAIN_MEMORY -> SKIPPED，不扣库存）
        var skipResolved = false
        viewModel.executeSkipDose(pendingItem) { skipResolved = true }
        assertTrue(skipResolved)
        assertEquals(1, coordinator.skipRequests.size)
        val afterSkip = routineDao.getOccurrencesForSchedule(10).first { it.id == 100 }
        assertEquals(MedicationMemoryState.SKIPPED, afterSkip.memoryState)
        assertEquals(RoutineOccurrenceStatus.SKIPPED, afterSkip.status)
        assertEquals(3, afterSkip.stateVersion)
        assertEquals("USER_SKIP_NO_DEDUCT", transitionDao.currentTransitions().last().eventType)
    }

    @Test
    fun bannerViewModelIsEmptyWhenNoAlertsAndPartitionsActiveVsMutedItems() = runBlocking {
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val routineDao = FakeRoutineDao()
        val inventoryDao = FakeInventoryDao()
        val userProfileDao = FakeUserProfileDao()
        val reminderController = DefaultMedicationReminderController(
            routineDao = routineDao,
            muteStore = MemoryMutePreferencesStore.inMemory()
        )
        val memoryEngine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = clock,
            reminderController = reminderController
        )
        val replenishmentEngine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = clock,
            forTest = true
        )
        val bannerVm = MemoryPendingBannerViewModel(
            memoryEngine = memoryEngine,
            replenishmentEngine = replenishmentEngine,
            userProfileDao = userProfileDao
        )

        // 1. 无待办、无补药告警 -> hasAnyContent == false（槽位 0dp 不占位）
        val emptyState = bannerVm.observeDefaultProfileBannerState().first()
        assertFalse(emptyState.hasAnyContent)

        // 2. 注入 1 条活跃待核对 + 1 条静音待核对 + 1 条低库存告警
        val slotJson = ScheduleSlotCodec.encodeSlots(
            listOf(ScheduleTimeSlot(id = "s1", hour = 9, minute = 30))
        )
        routineDao.seedSchedules(
            MedicationSchedule(
                id = 1,
                substanceName = "Metformin",
                administrationRoute = AdministrationRoute.ORAL,
                timeSlotsJson = slotJson,
                createdAt = now.minus(3, ChronoUnit.DAYS)
            )
        )
        routineDao.seedOccurrences(
            RoutineOccurrence(
                id = 1,
                scheduleId = 1,
                slotId = "s1",
                scheduledEpochMillis = now.minus(15, ChronoUnit.MINUTES).toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                reminderMuted = false
            ),
            RoutineOccurrence(
                id = 2,
                scheduleId = 1,
                slotId = "s1",
                scheduledEpochMillis = now.minus(10, ChronoUnit.MINUTES).toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.DUE,
                reminderMuted = true
            )
        )
        inventoryDao.seedBatches(
            InventoryBatch(
                id = 1L,
                groupKey = "group_metformin",
                legacyName = "Metformin",
                initialQty = 30.0,
                currentQty = 3.0,
                qtyUnit = "片"
            )
        )

        val populated = bannerVm.observeDefaultProfileBannerState().first()
        assertTrue(populated.hasAnyContent)
        assertEquals(1, populated.activePendingItems.size)
        assertEquals(1, populated.mutedPendingItems.size)
        assertEquals(1, populated.replenishmentAlerts.size)
    }

    @Test
    fun timelineViewModelFiltersTransitionsByFourChipsAndUpdatesThreeMuteLevels() = runBlocking {
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val routineDao = FakeRoutineDao()
        val transitionDao = FakeMemoryTransitionDao()
        val reminderController = DefaultMedicationReminderController(
            routineDao = routineDao,
            muteStore = MemoryMutePreferencesStore.inMemory()
        )
        val memoryEngine = DefaultMedicationMemoryEngine(
            routineDao = routineDao,
            clock = clock,
            reminderController = reminderController
        )

        routineDao.seedOccurrences(
            RoutineOccurrence(
                id = 55,
                scheduleId = 5,
                slotId = "s1",
                scheduledEpochMillis = now.minus(1, ChronoUnit.HOURS).toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                memoryState = MedicationMemoryState.UNCERTAIN_MEMORY
            )
        )
        transitionDao.insert(
            MemoryStateTransition(
                scheduleId = 5,
                occurrenceId = 55,
                fromState = MedicationMemoryState.SCHEDULED,
                toState = MedicationMemoryState.DUE,
                eventType = "ALARM_DUE",
                triggerSource = MemoryTriggerSource.ALARM,
                createdAt = now.minus(60, ChronoUnit.MINUTES).toEpochMilli()
            )
        )
        transitionDao.insert(
            MemoryStateTransition(
                scheduleId = 5,
                occurrenceId = 55,
                fromState = MedicationMemoryState.DUE,
                toState = MedicationMemoryState.UNCERTAIN_MEMORY,
                eventType = "USER_MARK_UNCERTAIN",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = now.minus(30, ChronoUnit.MINUTES).toEpochMilli()
            )
        )
        transitionDao.insert(
            MemoryStateTransition(
                scheduleId = 5,
                occurrenceId = 55,
                fromState = MedicationMemoryState.UNCERTAIN_MEMORY,
                toState = MedicationMemoryState.LATE_TAKEN,
                eventType = "USER_LATE_TAKEN",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = now.minus(5, ChronoUnit.MINUTES).toEpochMilli()
            )
        )

        val vm = RoutineMemoryTimelineViewModel(
            memoryTransitionDao = transitionDao,
            routineDao = routineDao,
            memoryEngine = memoryEngine,
            reminderController = reminderController,
            clock = clock,
            forTest = true
        )

        val state = vm.observeTimelineState(55, 5, UserProfile.DEFAULT_ID).first()
        assertEquals(3, state.filteredTransitions(MemoryTimelineFilter.ALL).size)
        assertEquals(1, state.filteredTransitions(MemoryTimelineFilter.PENDING).size)
        assertEquals(2, state.filteredTransitions(MemoryTimelineFilter.UNCERTAIN).size)
        assertEquals(1, state.filteredTransitions(MemoryTimelineFilter.FINISHED).size)

        vm.executeToggleOccurrenceMute(55, true)
        vm.executeMuteScheduleForHours(5, 2L)
        vm.executeMuteProfileGloballyForHours(UserProfile.DEFAULT_ID, 8L)
        vm.executeSetDiscreetNotificationEnabled(true)

        val updated = vm.observeTimelineState(55, 5, UserProfile.DEFAULT_ID).first()
        assertTrue(updated.isOccurrenceMuted)
        assertTrue(updated.isScheduleMuteActive)
        assertTrue(updated.isProfileMuteActive)
        assertTrue(updated.isDiscreetNotificationEnabled)
    }
}
