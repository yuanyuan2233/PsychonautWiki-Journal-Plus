package com.isaakhanimann.journal.data.room

import androidx.room.TypeConverter
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import com.isaakhanimann.journal.data.room.v2.OutboxReportType
import com.isaakhanimann.journal.data.room.v2.OutboxStatus
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.room.v2.TimeAnchorMode
import com.isaakhanimann.journal.data.room.v2.TraceSyncState

class RoutineTypeConverters {
    @TypeConverter
    fun fromRecurrenceType(value: RecurrenceType): String = value.name

    @TypeConverter
    fun toRecurrenceType(value: String): RecurrenceType {
        return runCatching { RecurrenceType.valueOf(value) }.getOrDefault(RecurrenceType.DAILY)
    }

    @TypeConverter
    fun fromOccurrenceStatus(value: RoutineOccurrenceStatus): String = value.name

    @TypeConverter
    fun toOccurrenceStatus(value: String): RoutineOccurrenceStatus {
        return runCatching { RoutineOccurrenceStatus.valueOf(value) }
            .getOrDefault(RoutineOccurrenceStatus.RECORDED_UNCONFIRMED)
    }

    @TypeConverter
    fun fromMemoryState(value: MedicationMemoryState): String = value.name

    @TypeConverter
    fun toMemoryState(value: String): MedicationMemoryState {
        return runCatching { MedicationMemoryState.valueOf(value) }
            .getOrDefault(MedicationMemoryState.DUE)
    }

    @TypeConverter
    fun fromTimeAnchorMode(value: TimeAnchorMode): String = value.name

    @TypeConverter
    fun toTimeAnchorMode(value: String): TimeAnchorMode {
        return runCatching { TimeAnchorMode.valueOf(value) }
            .getOrDefault(TimeAnchorMode.LOCAL_WALL_CLOCK)
    }

    @TypeConverter
    fun fromInventoryTxType(value: InventoryTxType): String = value.name

    @TypeConverter
    fun toInventoryTxType(value: String): InventoryTxType {
        return runCatching { InventoryTxType.valueOf(value) }
            .getOrDefault(InventoryTxType.ADJUST)
    }

    @TypeConverter
    fun fromBatchCodeType(value: BatchCodeType): String = value.name

    @TypeConverter
    fun toBatchCodeType(value: String): BatchCodeType {
        return runCatching { BatchCodeType.valueOf(value) }
            .getOrDefault(BatchCodeType.MANUAL)
    }

    @TypeConverter
    fun fromExpirySource(value: ExpirySource): String = value.name

    @TypeConverter
    fun toExpirySource(value: String): ExpirySource {
        return runCatching { ExpirySource.valueOf(value) }
            .getOrDefault(ExpirySource.MANUAL)
    }

    @TypeConverter
    fun fromTraceSyncState(value: TraceSyncState): String = value.name

    @TypeConverter
    fun toTraceSyncState(value: String): TraceSyncState {
        return runCatching { TraceSyncState.valueOf(value) }
            .getOrDefault(TraceSyncState.NOT_NEEDED)
    }

    @TypeConverter
    fun fromReplenishScope(value: ReplenishScope): String = value.name

    @TypeConverter
    fun toReplenishScope(value: String): ReplenishScope {
        return runCatching { ReplenishScope.valueOf(value) }
            .getOrDefault(ReplenishScope.GROUP)
    }

    @TypeConverter
    fun fromStockBaselineMode(value: StockBaselineMode): String = value.name

    @TypeConverter
    fun toStockBaselineMode(value: String): StockBaselineMode {
        return runCatching { StockBaselineMode.valueOf(value) }
            .getOrDefault(StockBaselineMode.ACTIVE_BATCHES_INITIAL)
    }

    @TypeConverter
    fun fromMemoryTriggerSource(value: MemoryTriggerSource): String = value.name

    @TypeConverter
    fun toMemoryTriggerSource(value: String): MemoryTriggerSource {
        return runCatching { MemoryTriggerSource.valueOf(value) }
            .getOrDefault(MemoryTriggerSource.USER)
    }

    @TypeConverter
    fun fromOutboxReportType(value: OutboxReportType): String = value.name

    @TypeConverter
    fun toOutboxReportType(value: String): OutboxReportType {
        return runCatching { OutboxReportType.valueOf(value) }
            .getOrDefault(OutboxReportType.DRUG_SPEC_CORRECTION)
    }

    @TypeConverter
    fun fromOutboxStatus(value: OutboxStatus): String = value.name

    @TypeConverter
    fun toOutboxStatus(value: String): OutboxStatus {
        return runCatching { OutboxStatus.valueOf(value) }
            .getOrDefault(OutboxStatus.DRAFT)
    }
}
