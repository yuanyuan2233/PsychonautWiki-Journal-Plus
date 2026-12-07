package com.isaakhanimann.journal.data.prescription

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.ocr.PrescriptionTimeSlotHint
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 处方夹中保存的每条药品结构化快照（用于详情展示与“一键续方入库”无损回填）。
 */
@Serializable
data class SavedPrescriptionItemSnapshot(
    val drugName: String,
    val brandName: String? = null,
    val groupKey: String? = null,
    val formulationId: String? = null,
    val variantId: String? = null,
    val releaseMechanism: ReleaseMechanism? = null,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val totalQty: Double,
    val qtyUnit: String,
    val packSizePerBox: Double? = null,
    val packCount: Double? = null,
    val sigText: String? = null,
    val prescribedDailyQty: Double? = null,
    val suggestedTimeSlots: List<PrescriptionTimeSlotHint> = emptyList()
)

object PrescriptionSnapshotCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encodeItems(items: List<SavedPrescriptionItemSnapshot>): String {
        return runCatching { json.encodeToString(items) }.getOrDefault("[]")
    }

    fun decodeItems(rawJson: String?): List<SavedPrescriptionItemSnapshot> {
        val trimmed = rawJson?.trim() ?: return emptyList()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<SavedPrescriptionItemSnapshot>>(trimmed) }
            .getOrDefault(emptyList())
    }

    fun encodeStringList(values: List<String>): String {
        val cleaned = values.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return runCatching { json.encodeToString(cleaned) }.getOrDefault("[]")
    }

    fun decodeStringList(rawJson: String?): List<String> {
        val trimmed = rawJson?.trim() ?: return emptyList()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(trimmed) }
            .getOrDefault(emptyList())
    }
}
