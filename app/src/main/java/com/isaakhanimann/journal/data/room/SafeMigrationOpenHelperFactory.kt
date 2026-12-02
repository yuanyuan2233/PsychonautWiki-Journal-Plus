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

/**
 * S2.1 底层 OpenHelper 拦截式 WAL 一致性快照与故障上报包装器：
 * - 无论前台 Activity、闹钟广播、开机广播还是 WorkManager 谁最先触发 Room 打开数据库，
 *   均在进程级单锁内先检测旧库 user_version < TARGET_VERSION；
 * - 若需升级，先执行原生 PRAGMA wal_checkpoint(TRUNCATE) 再拷贝一致性 .bak 快照（空间不足记日志不阻断）；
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
            if (!snapshotChecked && !dbName.isNullOrBlank()) {
                bakPath = maybeCreatePreMigrationSnapshot(dbName)
                lastCreatedBakPath = bakPath
                snapshotChecked = true
            }
            return try {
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
        return try {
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

            // 触发 WAL 截断检查点，确保主库文件自包含最新事务
            nativeDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                c.moveToFirst()
            }
            nativeDb.close()
            nativeDb = null

            val backupDir = File(appContext.filesDir, "db_migration_backups").apply { mkdirs() }
            val requiredSpace = (dbFile.length() * 2L).coerceAtLeast(1024L * 1024L)
            if (backupDir.usableSpace < requiredSpace) {
                Log.w(TAG, "Insufficient disk space for pre-migration .bak snapshot; proceeding without backup")
                return null
            }

            val bakFile = File(backupDir, "${dbName}_v${currentVersion}_before_v${targetVersion}.bak")
            val tmpFile = File(backupDir, "${bakFile.name}.tmp")
            FileInputStream(dbFile).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            if (bakFile.exists()) bakFile.delete()
            if (!tmpFile.renameTo(bakFile)) {
                tmpFile.copyTo(bakFile, overwrite = true)
                tmpFile.delete()
            }
            Log.i(TAG, "Created pre-migration WAL snapshot: ${bakFile.absolutePath}")
            bakFile.absolutePath
        } catch (e: Throwable) {
            Log.w(TAG, "Pre-migration .bak snapshot skipped due to error: ${e.message}")
            null
        } finally {
            runCatching { nativeDb?.close() }
        }
    }

    companion object {
        private const val TAG = "SafeMigrationOpenHelper"
        private const val CURRENT_DB_VERSION = 12
        private val processOpenLock = Any()

        @Volatile
        private var snapshotChecked: Boolean = false

        @Volatile
        private var lastCreatedBakPath: String? = null
    }
}
