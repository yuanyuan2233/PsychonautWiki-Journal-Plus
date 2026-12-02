package com.isaakhanimann.journal.data.datapack

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.isaakhanimann.journal.BuildConfig
import com.isaakhanimann.journal.data.catalog.sqlite.DataPackDescriptorDto
import com.isaakhanimann.journal.data.catalog.sqlite.GoldenCheckSpecDto
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestEnvelopeVerifier
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestValidationPolicy
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestVerifyResult
import com.isaakhanimann.journal.data.catalog.sqlite.PackPublicKeyRegistry
import com.isaakhanimann.journal.data.catalog.sqlite.SqliteGoldenPackValidator
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地优先只读分片包管理器真实实现（S2-MVP）：
 * - 冷启动自动验签并幂等释放内置兜底包（core-pharma-v2.db.gz 与 region-cn-shanghai-v2.db.gz）；
 * - 支持本地 SAF 导入 .db / .db.gz 分片包（user_version=2 + journal_mode=delete + integrity_check）；
 * - 按 PHARMA_OVERLAY → PHARMA_EXTENSION → CORE_PHARMA 优先级向 SqliteClinicalDrugCatalogReader 提供叠读路径；
 * - 纯离线模式开关开启时硬阻断一切远端拉取请求，本地内置与 SAF 导入始终可用。
 */
@Singleton
class DefaultDataPackManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val userPreferences: UserPreferences,
    private val endpointProvider: DataPackEndpointProvider
) : DataPackManager {

    private val syncMutex = Mutex()
    private val bootstrapLock = Any()

    @Volatile
    private var builtInBootstrapped = false

    private val activePacksLock = Any()
    private val activePackFiles = LinkedHashMap<String, ActivePackRecord>()

    private val _installedPacksFlow = MutableStateFlow<List<InstalledDataPackState>>(emptyList())

    override val isPureOfflineEnabledFlow: Flow<Boolean> = userPreferences.isPureOfflineModeEnabledFlow
    override val regionProfileFlow: Flow<RegionProfile> = userPreferences.regionProfileFlow
    override val installedPacksFlow: Flow<List<InstalledDataPackState>> = _installedPacksFlow.asStateFlow()

    private val rootDir: File
        get() = File(appContext.filesDir, ROOT_DIR_NAME).apply { mkdirs() }

    private data class ActivePackRecord(
        val packId: String,
        val packType: DataPackType,
        val displayName: String,
        val cityCode: String?,
        val version: Int,
        val dbFile: File,
        val isBuiltInFallback: Boolean,
        val updatedAtMillis: Long
    )

    override suspend fun setPureOfflineEnabled(enabled: Boolean) {
        userPreferences.savePureOfflineModeEnabled(enabled)
    }

    override suspend fun setRegionProfile(profile: RegionProfile) {
        userPreferences.saveRegionProfile(profile)
    }

    override suspend fun refreshManifest(): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
            return@withContext DataPackSyncResult.BlockedPureOffline
        }
        val profile = userPreferences.regionProfileFlow.first()
        val url = endpointProvider.getManifestUrl(profile)
        if (url.isBlank()) {
            return@withContext DataPackSyncResult.Success(
                synchronized(activePacksLock) { activePackFiles.keys.toList() }
            )
        }
        DataPackSyncResult.Failed("当前版本仅启用本地静态包与 SAF 导入，远端清单拉取尚未配置")
    }

    override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
            return@withContext DataPackSyncResult.BlockedPureOffline
        }
        val existing = synchronized(activePacksLock) { activePackFiles[packId] }
        if (existing != null && existing.dbFile.isFile) {
            return@withContext DataPackSyncResult.Success(listOf(packId))
        }
        DataPackSyncResult.Failed("未找到远端分片包：$packId（可通过本地导入加载 .db / .db.gz 包）")
    }

    override suspend fun importLocalPackFile(
        filePath: String,
        packTypeHint: DataPackType?
    ): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            val source = File(filePath)
            if (!source.isFile || source.length() == 0L) {
                return@withLock DataPackSyncResult.Failed("本地数据包文件不存在或为空")
            }

            val stagingDir = File(rootDir, "staging").apply { mkdirs() }
            val tempDb = File(stagingDir, "import_${System.currentTimeMillis()}.db.tmp")
            try {
                if (isGzipFile(source)) {
                    FileInputStream(source).use { fis ->
                        decompressGzipBounded(
                            input = fis,
                            outputFile = tempDb,
                            maxUncompressedBytes = MAX_IMPORT_UNCOMPRESSED_BYTES
                        )
                    }
                } else {
                    if (source.length() > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                        return@withLock DataPackSyncResult.Failed("本地数据包超出单包大小上限")
                    }
                    source.copyTo(tempDb, overwrite = true)
                }

                val meta = readPackMeta(tempDb)
                val resolvedType = parsePackType(meta["pack_type"])
                    ?: packTypeHint
                    ?: inferPackTypeFromSchema(tempDb)
                    ?: return@withLock DataPackSyncResult.Failed("无法识别数据包类型（缺少 pack_meta 或核心表）")

                val packId = meta["pack_id"]?.takeIf { it.isNotBlank() }
                    ?: source.nameWithoutExtension.removeSuffix(".db").ifBlank { "imported_${resolvedType.name.lowercase()}" }
                val cityCode = meta["city_code"]?.takeIf { it.isNotBlank() }
                val dataVersion = meta["data_version"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1

                val (probeTable, probeColumn) = probeTargetFor(resolvedType)
                val golden = SqliteGoldenPackValidator.validate(
                    dbFile = tempDb,
                    expectedUserVersion = EXPECTED_SCHEMA_VERSION,
                    probeTable = probeTable,
                    probeColumn = probeColumn,
                    goldenCheck = GoldenCheckSpecDto()
                )
                if (!golden.isValid) {
                    return@withLock DataPackSyncResult.Failed(
                        "数据包完整性校验失败：${golden.errors.joinToString("; ")}"
                    )
                }

                val targetDir = File(File(rootDir, "imported"), sanitizeSegment(packId)).apply { mkdirs() }
                val targetFile = File(targetDir, "v$dataVersion.db")
                atomicMove(tempDb, targetFile)

                val record = ActivePackRecord(
                    packId = packId,
                    packType = resolvedType,
                    displayName = buildDisplayName(packId, resolvedType, cityCode),
                    cityCode = cityCode,
                    version = dataVersion,
                    dbFile = targetFile,
                    isBuiltInFallback = false,
                    updatedAtMillis = System.currentTimeMillis()
                )
                synchronized(activePacksLock) {
                    activePackFiles[packId] = record
                }
                publishInstalledStates()
                DataPackSyncResult.Success(listOf(packId))
            } catch (e: Exception) {
                Log.w(TAG, "importLocalPackFile failed: ${e.message}", e)
                DataPackSyncResult.Failed("导入失败：${e.message ?: e::class.java.simpleName}")
            } finally {
                tempDb.delete()
            }
        }
    }

    override suspend fun removePack(packId: String): Boolean = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            val current = synchronized(activePacksLock) { activePackFiles[packId] } ?: return@withLock false
            if (current.isBuiltInFallback) {
                return@withLock false
            }
            val deleted = current.dbFile.delete()
            synchronized(activePacksLock) {
                activePackFiles.remove(packId)
            }
            // 删除覆盖包后重新检查内置兜底包
            builtInBootstrapped = false
            ensureBootstrappedSync()
            deleted
        }
    }

    override suspend fun getActivePackFilePath(packId: String): String? = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        synchronized(activePacksLock) {
            activePackFiles[packId]?.dbFile?.takeIf { it.isFile && it.length() > 0L }?.absolutePath
        }
    }

    override suspend fun getActivePharmaPackPaths(): List<String> = withContext(Dispatchers.IO) {
        getActivePharmaPackFilesSync().map { it.absolutePath }
    }

    /**
     * 供 [com.isaakhanimann.journal.data.catalog.sqlite.SqliteClinicalDrugCatalogReader] 同步回调使用。
     * 按高优先级覆盖低优先级返回：PHARMA_OVERLAY → PHARMA_EXTENSION → CORE_PHARMA。
     */
    fun getActivePharmaPackFilesSync(): List<File> {
        ensureBootstrappedSync()
        val records = synchronized(activePacksLock) { activePackFiles.values.toList() }
        val priority = mapOf(
            DataPackType.PHARMA_OVERLAY to 0,
            DataPackType.PHARMA_EXTENSION to 1,
            DataPackType.CORE_PHARMA to 2
        )
        return records
            .filter { it.packType in priority && it.dbFile.isFile && it.dbFile.length() > 0L }
            .sortedWith(compareBy<ActivePackRecord> { priority[it.packType] ?: 99 }.thenByDescending { it.version })
            .map { it.dbFile }
    }

    /**
     * 供 [com.isaakhanimann.journal.data.catalog.sqlite.SqliteRegionPharmacyReader] 按城市代码解析只读药房库。
     */
    fun getRegionPharmacyPackFileSync(cityCode: String): File? {
        ensureBootstrappedSync()
        val normalized = cityCode.trim().lowercase()
        val records = synchronized(activePacksLock) { activePackFiles.values.toList() }
        return records
            .filter {
                it.packType == DataPackType.REGION_PHARMACY &&
                    it.cityCode?.lowercase() == normalized &&
                    it.dbFile.isFile &&
                    it.dbFile.length() > 0L
            }
            .maxByOrNull { it.version }
            ?.dbFile
    }

    /**
     * 返回当前所有已激活城市药房包的城市代码列表。
     */
    fun listAvailableCityCodesSync(): List<String> {
        ensureBootstrappedSync()
        return synchronized(activePacksLock) {
            activePackFiles.values
                .filter { it.packType == DataPackType.REGION_PHARMACY && !it.cityCode.isNullOrBlank() && it.dbFile.isFile }
                .mapNotNull { it.cityCode }
                .distinct()
                .sorted()
        }
    }

    fun ensureBootstrappedSync() {
        if (builtInBootstrapped) return
        synchronized(bootstrapLock) {
            if (builtInBootstrapped) return
            try {
                bootstrapBuiltInAssets()
                scanImportedPacks()
                publishInstalledStates()
            } catch (e: Exception) {
                Log.e(TAG, "Built-in pharma packs bootstrap failed", e)
            } finally {
                builtInBootstrapped = true
            }
        }
    }

    private fun bootstrapBuiltInAssets() {
        val manifestText = appContext.assets.open(BUILT_IN_MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val verifier = ManifestEnvelopeVerifier(
            // APK 内置只读资产由构建产物提供，Demo 阶段允许随包 Demo 公钥验签
            keyLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = true),
            defaultPolicy = ManifestValidationPolicy(
                currentAppVersion = BuildConfig.VERSION_CODE,
                expectedPackSchemaVersion = EXPECTED_SCHEMA_VERSION,
                // 内置离线兜底包不因系统时钟异常或过保质期而被锁死
                enforceTimeWindow = false
            )
        )
        val parsed = when (val result = verifier.verifyAndParse(manifestText)) {
            is ManifestVerifyResult.Valid -> result.payload
            is ManifestVerifyResult.Invalid -> {
                Log.e(TAG, "Built-in manifest verification failed: ${result.reason}")
                return
            }
        }

        val builtInDir = File(rootDir, "builtin").apply { mkdirs() }
        for (descriptor in parsed.packs) {
            val packType = parsePackType(descriptor.packType) ?: continue
            val artifact = descriptor.artifacts.firstOrNull { it.url.startsWith(ASSET_URL_PREFIX) } ?: continue
            val assetPath = artifact.url.removePrefix(ASSET_URL_PREFIX)
            val packDir = File(builtInDir, sanitizeSegment(descriptor.packId)).apply { mkdirs() }
            val targetDb = File(packDir, "v${descriptor.dataVersion}.db")

            if (!targetDb.isFile || targetDb.length() != artifact.uncompressedSize) {
                extractAndVerifyBuiltInAsset(
                    assetPath = assetPath,
                    descriptor = descriptor,
                    expectedSha256 = artifact.sha256,
                    expectedUncompressedSize = artifact.uncompressedSize,
                    targetDb = targetDb
                )
            }

            if (targetDb.isFile && targetDb.length() > 0L) {
                synchronized(activePacksLock) {
                    activePackFiles.putIfAbsent(
                        descriptor.packId,
                        ActivePackRecord(
                            packId = descriptor.packId,
                            packType = packType,
                            displayName = buildDisplayName(descriptor.packId, packType, descriptor.cityCode),
                            cityCode = descriptor.cityCode,
                            version = descriptor.dataVersion,
                            dbFile = targetDb,
                            isBuiltInFallback = true,
                            updatedAtMillis = targetDb.lastModified()
                        )
                    )
                }
            }
        }
    }

    private fun extractAndVerifyBuiltInAsset(
        assetPath: String,
        descriptor: DataPackDescriptorDto,
        expectedSha256: String,
        expectedUncompressedSize: Long,
        targetDb: File
    ) {
        val rawAssetBytes = appContext.assets.open(assetPath).use { it.readBytes() }
        val actualSha256 = sha256Hex(rawAssetBytes)
        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            Log.e(TAG, "Built-in asset sha256 mismatch for ${descriptor.packId}: $actualSha256 != $expectedSha256")
            return
        }

        val tempDb = File(targetDb.parentFile, "${targetDb.name}.tmp")
        try {
            ByteArrayInputStream(rawAssetBytes).use { bais ->
                decompressGzipBounded(
                    input = bais,
                    outputFile = tempDb,
                    maxUncompressedBytes = expectedUncompressedSize + 64 * 1024L
                )
            }
            val packType = parsePackType(descriptor.packType) ?: return
            val (probeTable, probeColumn) = probeTargetFor(packType)
            val golden = SqliteGoldenPackValidator.validate(
                dbFile = tempDb,
                expectedUserVersion = EXPECTED_SCHEMA_VERSION,
                probeTable = probeTable,
                probeColumn = probeColumn,
                goldenCheck = descriptor.goldenCheck
            )
            if (!golden.isValid) {
                Log.e(TAG, "Built-in golden validation failed for ${descriptor.packId}: ${golden.errors}")
                return
            }
            atomicMove(tempDb, targetDb)
        } finally {
            tempDb.delete()
        }
    }

    private fun scanImportedPacks() {
        val importedDir = File(rootDir, "imported")
        if (!importedDir.isDirectory) return
        val packDirs = importedDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (packDir in packDirs) {
            val latestDb = packDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".db") && it.length() > 0L }
                ?.maxByOrNull { it.lastModified() }
                ?: continue
            val meta = readPackMeta(latestDb)
            val packType = parsePackType(meta["pack_type"]) ?: inferPackTypeFromSchema(latestDb) ?: continue
            val packId = meta["pack_id"]?.takeIf { it.isNotBlank() } ?: packDir.name
            val cityCode = meta["city_code"]?.takeIf { it.isNotBlank() }
            val version = meta["data_version"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            synchronized(activePacksLock) {
                activePackFiles[packId] = ActivePackRecord(
                    packId = packId,
                    packType = packType,
                    displayName = buildDisplayName(packId, packType, cityCode),
                    cityCode = cityCode,
                    version = version,
                    dbFile = latestDb,
                    isBuiltInFallback = false,
                    updatedAtMillis = latestDb.lastModified()
                )
            }
        }
    }

    private fun publishInstalledStates() {
        val states = synchronized(activePacksLock) {
            activePackFiles.values.map { record ->
                InstalledDataPackState(
                    packId = record.packId,
                    packType = record.packType,
                    displayName = record.displayName,
                    cityCode = record.cityCode,
                    installedVersion = record.version,
                    localSizeBytes = record.dbFile.length(),
                    lastUpdatedEpochMillis = record.updatedAtMillis,
                    isBuiltInFallback = record.isBuiltInFallback
                )
            }
        }
        _installedPacksFlow.value = states
    }

    private fun readPackMeta(dbFile: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'pack_meta' LIMIT 1",
                null
            ).use { check ->
                if (!check.moveToFirst()) return out
            }
            db.rawQuery("SELECT meta_key, meta_value FROM pack_meta", null).use { cursor ->
                while (cursor.moveToNext()) {
                    out[cursor.getString(0)] = cursor.getString(1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "readPackMeta failed for ${dbFile.name}: ${e.message}")
        } finally {
            runCatching { db?.close() }
        }
        return out
    }

    private fun inferPackTypeFromSchema(dbFile: File): DataPackType? {
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val tables = HashSet<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
                while (c.moveToNext()) tables += c.getString(0)
            }
            when {
                "pharmacy_poi" in tables -> DataPackType.REGION_PHARMACY
                "clinical_formulation" in tables -> DataPackType.CORE_PHARMA
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun probeTargetFor(type: DataPackType): Pair<String, String> = when (type) {
        DataPackType.REGION_PHARMACY -> "pharmacy_poi" to "pharmacy_id"
        DataPackType.CORE_PHARMA,
        DataPackType.PHARMA_EXTENSION,
        DataPackType.PHARMA_OVERLAY -> "clinical_formulation" to "formulation_id"
        DataPackType.OCR_MODEL -> "pack_meta" to "meta_key"
    }

    private fun parsePackType(raw: String?): DataPackType? =
        raw?.let { runCatching { DataPackType.valueOf(it.trim().uppercase()) }.getOrNull() }

    private fun buildDisplayName(packId: String, type: DataPackType, cityCode: String?): String = when (type) {
        DataPackType.CORE_PHARMA -> "核心临床药理库 ($packId)"
        DataPackType.PHARMA_OVERLAY -> "药理增量补丁 ($packId)"
        DataPackType.PHARMA_EXTENSION -> "临床药理扩展包 ($packId)"
        DataPackType.REGION_PHARMACY -> "城市药房包 (${cityCode ?: packId})"
        DataPackType.OCR_MODEL -> "离线 OCR 模型 ($packId)"
    }

    private fun isGzipFile(file: File): Boolean {
        val header = ByteArray(2)
        FileInputStream(file).use { fis ->
            val read = fis.read(header)
            return read == 2 && header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte()
        }
    }

    private fun decompressGzipBounded(
        input: java.io.InputStream,
        outputFile: File,
        maxUncompressedBytes: Long
    ) {
        var totalWritten = 0L
        val buffer = ByteArray(16 * 1024)
        GZIPInputStream(input).use { gzis ->
            FileOutputStream(outputFile).use { fos ->
                while (true) {
                    val count = gzis.read(buffer)
                    if (count < 0) break
                    totalWritten += count
                    if (totalWritten > maxUncompressedBytes) {
                        throw IOException("解压体积超过上限（$maxUncompressedBytes 字节）")
                    }
                    fos.write(buffer, 0, count)
                }
                fos.fd.sync()
            }
        }
    }

    private fun atomicMove(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pack" }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "DefaultDataPackManager"
        private const val ROOT_DIR_NAME = "pharma_packs_v2"
        private const val BUILT_IN_MANIFEST_ASSET = "pharma_packs/manifest.json"
        private const val ASSET_URL_PREFIX = "asset://"
        private const val EXPECTED_SCHEMA_VERSION = 2
        private const val MAX_IMPORT_UNCOMPRESSED_BYTES = 64L * 1024L * 1024L
    }
}
