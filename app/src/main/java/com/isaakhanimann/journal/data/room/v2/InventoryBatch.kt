package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(
    tableName = "InventoryBatch",
    foreignKeys = [
        ForeignKey(
            entity = UserProfile::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["profileId"]),
        Index(value = ["profileId", "conceptId", "isArchived", "expiryEpochDay"]),
        Index(value = ["traceCode20"])
    ]
)
data class InventoryBatch(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val substanceName: String,
    val conceptId: String? = null,
    val variantId: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val expirySyncStatus: String = "NONE",
    val codeType: String = "MANUAL",
    val rawCode: String? = null,
    val traceCode20: String? = null,
    val gs1Serial: String? = null,
    val initialQuantity: Double,
    val remainingQuantity: Double,
    val unit: String,
    val isArchived: Boolean = false,
    val openedAtEpochMillis: Long? = null,
    val notes: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now()
)
