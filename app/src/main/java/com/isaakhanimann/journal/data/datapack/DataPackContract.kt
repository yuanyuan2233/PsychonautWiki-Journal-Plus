package com.isaakhanimann.journal.data.datapack

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 单文件无状态签名信封（对应 docs/contracts/manifest-v1.schema.json）。
 * 验签必须作用于原始 payloadUtf8 字节，通过后再反序列化为 ManifestPayload。
 */
@Serializable
data class SignedManifestEnvelope(
    @SerialName("schema_version")
    val schemaVersion: Int,
    @SerialName("key_id")
    val keyId: String,
    @SerialName("payload_utf8")
    val payloadUtf8: String,
    @SerialName("signature_base64")
    val signatureBase64: String
)

/**
 * 验签通过后的清单内层载荷。
 */
@Serializable
data class ManifestPayload(
    @SerialName("manifest_version")
    val manifestVersion: Int,
    @SerialName("issued_at")
    val issuedAt: String,
    @SerialName("expires_at")
    val expiresAt: String,
    @SerialName("pack_schema_version")
    val packSchemaVersion: Int,
    @SerialName("revoked_versions")
    val revokedVersions: Map<String, List<Int>> = emptyMap(),
    @SerialName("packs")
    val packs: List<DataPackDescriptor> = emptyList()
)

@Serializable
enum class DataPackType {
    CORE_PHARMA,
    REGION_PHARMACY,
    AUXILIARY
}

@Serializable
data class DataPackDescriptor(
    @SerialName("pack_id")
    val packId: String,
    @SerialName("pack_type")
    val packType: DataPackType,
    @SerialName("region_code")
    val regionCode: String? = null,
    @SerialName("version")
    val version: Int,
    @SerialName("requires")
    val requires: List<String> = emptyList(),
    @SerialName("artifacts")
    val artifacts: List<DataPackArtifact> = emptyList(),
    @SerialName("patches")
    val patches: List<DataPackPatch> = emptyList(),
    @SerialName("golden_check")
    val goldenCheck: GoldenCheckSpec = GoldenCheckSpec()
)

@Serializable
data class DataPackArtifact(
    @SerialName("url")
    val url: String,
    @SerialName("sha256")
    val sha256: String,
    @SerialName("compressed_size")
    val compressedSize: Long,
    @SerialName("uncompressed_size")
    val uncompressedSize: Long
)

@Serializable
data class DataPackPatch(
    @SerialName("from_version")
    val fromVersion: Int,
    @SerialName("url")
    val url: String,
    @SerialName("sha256")
    val sha256: String,
    @SerialName("compressed_size")
    val compressedSize: Long
)

@Serializable
data class GoldenCheckSpec(
    @SerialName("min_table_rows")
    val minTableRows: Map<String, Int> = emptyMap(),
    @SerialName("required_probe_ids")
    val requiredProbeIds: List<String> = emptyList()
)

enum class DataPackInstallStatus {
    NOT_INSTALLED,
    DOWNLOADING,
    VERIFYING,
    INSTALLED,
    FAILED,
    REVOKED
}

data class InstalledDataPackState(
    val packId: String,
    val packType: DataPackType,
    val regionCode: String? = null,
    val installedVersion: Int? = null,
    val availableVersion: Int? = null,
    val status: DataPackInstallStatus = DataPackInstallStatus.NOT_INSTALLED,
    val localFilePath: String? = null,
    val lastErrorMessage: String? = null
)

sealed interface DataPackSyncResult {
    data class Success(val manifestVersion: Int, val updatedPackIds: List<String>) : DataPackSyncResult
    data object SkippedPureOffline : DataPackSyncResult
    data class Failure(val reason: String, val cause: Throwable? = null) : DataPackSyncResult
}

/**
 * 云端分片包 API 端点提供器（隔离生产/自建/Mock 端点）。
 */
interface DataPackEndpointProvider {
    fun getManifestUrl(): String
    fun resolveArtifactUrl(rawUrl: String): String
    fun getTrustedPublicKeyBase64(keyId: String): String?
}

/**
 * 分片数据包管理器契约（含纯离线模式开关流）。
 */
interface DataPackManager {
    val isPureOfflineEnabledFlow: Flow<Boolean>
    val installedPacksFlow: Flow<List<InstalledDataPackState>>

    suspend fun setPureOfflineEnabled(enabled: Boolean)
    suspend fun refreshManifest(): DataPackSyncResult
    suspend fun installOrUpdatePack(packId: String): DataPackSyncResult
    suspend fun removePack(packId: String): Boolean
    suspend fun getActivePackFilePath(packId: String): String?
}
