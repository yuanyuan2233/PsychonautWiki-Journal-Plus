package com.isaakhanimann.journal.data.catalog.sqlite

import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.repositories.SearchRepository
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepositoryInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 并发竞态防回归测试：
 * 1. ReadOnlySqlitePool.retainActiveFiles 与并发淘汰路径查询不会向连接池回插孤儿句柄；
 * 2. SqliteClinicalDrugCatalogReader.tableColumnsCache 在同路径文件元信息变更时立即失效，并在路径淘汰后清理；
 * 3. SqliteClinicalDrugCatalogReader.findVariantsByApprovalNumber 不在 pool.withDatabase 读锁内嵌套调用 isFormulationAlive；
 * 4. SearchRepository 在多并发读取与目录热切换期间不发生陈旧索引覆写。
 */
class CatalogAndSearchConcurrencyTest {

    @Test
    fun readOnlySqlitePool_retiredPathDoesNotReinsertOrphanHandle() {
        val tempOld = File.createTempFile("pool_old_", ".db").apply {
            writeBytes(ByteArray(32) { 0x41 })
            deleteOnExit()
        }
        val tempNew = File.createTempFile("pool_new_", ".db").apply {
            writeBytes(ByteArray(32) { 0x42 })
            deleteOnExit()
        }

        val pool = ReadOnlySqlitePool()
        try {
            // 先标记活跃集合仅包含 tempNew（模拟并发热切换已完成淘汰）
            pool.retainActiveFiles(listOf(tempNew))
            assertEquals(0, pool.activeHandleCount())

            // 模拟在途旧查询继续访问已淘汰的 tempOld：即使 JVM 上 SQLiteDatabase 存根不可打开，
            // 也不得将 tempOld 重新插入 handles 池导致句柄泄漏
            runCatching {
                pool.withDatabase(tempOld) { true }
            }
            assertEquals(
                "Retired file path must not be re-inserted into ReadOnlySqlitePool",
                0,
                pool.activeHandleCount()
            )
        } finally {
            pool.close()
            tempOld.delete()
            tempNew.delete()
        }
    }

    @Test
    fun tableColumnsCache_invalidatesOnStampChangeAndPrunesInactivePaths() {
        val reader = SqliteClinicalDrugCatalogReader(dbFileProvider = { null })
        try {
            val loads = AtomicInteger(0)
            val pathA = "/virtual/pack_a.db"
            val pathB = "/virtual/pack_b.db"

            val cols1 = reader.getOrComputeTableColumns(pathA, 1000L, 1024L, "clinical_formulation") {
                loads.incrementAndGet()
                setOf("formulation_id", "generic_name_zh")
            }
            val cols1Cached = reader.getOrComputeTableColumns(pathA, 1000L, 1024L, "clinical_formulation") {
                loads.incrementAndGet()
                setOf("unexpected")
            }
            assertEquals(cols1, cols1Cached)
            assertEquals(1, loads.get())

            // 同路径文件原地替换（length / mtime 变更）必须立即失效并重查
            val cols2 = reader.getOrComputeTableColumns(pathA, 2000L, 2048L, "clinical_formulation") {
                loads.incrementAndGet()
                setOf("formulation_id", "generic_name_zh", "risk_banner_en")
            }
            assertEquals(2, loads.get())
            assertTrue("risk_banner_en" in cols2)

            reader.getOrComputeTableColumns(pathB, 1000L, 512L, "active_moiety") {
                setOf("moiety_id")
            }
            assertEquals(2, reader.tableColumnsCacheSize())

            // 淘汰 pathA 后仅保留 pathB 缓存项
            reader.pruneTableColumnsCache(setOf(pathB))
            assertEquals(1, reader.tableColumnsCacheSize())
        } finally {
            reader.close()
        }
    }

    @Test
    fun sqliteCatalogReader_findVariantsByApprovalNumber_neverCallsIsFormulationAliveInsideWithDatabase() {
        val candidates = listOf(
            File("src/main/java/com/isaakhanimann/journal/data/catalog/sqlite/SqliteClinicalDrugCatalogReader.kt"),
            File("app/src/main/java/com/isaakhanimann/journal/data/catalog/sqlite/SqliteClinicalDrugCatalogReader.kt")
        )
        val sourceFile = candidates.firstOrNull { it.isFile }
            ?: error("Cannot locate SqliteClinicalDrugCatalogReader.kt from ${File(".").absolutePath}")
        val source = sourceFile.readText(Charsets.UTF_8)
        val start = source.indexOf("override suspend fun findVariantsByApprovalNumber")
        assertTrue("findVariantsByApprovalNumber method not found", start >= 0)
        val nextMethod = source.indexOf("override suspend fun findVariantsByBoxText", start)
        assertTrue("findVariantsByBoxText method not found", nextMethod > start)
        val methodBody = source.substring(start, nextMethod)

        val withDbStart = methodBody.indexOf("pool.withDatabase(file)")
        val orEmptyPos = methodBody.indexOf(".orEmpty()", withDbStart)
        val aliveCallPos = methodBody.indexOf("isFormulationAlive(")
        assertTrue("Expected pool.withDatabase(file) in findVariantsByApprovalNumber", withDbStart >= 0)
        assertTrue("Expected pool.withDatabase(file) block to close before isFormulationAlive", orEmptyPos > withDbStart)
        assertTrue(
            "isFormulationAlive must be called AFTER pool.withDatabase(file) releases its read lock",
            aliveCallPos > orEmptyPos
        )
    }

    @Test
    fun searchRepository_concurrentQueriesDuringHotSwap_neverRetainStaleIndex() {
        val cat = Category(name = "clinical", description = "", url = null, color = Color.Cyan)
        fun makeList(prefix: String, count: Int): List<SubstanceWithCategories> =
            (1..count).map { idx ->
                val sub = Substance(
                    name = "${prefix}_Drug_$idx",
                    commonNames = listOf("${prefix}Alias$idx"),
                    url = "",
                    isApproved = true,
                    tolerance = null,
                    crossTolerances = emptyList(),
                    addictionPotential = null,
                    toxicities = emptyList(),
                    categories = listOf("clinical"),
                    summary = null,
                    effectsSummary = null,
                    dosageRemark = null,
                    generalRisks = null,
                    longtermRisks = null,
                    saferUse = emptyList(),
                    interactions = null,
                    roas = emptyList()
                )
                SubstanceWithCategories(substance = sub, categories = listOf(cat))
            }

        val initialList = makeList("V1", 40)
        val finalList = makeList("V2", 40)
        val currentListRef = AtomicReference(initialList)

        val fakeRepo = object : SubstanceRepositoryInterface {
            override fun getAllSubstances(): List<Substance> = currentListRef.get().map { it.substance }
            override fun getAllSubstancesWithCategories(): List<SubstanceWithCategories> = currentListRef.get()
            override fun getAllCategories(): List<Category> = listOf(cat)
            override fun getSubstance(substanceName: String): Substance? =
                currentListRef.get().firstOrNull { it.substance.name == substanceName }?.substance
            override fun getCategory(categoryName: String): Category? = if (categoryName == "clinical") cat else null
            override fun getSubstanceWithCategories(substanceName: String): SubstanceWithCategories? =
                currentListRef.get().firstOrNull { it.substance.name == substanceName }
        }

        val searchRepo = SearchRepository(fakeRepo)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val startLatch = CountDownLatch(1)
            val tasks = (0 until 8).map { worker ->
                Callable {
                    startLatch.await(5, TimeUnit.SECONDS)
                    repeat(25) { iter ->
                        if (worker == 0 && iter == 10) {
                            currentListRef.set(finalList)
                        }
                        val query = if (iter % 2 == 0) "Drug_1" else "Alias2"
                        val hits = searchRepo.getMatchingSubstances(query, emptyList(), emptyList())
                        assertTrue("Search returned empty under concurrent hot swap", hits.isNotEmpty())
                    }
                }
            }
            val futures = tasks.map { pool.submit(it) }
            startLatch.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }

            // 确保最终列表生效后，彻底可见 V2 且不再返回陈旧 V1 缓存
            val v2Hits = searchRepo.getMatchingSubstances("V2_Drug_1", emptyList(), emptyList())
            assertTrue("Final catalog V2 entries must be searchable", v2Hits.any { it.substance.name == "V2_Drug_1" })
            val v1Hits = searchRepo.getMatchingSubstances("V1_Drug_1", emptyList(), emptyList())
            assertFalse("Stale catalog V1 entries must not linger after hot swap", v1Hits.any { it.substance.name == "V1_Drug_1" })
        } finally {
            pool.shutdownNow()
        }
    }
}
