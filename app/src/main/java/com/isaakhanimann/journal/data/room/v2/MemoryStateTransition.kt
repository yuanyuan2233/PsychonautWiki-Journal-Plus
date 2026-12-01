package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.memory.MedicationMemoryState
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import java.time.Instant

@Entity(
    tableName = "MemoryStateTransition",
    foreignKeys = [
        ForeignKey(
            entity = RoutineOccurrence::class,
            parentColumns = ["id"],
            childColumns = ["occurrenceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Ingestion::class,
            parentColumns = ["id"],
            childColumns = ["relatedIngestionId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["occurrenceId"]),
        Index(value = ["profileId"]),
        Index(value = ["relatedIngestionId"]),
        Index(value = ["transitionedAt"])
    ]
)
data class MemoryStateTransition(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val occurrenceId: Int,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val fromState: MedicationMemoryState? = null,
    val toState: MedicationMemoryState,
    val triggerSource: String,
    val relatedIngestionId: Int? = null,
    val note: String? = null,
    val transitionedAt: Instant = Instant.now()
)
