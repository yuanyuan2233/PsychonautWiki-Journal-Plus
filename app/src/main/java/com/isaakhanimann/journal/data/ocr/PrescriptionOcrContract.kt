package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import kotlinx.serialization.Serializable

/**
 * 从处方中提取的用法用量结构化结果（纯 Kotlin，零 Android 依赖）。
 */
@Serializable
data class PrescriptionSig(
    val rawSigText: String? = null,
    val dosePerTake: Double? = null,
    val doseUnit: String? = null,
    val timesPerDay: Double? = null,
    val isPrn: Boolean = false,
    val dailyQtyInBaseUnits: Double? = null,
    val suggestedTimeSlots: List<PrescriptionTimeSlotHint> = emptyList()
)

@Serializable
data class PrescriptionTimeSlotHint(
    val hour: Int,
    val minute: Int
)

/**
 * 处方中拆分出的单条药品入库草稿。
 */
@Serializable
data class PrescriptionParsedItem(
    val drugName: String,
    val brandName: String? = null,
    val releaseMechanism: ReleaseMechanism? = null,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val packSizePerBox: Double? = null,
    val packCount: Double? = null,
    val totalQuantity: Double? = null,
    val quantityUnit: String = "片",
    val needsPackSizeReview: Boolean = false,
    val sig: PrescriptionSig? = null,
    val rawLines: List<String> = emptyList()
)

/**
 * 多页处方照片联合解析后的整单结构化文档。
 */
@Serializable
data class PrescriptionParsedDocument(
    val hospitalName: String? = null,
    val prescriptionDateEpochDay: Long? = null,
    val prescriptionDateRaw: String? = null,
    val items: List<PrescriptionParsedItem> = emptyList(),
    val rawLines: List<String> = emptyList(),
    val contentFingerprint: String = ""
)
