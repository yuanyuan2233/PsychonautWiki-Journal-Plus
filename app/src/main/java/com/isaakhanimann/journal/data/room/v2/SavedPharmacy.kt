package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 收藏 / 常去药房本地快照表。
 */
@Entity(
    tableName = "SavedPharmacy",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["pharmacyId"], unique = true),
        Index(value = ["cityCode"])
    ]
)
data class SavedPharmacy(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    val pharmacyId: String,
    val cityCode: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lng: Double,
    @ColumnInfo(defaultValue = "'WGS84'")
    val coordCrs: String = "WGS84",
    @ColumnInfo(defaultValue = "0")
    val isMedInsurance: Boolean = false,
    val note: String? = null,
    val lastPurchasedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val metaJson: String? = null
)
