package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(
    tableName = "SavedPharmacy",
    foreignKeys = [
        ForeignKey(
            entity = UserProfile::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["profileId", "pharmacyId"], unique = true),
        Index(value = ["regionCode"])
    ]
)
data class SavedPharmacy(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val pharmacyId: String,
    val regionCode: String,
    val nameSnapshotZh: String,
    val addressSnapshotZh: String,
    val latitude: Double,
    val longitude: Double,
    val coordinateCrs: String,
    val isMedicalInsurance: Boolean = false,
    val userNote: String? = null,
    val savedAt: Instant = Instant.now()
)
