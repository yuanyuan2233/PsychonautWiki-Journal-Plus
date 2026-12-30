package com.isaakhanimann.journal.ui.rescue

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonWriter
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.OutputStreamWriter
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class RescueStatusFeedback(
    @StringRes val messageRes: Int,
    val formatArgs: List<Any> = emptyList(),
    val isError: Boolean = false
)

data class RescueUiState(
    val isExporting: Boolean = false,
    val statusFeedback: RescueStatusFeedback? = null
)

/**
 * 零 Room 依赖的故障救援视图模型（严禁引入 AppDatabase 或任何 DAO）：
 * - 绑定 viewModelScope，配置变更/旋转屏幕不会中断导出任务；
 * - 校验 bakFilePath 必须落在私有备份目录或数据库目录内，防止任意路径读取；
 * - 导出原始库时自动打包伴随 -wal/-shm（ZIP），抢救 JSON 采用 JsonWriter 流式写入与 Base64 BLOB 保留。
 */
class RescueViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(RescueUiState())
    val uiState: StateFlow<RescueUiState> = _uiState.asStateFlow()

    fun resolveSafeSourceFile(bakFilePath: String?): File? {
        val context = getApplication<Application>()
        val backupDirCanonical = runCatching {
            File(context.filesDir, BACKUP_DIR_NAME).canonicalFile.toPath()
        }.getOrNull()
        val liveDbFile = context.getDatabasePath(LIVE_DB_NAME)
        val dbDirCanonical = runCatching {
            liveDbFile.parentFile?.canonicalFile?.toPath()
        }.getOrNull()

        val explicitCandidate = bakFilePath
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::File)
            ?.takeIf { candidate ->
                val canonical = runCatching { candidate.canonicalFile.toPath() }.getOrNull() ?: return@takeIf false
                val inBackupDir = backupDirCanonical != null && canonical.startsWith(backupDirCanonical)
                val inDbDir = dbDirCanonical != null && canonical.startsWith(dbDirCanonical)
                (inBackupDir || inDbDir) && candidate.isFile && candidate.length() > 0L
            }

        return explicitCandidate ?: liveDbFile.takeIf { it.isFile && it.length() > 0L }
    }

    fun hasCompanionWal(sourceFile: File?): Boolean {
        if (sourceFile == null) return false
        val walFile = File("${sourceFile.absolutePath}-wal")
        return walFile.isFile && walFile.length() > 0L
    }

    fun exportRawSnapshot(uri: Uri, bakFilePath: String?) {
        val source = resolveSafeSourceFile(bakFilePath) ?: return
        if (_uiState.value.isExporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, statusFeedback = null) }
            try {
                val feedback = withContext(Dispatchers.IO) {
                    exportRawSnapshotInternal(source, uri)
                }
                _uiState.update { it.copy(statusFeedback = feedback) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "exportRawSnapshot failed", e)
                _uiState.update {
                    it.copy(
                        statusFeedback = RescueStatusFeedback(
                            messageRes = R.string.rescue_export_bak_failed,
                            isError = true
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(isExporting = false) }
            }
        }
    }

    fun salvageTablesToJson(uri: Uri, bakFilePath: String?) {
        val source = resolveSafeSourceFile(bakFilePath) ?: return
        if (_uiState.value.isExporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, statusFeedback = null) }
            try {
                val feedback = withContext(Dispatchers.IO) {
                    salvageTablesToJsonInternal(source, uri)
                }
                _uiState.update { it.copy(statusFeedback = feedback) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "salvageTablesToJson failed", e)
                _uiState.update {
                    it.copy(
                        statusFeedback = RescueStatusFeedback(
                            messageRes = R.string.rescue_salvage_json_failed,
                            isError = true
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(isExporting = false) }
            }
        }
    }

    private fun exportRawSnapshotInternal(source: File, uri: Uri): RescueStatusFeedback {
        val context = getApplication<Application>()
        val walFile = File("${source.absolutePath}-wal").takeIf { it.isFile && it.length() > 0L }
        val shmFile = File("${source.absolutePath}-shm").takeIf { it.isFile && it.length() > 0L }

        return if (walFile != null || shmFile != null) {
            val filesToZip = listOfNotNull(source, walFile, shmFile)
            var totalBytes = 0L
            context.contentResolver.openOutputStream(uri)?.use { os ->
                ZipOutputStream(BufferedOutputStream(os)).use { zos ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    for (file in filesToZip) {
                        zos.putNextEntry(ZipEntry(file.name))
                        BufferedInputStream(FileInputStream(file)).use { bis ->
                            while (true) {
                                val read = bis.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                                totalBytes += read
                            }
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                }
            } ?: error("Output stream unavailable")
            RescueStatusFeedback(
                messageRes = R.string.rescue_export_zip_success,
                formatArgs = listOf(totalBytes / 1024L),
                isError = false
            )
        } else {
            context.contentResolver.openOutputStream(uri)?.use { fos ->
                BufferedInputStream(FileInputStream(source)).use { bis ->
                    bis.copyTo(fos)
                }
            } ?: error("Output stream unavailable")
            RescueStatusFeedback(
                messageRes = R.string.rescue_export_bak_success,
                formatArgs = listOf(source.length() / 1024L),
                isError = false
            )
        }
    }

    private fun salvageTablesToJsonInternal(source: File, uri: Uri): RescueStatusFeedback {
        val context = getApplication<Application>()
        var stagingDir: File? = null
        var db: SQLiteDatabase? = null
        try {
            val walFile = File("${source.absolutePath}-wal").takeIf { it.isFile && it.length() > 0L }
            val shmFile = File("${source.absolutePath}-shm").takeIf { it.isFile && it.length() > 0L }
            val dbToOpen: File = if (walFile != null) {
                val tmpDir = File(context.cacheDir, "rescue_ro_${System.currentTimeMillis()}").apply { mkdirs() }
                stagingDir = tmpDir
                val copiedDb = File(tmpDir, source.name)
                source.copyTo(copiedDb, overwrite = true)
                walFile.copyTo(File(tmpDir, walFile.name), overwrite = true)
                shmFile?.copyTo(File(tmpDir, shmFile.name), overwrite = true)
                copiedDb
            } else {
                source
            }

            db = SQLiteDatabase.openDatabase(
                dbToOpen.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )

            var rescuedRows = 0
            val tableErrors = LinkedHashMap<String, String>()
            val base64Encoder = Base64.getEncoder()

            context.contentResolver.openOutputStream(uri)?.use { fos ->
                JsonWriter(BufferedWriter(OutputStreamWriter(fos, Charsets.UTF_8))).use { writer ->
                    writer.setIndent("  ")
                    writer.beginObject()
                    for (table in CANDIDATE_TABLES) {
                        val exists = db.rawQuery(
                            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                            arrayOf(table)
                        ).use { it.moveToFirst() }
                        if (!exists) continue

                        writer.name(table)
                        writer.beginArray()
                        try {
                            db.rawQuery("SELECT * FROM \"$table\"", null).use { cursor ->
                                val writeStats = writeCursorRowsWithStats(
                                    cursor = cursor,
                                    writer = writer,
                                    base64Encoder = base64Encoder
                                )
                                rescuedRows += writeStats.writtenRows
                                writeStats.firstErrorName?.let { errName ->
                                    tableErrors[table] = errName
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Salvage failed on table $table", e)
                            tableErrors[table] = e::class.java.simpleName
                        }
                        writer.endArray()
                    }
                    if (tableErrors.isNotEmpty()) {
                        writer.name("_salvageErrors")
                        writer.beginObject()
                        for ((table, errType) in tableErrors) {
                            writer.name(table).value(errType)
                        }
                        writer.endObject()
                    }
                    writer.endObject()
                    writer.flush()
                }
            } ?: error("Output stream unavailable")

            return if (tableErrors.isEmpty()) {
                RescueStatusFeedback(
                    messageRes = R.string.rescue_salvage_json_success,
                    formatArgs = listOf(rescuedRows),
                    isError = false
                )
            } else {
                RescueStatusFeedback(
                    messageRes = R.string.rescue_salvage_json_partial,
                    formatArgs = listOf(rescuedRows, tableErrors.size),
                    isError = true
                )
            }
        } finally {
            runCatching { db?.close() }
            runCatching { stagingDir?.deleteRecursively() }
        }
    }

    companion object {
        private const val TAG = "RescueViewModel"
        private const val BACKUP_DIR_NAME = "db_migration_backups"
        private const val LIVE_DB_NAME = "experiences_db"

        internal interface SalvageRowReader {
            val columnNames: Array<String>
            fun moveToNext(): Boolean
            fun readColumnValue(index: Int, base64Encoder: Base64.Encoder): Any?
        }

        internal interface SalvageJsonSink {
            fun beginObject()
            fun endObject()
            fun name(name: String)
            fun nullValue()
            fun value(value: Long)
            fun value(value: Double)
            fun value(value: String)
        }

        private class CursorRowReader(private val cursor: Cursor) : SalvageRowReader {
            override val columnNames: Array<String> = cursor.columnNames
            override fun moveToNext(): Boolean = cursor.moveToNext()
            override fun readColumnValue(index: Int, base64Encoder: Base64.Encoder): Any? =
                when (cursor.getType(index)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index).takeIf { it.isFinite() }
                    Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                    Cursor.FIELD_TYPE_BLOB -> "base64:${base64Encoder.encodeToString(cursor.getBlob(index))}"
                    else -> null
                }
        }

        private class AndroidJsonWriterSink(private val writer: JsonWriter) : SalvageJsonSink {
            override fun beginObject() { writer.beginObject() }
            override fun endObject() { writer.endObject() }
            override fun name(name: String) { writer.name(name) }
            override fun nullValue() { writer.nullValue() }
            override fun value(value: Long) { writer.value(value) }
            override fun value(value: Double) { writer.value(value) }
            override fun value(value: String) { writer.value(value) }
        }

        internal data class SalvageWriteStats(
            val writtenRows: Int,
            val failedRows: Int,
            val firstErrorName: String?
        )

        /**
         * 先将单行全部列值完整读入内存后再写入 JsonWriter，
         * 确保读列抛异常（如 SQLiteDatabaseCorruptException / SQLiteBlobTooBigException）时
         * 不会留下半开对象导致外层 writer.endArray() 崩溃，同时单行跳过损坏记录以继续抢救后续行。
         */
        internal fun writeCursorRowsWithStats(
            cursor: Cursor,
            writer: JsonWriter,
            base64Encoder: Base64.Encoder = Base64.getEncoder()
        ): SalvageWriteStats = writeRowsWithStats(
            reader = CursorRowReader(cursor),
            sink = AndroidJsonWriterSink(writer),
            base64Encoder = base64Encoder
        )

        internal fun writeCursorRowsSafely(
            cursor: Cursor,
            writer: JsonWriter,
            base64Encoder: Base64.Encoder = Base64.getEncoder()
        ): Int = writeRowsSafely(
            reader = CursorRowReader(cursor),
            sink = AndroidJsonWriterSink(writer),
            base64Encoder = base64Encoder
        )

        internal fun writeRowsWithStats(
            reader: SalvageRowReader,
            sink: SalvageJsonSink,
            base64Encoder: Base64.Encoder = Base64.getEncoder()
        ): SalvageWriteStats {
            val cols = reader.columnNames
            var writtenRows = 0
            var failedRows = 0
            var firstErrorName: String? = null
            while (true) {
                val hasNext = try {
                    reader.moveToNext()
                } catch (e: Exception) {
                    failedRows++
                    if (firstErrorName == null) firstErrorName = e::class.java.simpleName
                    break
                }
                if (!hasNext) break

                val rowValues = ArrayList<Pair<String, Any?>>(cols.size)
                var rowReadFailed = false
                for (i in cols.indices) {
                    try {
                        rowValues += cols[i] to reader.readColumnValue(i, base64Encoder)
                    } catch (e: Exception) {
                        failedRows++
                        if (firstErrorName == null) firstErrorName = e::class.java.simpleName
                        rowReadFailed = true
                        break
                    }
                }
                if (rowReadFailed) continue

                sink.beginObject()
                for ((colName, value) in rowValues) {
                    sink.name(colName)
                    when (value) {
                        null -> sink.nullValue()
                        is Long -> sink.value(value)
                        is Double -> sink.value(value)
                        is String -> sink.value(value)
                        else -> sink.nullValue()
                    }
                }
                sink.endObject()
                writtenRows++
            }
            return SalvageWriteStats(
                writtenRows = writtenRows,
                failedRows = failedRows,
                firstErrorName = firstErrorName
            )
        }

        internal fun writeRowsSafely(
            reader: SalvageRowReader,
            sink: SalvageJsonSink,
            base64Encoder: Base64.Encoder = Base64.getEncoder()
        ): Int {
            val cols = reader.columnNames
            var writtenRows = 0
            while (reader.moveToNext()) {
                val rowValues = ArrayList<Pair<String, Any?>>(cols.size)
                for (i in cols.indices) {
                    rowValues += cols[i] to reader.readColumnValue(i, base64Encoder)
                }
                sink.beginObject()
                for ((colName, value) in rowValues) {
                    sink.name(colName)
                    when (value) {
                        null -> sink.nullValue()
                        is Long -> sink.value(value)
                        is Double -> sink.value(value)
                        is String -> sink.value(value)
                        else -> sink.nullValue()
                    }
                }
                sink.endObject()
                writtenRows++
            }
            return writtenRows
        }

        // 包含全部个人业务与临床记忆表，严守隐私隔离红线排除 AnonymousContributionOutbox
        internal val CANDIDATE_TABLES = listOf(
            "Experience",
            "Ingestion",
            "CustomUnit",
            "CustomSubstance",
            "SubstanceCompanion",
            "ShulginRating",
            "TimedNote",
            "MedicationSchedule",
            "RoutineOccurrence",
            "UserProfile",
            "InventoryBatch",
            "InventoryTransaction",
            "InventoryReplenishmentPolicy",
            "MemoryStateTransition",
            "SavedPharmacy",
            "PrescriptionRecord"
        )
    }
}
