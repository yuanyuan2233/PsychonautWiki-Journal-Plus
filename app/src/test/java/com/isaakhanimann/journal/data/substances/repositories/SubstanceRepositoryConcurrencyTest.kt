package com.isaakhanimann.journal.data.substances.repositories

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.parse.SubstanceParserInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * SubstanceRepository 热刷新与并发初始化防回归测试：
 * 1. 冷启动命中已释放核心包时不触发重复全量快照合库；
 * 2. 并发等待 initialLoadDeferred 的线程唤醒后不会将 cachedSubstanceFiles 回退覆写为旧快照；
 * 3. 热刷新期间 loadCatalogSnapshot 瞬时异常时保留现有临床目录而非清空退回基础库；
 * 4. 连续多次数据包切换下最终稳定收敛至最新版本且修订号单调递增。
 */
class SubstanceRepositoryConcurrencyTest {

    private class FakeDataPackManager(
        initialPacks: List<InstalledDataPackState> = emptyList()
    ) : DataPackManager {
        val packsFlow = MutableStateFlow(initialPacks)
        override val isPureOfflineEnabledFlow: Flow<Boolean> = MutableStateFlow(true)
        override val regionProfileFlow: Flow<RegionProfile> = MutableStateFlow(RegionProfile.AUTO)
        override val installedPacksFlow: Flow<List<InstalledDataPackState>> = packsFlow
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

    private class FakeCatalogReader(
        private val snapshotProvider: () -> ClinicalCatalogSnapshot
    ) : ClinicalDrugCatalogReader {
        val loadCount = AtomicInteger(0)
        override suspend fun isReady(): Boolean = true
        override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> = emptyList()
        override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? = null
        override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? = null
        override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByBoxText(
            genericNameQuery: String,
            specQuery: String?,
            manufacturerQuery: String?,
            limit: Int
        ): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun resolvePackageCode(
            codeType: PackageCodeType,
            codePrefixOrGtin: String
        ): PackageCodeMappingDto? = null
        override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? = null
        override suspend fun findInteractionRules(
            moietyIds: Set<String>,
            pharmaClassCodes: Set<String>,
            cypSubstrateEnzymes: Set<String>
        ): List<DrugInteractionRuleDto> = emptyList()
        override suspend fun loadCatalogSnapshot(): ClinicalCatalogSnapshot {
            loadCount.incrementAndGet()
            return snapshotProvider()
        }
    }

    private fun stubParser(): SubstanceParserInterface = object : SubstanceParserInterface {
        override fun extractSubstanceString(string: String): String? = null

        override fun parseSubstanceFile(string: String): SubstanceFile = SubstanceFile(
            categories = emptyList(),
            substances = listOf(
                Substance(
                    name = "Caffeine",
                    commonNames = emptyList(),
                    url = "",
                    isApproved = true,
                    tolerance = null,
                    crossTolerances = emptyList(),
                    addictionPotential = null,
                    toxicities = emptyList(),
                    categories = emptyList(),
                    summary = null,
                    effectsSummary = null,
                    dosageRemark = null,
                    generalRisks = null,
                    longtermRisks = null,
                    saferUse = emptyList(),
                    interactions = null,
                    roas = emptyList()
                )
            )
        )
    }

    private fun snapshotWithMoiety(id: String, nameEn: String, nameZh: String): ClinicalCatalogSnapshot =
        ClinicalCatalogSnapshot(
            moieties = listOf(
                ActiveMoietyDto(
                    moietyId = id,
                    canonicalNameZh = nameZh,
                    canonicalNameEn = nameEn,
                    innName = nameEn,
                    atcCode = "C09AA01",
                    pharmaClassCodesJson = "[\"ANTIHYPERTENSIVE\"]",
                    receptorProfileJson = "[]",
                    cyp450ProfileJson = "{}",
                    referenceHalfLifeHours = 12.0,
                    defaultWashoutHours = 48.0,
                    pregnancyLactationWarningZh = null,
                    hepaticRenalWarningZh = null,
                    contraindicationSummaryZh = null,
                    deprecatedAt = null,
                    replacedById = null
                )
            )
        )

    private fun packState(packId: String, version: Int, updatedAt: Long) = InstalledDataPackState(
        packId = packId,
        packType = DataPackType.CORE_PHARMA,
        displayName = packId,
        installedVersion = version,
        lastUpdatedEpochMillis = updatedAt
    )

    @Test
    fun coldStartWithBootstrappedCorePack_doesNotDuplicateSnapshotLoad() = runBlocking {
        val packManager = FakeDataPackManager()
        val reader = FakeCatalogReader {
            // 模拟首次 loadCatalogSnapshot() 内部触发内置核心包释放并推送 installedPacksFlow
            packManager.packsFlow.value = listOf(packState("core-pharma", version = 5, updatedAt = 100L))
            snapshotWithMoiety("moi:amlodipine", "Amlodipine", "氨氯地平")
        }
        val repo = SubstanceRepository.createForTest(
            assetTextProvider = { "{}" },
            substanceParser = stubParser(),
            clinicalCatalogReader = reader,
            dataPackManager = packManager,
            ioDispatcher = Dispatchers.IO
        )
        try {
            repo.awaitLoaded()
            // 给观察者协程充足调度窗口，验证其不会对同一签名重复拉取快照
            Thread.sleep(150L)
            assertEquals("Cold start must not duplicate loadCatalogSnapshot for same pack signature", 1, reader.loadCount.get())
            assertNotNull(repo.getSubstance("Amlodipine"))
            assertEquals(1L, repo.catalogRevisionFlow.value)
        } finally {
            repo.closeForTest()
        }
    }

    @Test
    fun concurrentAwaitersAndHotRefresh_neverRollbackToStaleSnapshotAndPreserveOnTransientFailure() = runBlocking {
        val initialGate = CountDownLatch(1)
        val snapshotRef = AtomicReference(ClinicalCatalogSnapshot.EMPTY)
        val failNext = AtomicInteger(0)
        val packManager = FakeDataPackManager(emptyList())
        val reader = FakeCatalogReader {
            if (failNext.getAndSet(0) > 0) {
                throw IllegalStateException("Simulated transient SQLite read error")
            }
            snapshotRef.get()
        }

        val repo = SubstanceRepository.createForTest(
            assetTextProvider = {
                initialGate.await(5, TimeUnit.SECONDS)
                "{}"
            },
            substanceParser = stubParser(),
            clinicalCatalogReader = reader,
            dataPackManager = packManager,
            ioDispatcher = Dispatchers.IO
        )

        val executor = Executors.newFixedThreadPool(6)
        try {
            // 启动多个线程在冷启动尚未完成时并发等待 getAllSubstances()
            val callers = (0 until 6).map {
                executor.submit(Callable {
                    repo.getAllSubstances().map { it.name }
                })
            }

            // 放行冷启动（初始临床快照为空）
            initialGate.countDown()
            withTimeout(5000L) {
                repo.catalogRevisionFlow.first { it >= 1L }
            }
            callers.forEach { it.get(5, TimeUnit.SECONDS) }
            assertNull(repo.getSubstance("Amlodipine"))

            // 触发热刷新 v5：导入核心药理包
            snapshotRef.set(snapshotWithMoiety("moi:amlodipine", "Amlodipine", "氨氯地平"))
            packManager.packsFlow.value = listOf(packState("core-pharma", version = 5, updatedAt = 200L))
            withTimeout(5000L) {
                repo.catalogRevisionFlow.first { it >= 2L }
            }
            assertNotNull("Hot-refreshed clinical moiety must be visible", repo.getSubstance("Amlodipine"))

            // 模拟热刷新期间瞬时异常：必须保留 v5 已有临床目录，不得清空回退为 baseFiles
            failNext.set(1)
            packManager.packsFlow.value = listOf(packState("core-pharma", version = 6, updatedAt = 300L))
            Thread.sleep(150L)
            assertNotNull("Transient refresh failure must preserve previously loaded clinical catalog", repo.getSubstance("Amlodipine"))
            assertEquals(2L, repo.catalogRevisionFlow.value)

            // 再次变更至 v7 恢复正常：应收敛至新版本内容
            snapshotRef.set(snapshotWithMoiety("moi:losartan", "Losartan", "氯沙坦"))
            packManager.packsFlow.value = listOf(packState("core-pharma", version = 7, updatedAt = 400L))
            withTimeout(5000L) {
                repo.catalogRevisionFlow.first { it >= 3L }
            }
            assertNotNull("Recovered hot refresh must expose latest moiety", repo.getSubstance("Losartan"))
            assertNull("Old moiety from previous pack must be replaced", repo.getSubstance("Amlodipine"))
        } finally {
            executor.shutdownNow()
            repo.closeForTest()
        }
    }

    @Test
    fun getAllSubstances_returnsBaseJsonImmediatelyWithoutBlockingOnSlowSqliteCatalog() = runBlocking {
        val sqliteBlockLatch = CountDownLatch(1)
        val packManager = FakeDataPackManager(emptyList())
        val reader = FakeCatalogReader {
            sqliteBlockLatch.await(10, TimeUnit.SECONDS)
            snapshotWithMoiety("moi:amlodipine", "Amlodipine", "氨氯地平")
        }
        val repo = SubstanceRepository.createForTest(
            assetTextProvider = { "{}" },
            substanceParser = stubParser(),
            clinicalCatalogReader = reader,
            dataPackManager = packManager,
            ioDispatcher = Dispatchers.IO
        )
        try {
            // SQLite 快照仍在阻塞时，getAllSubstances() 必须立即返回基础 JSON（Caffeine），不得串行卡死在 SQLite
            val baseSubstances = withTimeout(1500L) {
                repo.getAllSubstances()
            }
            assertEquals(listOf("Caffeine"), baseSubstances.map { it.name })
            assertNull(repo.getSubstance("Amlodipine"))

            // 放行 SQLite 后，awaitLoaded() 与修订号推进并展示合并后的临床药物
            sqliteBlockLatch.countDown()
            withTimeout(5000L) {
                repo.awaitLoaded()
            }
            assertNotNull(repo.getSubstance("Amlodipine"))
            assertEquals(1L, repo.catalogRevisionFlow.value)
        } finally {
            sqliteBlockLatch.countDown()
            repo.closeForTest()
        }
    }
}
