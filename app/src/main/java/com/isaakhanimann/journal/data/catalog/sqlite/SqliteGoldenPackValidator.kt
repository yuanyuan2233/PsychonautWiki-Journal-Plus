package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.sqlite.SQLiteDatabase
import java.io.File

data class GoldenValidationResult(
    val isValid: Boolean,
    val errors: List<String> = emptyList()
)

/**
 * 只读分片 SQLite 包完整性与 Golden 探针校验器（纯原生 SQLiteDatabase.OPEN_READONLY）。
 */
object SqliteGoldenPackValidator {

    private val SAFE_IDENTIFIER = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

    fun validate(
        dbFile: File,
        expectedUserVersion: Int,
        probeTable: String,
        probeColumn: String,
        goldenCheck: GoldenCheckSpecDto
    ): GoldenValidationResult {
        if (!dbFile.isFile || dbFile.length() == 0L) {
            return GoldenValidationResult(false, listOf("分片库文件不存在或为空：${dbFile.path}"))
        }
        if (!SAFE_IDENTIFIER.matches(probeTable) || !SAFE_IDENTIFIER.matches(probeColumn)) {
            return GoldenValidationResult(false, listOf("非法探针表名或列名"))
        }

        val errors = ArrayList<String>()
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )

            // 1. user_version
            val uv = querySingleString(db, "PRAGMA user_version")?.toIntOrNull()
            if (uv != expectedUserVersion) {
                errors += "user_version 不匹配：期望 $expectedUserVersion，实际 $uv"
            }

            // 2. journal_mode 必须为 delete，确保无 -wal/-shm 依赖
            val jm = querySingleString(db, "PRAGMA journal_mode")?.lowercase()
            if (jm != "delete") {
                errors += "journal_mode 非 delete：$jm"
            }

            // 3. quick_check / integrity_check
            val ic = querySingleString(db, "PRAGMA integrity_check")?.lowercase()
            if (ic != "ok") {
                errors += "integrity_check 失败：$ic"
            }

            // 4. 最低行数门禁
            for ((table, minRows) in goldenCheck.minTableRows) {
                if (!SAFE_IDENTIFIER.matches(table)) {
                    errors += "非法表名：$table"
                    continue
                }
                val actual = querySingleString(db, "SELECT COUNT(*) FROM $table")?.toIntOrNull() ?: -1
                if (actual < minRows) {
                    errors += "表 $table 行数不足：实际 $actual < 最低 $minRows"
                }
            }

            // 5. Golden 探针 ID 存在性
            for (probeId in goldenCheck.requiredProbeIds) {
                val hit = db.rawQuery(
                    "SELECT 1 FROM $probeTable WHERE $probeColumn = ? LIMIT 1",
                    arrayOf(probeId)
                ).use { it.moveToFirst() }
                if (!hit) {
                    errors += "缺少 Golden 探针：$probeTable.$probeColumn = $probeId"
                }
            }
        } catch (t: Throwable) {
            errors += "只读库打开或校验异常：${t.message}"
        } finally {
            runCatching { db?.close() }
        }

        return GoldenValidationResult(isValid = errors.isEmpty(), errors = errors)
    }

    private fun querySingleString(db: SQLiteDatabase, sql: String): String? {
        return db.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }
}
