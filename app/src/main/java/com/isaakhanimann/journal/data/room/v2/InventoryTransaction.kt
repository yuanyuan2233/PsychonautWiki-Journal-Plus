package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import java.util.UUID

/**
 * 不可变库存账本流水表（永不自动剪枝删除）。
 */
@Entity(
    tableName = "InventoryTransaction",
    foreignKeys = [
        ForeignKey(
            entity = InventoryBatch::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Ingestion::class,
            parentColumns = ["id"],
            childColumns = ["ingestionId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["batchId", "createdAt"]),
        Index(value = ["ingestionId"]),
        Index(value = ["profileId", "createdAt"])
    ]
)
data class InventoryTransaction(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = UserProfile.DEFAULT_ID,
    val batchId: Long,
    val ingestionId: Int? = null,
    val txType: InventoryTxType,
    val deltaQty: Double,
    val balanceAfter: Double,
    val reasonCode: String? = null,
    val note: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val metaJson: String? = null
)
