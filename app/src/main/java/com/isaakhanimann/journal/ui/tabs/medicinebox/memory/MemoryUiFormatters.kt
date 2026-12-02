package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal object MemoryUiFormatters {

    fun formatEpochMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale)
        return formatter.format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))
    }

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        return formatter.format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))
    }

    fun formatInstant(
        instant: Instant,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale)
        return formatter.format(instant.atZone(zoneId))
    }

    @StringRes
    fun memoryStateLabelRes(state: MedicationMemoryState): Int {
        return when (state) {
            MedicationMemoryState.SCHEDULED -> R.string.memory_state_scheduled
            MedicationMemoryState.DUE -> R.string.memory_state_due
            MedicationMemoryState.SNOOZED -> R.string.memory_state_snoozed
            MedicationMemoryState.UNCERTAIN_MEMORY -> R.string.memory_state_uncertain
            MedicationMemoryState.TAKEN_CONFIRMED -> R.string.memory_state_taken_confirmed
            MedicationMemoryState.MISSED_WINDOW -> R.string.memory_state_missed_window
            MedicationMemoryState.LATE_TAKEN -> R.string.memory_state_late_taken
            MedicationMemoryState.SKIPPED -> R.string.memory_state_skipped
        }
    }

    @Composable
    fun memoryStateColors(state: MedicationMemoryState): Pair<Color, Color> {
        return when (state) {
            MedicationMemoryState.TAKEN_CONFIRMED,
            MedicationMemoryState.LATE_TAKEN ->
                MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED ->
                MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer

            MedicationMemoryState.UNCERTAIN_MEMORY ->
                MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

            MedicationMemoryState.MISSED_WINDOW ->
                MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

            MedicationMemoryState.SCHEDULED,
            MedicationMemoryState.SKIPPED ->
                MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

    @StringRes
    fun replenishmentLevelLabelRes(level: ReplenishmentAlertLevel): Int {
        return when (level) {
            ReplenishmentAlertLevel.OK -> R.string.memory_replenish_level_ok
            ReplenishmentAlertLevel.LOW_SOON -> R.string.memory_replenish_level_low_soon
            ReplenishmentAlertLevel.LOW_URGENT -> R.string.memory_replenish_level_low_urgent
            ReplenishmentAlertLevel.EMPTY -> R.string.memory_replenish_level_empty
        }
    }

    @Composable
    fun replenishmentLevelColors(level: ReplenishmentAlertLevel): Pair<Color, Color> {
        return when (level) {
            ReplenishmentAlertLevel.EMPTY,
            ReplenishmentAlertLevel.LOW_URGENT ->
                MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

            ReplenishmentAlertLevel.LOW_SOON ->
                MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

            ReplenishmentAlertLevel.OK ->
                MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        }
    }

    @StringRes
    fun triggerSourceLabelRes(source: MemoryTriggerSource): Int {
        return when (source) {
            MemoryTriggerSource.ALARM -> R.string.memory_trigger_source_alarm
            MemoryTriggerSource.USER -> R.string.memory_trigger_source_user
            MemoryTriggerSource.BOOT_RECOVERY -> R.string.memory_trigger_source_boot_recovery
            MemoryTriggerSource.TIMEOUT -> R.string.memory_trigger_source_timeout
        }
    }
}
