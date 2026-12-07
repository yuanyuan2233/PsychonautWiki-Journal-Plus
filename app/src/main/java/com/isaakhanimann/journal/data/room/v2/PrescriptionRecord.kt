package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 处方存档主表：记录拍照/导入处方元信息、收藏标记、加密原图相对文件名及关联入库批次。
 */
@Entity(
    tableName = "PrescriptionRecord",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["profileId", "isFavorite", "createdAt"]),
        Index(value = ["profileId", "contentFingerprint"])
    ]
)
data class PrescriptionRecord(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = UserProfile.DEFAULT_ID,
    val title: String,
    val hospitalName: String? = null,
    val prescriptionDateEpochDay: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val isFavorite: Boolean = false,
    val photoFilesJson: String = "[]",
    val itemsSnapshotJson: String = "[]",
    val linkedBatchUidsJson: String = "[]",
    val contentFingerprint: String? = null,
    val note: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
