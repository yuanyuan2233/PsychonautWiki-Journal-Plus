package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(
    tableName = "InventoryReplenishmentPolicy",
    foreignKeys = [
        ForeignKey(
            entity = UserProfile::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["profileId", "targetKey"], unique = true),
        Index(value = ["conceptId"])
    ]
)
data class InventoryReplenishmentPolicy(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val targetKey: String,
    val conceptId: String? = null,
    val substanceName: String,
    val baselineMode: String = "ACTIVE_BATCHES_INITIAL",
    val targetStockQuantity: Double? = null,
    val thresholdPercent: Double = 0.25,
    val leadTimeDays: Int = 7,
    val rateMode: String = "AUTO_HYBRID",
    val prnWindowDays: Int = 30,
    val isAlertEnabled: Boolean = true,
    val snoozedUntilEpochMillis: Long? = null,
    val updatedAt: Instant = Instant.now()
)
