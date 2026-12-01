package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 药盒入库快照（序列化存于 InventoryBatch.snapshotJson）。
 * 用于保留拍药盒 OCR / 扫码提取的批文号、NDC、厂商、商品名与剂型信息，
 * 同时为本机历史自学习缓存（含已归档旧盒）提供秒级复原依据。
 */
@Serializable
data class BatchOcrSnapshot(
    val approvalOrNdcRaw: String? = null,
    val approvalOrNdcNormalized: String? = null,
    val manufacturer: String? = null,
    val brandName: String? = null,
    val genericName: String? = null,
    val releaseMechanism: String? = null,
    val specLabel: String? = null,
    val originType: String? = null,
    val note: String? = null
)

object MedicineBoxSnapshotCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encode(snapshot: BatchOcrSnapshot?): String? {
        if (snapshot == null) return null
        val isEmpty = snapshot.approvalOrNdcRaw.isNullOrBlank() &&
            snapshot.approvalOrNdcNormalized.isNullOrBlank() &&
            snapshot.manufacturer.isNullOrBlank() &&
            snapshot.brandName.isNullOrBlank() &&
            snapshot.genericName.isNullOrBlank() &&
            snapshot.releaseMechanism.isNullOrBlank() &&
            snapshot.specLabel.isNullOrBlank() &&
            snapshot.originType.isNullOrBlank() &&
            snapshot.note.isNullOrBlank()
        if (isEmpty) return null
        return runCatching { json.encodeToString(snapshot) }.getOrNull()
    }

    fun decode(rawJson: String?): BatchOcrSnapshot? {
        val trimmed = rawJson?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return runCatching { json.decodeFromString<BatchOcrSnapshot>(trimmed) }.getOrNull()
    }
}
