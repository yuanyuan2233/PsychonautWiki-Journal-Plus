package com.isaakhanimann.journal.data.room.experiences.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.memory.MedicationMemoryState
import java.time.Instant

@Entity(
    foreignKeys = [
        ForeignKey(
            entity = MedicationSchedule::class,
            parentColumns = ["id"],
            childColumns = ["scheduleId"],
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
        Index(value = ["scheduleId", "scheduledEpochMillis", "slotId"], unique = true),
        Index(value = ["ingestionId"]),
        Index(value = ["profileId"]),
        Index(value = ["memoryState"])
    ]
)
data class RoutineOccurrence(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val scheduleId: Int,
    val slotId: String,
    val scheduledEpochMillis: Long,
    val status: RoutineOccurrenceStatus,
    val ingestionId: Int? = null,
    val handledAt: Instant = Instant.now(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = "self",
    @ColumnInfo(defaultValue = "'SCHEDULED'")
    val memoryState: MedicationMemoryState = MedicationMemoryState.SCHEDULED,
    @ColumnInfo(defaultValue = "0")
    val reminderMuted: Boolean = false
)
