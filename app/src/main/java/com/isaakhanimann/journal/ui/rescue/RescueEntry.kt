package com.isaakhanimann.journal.ui.rescue

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/**
 * 零 Room 依赖的数据库故障独立救援页（严禁注入 AppDatabase 或任何 DAO）：
 * - 支持直接 SAF 导出迁移前 .bak 原始快照文件（或原库文件）；
 * - 支持绕开 Room 使用原生 SQLiteDatabase.OPEN_READONLY 紧急抢救核心业务表为可读 JSON；
 * - 支持重试重新打开数据库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RescueEntry(
    reason: String,
    bakFilePath: String?,
    onRetryOpen: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    val sourceFile = remember(bakFilePath, context) {
        val explicitBak = bakFilePath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
        explicitBak ?: context.getDatabasePath("experiences_db").takeIf { it.isFile && it.length() > 0L }
    }

    val exportBakLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null && sourceFile != null) {
            scope.launch {
                isExporting = true
                statusMessage = copyRawFileToUri(context, sourceFile, uri)
                isExporting = false
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null && sourceFile != null) {
            scope.launch {
                isExporting = true
                statusMessage = salvageSqliteTablesToJsonUri(context, sourceFile, uri)
                isExporting = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rescue_title)) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.rescue_desc),
                style = MaterialTheme.typography.bodyMedium
            )

            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (sourceFile != null) {
                        Text(
                            text = "${sourceFile.name} (${sourceFile.length() / 1024L} KB)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = { exportBakLauncher.launch("journal_rescue_snapshot.bak") },
                enabled = sourceFile != null && !isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_export_bak_btn))
            }

            FilledTonalButton(
                onClick = { exportJsonLauncher.launch("journal_salvage_dump.json") },
                enabled = sourceFile != null && !isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_salvage_json_btn))
            }

            OutlinedButton(
                onClick = onRetryOpen,
                enabled = !isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_retry_btn))
            }

            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

private suspend fun copyRawFileToUri(context: Context, source: File, uri: Uri): String =
    withContext(Dispatchers.IO) {
        runCatching {
            FileInputStream(source).use { fis ->
                context.contentResolver.openOutputStream(uri)?.use { fos ->
                    fis.copyTo(fos)
                } ?: error("无法打开导出目标流")
            }
            "已导出原始数据库快照（${source.length() / 1024L} KB）"
        }.getOrElse { "导出快照失败：${it.message}" }
    }

private suspend fun salvageSqliteTablesToJsonUri(context: Context, dbFile: File, uri: Uri): String =
    withContext(Dispatchers.IO) {
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val root = JSONObject()
            val candidateTables = listOf(
                "Experience",
                "Ingestion",
                "CustomUnit",
                "CustomSubstance",
                "MedicationSchedule",
                "RoutineOccurrence",
                "InventoryBatch",
                "InventoryTransaction",
                "InventoryReplenishmentPolicy"
            )
            var rescuedRows = 0
            for (table in candidateTables) {
                val exists = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                    arrayOf(table)
                ).use { it.moveToFirst() }
                if (!exists) continue

                val arr = JSONArray()
                runCatching {
                    db.rawQuery("SELECT * FROM $table", null).use { cursor ->
                        val cols = cursor.columnNames
                        while (cursor.moveToNext()) {
                            val row = JSONObject()
                            for (i in cols.indices) {
                                when (cursor.getType(i)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> row.put(cols[i], JSONObject.NULL)
                                    android.database.Cursor.FIELD_TYPE_INTEGER -> row.put(cols[i], cursor.getLong(i))
                                    android.database.Cursor.FIELD_TYPE_FLOAT -> row.put(cols[i], cursor.getDouble(i))
                                    android.database.Cursor.FIELD_TYPE_STRING -> row.put(cols[i], cursor.getString(i))
                                    android.database.Cursor.FIELD_TYPE_BLOB -> row.put(cols[i], "<blob>")
                                }
                            }
                            arr.put(row)
                            rescuedRows++
                        }
                    }
                }
                root.put(table, arr)
            }
            context.contentResolver.openOutputStream(uri)?.use { fos ->
                fos.write(root.toString(2).toByteArray(Charsets.UTF_8))
            } ?: error("无法写入抢救 JSON 文件")
            "已通过原生只读模式抢救导出 $rescuedRows 条记录"
        } catch (e: Throwable) {
            "抢救 JSON 失败：${e.message ?: e::class.java.simpleName}"
        } finally {
            runCatching { db?.close() }
        }
    }
