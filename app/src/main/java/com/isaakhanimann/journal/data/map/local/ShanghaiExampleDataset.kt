package com.isaakhanimann.journal.data.map.local

import com.isaakhanimann.journal.data.map.CoordinateCrs
import com.isaakhanimann.journal.data.map.GeoCoordinate
import com.isaakhanimann.journal.data.map.MapCameraBounds
import com.isaakhanimann.journal.data.map.PharmacyCatalogHintDto
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.data.map.PharmacyQueryFilter
import java.util.UUID

/**
 * 上海市（cn-shanghai）默认例图常量与用户确认的 4 家实录医疗机构示例数据集。
 *
 * - 所有主键均采用基于规范键的确定性 UUID，避免手工硬编码非标准主键。
 * - 坐标统一为 WGS84，用于 MapLibre 上海市中心例图展示与离线兜底检索。
 * - 药品关联复用仓库既有的咪达唑仑（Midazolam）概念，不含任何个人身份或就诊隐私。
 */
object ShanghaiExampleDataset {

    const val DEFAULT_REGION_CODE: String = "cn-shanghai"
    const val DEFAULT_REGION_PACK_ID: String = "region-cn-shanghai"
    const val DEFAULT_REGION_NAME_ZH: String = "上海市"

    const val SHANGHAI_CENTER_LAT: Double = 31.2304
    const val SHANGHAI_CENTER_LNG: Double = 121.4737
    const val SHANGHAI_DEFAULT_ZOOM: Double = 10.6

    val SHANGHAI_DEFAULT_BOUNDS: MapCameraBounds = MapCameraBounds(
        northLatitude = 31.46,
        southLatitude = 31.02,
        eastLongitude = 121.66,
        westLongitude = 121.18,
        crs = CoordinateCrs.WGS84
    )

    const val MIDAZOLAM_CONCEPT_ID: String = "concept_midazolam_ir_tab"
    const val MIDAZOLAM_GENERIC_NAME_ZH: String = "马来酸咪达唑仑片"
    const val MIDAZOLAM_GENERIC_NAME_EN: String = "Midazolam"
    const val MIDAZOLAM_APPROVAL_NUMBER: String = "国药准字H20041869"
    const val SNAPSHOT_DATE: String = "2026-12-02"

    fun deterministicPharmacyUuid(canonicalSlug: String): String =
        UUID.nameUUIDFromBytes("journal-drugmap:$DEFAULT_REGION_CODE:$canonicalSlug".toByteArray(Charsets.UTF_8))
            .toString()

    val UUID_BAOSHAN_TCM_WM: String = deterministicPharmacyUuid("baoshan-tcm-wm-hospital")
    val UUID_HONGKOU_JIANGWAN: String = deterministicPharmacyUuid("hongkou-jiangwan-hospital")
    val UUID_HUADONG_HOSPITAL: String = deterministicPharmacyUuid("fudan-huadong-hospital")
    val UUID_EIGHTH_PEOPLES: String = deterministicPharmacyUuid("shanghai-8th-peoples-hospital")

    val CONFIRMED_HOSPITALS: List<PharmacyPoiDto> = listOf(
        PharmacyPoiDto(
            pharmacyId = UUID_BAOSHAN_TCM_WM,
            regionCode = DEFAULT_REGION_CODE,
            nameZh = "上海市宝山区中西医结合医院",
            addressZh = "上海市宝山区友谊路181号",
            districtZh = "宝山区",
            coordinate = GeoCoordinate(
                latitude = 31.408108,
                longitude = 121.479522,
                crs = CoordinateCrs.WGS84
            ),
            isMedicalInsurance = true,
            is24h = false,
            phone = "(021)56601100",
            openingHoursZh = "门诊 07:30-11:00, 12:30-16:30",
            snapshotDate = SNAPSHOT_DATE
        ),
        PharmacyPoiDto(
            pharmacyId = UUID_HONGKOU_JIANGWAN,
            regionCode = DEFAULT_REGION_CODE,
            nameZh = "上海市虹口区江湾医院",
            addressZh = "上海市虹口区场中路22号",
            districtZh = "虹口区",
            coordinate = GeoCoordinate(
                latitude = 31.308943,
                longitude = 121.475861,
                crs = CoordinateCrs.WGS84
            ),
            isMedicalInsurance = true,
            is24h = false,
            phone = "(021)65422593",
            openingHoursZh = "门诊 07:30-11:45, 13:00-17:00",
            snapshotDate = SNAPSHOT_DATE
        ),
        PharmacyPoiDto(
            pharmacyId = UUID_HUADONG_HOSPITAL,
            regionCode = DEFAULT_REGION_CODE,
            nameZh = "复旦大学附属华东医院",
            addressZh = "上海市静安区延安西路221号",
            districtZh = "静安区",
            coordinate = GeoCoordinate(
                latitude = 31.220197,
                longitude = 121.437035,
                crs = CoordinateCrs.WGS84
            ),
            isMedicalInsurance = true,
            is24h = false,
            phone = "(021)62483180",
            openingHoursZh = "门诊 07:30-11:30, 13:00-16:30",
            snapshotDate = SNAPSHOT_DATE
        ),
        PharmacyPoiDto(
            pharmacyId = UUID_EIGHTH_PEOPLES,
            regionCode = DEFAULT_REGION_CODE,
            nameZh = "上海市第八人民医院",
            addressZh = "上海市徐汇区漕宝路8号",
            districtZh = "徐汇区",
            coordinate = GeoCoordinate(
                latitude = 31.169205,
                longitude = 121.428621,
                crs = CoordinateCrs.WGS84
            ),
            isMedicalInsurance = true,
            is24h = false,
            phone = "(021)34284588",
            openingHoursZh = "门诊 07:00-11:30, 12:30-16:30",
            snapshotDate = SNAPSHOT_DATE
        )
    )

    val CONFIRMED_CATALOG_HINTS: Map<String, List<PharmacyCatalogHintDto>> =
        CONFIRMED_HOSPITALS.associate { poi ->
            poi.pharmacyId to listOf(
                PharmacyCatalogHintDto(
                    pharmacyId = poi.pharmacyId,
                    conceptId = MIDAZOLAM_CONCEPT_ID,
                    variantId = null,
                    availabilityTag = "CONTROLLED_PSYCH_II",
                    lastVerifiedDate = SNAPSHOT_DATE,
                    sourceType = "USER_CONFIRMED_SIGHTING"
                )
            )
        }

    /**
     * 仅保留与医疗机构客观流程相关的脱敏备注，绝不包含任何个人身份或服药档案。
     */
    val HOSPITAL_DISPENSING_NOTES_ZH: Map<String, String> = mapOf(
        UUID_BAOSHAN_TCM_WM to "三甲中西医结合医院；实录提示支持既往咪达唑仑用药史开方，单次约 14 天用量（以面诊时实际规章为准）。",
        UUID_HONGKOU_JIANGWAN to "二甲医院；实录提示就诊流程较快，初诊可能需查验上级医院既往处方，单次示例 10 片。",
        UUID_HUADONG_HOSPITAL to "三甲综合医院；实录确认有咪达唑仑供应，具体开方规则以线下专科门诊为准。",
        UUID_EIGHTH_PEOPLES to "二甲综合医院；实录确认有咪达唑仑供应，具体开方规则以线下专科门诊为准。"
    )

    fun filterShowcasePois(filter: PharmacyQueryFilter): List<PharmacyPoiDto> {
        val targetRegion = filter.regionCode?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedQuery = filter.query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val targetConcept = filter.conceptId?.trim()?.takeIf { it.isNotEmpty() }
        return CONFIRMED_HOSPITALS.filter { poi ->
            if (targetRegion != null && poi.regionCode != targetRegion) return@filter false
            if (filter.medicalInsuranceOnly && !poi.isMedicalInsurance) return@filter false
            if (filter.open24hOnly && !poi.is24h) return@filter false
            filter.bounds?.let { b ->
                if (poi.coordinate.latitude !in b.southLatitude..b.northLatitude ||
                    poi.coordinate.longitude !in b.westLongitude..b.eastLongitude
                ) {
                    return@filter false
                }
            }
            if (targetConcept != null) {
                val hints = CONFIRMED_CATALOG_HINTS[poi.pharmacyId].orEmpty()
                val matchesConcept = hints.any { it.conceptId == targetConcept } ||
                    targetConcept.contains("midazolam", ignoreCase = true)
                if (!matchesConcept) return@filter false
            }
            if (normalizedQuery != null) {
                val matchesText = poi.nameZh.lowercase().contains(normalizedQuery) ||
                    poi.addressZh.lowercase().contains(normalizedQuery) ||
                    (poi.districtZh?.lowercase()?.contains(normalizedQuery) == true) ||
                    MIDAZOLAM_GENERIC_NAME_ZH.contains(normalizedQuery) ||
                    MIDAZOLAM_GENERIC_NAME_EN.lowercase().contains(normalizedQuery) ||
                    "咪达唑仑".contains(normalizedQuery)
                if (!matchesText) return@filter false
            }
            true
        }.take(filter.limit.coerceIn(1, 500))
    }
}
