package com.isaakhanimann.journal.data.room

import com.isaakhanimann.journal.data.memory.MedicationMemoryState
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RoomSchemaAdditiveGateTest {

    private fun resolveSchemaFile(version: Int): File {
        val relative = "schemas/com.isaakhanimann.journal.data.room.AppDatabase/$version.json"
        val candidates = listOf(File(relative), File("app", relative))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 Room Schema 文件: $relative (当前目录=${File("").absolutePath})")
    }

    private fun loadEntitiesByTable(version: Int): Map<String, JSONObject> {
        val root = JSONObject(resolveSchemaFile(version).readText(Charsets.UTF_8))
        val database = root.getJSONObject("database")
        assertEquals(version, database.getInt("version"))
        val entities = database.getJSONArray("entities")
        val map = linkedMapOf<String, JSONObject>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            map[entity.getString("tableName")] = entity
        }
        return map
    }

    private fun JSONArray.toObjectList(): List<JSONObject> =
        (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).map { getString(it) }

    @Test
    fun schema11To12IsStrictlyAdditiveForLegacyTables() {
        val v11 = loadEntitiesByTable(11)
        val v12 = loadEntitiesByTable(12)

        // 1. 11.json 所有表均存在于 12.json
        for ((tableName, oldEntity) in v11) {
            val newEntity = v12[tableName]
            assertNotNull("v12 缺失存量表 $tableName", newEntity)
            requireNotNull(newEntity)

            // 2. 所有旧列名称、亲和类型、可空性与默认值 100% 未变
            val oldFields = oldEntity.getJSONArray("fields").toObjectList()
            val newFieldsByCol = newEntity.getJSONArray("fields").toObjectList()
                .associateBy { it.getString("columnName") }

            for (oldField in oldFields) {
                val colName = oldField.getString("columnName")
                val newField = newFieldsByCol[colName]
                assertNotNull("表 $tableName 缺失旧列 $colName", newField)
                requireNotNull(newField)
                assertEquals("$tableName.$colName affinity 不可变更", oldField.getString("affinity"), newField.getString("affinity"))
                assertEquals("$tableName.$colName notNull 不可变更", oldField.getBoolean("notNull"), newField.getBoolean("notNull"))
                assertEquals(
                    "$tableName.$colName defaultValue 不可变更",
                    oldField.optString("defaultValue", ""),
                    newField.optString("defaultValue", "")
                )
            }

            // 3. 主键不可变
            val oldPk = oldEntity.getJSONObject("primaryKey")
            val newPk = newEntity.getJSONObject("primaryKey")
            assertEquals("$tableName primaryKey.autoGenerate 不可变更", oldPk.getBoolean("autoGenerate"), newPk.getBoolean("autoGenerate"))
            assertEquals("$tableName primaryKey.columnNames 不可变更", oldPk.getJSONArray("columnNames").toStringList(), newPk.getJSONArray("columnNames").toStringList())

            // 4. 所有旧索引 100% 保留且定义不变
            val oldIndices = oldEntity.getJSONArray("indices").toObjectList()
            val newIndicesByName = newEntity.getJSONArray("indices").toObjectList()
                .associateBy { it.getString("name") }
            for (oldIndex in oldIndices) {
                val idxName = oldIndex.getString("name")
                val newIndex = newIndicesByName[idxName]
                assertNotNull("表 $tableName 缺失旧索引 $idxName", newIndex)
                requireNotNull(newIndex)
                assertEquals("$tableName 索引 $idxName unique 不可变更", oldIndex.getBoolean("unique"), newIndex.getBoolean("unique"))
                assertEquals(
                    "$tableName 索引 $idxName columnNames 不可变更",
                    oldIndex.getJSONArray("columnNames").toStringList(),
                    newIndex.getJSONArray("columnNames").toStringList()
                )
            }

            // 5. 旧表外键集合 100% 不变（确保旧表新增列零外键，零表重建）
            val oldFks = oldEntity.getJSONArray("foreignKeys").toObjectList().map { fkSignature(it) }.toSet()
            val newFks = newEntity.getJSONArray("foreignKeys").toObjectList().map { fkSignature(it) }.toSet()
            assertEquals("旧表 $tableName 严禁改动或新增外键约束", oldFks, newFks)
        }
    }

    @Test
    fun v12ContainsAllSevenNewTablesWithExpectedPrivacyAndIndexInvariants() {
        val v12 = loadEntitiesByTable(12)
        val expectedNewTables = setOf(
            "UserProfile",
            "InventoryBatch",
            "InventoryTransaction",
            "InventoryReplenishmentPolicy",
            "MemoryStateTransition",
            "SavedPharmacy",
            "AnonymousContributionOutbox"
        )
        for (table in expectedNewTables) {
            assertTrue("v12 缺失新表 $table", v12.containsKey(table))
        }

        // InventoryBatch: 严禁全局 UNIQUE(traceCode20)，且须存在普通 traceCode20 索引
        val batchIndices = v12.getValue("InventoryBatch").getJSONArray("indices").toObjectList()
        val traceIndices = batchIndices.filter { idx ->
            idx.getJSONArray("columnNames").toStringList().contains("traceCode20")
        }
        assertTrue("InventoryBatch 应包含 traceCode20 普通索引", traceIndices.isNotEmpty())
        assertTrue(
            "InventoryBatch 严禁对 traceCode20 建立 UNIQUE 索引",
            traceIndices.none { it.getBoolean("unique") }
        )

        // AnonymousContributionOutbox: 零 profileId 列、零个人表外键
        val outbox = v12.getValue("AnonymousContributionOutbox")
        val outboxCols = outbox.getJSONArray("fields").toObjectList().map { it.getString("columnName") }
        assertFalse("AnonymousContributionOutbox 严禁包含 profileId 列", outboxCols.contains("profileId"))
        assertEquals("AnonymousContributionOutbox 严禁存在外键约束", 0, outbox.getJSONArray("foreignKeys").length())
    }

    @Test
    fun legacyOccurrenceStatusMapsToExpectedMemoryState() {
        assertEquals(
            MedicationMemoryState.TAKEN_ON_TIME,
            MedicationMemoryState.fromLegacyOccurrenceStatus(RoutineOccurrenceStatus.CONFIRMED)
        )
        assertEquals(
            MedicationMemoryState.SKIPPED_INTENTIONAL,
            MedicationMemoryState.fromLegacyOccurrenceStatus(RoutineOccurrenceStatus.SKIPPED)
        )
        assertEquals(
            MedicationMemoryState.DUE_NOTIFIED,
            MedicationMemoryState.fromLegacyOccurrenceStatus(RoutineOccurrenceStatus.RECORDED_UNCONFIRMED)
        )
    }

    private fun fkSignature(fk: JSONObject): String {
        return listOf(
            fk.getString("table"),
            fk.getString("onDelete"),
            fk.getString("onUpdate"),
            fk.getJSONArray("columns").toStringList().joinToString(","),
            fk.getJSONArray("referencedColumns").toStringList().joinToString(",")
        ).joinToString("|")
    }
}
