package com.isaakhanimann.journal.data.datapack

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import com.isaakhanimann.journal.BuildConfig
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.catalog.sqlite.DataPackDescriptorDto
import com.isaakhanimann.journal.data.catalog.sqlite.GoldenCheckSpecDto
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestEnvelopeVerifier
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestValidationPolicy
import com.isaakhanimann.journal.data.catalog.sqlite.ManifestVerifyResult
import com.isaakhanimann.journal.data.catalog.sqlite.PackPublicKeyRegistry
import com.isaakhanimann.journal.data.catalog.sqlite.SqliteGoldenPackValidator
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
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
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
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
import java.util.UUID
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
                return@withLock DataPackSyncResult.Failed(
                    reason = "Remote manifest URL is not configured; only local offline packs are supported",
                    messageCode = DomainMessageCode.DATAPACK_NO_REMOTE_MANIFEST
                )
            }
            DataPackSyncResult.Failed(
                reason = "Only local static packs and SAF import are enabled in this build",
                messageCode = DomainMessageCode.DATAPACK_NO_REMOTE_MANIFEST
            )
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
            DataPackSyncResult.Failed(
                reason = "Remote data pack not found: $packId (import a signed local pack instead)",
                messageCode = DomainMessageCode.DATAPACK_PACK_NOT_FOUND
            )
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
                return@withLock DataPackSyncResult.Failed(
                    reason = "Local data pack file does not exist or is empty",
                    messageCode = DomainMessageCode.DATAPACK_FILE_EMPTY
                )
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
                return@withLock DataPackSyncResult.Failed(
                    reason = "Invalid file URI",
                    messageCode = DomainMessageCode.DATAPACK_INVALID_PATH
                )
            }

            val stagingDir = File(rootDir, "staging").apply { mkdirs() }
            val stagedInput = File(stagingDir, "uri_src_${UUID.randomUUID()}.tmp")
            try {
                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: return@withLock DataPackSyncResult.Failed(
                        reason = "Unable to open selected file URI",
                        messageCode = DomainMessageCode.DATAPACK_FILE_EMPTY
                    )
                inputStream.use { stream ->
                    copyStreamBounded(
                        input = stream,
                        outputFile = stagedInput,
                        maxBytes = MAX_IMPORT_UNCOMPRESSED_BYTES
                    )
                }
                if (!stagedInput.isFile || stagedInput.length() == 0L) {
                    return@withLock DataPackSyncResult.Failed(
                        reason = "Selected data pack file is empty",
                        messageCode = DomainMessageCode.DATAPACK_FILE_EMPTY
                    )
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
                DataPackSyncResult.Failed(
                    reason = "Local pack import failed: ${e.message}",
                    messageCode = DomainMessageCode.DATAPACK_IMPORT_FAILED
                )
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
        val tempDb = File(stagingDir, "import_${UUID.randomUUID()}.db.tmp")
        val tempZipArtifact = File(stagingDir, "zip_artifact_${UUID.randomUUID()}.tmp")
        return try {
            var artifactFile = source
            var manifestText = explicitManifestJson

            if (isZipFile(source)) {
                val extracted = extractSignedZipBundle(
                    zipFile = source,
                    artifactOut = tempZipArtifact
                ) ?: return DataPackSyncResult.Failed(
                    reason = "ZIP archive is missing a valid data pack artifact or uses an unsupported layout",
                    messageCode = DomainMessageCode.DATAPACK_FORMAT_UNSUPPORTED
                )
                manifestText = manifestText ?: extracted.manifestJson
                artifactFile = tempZipArtifact
            }

            val artifactBytesSize = artifactFile.length()
            if (artifactBytesSize <= 0L || artifactBytesSize > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                return DataPackSyncResult.Failed(
                    reason = "Local data pack size is invalid or exceeds single-pack limit",
                    messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                )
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
                return DataPackSyncResult.Failed(
                    reason = "Decompressed SQLite database file is empty",
                    messageCode = DomainMessageCode.DATAPACK_FILE_EMPTY
                )
            }

            val meta = readPackMeta(tempDb)
            val metaPackType = parsePackType(meta["pack_type"])
            val inferredSchemaType = inferPackTypeFromSchema(tempDb)
            var effectiveType = metaPackType
                ?: packTypeHint
                ?: inferredSchemaType
                ?: return DataPackSyncResult.Failed(
                    reason = "Unable to recognize data pack type (missing pack_meta or core tables)",
                    messageCode = DomainMessageCode.DATAPACK_FORMAT_UNSUPPORTED
                )

            val metaPackId = meta["pack_id"]?.trim()?.takeIf { it.isNotEmpty() }
            var effectivePackId = metaPackId
                ?: fallbackName.trim().ifBlank { "imported_${effectiveType.name.lowercase(Locale.ROOT)}" }
            val metaCityCode = meta["city_code"]?.trim()?.takeIf { it.isNotEmpty() }
            var effectiveCityCode = metaCityCode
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
                        return DataPackSyncResult.Failed(
                            reason = "Data pack manifest verification failed: ${verifyRes.reason}",
                            messageCode = verifyRes.code
                        )
                    }
                }
                val descriptor = if (metaPackId != null) {
                    payload.packs.firstOrNull { it.packId.trim() == metaPackId }
                } else {
                    payload.packs.firstOrNull { it.packId.trim() == effectivePackId }
                        ?: payload.packs.singleOrNull()
                } ?: return DataPackSyncResult.Failed(
                    reason = "Signed manifest does not contain matching pack descriptor: $effectivePackId",
                    messageCode = DomainMessageCode.MANIFEST_SIGNATURE_INVALID
                )

                val signedPackId = descriptor.packId.trim()
                if (signedPackId.isEmpty()) {
                    return DataPackSyncResult.Failed(
                        reason = "Signed manifest pack descriptor is missing pack_id",
                        messageCode = DomainMessageCode.MANIFEST_SIGNATURE_INVALID
                    )
                }
                val signedPackType = parsePackType(descriptor.packType)
                    ?: return DataPackSyncResult.Failed(
                        reason = "Signed manifest pack descriptor has unsupported pack_type: ${descriptor.packType}",
                        messageCode = DomainMessageCode.MANIFEST_SIGNATURE_INVALID
                    )
                if (metaPackType != null && metaPackType != signedPackType) {
                    return DataPackSyncResult.Failed(
                        reason = "Data pack pack_type ($metaPackType) mismatches signed manifest ($signedPackType)",
                        messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                    )
                }
                if (packTypeHint != null && packTypeHint != signedPackType) {
                    return DataPackSyncResult.Failed(
                        reason = "Requested pack type ($packTypeHint) mismatches signed manifest ($signedPackType)",
                        messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                    )
                }
                if (inferredSchemaType != null && inferredSchemaType != signedPackType) {
                    val compatiblePharmaSchema =
                        inferredSchemaType == DataPackType.CORE_PHARMA &&
                            (signedPackType == DataPackType.PHARMA_OVERLAY || signedPackType == DataPackType.PHARMA_EXTENSION)
                    if (!compatiblePharmaSchema) {
                        return DataPackSyncResult.Failed(
                            reason = "Data pack SQLite schema ($inferredSchemaType) mismatches signed manifest ($signedPackType)",
                            messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                        )
                    }
                }
                val signedCityCode = descriptor.cityCode?.trim()?.takeIf { it.isNotEmpty() }
                if (metaCityCode != null && !metaCityCode.equals(signedCityCode, ignoreCase = true)) {
                    return DataPackSyncResult.Failed(
                        reason = "Data pack city_code ($metaCityCode) mismatches signed manifest ($signedCityCode)",
                        messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                    )
                }

                val matchedArtifact = descriptor.artifacts.firstOrNull {
                    it.sha256.equals(artifactSha256, ignoreCase = true)
                } ?: return DataPackSyncResult.Failed(
                    reason = "Data pack SHA-256 mismatch against signed manifest",
                    messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                )

                if (matchedArtifact.size > 0 && matchedArtifact.size != artifactBytesSize) {
                    return DataPackSyncResult.Failed(
                        reason = "Compressed data pack size mismatch against signed manifest",
                        messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                    )
                }
                if (matchedArtifact.uncompressedSize > 0 && matchedArtifact.uncompressedSize != tempDb.length()) {
                    return DataPackSyncResult.Failed(
                        reason = "Uncompressed data pack size mismatch against signed manifest",
                        messageCode = DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                    )
                }
                effectivePackId = signedPackId
                effectiveType = signedPackType
                effectiveCityCode = signedCityCode
                dataVersion = descriptor.dataVersion.coerceAtLeast(1)
                goldenSpec = descriptor.goldenCheck
            } else {
                if (!(BuildConfig.DEBUG && allowUnsignedForDebug)) {
                    return DataPackSyncResult.Failed(
                        reason = "Unsigned data pack import rejected: provide a signed archive containing manifest.json",
                        messageCode = DomainMessageCode.DATAPACK_UNSIGNED_REJECTED
                    )
                }
                Log.w(TAG, "Debug-only unsigned local pack import allowed for packId=$effectivePackId")
            }

            val (probeTable, probeColumn) = probeTargetFor(effectiveType)
            val golden = SqliteGoldenPackValidator.validate(
                dbFile = tempDb,
                expectedUserVersion = EXPECTED_SCHEMA_VERSION,
                probeTable = probeTable,
                probeColumn = probeColumn,
                goldenCheck = goldenSpec
            )
            if (!golden.isValid) {
                Log.w(TAG, "Imported pack golden check failed: ${golden.errors}")
                return DataPackSyncResult.Failed(
                    reason = "Data pack golden integrity validation failed",
                    messageCode = golden.errorCodes.firstOrNull() ?: DomainMessageCode.DATAPACK_VERIFICATION_FAILED
                )
            }

            val importedRoot = File(rootDir, "imported").apply { mkdirs() }
            val targetDir = resolveContainedChildDir(importedRoot, sanitizeSegment(effectivePackId))
                ?: return DataPackSyncResult.Failed(
                    reason = "Invalid pack_id path segment",
                    messageCode = DomainMessageCode.DATAPACK_INVALID_PATH
                )
            val immutableName = "v${dataVersion}_${dbSha256.take(8)}.db"
            val targetFile = File(targetDir, immutableName)
            atomicMove(tempDb, targetFile)
            writeSha256Marker(targetFile, dbSha256)
            writeGoldenSpecMarker(targetFile, goldenSpec)

            val record = ActivePackRecord(
                packId = effectivePackId,
                packType = effectiveType,
                displayName = buildDisplayName(effectivePackId, effectiveType, effectiveCityCode),
                cityCode = effectiveCityCode,
                version = dataVersion,
                dbFile = targetFile,
                isBuiltInFallback = false,
                updatedAtMillis = System.currentTimeMillis()
            )
            synchronized(activePacksLock) {
                activePackFiles[effectivePackId] = record
            }
            publishInstalledStates()
            // 先切换活跃指针并发布状态，再清理旧版本文件，防止并发读取方命中刚被删除的旧路径
            cleanupOlderVersionFiles(targetDir, keepDbFile = targetFile)
            DataPackSyncResult.Success(listOf(effectivePackId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "importFromSourceFileLocked failed: ${e.message}", e)
            DataPackSyncResult.Failed(
                reason = "Data pack import failed: invalid format or verification error",
                messageCode = DomainMessageCode.DATAPACK_IMPORT_FAILED
            )
        } finally {
            tempDb.delete()
            tempZipArtifact.delete()
        }
    }

    override suspend fun removePack(packId: String): Boolean = withContext(Dispatchers.IO) {
        ensureBootstrappedSync()
        syncMutex.withLock {
            val removedRecord: ActivePackRecord = synchronized(bootstrapLock) {
                val current = synchronized(activePacksLock) { activePackFiles[packId] }
                    ?: return@withLock false
                if (current.isBuiltInFallback) {
                    return@withLock false
                }
                // 先在磁盘上准备好内置兜底包记录，再在单次锁内原子替换或移除，消除并发读取真空期
                val builtInFallbacks = runCatching { prepareBuiltInFallbackRecords() }.getOrElse { e ->
                    Log.e(TAG, "Failed to prepare built-in fallback packs while removing $packId", e)
                    emptyMap()
                }
                val fallback = builtInFallbacks[packId]
                synchronized(activePacksLock) {
                    if (fallback != null) {
                        activePackFiles[packId] = fallback
                    } else {
                        activePackFiles.remove(packId)
                    }
                    for ((builtInId, builtInRecord) in builtInFallbacks) {
                        activePackFiles.putIfAbsent(builtInId, builtInRecord)
                    }
                }
                builtInBootstrapped = builtInFallbacks.isNotEmpty()
                publishInstalledStates()
                current
            }
            val deleted = removedRecord.dbFile.delete()
            sha256MarkerFile(removedRecord.dbFile).delete()
            goldenSpecMarkerFile(removedRecord.dbFile).delete()
            val parentDir = removedRecord.dbFile.parentFile
            val importedRoot = File(rootDir, "imported")
            if (parentDir != null &&
                parentDir != importedRoot &&
                parentDir.parentFile == importedRoot &&
                parentDir.listFiles().isNullOrEmpty()
            ) {
                parentDir.delete()
            }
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
        val builtInRecords = prepareBuiltInFallbackRecords()
        if (builtInRecords.isEmpty()) return false
        synchronized(activePacksLock) {
            for ((packId, record) in builtInRecords) {
                activePackFiles.putIfAbsent(packId, record)
            }
        }
        return true
    }

    private fun prepareBuiltInFallbackRecords(): Map<String, ActivePackRecord> {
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
                    return emptyMap()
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
                        return emptyMap()
                    }
                }
            }
        }

        val builtInDir = File(rootDir, "builtin").apply { mkdirs() }
        val resolved = LinkedHashMap<String, ActivePackRecord>()
        for (descriptor in parsed.packs) {
            val packType = parsePackType(descriptor.packType) ?: continue
            val artifact = descriptor.artifacts.firstOrNull { it.url.startsWith(ASSET_URL_PREFIX) } ?: continue
            val assetPath = artifact.url.removePrefix(ASSET_URL_PREFIX)
            val packDir = resolveContainedChildDir(builtInDir, sanitizeSegment(descriptor.packId)) ?: continue
            val targetDb = File(packDir, "v${descriptor.dataVersion}.db")

            val integrityOk = targetDb.isFile &&
                targetDb.length() == artifact.uncompressedSize &&
                verifyExistingFileMarker(targetDb)
            val verified = integrityOk || extractAndVerifyBuiltInAsset(
                assetPath = assetPath,
                encoding = artifact.encoding,
                descriptor = descriptor,
                expectedSha256 = artifact.sha256,
                expectedUncompressedSize = artifact.uncompressedSize,
                targetDb = targetDb
            )

            if (verified && targetDb.isFile && targetDb.length() > 0L) {
                resolved[descriptor.packId] = ActivePackRecord(
                    packId = descriptor.packId,
                    packType = packType,
                    displayName = buildDisplayName(descriptor.packId, packType, descriptor.cityCode),
                    cityCode = descriptor.cityCode,
                    version = descriptor.dataVersion,
                    dbFile = targetDb,
                    isBuiltInFallback = true,
                    updatedAtMillis = targetDb.lastModified()
                )
                cleanupOlderVersionFiles(packDir, keepDbFile = targetDb)
            }
        }
        return resolved
    }

    private fun extractAndVerifyBuiltInAsset(
        assetPath: String,
        encoding: String,
        descriptor: DataPackDescriptorDto,
        expectedSha256: String,
        expectedUncompressedSize: Long,
        targetDb: File
    ): Boolean {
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
                    return false
                }
            }

            if (!artifactSha256.equals(expectedSha256, ignoreCase = true)) {
                Log.e(
                    TAG,
                    "Built-in asset sha256 mismatch for ${descriptor.packId}: $artifactSha256 != $expectedSha256"
                )
                return false
            }
            if (expectedUncompressedSize > 0L && tempDb.length() != expectedUncompressedSize) {
                Log.e(
                    TAG,
                    "Built-in uncompressed size mismatch for ${descriptor.packId}: ${tempDb.length()} != $expectedUncompressedSize"
                )
                return false
            }

            val packType = parsePackType(descriptor.packType) ?: return false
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
                return false
            }
            atomicMove(tempDb, targetDb)
            writeSha256Marker(targetDb, uncompressedSha256)
            return true
        } finally {
            tempDb.delete()
        }
    }

    private fun scanImportedPacks() {
        val importedDir = File(rootDir, "imported")
        if (!importedDir.isDirectory) return
        val packDirs = importedDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (packDir in packDirs) {
            val candidates = packDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".db") && it.length() > 0L }
                ?.sortedWith(
                    compareByDescending<File> { parseVersionFromFilename(it.name) }
                        .thenByDescending { it.lastModified() }
                        .thenByDescending { it.name }
                )
                .orEmpty()
            for (candidate in candidates) {
                if (!verifyExistingFileMarker(candidate)) {
                    Log.w(TAG, "Skipping imported pack with missing or invalid sha256 marker: ${candidate.name}")
                    continue
                }
                val meta = readPackMeta(candidate)
                val packType = parsePackType(meta["pack_type"]) ?: inferPackTypeFromSchema(candidate)
                if (packType == null) {
                    Log.w(TAG, "Skipping imported pack with unrecognized type: ${candidate.name}")
                    continue
                }
                val (probeTable, probeColumn) = probeTargetFor(packType)
                val persistedGoldenSpec = readGoldenSpecMarker(candidate) ?: GoldenCheckSpecDto()
                val golden = SqliteGoldenPackValidator.validate(
                    dbFile = candidate,
                    expectedUserVersion = EXPECTED_SCHEMA_VERSION,
                    probeTable = probeTable,
                    probeColumn = probeColumn,
                    goldenCheck = persistedGoldenSpec
                )
                if (!golden.isValid) {
                    Log.w(TAG, "Skipping imported pack failing golden/schema check (${candidate.name}): ${golden.errors}")
                    continue
                }
                val packId = meta["pack_id"]?.takeIf { it.isNotBlank() } ?: packDir.name
                val cityCode = meta["city_code"]?.takeIf { it.isNotBlank() }
                val version = meta["data_version"]?.toIntOrNull()?.coerceAtLeast(1)
                    ?: parseVersionFromFilename(candidate.name).coerceAtLeast(1)
                synchronized(activePacksLock) {
                    val existing = activePackFiles[packId]
                    if (existing == null || version >= existing.version) {
                        activePackFiles[packId] = ActivePackRecord(
                            packId = packId,
                            packType = packType,
                            displayName = buildDisplayName(packId, packType, cityCode),
                            cityCode = cityCode,
                            version = version,
                            dbFile = candidate,
                            isBuiltInFallback = false,
                            updatedAtMillis = candidate.lastModified()
                        )
                    }
                }
                break
            }
        }
    }

    private fun parseVersionFromFilename(fileName: String): Int {
        return VERSIONED_DB_NAME_REGEX.find(fileName)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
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
        DataPackType.CORE_PHARMA -> appContext.getString(R.string.datapack_name_core_pharma, packId)
        DataPackType.PHARMA_OVERLAY -> appContext.getString(R.string.datapack_name_pharma_overlay, packId)
        DataPackType.PHARMA_EXTENSION -> appContext.getString(R.string.datapack_name_pharma_extension, packId)
        DataPackType.REGION_PHARMACY -> appContext.getString(R.string.datapack_name_region_pharmacy, cityCode ?: packId)
        DataPackType.OCR_MODEL -> appContext.getString(R.string.datapack_name_ocr_model, packId)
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
                    throw IOException("ZIP archive contains unsafe path entry")
                }
                val baseName = entryName.substringAfterLast('/')
                when {
                    baseName.equals("manifest.json", ignoreCase = true) -> {
                        if (manifestJson != null) {
                            throw IOException("ZIP archive must contain only a single manifest.json")
                        }
                        val manifestOut = ByteArrayOutputStream()
                        var manifestBytes = 0L
                        while (true) {
                            val n = zis.read(buffer)
                            if (n < 0) break
                            manifestBytes += n
                            totalExtracted += n
                            if (manifestBytes > MAX_MANIFEST_BYTES || totalExtracted > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                                throw IOException("ZIP manifest exceeds size limit")
                            }
                            manifestOut.write(buffer, 0, n)
                        }
                        manifestJson = manifestOut.toByteArray().toString(Charsets.UTF_8)
                    }
                    baseName.endsWith(".db", ignoreCase = true) ||
                        baseName.endsWith(".db.gz", ignoreCase = true) -> {
                        if (hasArtifact) {
                            throw IOException("ZIP archive must contain only a single data pack artifact")
                        }
                        FileOutputStream(artifactOut).use { fos ->
                            while (true) {
                                val n = zis.read(buffer)
                                if (n < 0) break
                                totalExtracted += n
                                if (totalExtracted > MAX_IMPORT_UNCOMPRESSED_BYTES) {
                                    throw IOException("ZIP extracted artifact exceeds size limit")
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
                    throw IOException("Input stream exceeds size limit ($maxBytes bytes)")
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
                    throw IOException("File exceeds size limit ($maxBytes bytes)")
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
                        throw IOException("Uncompressed output exceeds size limit ($maxUncompressedBytes bytes)")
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

    private fun goldenSpecMarkerFile(dbFile: File): File = File("${dbFile.absolutePath}.golden.json")

    private fun writeSha256Marker(dbFile: File, hexSha256: String) {
        runCatching {
            sha256MarkerFile(dbFile).writeText(hexSha256, Charsets.UTF_8)
        }
    }

    private fun writeGoldenSpecMarker(dbFile: File, spec: GoldenCheckSpecDto) {
        runCatching {
            if (spec.minTableRows.isEmpty() && spec.requiredProbeIds.isEmpty()) {
                goldenSpecMarkerFile(dbFile).delete()
                return
            }
            val payload = GOLDEN_SPEC_JSON.encodeToString(GoldenCheckSpecDto.serializer(), spec)
            goldenSpecMarkerFile(dbFile).writeText(payload, Charsets.UTF_8)
        }
    }

    private fun readGoldenSpecMarker(dbFile: File): GoldenCheckSpecDto? {
        val marker = goldenSpecMarkerFile(dbFile)
        if (!marker.isFile) return null
        return runCatching {
            GOLDEN_SPEC_JSON.decodeFromString(GoldenCheckSpecDto.serializer(), marker.readText(Charsets.UTF_8))
        }.getOrNull()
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
        val keepGolden = goldenSpecMarkerFile(keepDbFile).name
        packDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != keepDbFile.name && f.name != keepMarker && f.name != keepGolden) {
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
        private val VERSIONED_DB_NAME_REGEX = Regex("^v(\\d+)_")
        private val GOLDEN_SPEC_JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
