package com.isaakhanimann.journal.data.datapack

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地优先只读分片包管理器真实实现：
 * - 冷启动自动验签并幂等释放内置核心药理包（Release 严格校验生产公钥，Debug 允许兼容 Demo 公钥），瞬时失败不死锁；
 * - 支持本地 SAF URI 与路径导入签名包（.zip 含 manifest.json + .db/.db.gz，或附带 manifest.json）；
 *   外部未签名裸包在 Release 下硬拒绝（Debug 须显式允许）；
 * - 导入包使用不可变内容哈希文件名（v<ver>_<hash8>.db）防止覆盖陈旧连接池句柄，严格禁止目录穿越；
 * - 纯离线模式开关开启时硬阻断一切远端拉取请求，并全链路受 syncMutex 串行保护。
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
        syncMutex.withLock {
            if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
                return@withLock DataPackSyncResult.BlockedPureOffline
            }
            val profile = userPreferences.regionProfileFlow.first()
            val url = endpointProvider.getManifestUrl(profile)
            if (url.isBlank()) {
                return@withLock DataPackSyncResult.Failed("尚未配置远端清单地址，当前仅支持本地离线包")
            }
            DataPackSyncResult.Failed("当前版本仅启用本地静态包与 SAF 导入，远端清单拉取尚未配置")
        }
    }

    override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
                return@withLock DataPackSyncResult.BlockedPureOffline
            }
            val existing = synchronized(activePacksLock) { activePackFiles[packId] }
            if (existing != null && existing.dbFile.isFile) {
                return@withLock DataPackSyncResult.Success(listOf(packId))
            }
            DataPackSyncResult.Failed("未找到远端分片包：$packId（可通过本地导入加载已签名数据包）")
        }
    }

    override suspend fun importLocalPackFile(
        filePath: String,
        packTypeHint: DataPackType?,
        manifestJson: String?,
        allowUnsignedForDebug: Boolean
    ): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            val source = File(filePath)
            if (!source.isFile || source.length() == 0L) {
                return@withLock DataPackSyncResult.Failed("本地数据包文件不存在或为空")
            }
            val resolvedManifest = manifestJson ?: findSiblingManifestText(source)
            importFromSourceFileLocked(
                source = source,
                fallbackName = source.nameWithoutExtension.removeSuffix(".db"),
                packTypeHint = packTypeHint,
                explicitManifestJson = resolvedManifest,
                allowUnsignedForDebug = allowUnsignedForDebug
            )
        }
    }

    override suspend fun importLocalPackUri(
        uriString: String,
        packTypeHint: DataPackType?,
        allowUnsignedForDebug: Boolean
    ): DataPackSyncResult = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            val uri = try {
                Uri.parse(uriString)
            } catch (e: Exception) {
                Log.w(TAG, "Invalid SAF URI", e)
                return@withLock DataPackSyncResult.Failed("无效的文件路径")
            }

            val stagingDir = File(rootDir, "staging").apply { mkdirs() }
            val stagedInput = File(stagingDir, "uri_src_${System.currentTimeMillis()}.tmp")
            try {
                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: return@withLock DataPackSyncResult.Failed("无法打开所选文件")
                inputStream.use { stream ->
                    copyStreamBounded(
                        input = stream,
                        outputFile = stagedInput,
                        maxBytes = MAX_IMPORT_UNCOMPRESSED_BYTES
                    )
                }
                if (!stagedInput.isFile || stagedInput.length() == 0L) {
                    return@withLock DataPackSyncResult.Failed("所选数据包文件为空")
                }
                importFromSourceFileLocked(
                    source = stagedInput,
                    fallbackName = "imported_pack",
                    packTypeHint = packTypeHint,
                    explicitManifestJson = null,
                    allowUnsignedForDebug = allowUnsignedForDebug
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "importLocalPackUri failed", e)
                DataPackSyncResult.Failed("本地导入失败，请确认文件格式与签名完整")
            } finally {
                stagedInput.delete()
            }
        }
    }

    private fun importFromSourceFileLocked(
        source: File,
        fallbackName: String,
        packTypeHint: DataPackType?,
        explicitManifestJson: String?,
        allowUnsignedForDebug: Boolean
    ): DataPackSyncResult {
        val stagingDir = File(rootDir, "staging").apply { mkdirs() }
        val tempDb = File(stagingDir, "import_${System.currentTimeMillis()}.db.tmp")
        val tempZipArtifact = File(stagingDir, "zip_artifact_${System.currentTimeMillis()}.tmp")
        return try {
            var artifactFile = source
            var manifestText = explicitManifestJson

            if (isZipFile(source)) {
                val extracted = extractSignedZipBundle(
                    zipFile = source,
                    artifactOut = tempZipArtifact
                ) ?: return DataPackSyncResult.Failed("ZIP 包内缺少有效的数据文件或结构不受支持")
                manifestText = manifestText ?: extracted.manifestJson
                artifactFile = tempZipArtifact
            }

            val artifactBytesSize = artifactFile.length()
            if (artifactBytesSize <= 0L || artifactBytesSize > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                return DataPackSyncResult.Failed("本地数据包体积异常或超出单包上限")
            }
            val artifactSha256 = sha256FileHex(artifactFile)

            val dbSha256 = if (isGzipFile(artifactFile)) {
                FileInputStream(artifactFile).use { fis ->
                    decompressGzipBoundedAndHash(
                        input = fis,
                        outputFile = tempDb,
                        maxUncompressedBytes = MAX_IMPORT_UNCOMPRESSED_BYTES
                    )
                }
            } else {
                copyFileBoundedAndHash(
                    source = artifactFile,
                    outputFile = tempDb,
                    maxBytes = MAX_IMPORT_UNCOMPRESSED_BYTES
                )
            }

            if (!tempDb.isFile || tempDb.length() == 0L) {
                return DataPackSyncResult.Failed("解压后的数据库文件为空")
            }

            val meta = readPackMeta(tempDb)
            val resolvedType = parsePackType(meta["pack_type"])
                ?: packTypeHint
                ?: inferPackTypeFromSchema(tempDb)
                ?: return DataPackSyncResult.Failed("无法识别数据包类型（缺少 pack_meta 或核心表）")

            val packId = meta["pack_id"]?.takeIf { it.isNotBlank() }
                ?: fallbackName.ifBlank { "imported_${resolvedType.name.lowercase(Locale.ROOT)}" }
            val cityCode = meta["city_code"]?.takeIf { it.isNotBlank() }
            var dataVersion = meta["data_version"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            var goldenSpec = GoldenCheckSpecDto()

            if (!manifestText.isNullOrBlank()) {
                val verifier = ManifestEnvelopeVerifier(
                    keyLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = BuildConfig.DEBUG),
                    defaultPolicy = ManifestValidationPolicy(
                        currentAppVersion = BuildConfig.VERSION_CODE,
                        expectedPackSchemaVersion = EXPECTED_SCHEMA_VERSION,
                        enforceTimeWindow = true
                    )
                )
                val payload = when (val verifyRes = verifier.verifyAndParse(manifestText)) {
                    is ManifestVerifyResult.Valid -> verifyRes.payload
                    is ManifestVerifyResult.Invalid -> {
                        Log.w(TAG, "Import manifest signature check failed: ${verifyRes.reason}")
                        return DataPackSyncResult.Failed("数据包签名校验未通过，已拒绝导入")
                    }
                }
                val descriptor = payload.packs.firstOrNull { it.packId == packId }
                    ?: payload.packs.singleOrNull()
                    ?: return DataPackSyncResult.Failed("签名清单中未包含匹配的数据包描述：$packId")

                val matchedArtifact = descriptor.artifacts.firstOrNull {
                    it.sha256.equals(artifactSha256, ignoreCase = true)
                } ?: return DataPackSyncResult.Failed("数据包 SHA-256 与签名清单不一致，可能已被篡改")

                if (matchedArtifact.size > 0 && matchedArtifact.size != artifactBytesSize) {
                    return DataPackSyncResult.Failed("数据包压缩体积与签名清单不一致")
                }
                if (matchedArtifact.uncompressedSize > 0 && matchedArtifact.uncompressedSize != tempDb.length()) {
                    return DataPackSyncResult.Failed("数据包解压后体积与签名清单不一致")
                }
                dataVersion = descriptor.dataVersion.coerceAtLeast(1)
                goldenSpec = descriptor.goldenCheck
            } else {
                if (!(BuildConfig.DEBUG && allowUnsignedForDebug)) {
                    return DataPackSyncResult.Failed("拒绝导入未签名数据包：请提供包含有效 manifest.json 的签名包")
                }
                Log.w(TAG, "Debug-only unsigned local pack import allowed for packId=$packId")
            }

            val (probeTable, probeColumn) = probeTargetFor(resolvedType)
            val golden = SqliteGoldenPackValidator.validate(
                dbFile = tempDb,
                expectedUserVersion = EXPECTED_SCHEMA_VERSION,
                probeTable = probeTable,
                probeColumn = probeColumn,
                goldenCheck = goldenSpec
            )
            if (!golden.isValid) {
                Log.w(TAG, "Imported pack golden check failed: ${golden.errors}")
                return DataPackSyncResult.Failed("数据包完整性校验未通过")
            }

            val importedRoot = File(rootDir, "imported").apply { mkdirs() }
            val targetDir = resolveContainedChildDir(importedRoot, sanitizeSegment(packId))
                ?: return DataPackSyncResult.Failed("非法的 pack_id 路径标识")
            val immutableName = "v${dataVersion}_${dbSha256.take(8)}.db"
            val targetFile = File(targetDir, immutableName)
            atomicMove(tempDb, targetFile)
            writeSha256Marker(targetFile, dbSha256)
            cleanupOlderVersionFiles(targetDir, keepDbFile = targetFile)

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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "importFromSourceFileLocked failed: ${e.message}", e)
            DataPackSyncResult.Failed("导入失败：数据包格式异常或校验未通过")
        } finally {
            tempDb.delete()
            tempZipArtifact.delete()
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
            sha256MarkerFile(current.dbFile).delete()
            synchronized(activePacksLock) {
                activePackFiles.remove(packId)
            }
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
        val normalized = cityCode.trim().lowercase(Locale.ROOT)
        val records = synchronized(activePacksLock) { activePackFiles.values.toList() }
        return records
            .filter {
                it.packType == DataPackType.REGION_PHARMACY &&
                    it.cityCode?.lowercase(Locale.ROOT) == normalized &&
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
                val builtInOk = bootstrapBuiltInAssets()
                scanImportedPacks()
                publishInstalledStates()
                if (builtInOk) {
                    builtInBootstrapped = true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Built-in pharma packs bootstrap failed; will retry later", e)
            }
        }
    }

    private fun bootstrapBuiltInAssets(): Boolean {
        val manifestText = appContext.assets.open(BUILT_IN_MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val basePolicy = ManifestValidationPolicy(
            currentAppVersion = BuildConfig.VERSION_CODE,
            expectedPackSchemaVersion = EXPECTED_SCHEMA_VERSION,
            // 内置离线兜底包不因系统时钟异常或过保质期而被锁死
            enforceTimeWindow = false
        )
        val prodVerifier = ManifestEnvelopeVerifier(
            keyLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = false),
            defaultPolicy = basePolicy
        )
        val parsed = when (val prodResult = prodVerifier.verifyAndParse(manifestText)) {
            is ManifestVerifyResult.Valid -> prodResult.payload
            is ManifestVerifyResult.Invalid -> {
                if (!BuildConfig.DEBUG) {
                    Log.e(TAG, "Built-in manifest verification failed in release build: ${prodResult.reason}")
                    return false
                }
                // 仅 Debug 构建允许回退兼容本地 Demo 测试公钥
                val compatVerifier = ManifestEnvelopeVerifier(
                    keyLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = true),
                    defaultPolicy = basePolicy
                )
                when (val compatResult = compatVerifier.verifyAndParse(manifestText)) {
                    is ManifestVerifyResult.Valid -> {
                        Log.w(
                            TAG,
                            "Built-in asset manifest verified via Demo public key fallback (keyId=${compatResult.keyId})"
                        )
                        compatResult.payload
                    }
                    is ManifestVerifyResult.Invalid -> {
                        Log.e(TAG, "Built-in manifest verification failed: ${compatResult.reason}")
                        return false
                    }
                }
            }
        }

        val builtInDir = File(rootDir, "builtin").apply { mkdirs() }
        var activatedCount = 0
        for (descriptor in parsed.packs) {
            val packType = parsePackType(descriptor.packType) ?: continue
            val artifact = descriptor.artifacts.firstOrNull { it.url.startsWith(ASSET_URL_PREFIX) } ?: continue
            val assetPath = artifact.url.removePrefix(ASSET_URL_PREFIX)
            val packDir = resolveContainedChildDir(builtInDir, sanitizeSegment(descriptor.packId)) ?: continue
            val targetDb = File(packDir, "v${descriptor.dataVersion}.db")

            val integrityOk = targetDb.isFile &&
                targetDb.length() == artifact.uncompressedSize &&
                verifyExistingFileMarker(targetDb)
            if (!integrityOk) {
                extractAndVerifyBuiltInAsset(
                    assetPath = assetPath,
                    encoding = artifact.encoding,
                    descriptor = descriptor,
                    expectedSha256 = artifact.sha256,
                    expectedUncompressedSize = artifact.uncompressedSize,
                    targetDb = targetDb
                )
            }

            if (targetDb.isFile && targetDb.length() > 0L) {
                activatedCount++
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
        return activatedCount > 0
    }

    private fun extractAndVerifyBuiltInAsset(
        assetPath: String,
        encoding: String,
        descriptor: DataPackDescriptorDto,
        expectedSha256: String,
        expectedUncompressedSize: Long,
        targetDb: File
    ) {
        val tempDb = File(targetDb.parentFile, "${targetDb.name}.tmp")
        try {
            val maxBytes = expectedUncompressedSize.coerceAtLeast(1L)
            val normalizedEncoding = encoding.trim().lowercase(Locale.ROOT)
            val artifactSha256: String
            val uncompressedSha256: String

            when (normalizedEncoding) {
                "raw" -> {
                    val rawSha256 = appContext.assets.open(assetPath).use { rawStream ->
                        copyStreamBoundedAndHash(
                            input = BufferedInputStream(rawStream),
                            outputFile = tempDb,
                            maxBytes = maxBytes
                        )
                    }
                    artifactSha256 = rawSha256
                    uncompressedSha256 = rawSha256
                }

                "gzip" -> {
                    val compressedDigest = MessageDigest.getInstance("SHA-256")
                    uncompressedSha256 = appContext.assets.open(assetPath).use { rawStream ->
                        DigestInputStream(BufferedInputStream(rawStream), compressedDigest).use { dis ->
                            decompressGzipBoundedAndHash(
                                input = dis,
                                outputFile = tempDb,
                                maxUncompressedBytes = maxBytes
                            )
                        }
                    }
                    artifactSha256 = compressedDigest.digest().joinToString("") { "%02x".format(it) }
                }

                else -> {
                    Log.e(TAG, "Unsupported built-in asset encoding '$encoding' for ${descriptor.packId}")
                    return
                }
            }

            if (!artifactSha256.equals(expectedSha256, ignoreCase = true)) {
                Log.e(
                    TAG,
                    "Built-in asset sha256 mismatch for ${descriptor.packId}: $artifactSha256 != $expectedSha256"
                )
                return
            }
            if (expectedUncompressedSize > 0L && tempDb.length() != expectedUncompressedSize) {
                Log.e(
                    TAG,
                    "Built-in uncompressed size mismatch for ${descriptor.packId}: ${tempDb.length()} != $expectedUncompressedSize"
                )
                return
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
            writeSha256Marker(targetDb, uncompressedSha256)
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
        raw?.let { runCatching { DataPackType.valueOf(it.trim().uppercase(Locale.ROOT)) }.getOrNull() }

    private fun buildDisplayName(packId: String, type: DataPackType, cityCode: String?): String = when (type) {
        DataPackType.CORE_PHARMA -> "核心临床药理库 ($packId)"
        DataPackType.PHARMA_OVERLAY -> "药理增量补丁 ($packId)"
        DataPackType.PHARMA_EXTENSION -> "临床药理扩展包 ($packId)"
        DataPackType.REGION_PHARMACY -> "城市药房包 (${cityCode ?: packId})"
        DataPackType.OCR_MODEL -> "离线 OCR 模型 ($packId)"
    }

    private fun findSiblingManifestText(source: File): String? {
        val parent = source.parentFile ?: return null
        val candidates = listOf(
            File(parent, "${source.name}.manifest.json"),
            File(parent, "manifest.json")
        )
        return candidates.firstOrNull { it.isFile && it.length() in 1L..MAX_MANIFEST_BYTES }
            ?.readText(Charsets.UTF_8)
    }

    private data class ExtractedZipBundle(val manifestJson: String?)

    private fun extractSignedZipBundle(zipFile: File, artifactOut: File): ExtractedZipBundle? {
        var manifestJson: String? = null
        var hasArtifact = false
        var totalExtracted = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) continue
                val entryName = entry.name.replace('\\', '/')
                if (entryName.contains("..") || entryName.startsWith("/")) {
                    throw IOException("ZIP 包含非法路径项")
                }
                val baseName = entryName.substringAfterLast('/')
                when {
                    baseName.equals("manifest.json", ignoreCase = true) -> {
                        val sb = StringBuilder()
                        var manifestBytes = 0L
                        while (true) {
                            val n = zis.read(buffer)
                            if (n < 0) break
                            manifestBytes += n
                            totalExtracted += n
                            if (manifestBytes > MAX_MANIFEST_BYTES || totalExtracted > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                                throw IOException("ZIP manifest 体积超出限制")
                            }
                            sb.append(String(buffer, 0, n, Charsets.UTF_8))
                        }
                        manifestJson = sb.toString()
                    }
                    baseName.endsWith(".db", ignoreCase = true) ||
                        baseName.endsWith(".db.gz", ignoreCase = true) -> {
                        if (hasArtifact) {
                            throw IOException("ZIP 仅支持包含单个数据分片文件")
                        }
                        FileOutputStream(artifactOut).use { fos ->
                            while (true) {
                                val n = zis.read(buffer)
                                if (n < 0) break
                                totalExtracted += n
                                if (totalExtracted > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                                    throw IOException("ZIP 工件解压体积超出上限")
                                }
                                fos.write(buffer, 0, n)
                            }
                            fos.fd.sync()
                        }
                        hasArtifact = true
                    }
                }
                zis.closeEntry()
            }
        }
        return if (hasArtifact) ExtractedZipBundle(manifestJson) else null
    }

    private fun isZipFile(file: File): Boolean {
        val header = ByteArray(4)
        FileInputStream(file).use { fis ->
            return fis.read(header) == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }
    }

    private fun isGzipFile(file: File): Boolean {
        val header = ByteArray(2)
        FileInputStream(file).use { fis ->
            val read = fis.read(header)
            return read == 2 && header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte()
        }
    }

    private fun copyStreamBounded(input: InputStream, outputFile: File, maxBytes: Long) {
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        FileOutputStream(outputFile).use { fos ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("输入流体积超出上限（$maxBytes 字节）")
                }
                fos.write(buffer, 0, n)
            }
            fos.fd.sync()
        }
    }

    private fun copyFileBoundedAndHash(source: File, outputFile: File, maxBytes: Long): String {
        BufferedInputStream(FileInputStream(source)).use { bis ->
            return copyStreamBoundedAndHash(bis, outputFile, maxBytes)
        }
    }

    private fun copyStreamBoundedAndHash(input: InputStream, outputFile: File, maxBytes: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        FileOutputStream(outputFile).use { fos ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) {
                    throw IOException("文件体积超出上限（$maxBytes 字节）")
                }
                digest.update(buffer, 0, count)
                fos.write(buffer, 0, count)
            }
            fos.fd.sync()
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun decompressGzipBoundedAndHash(
        input: InputStream,
        outputFile: File,
        maxUncompressedBytes: Long
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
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
                    digest.update(buffer, 0, count)
                    fos.write(buffer, 0, count)
                }
                fos.fd.sync()
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun atomicMove(source: File, target: File) {
        target.parentFile?.mkdirs()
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

    private fun sha256MarkerFile(dbFile: File): File = File("${dbFile.absolutePath}.sha256")

    private fun writeSha256Marker(dbFile: File, hexSha256: String) {
        runCatching {
            sha256MarkerFile(dbFile).writeText(hexSha256, Charsets.UTF_8)
        }
    }

    private fun verifyExistingFileMarker(dbFile: File): Boolean {
        val marker = sha256MarkerFile(dbFile)
        if (!marker.isFile) return false
        val expected = runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
        if (expected.isNullOrBlank()) return false
        val actual = runCatching { sha256FileHex(dbFile) }.getOrNull() ?: return false
        return actual.equals(expected, ignoreCase = true)
    }

    private fun cleanupOlderVersionFiles(packDir: File, keepDbFile: File) {
        val keepMarker = sha256MarkerFile(keepDbFile).name
        packDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != keepDbFile.name && f.name != keepMarker) {
                runCatching { f.delete() }
            }
        }
    }

    private fun sanitizeSegment(raw: String): String {
        val cleaned = raw.trim().replace(UNSAFE_SEGMENT_REGEX, "_").trim('_')
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "pack" else cleaned
    }

    private fun resolveContainedChildDir(parentDir: File, childName: String): File? {
        val candidate = File(parentDir, childName)
        val parentCanonical = runCatching { parentDir.canonicalFile.toPath() }.getOrNull() ?: return null
        val candidateCanonical = runCatching { candidate.canonicalFile.toPath() }.getOrNull() ?: return null
        if (!candidateCanonical.startsWith(parentCanonical) || candidateCanonical == parentCanonical) {
            return null
        }
        candidate.mkdirs()
        return candidate
    }

    private fun sha256FileHex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        BufferedInputStream(FileInputStream(file)).use { bis ->
            while (true) {
                val n = bis.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "DefaultDataPackManager"
        private const val ROOT_DIR_NAME = "pharma_packs_v2"
        private const val BUILT_IN_MANIFEST_ASSET = "pharma_packs/manifest.json"
        private const val ASSET_URL_PREFIX = "asset://"
        private const val EXPECTED_SCHEMA_VERSION = 2
        private const val MAX_IMPORT_UNCOMPRESSED_BYTES = 64L * 1024L * 1024L
        private const val MAX_MANIFEST_BYTES = 1024L * 1024L
        private val UNSAFE_SEGMENT_REGEX = Regex("[^a-zA-Z0-9_-]")
    }
}
