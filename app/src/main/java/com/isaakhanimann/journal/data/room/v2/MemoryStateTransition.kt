package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import java.util.UUID

/**
 * 药物记忆状态机不可变审计日志表（支持超期细粒度日志折叠归档）。
 */
@Entity(
    tableName = "MemoryStateTransition",
    foreignKeys = [
        ForeignKey(
            entity = MedicationSchedule::class,
            parentColumns = ["id"],
            childColumns = ["scheduleId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = RoutineOccurrence::class,
            parentColumns = ["id"],
            childColumns = ["occurrenceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Ingestion::class,
            parentColumns = ["id"],
            childColumns = ["ingestionId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = InventoryTransaction::class,
            parentColumns = ["id"],
            childColumns = ["inventoryTxId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["scheduleId"]),
        Index(value = ["occurrenceId", "createdAt"]),
        Index(value = ["ingestionId"]),
        Index(value = ["inventoryTxId"]),
        Index(value = ["createdAt", "isArchived"])
    ]
)
data class MemoryStateTransition(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    @ColumnInfo(defaultValue = "'self'")
    val profileId: String = UserProfile.DEFAULT_ID,
    val scheduleId: Int,
    val occurrenceId: Int,
    val ingestionId: Int? = null,
    val inventoryTxId: Long? = null,
    val fromState: MedicationMemoryState? = null,
    val toState: MedicationMemoryState,
    val eventType: String,
    val triggerSource: MemoryTriggerSource,
    val warningSnapshotJson: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0")
    val isArchived: Boolean = false,
    val metaJson: String? = null
)
