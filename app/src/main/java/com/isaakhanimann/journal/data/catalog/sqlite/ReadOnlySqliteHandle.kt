package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * 线程安全的只读 SQLite 连接持有器（严格 OPEN_READONLY）：
 * - 查询期持有读锁（支持多线程并发 rawQuery）；
 * - 路径或文件元数据（inode/修改时间/长度）变更及 close() 持有写锁，确保全部在途查询退出后才关闭旧 SQLiteDatabase；
 * - 统一捕获 SQLiteException 并通过回调暴露诊断信息，防止坏库/缺表异常击穿调用方。
 */
internal class ReadOnlySqliteHandle(
    private val onWarning: (String) -> Unit = {}
) : Closeable {

    private data class FileStamp(
        val lastModifiedMillis: Long,
        val length: Long,
        val fileKeySignature: String?
    )

    private val rwLock = ReentrantReadWriteLock()
    private var cachedPath: String? = null
    private var cachedStamp: FileStamp? = null
    private var cachedDb: SQLiteDatabase? = null

    fun <T> withDatabase(file: File?, block: (SQLiteDatabase) -> T): T? {
        if (file == null || !file.isFile || file.length() == 0L) return null
        val targetPath = file.absolutePath
        val targetStamp = readFileStamp(file)

        val readLock = rwLock.readLock()
        val writeLock = rwLock.writeLock()

        readLock.lock()
        val fastDb = cachedDb
        if (fastDb != null && fastDb.isOpen && cachedPath == targetPath && cachedStamp == targetStamp) {
            return try {
                block(fastDb)
            } catch (e: SQLiteException) {
                onWarning("Read-only SQLite query error ($targetPath): ${e.message}")
                null
            } finally {
                readLock.unlock()
            }
        }
        readLock.unlock()

        // 写锁下切换或打开连接，再标准降级为读锁执行查询
        writeLock.lock()
        var downgradedToRead = false
        try {
            val refreshedStamp = readFileStamp(file)
            val current = cachedDb
            val dbToUse = if (current != null && current.isOpen && cachedPath == targetPath && cachedStamp == refreshedStamp) {
                current
            } else {
                closeQuietly(current)
                cachedDb = null
                cachedPath = null
                cachedStamp = null
                val opened = try {
                    SQLiteDatabase.openDatabase(targetPath, null, SQLiteDatabase.OPEN_READONLY)
                } catch (e: SQLiteException) {
                    onWarning("Failed to open read-only SQLite database ($targetPath): ${e.message}")
                    return null
                }
                cachedPath = targetPath
                cachedStamp = refreshedStamp
                cachedDb = opened
                opened
            }
            readLock.lock()
            downgradedToRead = true
            writeLock.unlock()
            return try {
                block(dbToUse)
            } catch (e: SQLiteException) {
                onWarning("Read-only SQLite query error ($targetPath): ${e.message}")
                null
            }
        } finally {
            if (downgradedToRead) {
                readLock.unlock()
            } else {
                writeLock.unlock()
            }
        }
    }

    override fun close() {
        val writeLock = rwLock.writeLock()
        writeLock.lock()
        try {
            closeQuietly(cachedDb)
            cachedDb = null
            cachedPath = null
            cachedStamp = null
        } finally {
            writeLock.unlock()
        }
    }

    private fun readFileStamp(file: File): FileStamp {
        val fileKeySig = runCatching {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey()?.toString()
        }.getOrNull()
        return FileStamp(
            lastModifiedMillis = file.lastModified(),
            length = file.length(),
            fileKeySignature = fileKeySig
        )
    }

    private fun closeQuietly(db: SQLiteDatabase?) {
        if (db == null) return
        try {
            if (db.isOpen) {
                db.close()
            }
        } catch (e: SQLiteException) {
            onWarning("Error closing read-only SQLite database: ${e.message}")
        }
    }
}

/**
 * 多只读分片库连接池（供多库叠读与多城市药房缓存统一复用，具备读写锁防 Use-After-Close 与过期句柄自动回收）。
 */
internal class ReadOnlySqlitePool(
    private val onWarning: (String) -> Unit = {}
) : Closeable {

    private val mapLock = Any()
    private val handles = LinkedHashMap<String, ReadOnlySqliteHandle>()
    private var retainedPaths: Set<String>? = null

    fun <T> withDatabase(file: File?, block: (SQLiteDatabase) -> T): T? {
        if (file == null || !file.isFile || file.length() == 0L) return null
        val path = file.absolutePath
        val pooledHandle = synchronized(mapLock) {
            val active = retainedPaths
            if (active != null && path !in active) {
                null
            } else {
                handles.getOrPut(path) { ReadOnlySqliteHandle(onWarning) }
            }
        }
        if (pooledHandle != null) {
            return pooledHandle.withDatabase(file, block)
        }
        // Concurrently retired file path: use an ephemeral handle so in-flight queries finish
        // without re-inserting an orphaned entry into the pool.
        val ephemeral = ReadOnlySqliteHandle(onWarning)
        return try {
            ephemeral.withDatabase(file, block)
        } finally {
            ephemeral.close()
        }
    }

    /**
     * 清理不在当前活跃集合内的旧路径句柄，避免切换分片包版本后泄漏文件描述符。
     * 返回被淘汰的路径集合，供上层同步清理关联元数据缓存。
     */
    fun retainActiveFiles(activeFiles: List<File>): Set<String> {
        val (evictedPaths, toClose) = retainActiveFilesDeferredClose(activeFiles)
        toClose.forEach { it.close() }
        return evictedPaths
    }

    /**
     * 在连接池锁内更新活跃路径集合并摘除过期句柄，将耗时关闭动作延迟到外部锁释放后执行，
     * 便于上层在同步块内原子完成「解析最新活跃文件 -> 更新连接池 -> 清理表结构缓存」防止反向驱逐。
     */
    fun retainActiveFilesDeferredClose(activeFiles: List<File>): Pair<Set<String>, List<ReadOnlySqliteHandle>> {
        val activePaths = activeFiles.mapTo(HashSet(activeFiles.size)) { it.absolutePath }
        val toClose = ArrayList<ReadOnlySqliteHandle>()
        val evictedPaths = LinkedHashSet<String>()
        synchronized(mapLock) {
            retainedPaths = activePaths
            val iter = handles.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in activePaths) {
                    evictedPaths += entry.key
                    toClose += entry.value
                    iter.remove()
                }
            }
        }
        return evictedPaths to toClose
    }

    internal fun activeHandleCount(): Int = synchronized(mapLock) { handles.size }

    override fun close() {
        val all = synchronized(mapLock) {
            val copy = handles.values.toList()
            handles.clear()
            retainedPaths = null
            copy
        }
        all.forEach { it.close() }
    }
}

internal object SqliteReadOnlyUtils {
    /** 远低于 SQLite 默认 999 绑定参数上限，留足其余 WHERE 参数余量 */
    const val IN_CLAUSE_BATCH_SIZE = 500

    /**
     * 转义 SQLite LIKE 通配符（\、%、_），配合 `LIKE ? ESCAPE '\'` 使用。
     */
    fun escapeLikePattern(raw: String): String {
        val sb = StringBuilder(raw.length + 8)
        for (ch in raw) {
            when (ch) {
                '\\', '%', '_' -> {
                    sb.append('\\')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun hasTable(db: SQLiteDatabase, tableName: String): Boolean {
        return db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            arrayOf(tableName)
        ).use { it.moveToFirst() }
    }
}
