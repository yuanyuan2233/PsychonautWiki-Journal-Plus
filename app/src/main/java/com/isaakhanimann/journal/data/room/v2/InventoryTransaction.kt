package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import java.time.Instant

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
            childColumns = ["relatedIngestionId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = RoutineOccurrence::class,
            parentColumns = ["id"],
            childColumns = ["relatedOccurrenceId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["batchId"]),
        Index(value = ["profileId"]),
        Index(value = ["relatedIngestionId"]),
        Index(value = ["relatedOccurrenceId"])
    ]
)
data class InventoryTransaction(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val batchId: Long,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val txType: String,
    val deltaQuantity: Double,
    val balanceAfter: Double,
    val relatedIngestionId: Int? = null,
    val relatedOccurrenceId: Int? = null,
    val revertedFromTxId: Long? = null,
    val reasonNote: String? = null,
    val createdAt: Instant = Instant.now()
)
