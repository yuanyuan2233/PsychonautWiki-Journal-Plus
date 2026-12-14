package com.isaakhanimann.journal.data.datapack

import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 区域使用习惯预设（与界面语言解耦：允许英文系统在国内、或中文系统在海外按需切换）。
 */
@Serializable
enum class RegionProfile {
    AUTO,
    CN,
    GLOBAL
}

/**
 * 分片数据包类型（对齐 manifest-v1.schema.json 并预留增量覆盖与专题自选扩展包）。
 */
@Serializable
enum class DataPackType {
    CORE_PHARMA,
    PHARMA_OVERLAY,
    PHARMA_EXTENSION,
    REGION_PHARMACY,
    OCR_MODEL
}

@Serializable
data class InstalledDataPackState(
    val packId: String,
    val packType: DataPackType,
    val displayName: String,
    val cityCode: String? = null,
    val installedVersion: Int? = null,
    val remoteAvailableVersion: Int? = null,
    val localSizeBytes: Long = 0L,
    val lastUpdatedEpochMillis: Long? = null,
    val lastAccessedEpochMillis: Long? = null,
    val isBuiltInFallback: Boolean = false
)

sealed interface DataPackSyncResult {
    data class Success(val updatedPackIds: List<String>) : DataPackSyncResult
    data object BlockedPureOffline : DataPackSyncResult
    data class Failed(
        val reason: String,
        val messageCode: DomainMessageCode = DomainMessageCode.DATAPACK_IMPORT_FAILED
    ) : DataPackSyncResult
}

/**
 * 静态数据包镜像源配置接口（零硬编码商业 Key，支持国内/海外镜像源配置）。
 */
interface DataPackEndpointProvider {
    fun getManifestUrl(regionProfile: RegionProfile): String
}

/**
 * 分片数据包管理与纯离线总开关契约（支持按需下载、本地 SAF 导入与温和体积提醒）。
 */
interface DataPackManager {
    val isPureOfflineEnabledFlow: Flow<Boolean>
    val regionProfileFlow: Flow<RegionProfile>
    val installedPacksFlow: Flow<List<InstalledDataPackState>>

    suspend fun setPureOfflineEnabled(enabled: Boolean)
    suspend fun setRegionProfile(profile: RegionProfile)
    suspend fun refreshManifest(): DataPackSyncResult
    suspend fun installOrUpdatePack(packId: String): DataPackSyncResult
    suspend fun importLocalPackFile(
        filePath: String,
        packTypeHint: DataPackType? = null,
        manifestJson: String? = null,
        allowUnsignedForDebug: Boolean = false
    ): DataPackSyncResult

    suspend fun importLocalPackUri(
        uriString: String,
        packTypeHint: DataPackType? = null,
        allowUnsignedForDebug: Boolean = false
    ): DataPackSyncResult

    suspend fun removePack(packId: String): Boolean
    suspend fun getActivePackFilePath(packId: String): String?
    suspend fun getActivePharmaPackPaths(): List<String>
}
