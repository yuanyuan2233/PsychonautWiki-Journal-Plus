package com.isaakhanimann.journal.data.finder

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 距离比较参考锚点（来自原生单次定位、区县默认中心点或收藏常去药房，统一 WGS84 口径）。
 */
@Serializable
data class GeoAnchorPoint(
    val lat: Double,
    val lng: Double,
    val label: String,
    val source: GeoAnchorSource = GeoAnchorSource.DISTRICT_CENTROID
)

@Serializable
enum class GeoAnchorSource {
    DEVICE_SINGLE_LOCATION,
    DISTRICT_CENTROID,
    SAVED_PHARMACY
}

@Serializable
enum class PharmacySortMode {
    DISTANCE_ASC,
    PRICE_ASC
}

/**
 * 找药与距离比较结果项：
 * 严格遵循产品展示红线：
 * 1. 无货项在查询层直接剔除，UI 不展示“有货/无货”状态；
 * 2. 不包含、不展示任何药物种类、处方或管制级别标注。
 */
@Serializable
data class PharmacyDirectoryItem(
    val pharmacyId: String,
    val cityCode: String,
    val name: String,
    val address: String,
    val district: String? = null,
    val lat: Double,
    val lng: Double,
    val distanceMeters: Double? = null,
    val isMedInsurance: Boolean = false,
    val is24h: Boolean = false,
    val phone: String? = null,
    val openHours: String? = null,
    val refPriceCents: Int? = null,
    val snapshotDate: String,
    val isSaved: Boolean = false
)

@Serializable
data class PharmacySearchFilter(
    val cityCode: String = "cn-shanghai",
    val formulationId: String? = null,
    val query: String? = null,
    val medInsuranceOnly: Boolean = false,
    val open24hOnly: Boolean = false,
    val sortMode: PharmacySortMode = PharmacySortMode.DISTANCE_ASC,
    val anchor: GeoAnchorPoint? = null,
    val limit: Int = 100
)

/**
 * 无 MapLibre 渲染引擎的轻量化「查物质 + 比距离 + 常去药房」契约。
 */
interface DrugFinderRepository {
    suspend fun searchPharmacies(filter: PharmacySearchFilter): List<PharmacyDirectoryItem>
    suspend fun listAvailableCities(): List<String>
    fun observeSavedPharmacyIds(): Flow<Set<String>>
    suspend fun toggleSavedPharmacy(item: PharmacyDirectoryItem): Boolean
}

/**
 * 纯 Kotlin Haversine 球面距离计算工具（零三方 SDK，WGS84 直线距离，单位：米）。
 */
object HaversineDistance {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        if (!lat1.isFinite() || !lng1.isFinite() || !lat2.isFinite() || !lng2.isFinite()) {
            return Double.NaN
        }
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val a = sin(dLat / 2.0).pow(2) +
            cos(rLat1) * cos(rLat2) * sin(dLng / 2.0).pow(2)
        val clampedA = a.coerceIn(0.0, 1.0)
        val c = 2.0 * atan2(sqrt(clampedA), sqrt(1.0 - clampedA))
        return EARTH_RADIUS_METERS * c
    }
}
