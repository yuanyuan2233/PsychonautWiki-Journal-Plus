package com.isaakhanimann.journal.data.room.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 补药策略扩展元数据（序列化存于 [InventoryReplenishmentPolicy.metaJson]），
 * 用于保存处方日用量基线以便在未建服药计划或尚无消耗流水时立即预测可用天数与不足预警。
 */
@Serializable
data class ReplenishmentPolicyMeta(
    val prescribedDailyQty: Double? = null,
    val prescribedDailyUnit: String? = null,
    val prescribedSigText: String? = null,
    val sourcePrescriptionUid: String? = null
)

object PolicyMetaCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun decode(metaJson: String?): ReplenishmentPolicyMeta? {
        val trimmed = metaJson?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return runCatching { json.decodeFromString<ReplenishmentPolicyMeta>(trimmed) }.getOrNull()
    }

    fun decodePrescribedDailyQty(metaJson: String?): Double? {
        return decode(metaJson)
            ?.prescribedDailyQty
            ?.takeIf { it.isFinite() && it > 0.0 }
    }

    fun mergePrescribedDailyQty(
        existingMetaJson: String?,
        dailyQty: Double?,
        unit: String?,
        sigText: String?,
        prescriptionUid: String?
    ): String? {
        val validDaily = dailyQty?.takeIf { it.isFinite() && it > 0.0 }
        val existing = decode(existingMetaJson)
        val merged = ReplenishmentPolicyMeta(
            prescribedDailyQty = validDaily ?: existing?.prescribedDailyQty,
            prescribedDailyUnit = unit?.takeIf { it.isNotBlank() } ?: existing?.prescribedDailyUnit,
            prescribedSigText = sigText?.takeIf { it.isNotBlank() } ?: existing?.prescribedSigText,
            sourcePrescriptionUid = prescriptionUid?.takeIf { it.isNotBlank() } ?: existing?.sourcePrescriptionUid
        )
        if (merged.prescribedDailyQty == null &&
            merged.prescribedDailyUnit == null &&
            merged.prescribedSigText == null &&
            merged.sourcePrescriptionUid == null
        ) {
            return existingMetaJson
        }
        return runCatching { json.encodeToString(merged) }.getOrNull() ?: existingMetaJson
    }
}
