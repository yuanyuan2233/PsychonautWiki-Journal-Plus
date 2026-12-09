package com.isaakhanimann.journal.data.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * S2.1 底层 OpenHelper 拦截式 WAL 一致性快照与故障上报包装器：
 * - 无论前台 Activity、闹钟广播、开机广播还是 WorkManager 谁最先触发 Room 打开数据库，
 *   均在进程级单锁内先检测旧库 user_version < TARGET_VERSION；
 * - 若需升级，先执行原生 PRAGMA wal_checkpoint(TRUNCATE) 并校验 busy==0 && log==checkpointed，
 *   随后原子替换写入一致性 .bak 快照（最多保留最近 3 份，并清理残留 .tmp）；
 * - 若迁移或打开失败，上报 [DatabaseOpenStateHolder.reportFailed] 以便前台切换零 Room 救援页、后台静默退出。
 */
class SafeMigrationOpenHelperFactory(
    private val appContext: Context,
    private val openStateHolder: DatabaseOpenStateHolder,
    private val targetVersion: Int = CURRENT_DB_VERSION,
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val inner = delegate.create(configuration)
        val dbName = configuration.name
        return object : SupportSQLiteOpenHelper by inner {
            override val writableDatabase: SupportSQLiteDatabase
                get() = openGuarded(dbName) { inner.writableDatabase }

            override val readableDatabase: SupportSQLiteDatabase
                get() = openGuarded(dbName) { inner.readableDatabase }
        }
    }

    private fun openGuarded(
        dbName: String?,
        opener: () -> SupportSQLiteDatabase
    ): SupportSQLiteDatabase {
        synchronized(processOpenLock) {
            var bakPath: String? = lastCreatedBakPath
            return try {
                if (!snapshotChecked && !dbName.isNullOrBlank()) {
                    bakPath = maybeCreatePreMigrationSnapshot(dbName)
                    lastCreatedBakPath = bakPath
                    snapshotChecked = true
                }
                val db = opener()
                openStateHolder.reportHealthy()
                db
            } catch (t: Throwable) {
                Log.e(TAG, "Database open/migration failed: ${t.message}", t)
                openStateHolder.reportFailed(
                    reason = t.message ?: t::class.java.simpleName,
                    bakFilePath = bakPath
                )
                throw t
            }
        }
    }

    private fun maybeCreatePreMigrationSnapshot(dbName: String): String? {
        val dbFile = appContext.getDatabasePath(dbName)
        if (!dbFile.isFile || dbFile.length() == 0L) return null

        var nativeDb: SQLiteDatabase? = null
        var tmpFile: File? = null
        try {
            nativeDb = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE
            )
            val currentVersion = nativeDb.rawQuery("PRAGMA user_version", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            if (currentVersion <= 0 || currentVersion >= targetVersion) {
                return null
            }

            // 触发 WAL 截断检查点并严格校验 busy == 0 且 log == checkpointed
            var checkpointClean = false
            for (attempt in 1..MAX_CHECKPOINT_ATTEMPTS) {
                var busy = 1
                var logFrames = -1
                var checkpointed = -1
                nativeDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                    if (c.moveToFirst()) {
                        busy = c.getInt(0)
                        logFrames = c.getInt(1)
                        checkpointed = c.getInt(2)
                    }
                }
                if (busy == 0 && (logFrames <= 0 || logFrames == checkpointed)) {
                    checkpointClean = true
                    break
                }
                Log.w(
                    TAG,
                    "WAL checkpoint attempt $attempt/$MAX_CHECKPOINT_ATTEMPTS incomplete: " +
                        "busy=$busy, log=$logFrames, checkpointed=$checkpointed"
                )
                if (attempt < MAX_CHECKPOINT_ATTEMPTS) {
                    Thread.sleep(50L)
                }
            }
            if (!checkpointClean) {
                Log.w(TAG, "WAL checkpoint(TRUNCATE) busy or incomplete; skipping pre-migration .bak snapshot so Room can migrate normally")
                return null
            }

            nativeDb.close()
            nativeDb = null

            val backupDir = File(appContext.filesDir, BACKUP_DIR_NAME).apply { mkdirs() }
            cleanupStaleTempFiles(backupDir)

            val requiredSpace = (dbFile.length() * 2L).coerceAtLeast(1024L * 1024L)
            if (backupDir.usableSpace < requiredSpace) {
                Log.w(TAG, "Insufficient disk space for pre-migration .bak snapshot; proceeding without backup")
                return null
            }

            val timestamp = System.currentTimeMillis()
            val bakFile = File(backupDir, "${dbName}_v${currentVersion}_before_v${targetVersion}_$timestamp.bak")
            val stagingTmp = File(backupDir, "${bakFile.name}.tmp")
            tmpFile = stagingTmp

            FileInputStream(dbFile).use { input ->
                FileOutputStream(stagingTmp).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            atomicReplace(stagingTmp, bakFile)
            tmpFile = null

            pruneOldBackups(backupDir, MAX_RETAINED_BACKUPS)
            Log.i(TAG, "Created pre-migration WAL snapshot: ${bakFile.absolutePath}")
            return bakFile.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "Pre-migration .bak snapshot skipped due to non-fatal error: ${e.message}", e)
            return null
        } finally {
            runCatching { nativeDb?.close() }
            runCatching { tmpFile?.delete() }
        }
    }

    private fun atomicReplace(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun cleanupStaleTempFiles(backupDir: File) {
        backupDir.listFiles()?.filter { it.isFile && it.name.endsWith(".tmp") }?.forEach {
            runCatching { it.delete() }
        }
    }

    private fun pruneOldBackups(backupDir: File, maxRetained: Int) {
        val backups = backupDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".bak") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        if (backups.size > maxRetained) {
            backups.drop(maxRetained).forEach { old ->
                runCatching { old.delete() }
            }
        }
    }

    companion object {
        private const val TAG = "SafeMigrationOpenHelper"
        private const val BACKUP_DIR_NAME = "db_migration_backups"
        private const val CURRENT_DB_VERSION = 13
        private const val MAX_CHECKPOINT_ATTEMPTS = 3
        private const val MAX_RETAINED_BACKUPS = 3
        private val processOpenLock = Any()

        @Volatile
        private var snapshotChecked: Boolean = false

        @Volatile
        private var lastCreatedBakPath: String? = null
    }
}
