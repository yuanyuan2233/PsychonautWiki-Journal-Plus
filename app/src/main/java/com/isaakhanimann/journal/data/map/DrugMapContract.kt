package com.isaakhanimann.journal.data.map

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 地理坐标系标识（仅冻结结构，不在 Stage 0 硬编码具体坐标数据）。
 */
@Serializable
enum class CoordinateCrs {
    WGS84,
    GCJ02,
    UNKNOWN
}

@Serializable
data class GeoCoordinate(
    val latitude: Double,
    val longitude: Double,
    val crs: CoordinateCrs = CoordinateCrs.WGS84
)

/**
 * 地图视野边界模型。
 */
@Serializable
data class MapCameraBounds(
    val northLatitude: Double,
    val southLatitude: Double,
    val eastLongitude: Double,
    val westLongitude: Double,
    val crs: CoordinateCrs = CoordinateCrs.WGS84
)

/**
 * 药房 POI 领域模型（对应 region-pharmacy-schema-v1.sql）。
 */
@Serializable
data class PharmacyPoiDto(
    val pharmacyId: String,
    val regionCode: String,
    val nameZh: String,
    val addressZh: String,
    val districtZh: String? = null,
    val coordinate: GeoCoordinate,
    val isMedicalInsurance: Boolean = false,
    val is24h: Boolean = false,
    val phone: String? = null,
    val openingHoursZh: String? = null,
    val snapshotDate: String
)

/**
 * 药房供给提示领域模型。
 */
@Serializable
data class PharmacyCatalogHintDto(
    val pharmacyId: String,
    val conceptId: String,
    val variantId: String? = null,
    val availabilityTag: String,
    val lastVerifiedDate: String? = null,
    val sourceType: String
)

data class PharmacyQueryFilter(
    val regionCode: String? = null,
    val query: String? = null,
    val conceptId: String? = null,
    val bounds: MapCameraBounds? = null,
    val medicalInsuranceOnly: Boolean = false,
    val open24hOnly: Boolean = false,
    val limit: Int = 100
)

data class CloudMapStyleConfig(
    val styleId: String,
    val styleUrl: String? = null,
    val styleJsonFallback: String? = null,
    val displayCrs: CoordinateCrs = CoordinateCrs.WGS84
)

/**
 * MapLibre 云端矢量底图样式提供器契约。
 */
interface CloudMapStyleProvider {
    suspend fun getStyleConfig(isDarkTheme: Boolean): CloudMapStyleConfig
}

/**
 * 药物地图只读检索与区域包查询契约。
 */
interface DrugMapRepository {
    val availableRegionsFlow: Flow<List<String>>
    suspend fun queryPharmacies(filter: PharmacyQueryFilter): List<PharmacyPoiDto>
    suspend fun getPharmacyById(pharmacyId: String): PharmacyPoiDto?
    suspend fun getCatalogHintsForPharmacy(pharmacyId: String): List<PharmacyCatalogHintDto>
    suspend fun getRegionDefaultBounds(regionCode: String): MapCameraBounds?
}
