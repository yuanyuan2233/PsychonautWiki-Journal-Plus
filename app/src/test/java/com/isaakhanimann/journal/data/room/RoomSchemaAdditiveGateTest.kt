package com.isaakhanimann.journal.data.room

import com.isaakhanimann.journal.ui.rescue.RescueViewModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Room Schema 只增不改自动门禁（11.json -> 12.json）：
 * 1. 所有 v11 存量表、旧列、亲和类型、可空性、旧主键、旧外键与旧索引 100% 保持不变；
 * 2. 3 张追加列的旧表（Ingestion / MedicationSchedule / RoutineOccurrence）严禁新增 SQL 外键；
 * 3. InventoryBatch 严禁对 traceCode 建立全局 UNIQUE 索引；
 * 4. AnonymousContributionOutbox 严禁含 profileId 且严禁建外键；
 * 5. 新增 7 张表与预期全部存在。
 */
class RoomSchemaAdditiveGateTest {

    private fun resolveSchemaFile(version: Int): File {
        val relative = "schemas/com.isaakhanimann.journal.data.room.AppDatabase/$version.json"
        val candidates = listOf(
            File(relative),
            File("app/$relative")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 Room schema 文件：$relative（cwd=${File(".").absolutePath}）")
    }

    private fun parseEntities(version: Int): Map<String, JSONObject> {
        val root = JSONObject(resolveSchemaFile(version).readText(Charsets.UTF_8))
        val entities = root.getJSONObject("database").getJSONArray("entities")
        val map = LinkedHashMap<String, JSONObject>(entities.length())
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            map[entity.getString("tableName")] = entity
        }
        return map
    }

    private fun fieldsByName(entity: JSONObject): Map<String, JSONObject> {
        val arr = entity.getJSONArray("fields")
        val map = LinkedHashMap<String, JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            map[f.getString("columnName")] = f
        }
        return map
    }

    private fun jsonArrayToStringSet(arr: JSONArray): Set<String> {
        val set = LinkedHashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            set += arr.get(i).toString()
        }
        return set
    }

    @Test
    fun v11ToV12_isStrictlyAdditiveWithNoLegacyTableRebuildOrForeignKeyLeak() {
        val v11 = parseEntities(11)
        val v12 = parseEntities(12)

        assertEquals(9, v11.size)
        assertEquals(16, v12.size)

        // 1. v11 全部表、旧列、旧主键、旧外键、旧索引保持不变
        for ((tableName, oldEntity) in v11) {
            val newEntity = v12[tableName]
            assertNotNull("v12 缺失存量表 $tableName", newEntity)
            newEntity!!

            assertEquals(
                "存量表 $tableName 主键发生变更",
                oldEntity.getJSONObject("primaryKey").toString(),
                newEntity.getJSONObject("primaryKey").toString()
            )

            // 存量表外键数量与内容必须与 v11 完全一致（零新增跨表 SQL 外键）
            assertEquals(
                "存量表 $tableName 禁止新增或修改 SQL ForeignKey",
                oldEntity.getJSONArray("foreignKeys").toString(),
                newEntity.getJSONArray("foreignKeys").toString()
            )

            val oldFields = fieldsByName(oldEntity)
            val newFields = fieldsByName(newEntity)
            for ((colName, oldField) in oldFields) {
                val newField = newFields[colName]
                assertNotNull("存量表 $tableName 删除了旧列 $colName", newField)
                newField!!
                assertEquals("列 $tableName.$colName 亲和类型被修改", oldField.getString("affinity"), newField.getString("affinity"))
                assertEquals("列 $tableName.$colName notNull 约束被修改", oldField.getBoolean("notNull"), newField.getBoolean("notNull"))
                assertEquals(
                    "列 $tableName.$colName 默认值被修改",
                    oldField.optString("defaultValue", ""),
                    newField.optString("defaultValue", "")
                )
            }

            // 存量表旧索引必须全部保留
            val oldIndexNames = (0 until oldEntity.getJSONArray("indices").length())
                .map { oldEntity.getJSONArray("indices").getJSONObject(it).getString("name") }
                .toSet()
            val newIndexNames = (0 until newEntity.getJSONArray("indices").length())
                .map { newEntity.getJSONArray("indices").getJSONObject(it).getString("name") }
                .toSet()
            assertTrue(
                "存量表 $tableName 丢失旧索引：${oldIndexNames - newIndexNames}",
                newIndexNames.containsAll(oldIndexNames)
            )
        }

        // 2. 7 张新表均存在
        val expectedNewTables = setOf(
            "UserProfile",
            "InventoryBatch",
            "InventoryTransaction",
            "InventoryReplenishmentPolicy",
            "MemoryStateTransition",
            "SavedPharmacy",
            "AnonymousContributionOutbox"
        )
        assertEquals(expectedNewTables, v12.keys - v11.keys)

        // 3. InventoryBatch 严禁对 traceCode 建全局 UNIQUE 索引，但必须保留 20 位追溯码字段
        val batchEntity = v12.getValue("InventoryBatch")
        val batchFields = fieldsByName(batchEntity)
        assertTrue("InventoryBatch 必须保留 traceCode 字段", "traceCode" in batchFields)
        assertTrue("InventoryBatch 必须保留 traceSyncState 字段", "traceSyncState" in batchFields)
        assertTrue("InventoryBatch 必须保留 uid 字段", "uid" in batchFields)
        assertTrue("InventoryBatch 必须保留 formulationId 字段", "formulationId" in batchFields)
        assertTrue("InventoryBatch 必须保留 variantId 字段", "variantId" in batchFields)
        val batchIndices = batchEntity.getJSONArray("indices")
        for (i in 0 until batchIndices.length()) {
            val idx = batchIndices.getJSONObject(i)
            val cols = jsonArrayToStringSet(idx.getJSONArray("columnNames"))
            if ("traceCode" in cols) {
                assertFalse("InventoryBatch.traceCode 严禁设置为 UNIQUE 索引", idx.getBoolean("unique"))
            }
        }

        // 4. AnonymousContributionOutbox 物理隐私隔离：零 profileId、零外键
        val outboxEntity = v12.getValue("AnonymousContributionOutbox")
        val outboxFields = fieldsByName(outboxEntity)
        assertFalse("AnonymousContributionOutbox 严禁包含 profileId", "profileId" in outboxFields)
        assertEquals("AnonymousContributionOutbox 严禁包含任何 SQL ForeignKey", 0, outboxEntity.getJSONArray("foreignKeys").length())
    }

    @Test
    fun latestSchema_isFullyCoveredByRescueCandidateTablesExceptOutbox() {
        val dirRelative = "schemas/com.isaakhanimann.journal.data.room.AppDatabase"
        val schemaDir = listOf(File(dirRelative), File("app/$dirRelative"))
            .firstOrNull { it.isDirectory }
            ?: error("找不到 Room schema 目录：$dirRelative")
        val latestVersion = schemaDir.listFiles()
            ?.mapNotNull { it.nameWithoutExtension.toIntOrNull() }
            ?.maxOrNull()
            ?: error("Room schema 目录中无有效版本文件")
        val latestEntities = parseEntities(latestVersion)
        val expectedPersonalTables = latestEntities.keys - setOf("AnonymousContributionOutbox")
        val rescueTables = RescueViewModel.CANDIDATE_TABLES.toSet()
        assertEquals(
            "RescueViewModel.CANDIDATE_TABLES 必须完整覆盖最新 Room v$latestVersion 全部个人业务表（且严禁包含 AnonymousContributionOutbox）",
            expectedPersonalTables,
            rescueTables
        )
    }
}
