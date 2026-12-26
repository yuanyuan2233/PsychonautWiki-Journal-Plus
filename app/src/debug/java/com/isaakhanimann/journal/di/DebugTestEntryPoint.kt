package com.isaakhanimann.journal.di

import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.v2.JournalBackupCoordinator
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Debug-only Hilt entry point allowing instrumentation E2E tests to inspect real singleton
 * database, coordinator, scheduler, and preferences instances without shipping into release builds.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugTestEntryPoint {
    fun appDatabase(): AppDatabase
    fun coordinator(): MedicationActionCoordinator
    fun schedulerManager(): RoutineSchedulerManager
    fun backupCoordinator(): JournalBackupCoordinator
    fun userPreferences(): UserPreferences
}
