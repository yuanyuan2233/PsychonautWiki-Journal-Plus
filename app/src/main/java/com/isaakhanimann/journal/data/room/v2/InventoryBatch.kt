package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 药盒 / 批次主表：支持大表单聚合（groupKey）、FEFO 扣减（formulationId + expiryEpochDay）、
 * 计数/含量双层换算、拍药盒 OCR 及 20 位国家流转码保留键。
 */
@Entity(
    tableName = "InventoryBatch",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["profileId", "isArchived", "groupKey"]),
        Index(value = ["profileId", "formulationId", "isArchived", "expiryEpochDay"]),
        Index(value = ["profileId", "codeType", "traceCode"])
    ]
)
data class InventoryBatch(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = UserProfile.DEFAULT_ID,
    val groupKey: String,
    val formulationId: String? = null,
    val variantId: String? = null,
    val legacyName: String? = null,
    @ColumnInfo(defaultValue = "'UNKNOWN'")
    val originType: String = "UNKNOWN",
    val snapshotJson: String? = null,
    @ColumnInfo(defaultValue = "'OCR_BOX'")
    val codeType: BatchCodeType = BatchCodeType.OCR_BOX,
    val traceCode: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    @ColumnInfo(defaultValue = "'MANUAL'")
    val expirySource: ExpirySource = ExpirySource.MANUAL,
    @ColumnInfo(defaultValue = "'NOT_NEEDED'")
    val traceSyncState: TraceSyncState = TraceSyncState.NOT_NEEDED,
    val initialQty: Double,
    val currentQty: Double,
    val qtyUnit: String,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val pharmacyId: String? = null,
    val pharmacyName: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isArchived: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val metaJson: String? = null
)
