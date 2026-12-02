package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.File

data class GoldenValidationResult(
    val isValid: Boolean,
    val errors: List<String> = emptyList()
)

/**
 * 只读分片 SQLite 包完整性与 Golden 探针校验器（纯原生 SQLiteDatabase.OPEN_READONLY）。
 * 单表缺失或单条查询异常不会短路中断后续表与探针校验；PRAGMA integrity_check 读取全部返回行。
 */
object SqliteGoldenPackValidator {

    private val SAFE_IDENTIFIER = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
    private val ALLOWED_PACK_TABLES = setOf(
        "pack_meta",
        "active_moiety",
        "active_metabolite",
        "clinical_formulation",
        "formulation_component",
        "manufactured_product_variant",
        "package_code_mapping",
        "drug_interaction_rule",
        "legacy_name_alias",
        "pharmacy_poi",
        "pharmacy_product_snapshot"
    )
    private val ALLOWED_PROBE_TARGETS = setOf(
        "clinical_formulation" to "formulation_id",
        "pharmacy_poi" to "pharmacy_id",
        "pack_meta" to "meta_key"
    )
    private const val MAX_INTEGRITY_ERROR_LINES = 20

    private sealed interface CheckOutcome<out T> {
        data class Ok<T>(val value: T) : CheckOutcome<T>
        data object QueryFailed : CheckOutcome<Nothing>
    }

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
        if (!SAFE_IDENTIFIER.matches(probeTable) ||
            !SAFE_IDENTIFIER.matches(probeColumn) ||
            (probeTable to probeColumn) !in ALLOWED_PROBE_TARGETS
        ) {
            return GoldenValidationResult(false, listOf("非法探针表名或列名：$probeTable.$probeColumn"))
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
            when (
                val uvOutcome = runSqliteCheck(errors, "user_version 查询失败") {
                    querySingleString(db, "PRAGMA user_version")?.toIntOrNull()
                }
            ) {
                is CheckOutcome.Ok -> {
                    if (uvOutcome.value != expectedUserVersion) {
                        errors += "user_version 不匹配：期望 $expectedUserVersion，实际 ${uvOutcome.value}"
                    }
                }
                CheckOutcome.QueryFailed -> Unit
            }

            // 2. journal_mode 必须为 delete，确保无 -wal/-shm 依赖
            when (
                val jmOutcome = runSqliteCheck(errors, "journal_mode 查询失败") {
                    querySingleString(db, "PRAGMA journal_mode")?.lowercase()
                }
            ) {
                is CheckOutcome.Ok -> {
                    if (jmOutcome.value != "delete") {
                        errors += "journal_mode 非 delete：${jmOutcome.value}"
                    }
                }
                CheckOutcome.QueryFailed -> Unit
            }

            // 3. integrity_check（读取全部返回行，避免多行错误仅保留首行）
            when (
                val integrityOutcome = runSqliteCheck(errors, "integrity_check 查询失败") {
                    queryAllFirstColumnStrings(db, "PRAGMA integrity_check")
                }
            ) {
                is CheckOutcome.Ok -> {
                    val integrityLines = integrityOutcome.value
                    val isOk = integrityLines.size == 1 && integrityLines.first().equals("ok", ignoreCase = true)
                    if (!isOk) {
                        val sample = integrityLines.take(MAX_INTEGRITY_ERROR_LINES).joinToString(" | ")
                        val suffix = if (integrityLines.size > MAX_INTEGRITY_ERROR_LINES) {
                            " ...（共 ${integrityLines.size} 条）"
                        } else {
                            ""
                        }
                        errors += "integrity_check 失败：$sample$suffix"
                    }
                }
                CheckOutcome.QueryFailed -> Unit
            }

            // 4. 最低行数门禁（表名白名单校验 + 双引号标识符 + 逐表独立捕获）
            for ((table, minRows) in goldenCheck.minTableRows) {
                if (!SAFE_IDENTIFIER.matches(table) || table !in ALLOWED_PACK_TABLES) {
                    errors += "非法表名：$table"
                    continue
                }
                if (!SqliteReadOnlyUtils.hasTable(db, table)) {
                    errors += "缺少必需表：$table"
                    continue
                }
                when (
                    val actualOutcome = runSqliteCheck(errors, "统计表 $table 行数失败") {
                        querySingleString(db, "SELECT COUNT(*) FROM \"$table\"")?.toIntOrNull()
                    }
                ) {
                    is CheckOutcome.Ok -> {
                        val actual = actualOutcome.value
                        if (actual == null || actual < minRows) {
                            errors += "表 $table 行数不足：实际 $actual < 最低 $minRows"
                        }
                    }
                    CheckOutcome.QueryFailed -> Unit
                }
            }

            // 5. Golden 探针 ID 存在性（独立捕获，不因前序缺表被跳过）
            if (goldenCheck.requiredProbeIds.isNotEmpty()) {
                if (!SqliteReadOnlyUtils.hasTable(db, probeTable)) {
                    errors += "缺少 Golden 探针表：$probeTable"
                } else {
                    for (probeId in goldenCheck.requiredProbeIds) {
                        when (
                            val hitOutcome = runSqliteCheck(errors, "Golden 探针查询失败（$probeTable.$probeColumn=$probeId）") {
                                db.rawQuery(
                                    "SELECT 1 FROM \"$probeTable\" WHERE \"$probeColumn\" = ? LIMIT 1",
                                    arrayOf(probeId)
                                ).use { it.moveToFirst() }
                            }
                        ) {
                            is CheckOutcome.Ok -> {
                                if (!hitOutcome.value) {
                                    errors += "缺少 Golden 探针：$probeTable.$probeColumn = $probeId"
                                }
                            }
                            CheckOutcome.QueryFailed -> Unit
                        }
                    }
                }
            }
        } catch (e: SQLiteException) {
            errors += "只读库打开或校验异常：${e.message}"
        } finally {
            try {
                db?.close()
            } catch (_: SQLiteException) {
                // ignore close error on validation teardown
            }
        }

        return GoldenValidationResult(isValid = errors.isEmpty(), errors = errors)
    }

    private inline fun <T> runSqliteCheck(
        errors: MutableList<String>,
        errorPrefix: String,
        block: () -> T
    ): CheckOutcome<T> {
        return try {
            CheckOutcome.Ok(block())
        } catch (e: SQLiteException) {
            errors += "$errorPrefix：${e.message}"
            CheckOutcome.QueryFailed
        }
    }

    private fun querySingleString(db: SQLiteDatabase, sql: String): String? {
        return db.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun queryAllFirstColumnStrings(db: SQLiteDatabase, sql: String): List<String> {
        val lines = ArrayList<String>()
        db.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                lines += c.getString(0).orEmpty()
            }
        }
        return lines
    }
}
