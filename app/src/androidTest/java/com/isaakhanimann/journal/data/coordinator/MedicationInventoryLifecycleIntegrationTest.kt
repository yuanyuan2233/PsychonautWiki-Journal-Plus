package com.isaakhanimann.journal.data.coordinator

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.MemoryMutePreferencesStore
import com.isaakhanimann.journal.data.prescription.PrescriptionPhotoVault
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.experiences.entities.AdaptiveColor
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.JournalBackupCoordinator
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.OutboxReportType
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.routine.RoutineNotificationHelper
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * L2 真实 Room 跨领域全量集成测试：
 * 直接驱动真实内存 SQLite [AppDatabase] + [DefaultMedicationActionCoordinator] + [RoutineSchedulerManager]
 * + [DefaultReplenishmentMemoryEngine] + [JournalBackupCoordinator]，完整验证：
 * - 药箱入库 → 手动记药扣库存（中英文匹配 + 规格换算）
 * - FEFO 排序、跳过过期批次、跨不同规格药盒按比例扣减与扣空自动归档
 * - 库存不足不阻塞记药、无规格单位不兼容防误扣
 * - 编辑服药改大/改小/清空剂量与仅改备注的精准库存重平衡
 * - 删除单条服药与删除整条 Experience 时先冲销再删（规避 ON DELETE SET NULL）与归档恢复
 * - 常规日程快捷确认、重复确认幂等、全部确认、取消确认与跳过删除全量联动库存与记忆状态机
 * - CustomUnit 双通道换算、处方批量入库联动补药预警、以及 v2 全表备份导出/清空/导入往返
 */
@RunWith(AndroidJUnit4::class)
class MedicationInventoryLifecycleIntegrationTest {

    private lateinit var appContext: Context
    private lateinit var db: AppDatabase
    private lateinit var testScope: CoroutineScope
    private lateinit var dataStoreFile: File
    private lateinit var userPreferences: UserPreferences
    private lateinit var schedulerManager: RoutineSchedulerManager
    private lateinit var coordinator: DefaultMedicationActionCoordinator
    private lateinit var backupCoordinator: JournalBackupCoordinator
    private lateinit var replenishmentEngine: DefaultReplenishmentMemoryEngine
    private lateinit var catalogReader: InMemoryTestCatalogReader

    private val fixedNow = Instant.parse("2026-12-26T08:00:00Z")
    private val todayEpochDay: Long
        get() = fixedNow.atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    @Before
    fun setUp() {
        appContext = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    db.execSQL(AppDatabase.SEED_DEFAULT_PROFILE_SQL)
                }
            })
            .allowMainThreadQueries()
            .build()

        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStoreFile = File(appContext.cacheDir, "l2_test_prefs_${UUID.randomUUID()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = testScope) { dataStoreFile }
        userPreferences = UserPreferences(dataStore)

        catalogReader = InMemoryTestCatalogReader()
        val stubDataPackManager = StubDataPackManager()
        val substanceRepo = SubstanceRepository(
            appContext = appContext,
            substanceParser = SubstanceParser(),
            clinicalCatalogReader = catalogReader,
            dataPackManager = stubDataPackManager
        )
        val notificationHelper = RoutineNotificationHelper(appContext, userPreferences)
        val reminderController = DefaultMedicationReminderController(
            routineDao = db.routineDao(),
            muteStore = MemoryMutePreferencesStore.inMemory(),
            initialDiscreetEnabled = false
        )
        val memoryEngine = DefaultMedicationMemoryEngine(
            routineDao = db.routineDao(),
            reminderController = reminderController
        )

        lateinit var coordRef: DefaultMedicationActionCoordinator
        schedulerManager = RoutineSchedulerManager(
            appContext = appContext,
            appDatabase = db,
            routineDao = db.routineDao(),
            substanceRepository = substanceRepo,
            userPreferences = userPreferences,
            notificationHelper = notificationHelper,
            reminderController = reminderController,
            actionCoordinator = Lazy { coordRef }
        )

        coordRef = DefaultMedicationActionCoordinator(
            appDatabase = db,
            experienceDao = db.experienceDao(),
            routineDao = db.routineDao(),
            inventoryDao = db.inventoryDao(),
            memoryTransitionDao = db.memoryTransitionDao(),
            prescriptionDao = db.prescriptionDao(),
            catalogReader = catalogReader,
            memoryEngine = memoryEngine,
            schedulerManager = schedulerManager,
            notificationHelper = notificationHelper
        )
        coordinator = coordRef

        backupCoordinator = JournalBackupCoordinator(
            appDatabase = db,
            experienceRepository = ExperienceRepository(db.experienceDao()),
            routineDao = db.routineDao(),
            userProfileDao = db.userProfileDao(),
            inventoryDao = db.inventoryDao(),
            memoryTransitionDao = db.memoryTransitionDao(),
            savedPharmacyDao = db.savedPharmacyDao(),
            prescriptionDao = db.prescriptionDao(),
            prescriptionPhotoVault = PrescriptionPhotoVault(appContext)
        )

        replenishmentEngine = DefaultReplenishmentMemoryEngine(
            inventoryDao = db.inventoryDao(),
            routineDao = db.routineDao()
        )
    }

    @After
    fun tearDown() {
        db.close()
        testScope.cancel()
        dataStoreFile.delete()
    }

    @Test
    fun l2_01_inboundChineseDrug_thenManualRecordEnglishMg_deductsExactTabletsAndWritesLedger() = runBlocking {
        val inbound = coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:盐酸舍曲林片",
                legacyName = "盐酸舍曲林片",
                initialQty = 28.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg",
                expiryEpochDay = todayEpochDay + 180
            )
        )
        assertTrue(inbound is CoordinatorActionResult.Success)
        val batchId = (inbound as CoordinatorActionResult.Success).affectedRecordId!!

        val recordResult = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Day 1"),
                actionTime = fixedNow
            )
        )
        assertTrue(recordResult is CoordinatorActionResult.Success)
        val ingestionId = (recordResult as CoordinatorActionResult.Success).affectedRecordId!!.toInt()

        val batchAfter = db.inventoryDao().getBatchById(batchId)!!
        assertEquals(27.0, batchAfter.currentQty, 1e-6)
        assertFalse(batchAfter.isArchived)

        val txs = db.inventoryDao().getTransactionsForIngestion(ingestionId)
        assertEquals(1, txs.size)
        assertEquals(InventoryTxType.CONSUME, txs.first().txType)
        assertEquals(-1.0, txs.first().deltaQty, 1e-6)
        assertEquals(27.0, txs.first().balanceAfter, 1e-6)
    }

    @Test
    fun l2_02_manualRecord_fefoSkipsExpired_archivesNearExpiry_andProportionalSpillsAcrossDifferentStrengths() = runBlocking {
        // A 盒：已过期（应被 FEFO 严格跳过）
        val expiredId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "moiety:sertraline",
                formulationId = "form_sertraline_50",
                legacyName = "盐酸舍曲林片",
                initialQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg",
                expiryEpochDay = todayEpochDay - 5
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        // B 盒：近效期，仅剩 1 片（50 mg/片）
        val nearId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "moiety:sertraline",
                formulationId = "form_sertraline_50",
                legacyName = "盐酸舍曲林片",
                initialQty = 1.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg",
                expiryEpochDay = todayEpochDay + 10
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        // C 盒：远效期，10 片（25 mg/片）
        val farId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "moiety:sertraline",
                formulationId = "form_sertraline_25",
                legacyName = "盐酸舍曲林片",
                initialQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 25.0,
                strengthUnit = "mg",
                expiryEpochDay = todayEpochDay + 120
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        // 服用 100 mg：B 盒 1 片覆盖 50 mg（扣空自动归档），剩余 50 mg 在 C 盒（25 mg/片）精确扣 2 片
        val record = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 100.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Cross-box"),
                actionTime = fixedNow
            )
        )
        assertTrue(record is CoordinatorActionResult.Success)

        val batchExpired = db.inventoryDao().getBatchById(expiredId)!!
        val batchNear = db.inventoryDao().getBatchById(nearId)!!
        val batchFar = db.inventoryDao().getBatchById(farId)!!

        assertEquals(10.0, batchExpired.currentQty, 1e-6)
        assertFalse(batchExpired.isArchived)

        assertEquals(0.0, batchNear.currentQty, 1e-6)
        assertTrue(batchNear.isArchived)

        assertEquals(8.0, batchFar.currentQty, 1e-6)
        assertFalse(batchFar.isArchived)
    }

    @Test
    fun l2_03_manualRecord_insufficientStock_neverBlocksSavingIngestion() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "Sertraline",
                initialQty = 1.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val res = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 150.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Low stock"),
                actionTime = fixedNow
            )
        )
        assertTrue(res is CoordinatorActionResult.Success)
        val ingId = (res as CoordinatorActionResult.Success).affectedRecordId!!.toInt()
        assertNotNull(db.routineDao().getIngestionById(ingId))

        val batch = db.inventoryDao().getBatchById(batchId)!!
        assertEquals(0.0, batch.currentQty, 1e-6)
        assertTrue(batch.isArchived)
    }

    @Test
    fun l2_04_manualRecord_incompatibleUnitWithoutStrength_skipsDeductionSafely() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "Sertraline",
                initialQty = 28.0,
                qtyUnit = "片",
                strengthPerUnit = null,
                strengthUnit = null
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val res = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "No strength"),
                actionTime = fixedNow
            )
        )
        assertTrue(res is CoordinatorActionResult.Success)
        val ingId = (res as CoordinatorActionResult.Success).affectedRecordId!!.toInt()

        val batch = db.inventoryDao().getBatchById(batchId)!!
        assertEquals(28.0, batch.currentQty, 1e-6)
        assertTrue(db.inventoryDao().getTransactionsForIngestion(ingId).isEmpty())
    }

    @Test
    fun l2_05_editIngestion_increaseDecreaseClearAndNoteOnly_rebalancesInventoryAccurately() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 20.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val ingId = (coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Edit flow"),
                actionTime = fixedNow
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!.toInt()
        assertEquals(19.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        // 1. 仅修改备注不改剂量：不应重复扣减
        val stored1 = db.routineDao().getIngestionById(ingId)!!
        coordinator.updateIngestionWithInventory(
            UpdateIngestionRequest(stored1.copy(notes = "after breakfast"), actionTime = fixedNow.plusSeconds(60))
        )
        assertEquals(19.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
        assertEquals(1, db.inventoryDao().getTransactionsForIngestion(ingId).size)

        // 2. 改大剂量 50 mg -> 100 mg：净余量 18.0
        val stored2 = db.routineDao().getIngestionById(ingId)!!
        coordinator.updateIngestionWithInventory(
            UpdateIngestionRequest(stored2.copy(dose = 100.0), actionTime = fixedNow.plusSeconds(120))
        )
        assertEquals(18.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        // 3. 改小剂量 100 mg -> 25 mg：净余量 19.5
        val stored3 = db.routineDao().getIngestionById(ingId)!!
        coordinator.updateIngestionWithInventory(
            UpdateIngestionRequest(stored3.copy(dose = 25.0), actionTime = fixedNow.plusSeconds(180))
        )
        assertEquals(19.5, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        // 4. 改为未知剂量（null）：全额冲销回 20.0
        val stored4 = db.routineDao().getIngestionById(ingId)!!
        coordinator.updateIngestionWithInventory(
            UpdateIngestionRequest(stored4.copy(dose = null), actionTime = fixedNow.plusSeconds(240))
        )
        assertEquals(20.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
    }

    @Test
    fun l2_06_deleteSingleIngestion_revertsBeforeFkSetNullAndUnarchivesDepletedBatch() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 1.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val ingId = (coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Deplete and delete"),
                actionTime = fixedNow
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!.toInt()

        val depleted = db.inventoryDao().getBatchById(batchId)!!
        assertEquals(0.0, depleted.currentQty, 1e-6)
        assertTrue(depleted.isArchived)

        val del = coordinator.deleteIngestionWithInventory(ingId, reason = "mistake", actionTime = fixedNow.plusSeconds(30))
        assertTrue(del is CoordinatorActionResult.Success)
        assertNull(db.routineDao().getIngestionById(ingId))

        val restored = db.inventoryDao().getBatchById(batchId)!!
        assertEquals(1.0, restored.currentQty, 1e-6)
        assertFalse(restored.isArchived)

        val batchTxs = db.inventoryDao().getAllTransactions().filter { it.batchId == batchId }
        assertTrue(batchTxs.any { it.txType == InventoryTxType.REVERT && kotlin.math.abs(it.deltaQty - 1.0) < 1e-6 })
    }

    @Test
    fun l2_07_deleteExperience_revertsAllChildIngestionsAcrossMultipleDrugs() = runBlocking {
        val b1 = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!
        val b2 = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:ibuprofen",
                legacyName = "Ibuprofen",
                initialQty = 12.0,
                qtyUnit = "粒",
                strengthPerUnit = 200.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val firstRes = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg", experienceId = 0),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 0, title = "Multi-drug"),
                actionTime = fixedNow
            )
        )
        assertTrue(firstRes is CoordinatorActionResult.Success)
        val firstIngestionId = (firstRes as CoordinatorActionResult.Success).affectedRecordId!!.toInt()
        val createdExperienceId = db.routineDao().getIngestionById(firstIngestionId)!!.experienceId
        assertTrue(createdExperienceId > 0)

        val secondRes = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Ibuprofen", dose = 400.0, units = "mg", experienceId = createdExperienceId),
                substanceCompanion = SubstanceCompanion("Ibuprofen", AppColor(AdaptiveColor.GREEN)),
                newExperience = null,
                actionTime = fixedNow.plusSeconds(60)
            )
        )
        assertTrue(secondRes is CoordinatorActionResult.Success)
        assertEquals(9.0, db.inventoryDao().getBatchById(b1)!!.currentQty, 1e-6)
        assertEquals(10.0, db.inventoryDao().getBatchById(b2)!!.currentQty, 1e-6)

        val delExp = coordinator.deleteExperienceWithInventory(createdExperienceId, actionTime = fixedNow.plusSeconds(120))
        assertTrue(delExp is CoordinatorActionResult.Success)
        assertNull(db.routineDao().getExperienceById(createdExperienceId))
        assertEquals(10.0, db.inventoryDao().getBatchById(b1)!!.currentQty, 1e-6)
        assertEquals(12.0, db.inventoryDao().getBatchById(b2)!!.currentQty, 1e-6)
    }

    @Test
    fun l2_08_routineConfirmDose_deductsInventoryUpdatesMemoryStateAndIsIdempotent() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "盐酸舍曲林片",
                initialQty = 14.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val seeded = seedUnconfirmedRoutineDose(substanceName = "Sertraline", dose = 50.0, units = "mg")

        // 模拟通知栏/日志/详情页调 RoutineSchedulerManager.confirmDose
        schedulerManager.confirmDose(seeded.ingestionId)

        assertEquals(13.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
        assertTrue(db.routineDao().getIngestionById(seeded.ingestionId)!!.isConfirmed)
        val occAfter = db.routineDao().getOccurrenceById(seeded.occurrenceId)!!
        assertEquals(RoutineOccurrenceStatus.CONFIRMED, occAfter.status)
        assertEquals(MedicationMemoryState.TAKEN_CONFIRMED, occAfter.memoryState)
        assertTrue(db.memoryTransitionDao().getAllTransitions().any {
            it.occurrenceId == seeded.occurrenceId && it.toState == MedicationMemoryState.TAKEN_CONFIRMED
        })

        // 重复确认必须幂等，绝不二次扣减
        schedulerManager.confirmDose(seeded.ingestionId)
        assertEquals(13.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
    }

    @Test
    fun l2_09_routineConfirmAllUnconfirmed_deductsInventoryForEveryPendingDose() = runBlocking {
        val b1 = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!
        val b2 = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:melatonin",
                legacyName = "Melatonin",
                initialQty = 30.0,
                qtyUnit = "片",
                strengthPerUnit = 3.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val d1 = seedUnconfirmedRoutineDose(substanceName = "Sertraline", dose = 50.0, units = "mg", slotId = "am")
        val d2 = seedUnconfirmedRoutineDose(substanceName = "Melatonin", dose = 6.0, units = "mg", slotId = "pm")

        schedulerManager.confirmAllUnconfirmed()

        assertEquals(9.0, db.inventoryDao().getBatchById(b1)!!.currentQty, 1e-6)
        assertEquals(28.0, db.inventoryDao().getBatchById(b2)!!.currentQty, 1e-6)
        assertTrue(db.routineDao().getIngestionById(d1.ingestionId)!!.isConfirmed)
        assertTrue(db.routineDao().getIngestionById(d2.ingestionId)!!.isConfirmed)
    }

    @Test
    fun l2_10_routineUnconfirmAndSkipDelete_revertInventoryAndCleanEmptyRoutineExperience() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 5.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val seeded = seedUnconfirmedRoutineDose(substanceName = "Sertraline", dose = 50.0, units = "mg")

        schedulerManager.confirmDose(seeded.ingestionId)
        assertEquals(4.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        schedulerManager.markDoseUnconfirmed(seeded.ingestionId)
        assertEquals(5.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
        assertFalse(db.routineDao().getIngestionById(seeded.ingestionId)!!.isConfirmed)
        assertEquals(MedicationMemoryState.DUE, db.routineDao().getOccurrenceById(seeded.occurrenceId)!!.memoryState)

        // 再次确认后跳过/删除：应冲销库存、标记 SKIPPED 并清理空 isRoutineOnly 体验容器
        schedulerManager.confirmDose(seeded.ingestionId)
        assertEquals(4.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        schedulerManager.skipOrDeleteRoutineIngestion(seeded.ingestionId)
        assertEquals(5.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
        assertNull(db.routineDao().getIngestionById(seeded.ingestionId))
        assertNull(db.routineDao().getExperienceById(seeded.experienceId))
        assertEquals(MedicationMemoryState.SKIPPED, db.routineDao().getOccurrenceById(seeded.occurrenceId)!!.memoryState)
    }

    @Test
    fun l2_11_customUnitIngestion_convertsUsingPureDoseAgainstStrength() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 20.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg"
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        val customUnitId = db.experienceDao().insert(
            CustomUnit(
                substanceName = "Sertraline",
                name = "Half-split scoop",
                administrationRoute = AdministrationRoute.ORAL,
                dose = 25.0,
                estimatedDoseStandardDeviation = null,
                isEstimate = false,
                isArchived = false,
                unit = "scoop",
                unitPlural = "scoops",
                originalUnit = "mg",
                note = ""
            )
        ).toInt()

        // 2 scoops * 25 mg = 50 mg -> 扣减 1 片
        val res = coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(
                    substanceName = "Sertraline",
                    dose = 2.0,
                    units = "scoop",
                    customUnitId = customUnitId
                ),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Custom unit"),
                actionTime = fixedNow
            )
        )
        assertTrue(res is CoordinatorActionResult.Success)
        assertEquals(19.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)
    }

    @Test
    fun l2_12_prescriptionBatchInbound_createsBatchesPolicyScheduleAndTriggersReplenishmentWarning() = runBlocking {
        val rxResult = coordinator.inboundPrescriptionBatch(
            InboundPrescriptionRequest(
                prescriptionUid = "rx-001",
                title = "Outpatient Rx",
                hospitalName = "General Hospital",
                items = listOf(
                    InboundPrescriptionItemRequest(
                        inboundRequest = InboundBatchRequest(
                            groupKey = "moiety:sertraline",
                            formulationId = "form_sertraline_50",
                            legacyName = "盐酸舍曲林片",
                            initialQty = 10.0,
                            qtyUnit = "片",
                            strengthPerUnit = 50.0,
                            strengthUnit = "mg",
                            expiryEpochDay = todayEpochDay + 180
                        ),
                        prescribedDailyQty = 2.0,
                        prescribedSigText = "1 tablet bid",
                        createRoutineSchedule = true
                    )
                )
            )
        )
        assertTrue(rxResult is CoordinatorActionResult.Success)
        assertEquals(1, db.prescriptionDao().getAllPrescriptions().size)
        assertEquals(1, db.routineDao().getAllSchedulesSorted().size)
        assertEquals(1, db.inventoryDao().getAllPolicies().size)

        // 连续记录消耗 8 片（400 mg），余量降至 2 片（20% 且仅够 1 天）
        coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 400.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Heavy consume"),
                actionTime = fixedNow
            )
        )

        val alerts = replenishmentEngine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        val alert = alerts.firstOrNull { it.targetKey == "moiety:sertraline" }
        assertNotNull(alert)
        assertEquals(2.0, alert!!.remainingQty, 1e-6)
        assertTrue(
            "Expected LOW_SOON or LOW_URGENT alert after dropping to 20%, got ${alert.alertLevel}",
            alert.alertLevel == ReplenishmentAlertLevel.LOW_SOON ||
                alert.alertLevel == ReplenishmentAlertLevel.LOW_URGENT
        )
    }

    @Test
    fun l2_13_backupExportClearAndRestoreV2_preservesLedgerAndExcludesPrivacyOutbox() = runBlocking {
        val batchId = (coordinator.inboundBatch(
            InboundBatchRequest(
                groupKey = "legacy:sertraline",
                legacyName = "舍曲林",
                initialQty = 28.0,
                qtyUnit = "片",
                strengthPerUnit = 50.0,
                strengthUnit = "mg",
                expiryEpochDay = todayEpochDay + 180
            )
        ) as CoordinatorActionResult.Success).affectedRecordId!!

        coordinator.recordManualIngestion(
            RecordManualIngestionRequest(
                ingestion = manualIngestion(substanceName = "Sertraline", dose = 50.0, units = "mg"),
                substanceCompanion = SubstanceCompanion("Sertraline", AppColor(AdaptiveColor.BLUE)),
                newExperience = newExperience(id = 1, title = "Backup roundtrip"),
                actionTime = fixedNow
            )
        )
        assertEquals(27.0, db.inventoryDao().getBatchById(batchId)!!.currentQty, 1e-6)

        // 插入一条隐私贡献草稿，验证备份严格物理排除
        db.anonymousContributionOutboxDao().insert(
            AnonymousContributionOutbox(
                uid = "outbox-secret-1",
                reportType = OutboxReportType.PHARMACY_STOCK_SIGHTING,
                targetKey = "city:cn-shanghai",
                payloadJson = """{"cityCode":"cn-shanghai"}"""
            )
        )

        val export = backupCoordinator.buildFullExport(
            toleranceCustomizations = emptyList(),
            pkCustomizations = emptyList(),
            includePrescriptions = true
        )
        assertEquals(1, export.inventoryBatches.size)
        assertEquals(2, export.inventoryTransactions.size) // PURCHASE + CONSUME
        assertEquals(1, export.experiences.size)

        // 清空个人业务表并恢复
        backupCoordinator.deleteAllPersonalTables()
        assertTrue(db.inventoryDao().getAllBatches().isEmpty())
        assertTrue(db.inventoryDao().getAllTransactions().isEmpty())

        backupCoordinator.replaceEverythingV2(export)

        val restoredBatches = db.inventoryDao().getAllBatches()
        val restoredTxs = db.inventoryDao().getAllTransactions()
        assertEquals(1, restoredBatches.size)
        assertEquals(27.0, restoredBatches.first().currentQty, 1e-6)
        assertEquals(2, restoredTxs.size)
        assertTrue(restoredTxs.any { it.txType == InventoryTxType.CONSUME && it.ingestionId != null })
        assertTrue(db.userProfileDao().getAllProfiles().any { it.id == UserProfile.DEFAULT_ID })
    }

    private fun newExperience(id: Int, title: String) = Experience(
        id = id,
        title = title,
        text = "",
        creationDate = fixedNow,
        sortDate = fixedNow,
        location = null
    )

    private fun manualIngestion(
        substanceName: String,
        dose: Double?,
        units: String?,
        experienceId: Int = 1,
        customUnitId: Int? = null
    ) = Ingestion(
        substanceName = substanceName,
        time = fixedNow,
        endTime = null,
        administrationRoute = AdministrationRoute.ORAL,
        dose = dose,
        isDoseAnEstimate = false,
        estimatedDoseStandardDeviation = null,
        units = units,
        experienceId = experienceId,
        notes = null,
        stomachFullness = null,
        consumerName = null,
        customUnitId = customUnitId
    )

    private data class SeededRoutineDose(
        val scheduleId: Int,
        val experienceId: Int,
        val ingestionId: Int,
        val occurrenceId: Int
    )

    private suspend fun seedUnconfirmedRoutineDose(
        substanceName: String,
        dose: Double,
        units: String,
        slotId: String = "slot_1"
    ): SeededRoutineDose {
        val scheduleId = db.routineDao().insertSchedule(
            MedicationSchedule(
                substanceName = substanceName,
                administrationRoute = AdministrationRoute.ORAL,
                isEnabled = true,
                notifyOnTrigger = true,
                recurrenceType = RecurrenceType.DAILY,
                daysOfWeekMask = MedicationSchedule.ALL_DAYS_MASK,
                timeSlotsJson = ScheduleSlotCodec.encodeSlots(
                    listOf(ScheduleTimeSlot(id = slotId, hour = 8, minute = 0, dose = dose, units = units))
                ),
                anchorEpochMillis = fixedNow.toEpochMilli(),
                createdAt = fixedNow,
                updatedAt = fixedNow
            )
        ).toInt()

        val expId = db.routineDao().insertExperience(
            Experience(
                id = 0,
                title = substanceName,
                text = "",
                creationDate = fixedNow,
                sortDate = fixedNow,
                isRoutineOnly = true,
                location = null
            )
        ).toInt()

        val ingId = db.routineDao().insertIngestion(
            Ingestion(
                substanceName = substanceName,
                time = fixedNow,
                endTime = null,
                administrationRoute = AdministrationRoute.ORAL,
                dose = dose,
                isDoseAnEstimate = false,
                estimatedDoseStandardDeviation = null,
                units = units,
                experienceId = expId,
                notes = null,
                stomachFullness = null,
                consumerName = null,
                customUnitId = null,
                isConfirmed = false,
                routineScheduleId = scheduleId,
                scheduledEpochMillis = fixedNow.toEpochMilli()
            )
        ).toInt()

        val occId = db.routineDao().insertOccurrence(
            RoutineOccurrence(
                scheduleId = scheduleId,
                slotId = slotId,
                scheduledEpochMillis = fixedNow.toEpochMilli(),
                status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                ingestionId = ingId,
                handledAt = fixedNow,
                memoryState = MedicationMemoryState.DUE
            )
        ).toInt()

        return SeededRoutineDose(scheduleId, expId, ingId, occId)
    }

    private class InMemoryTestCatalogReader : ClinicalDrugCatalogReader {
        private val sertralineForm = ClinicalFormulationDto(
            formulationId = "form_sertraline_50",
            genericNameZh = "盐酸舍曲林片",
            genericNameEn = "Sertraline Hydrochloride Tablet",
            dosageForm = "Tablet",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL"
        )
        private val sertralineDetail = ClinicalFormulationDetailDto(
            formulation = sertralineForm,
            components = listOf(FormulationComponentDto("form_sertraline_50", "sertraline", 50.0, "mg", 50.0)),
            moieties = listOf(ActiveMoietyDto("sertraline", "舍曲林", "Sertraline", "sertraline"))
        )

        override suspend fun isReady(): Boolean = true
        override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> =
            if (query.contains("sertraline", ignoreCase = true) || query.contains("舍曲林")) {
                listOf(sertralineForm)
            } else {
                emptyList()
            }

        override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? =
            if (formulationId == sertralineForm.formulationId) sertralineDetail else null

        override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? = null
        override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByBoxText(
            genericNameQuery: String,
            specQuery: String?,
            manufacturerQuery: String?,
            limit: Int
        ): List<ManufacturedProductVariantDto> = emptyList()

        override suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto? = null
        override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? =
            if (substanceName.equals("Sertraline", ignoreCase = true) || substanceName.contains("舍曲林")) {
                sertralineForm
            } else {
                null
            }

        override suspend fun findInteractionRules(
            moietyIds: Set<String>,
            pharmaClassCodes: Set<String>,
            cypSubstrateEnzymes: Set<String>
        ): List<DrugInteractionRuleDto> = emptyList()
    }

    private class StubDataPackManager : DataPackManager {
        override val isPureOfflineEnabledFlow: Flow<Boolean> = MutableStateFlow(true)
        override val regionProfileFlow: Flow<RegionProfile> = MutableStateFlow(RegionProfile.CN)
        override val installedPacksFlow: Flow<List<InstalledDataPackState>> = MutableStateFlow(emptyList())
        override suspend fun setPureOfflineEnabled(enabled: Boolean) = Unit
        override suspend fun setRegionProfile(profile: RegionProfile) = Unit
        override suspend fun refreshManifest(): DataPackSyncResult = DataPackSyncResult.BlockedPureOffline
        override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult = DataPackSyncResult.BlockedPureOffline
        override suspend fun importLocalPackFile(
            filePath: String,
            packTypeHint: DataPackType?,
            manifestJson: String?,
            allowUnsignedForDebug: Boolean
        ): DataPackSyncResult = DataPackSyncResult.BlockedPureOffline

        override suspend fun importLocalPackUri(
            uriString: String,
            packTypeHint: DataPackType?,
            allowUnsignedForDebug: Boolean
        ): DataPackSyncResult = DataPackSyncResult.BlockedPureOffline

        override suspend fun removePack(packId: String): Boolean = false
        override suspend fun getActivePackFilePath(packId: String): String? = null
        override suspend fun getActivePharmaPackPaths(): List<String> = emptyList()
    }
}
