package com.isaakhanimann.journal.data.room.experiences.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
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
    @ColumnInfo(defaultValue = "'DUE'")
    val memoryState: MedicationMemoryState = MedicationMemoryState.fromLegacyStatus(status),
    val snoozeUntil: Long? = null,
    val alarmDeliveredAt: Long? = null,
    val graceWindowEnd: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val reminderMuted: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val stateVersion: Int = 0
)
