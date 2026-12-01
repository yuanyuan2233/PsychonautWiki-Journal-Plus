package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 药物 / 制剂级补药记忆策略表。
 */
@Entity(
    tableName = "InventoryReplenishmentPolicy",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["profileId", "targetScope", "targetKey"], unique = true)
    ]
)
data class InventoryReplenishmentPolicy(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = UserProfile.DEFAULT_ID,
    @ColumnInfo(defaultValue = "'GROUP'")
    val targetScope: ReplenishScope = ReplenishScope.GROUP,
    val targetKey: String,
    @ColumnInfo(defaultValue = "'ACTIVE_BATCHES_INITIAL'")
    val baselineMode: StockBaselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
    val targetQty: Double? = null,
    @ColumnInfo(defaultValue = "20.0")
    val lowPercent: Double = 20.0,
    @ColumnInfo(defaultValue = "7")
    val lowDays: Int = 7,
    @ColumnInfo(defaultValue = "30")
    val lookbackDays: Int = 30,
    val lowAbsQty: Double? = null,
    @ColumnInfo(defaultValue = "30")
    val expiryWarnDays: Int = 30,
    @ColumnInfo(defaultValue = "1")
    val notifyEnabled: Boolean = true,
    val mutedUntil: Long? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val metaJson: String? = null
)
