package com.isaakhanimann.journal.data.room

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class Migration9To13Test {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @Test
    @Throws(IOException::class)
    fun migrate9To13_preservesLegacyDataBackfillsMemoryStatesAndCreatesV13Tables() {
        helper.createDatabase(TEST_DB, 9).use { db ->
            db.execSQL(
                "INSERT INTO `Experience` (`id`, `title`, `text`, `creationDate`, `sortDate`, `isFavorite`, `isRoutineOnly`, `name`, `longitude`, `latitude`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1, "日常体验", "备注", 1650000L, 1650000L, 1, 0, null, null, null)
            )
            db.execSQL(
                "INSERT INTO `CustomSubstance` (`id`, `name`, `units`, `description`) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(1, "DupSub", "mg", "keep first")
            )
            db.execSQL(
                "INSERT INTO `CustomSubstance` (`id`, `name`, `units`, `description`) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(2, "DupSub", "mg", "duplicate to dedupe in 9->10")
            )
            db.execSQL(
                "INSERT INTO `CustomUnit` (`id`, `substanceName`, `name`, `creationDate`, `administrationRoute`, `dose`, `estimatedDoseStandardDeviation`, `isEstimate`, `isArchived`, `unit`, `unitPlural`, `originalUnit`, `note`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(10, "DupSub", "片", 1650000L, "ORAL", 10.0, null, 0, 0, "片", "片", "mg", "")
            )
            db.execSQL(
                "INSERT INTO `MedicationSchedule` (`id`, `substanceName`, `administrationRoute`, `customUnitId`, `consumerName`, `isEnabled`, `notifyOnTrigger`, `recurrenceType`, `daysOfWeekMask`, `intervalDays`, `intervalMinutes`, `cycleOnDays`, `cycleOffDays`, `timeSlotsJson`, `anchorEpochMillis`, `startEpochDay`, `endEpochDay`, `maxOccurrences`, `customHalfLifeHours`, `note`, `createdAt`, `updatedAt`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(20, "DupSub", "ORAL", 10, null, 1, 1, "DAILY", 127, 1, 480, 5, 2, "[]", 1650000000L, null, null, null, null, null, 1650000L, 1650000L)
            )
            db.execSQL(
                "INSERT INTO `Ingestion` (`id`, `substanceName`, `time`, `endTime`, `creationDate`, `administrationRoute`, `dose`, `isDoseAnEstimate`, `estimatedDoseStandardDeviation`, `units`, `experienceId`, `notes`, `stomachFullness`, `consumerName`, `customUnitId`, `isConfirmed`, `routineScheduleId`, `scheduledEpochMillis`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(30, "DupSub", 1650000L, null, 1650000L, "ORAL", 10.0, 0, null, "mg", 1, null, null, null, 10, 1, 20, 1650000000L)
            )
            db.execSQL(
                "INSERT INTO `RoutineOccurrence` (`id`, `scheduleId`, `slotId`, `scheduledEpochMillis`, `status`, `ingestionId`, `handledAt`) VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(61, 20, "s_confirmed", 1650000000L, "CONFIRMED", 30, 1650000L)
            )
            db.execSQL(
                "INSERT INTO `RoutineOccurrence` (`id`, `scheduleId`, `slotId`, `scheduledEpochMillis`, `status`, `ingestionId`, `handledAt`) VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(62, 20, "s_skipped", 1650010000L, "SKIPPED", null, 1650010L)
            )
            db.execSQL(
                "INSERT INTO `RoutineOccurrence` (`id`, `scheduleId`, `slotId`, `scheduledEpochMillis`, `status`, `ingestionId`, `handledAt`) VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(63, 20, "s_unconfirmed", 1650020000L, "RECORDED_UNCONFIRMED", null, 1650020L)
            )
        }

        helper.runMigrationsAndValidate(
            TEST_DB,
            13,
            true,
            AppDatabase.MIGRATION_9_10,
            AppDatabase.MIGRATION_10_11,
            AppDatabase.MIGRATION_11_12,
            AppDatabase.MIGRATION_12_13
        ).use { db ->
            assertEquals(1, countRows(db, "CustomSubstance"))
            assertEquals(1, countRows(db, "UserProfile"))
            assertEquals(0, countRows(db, "PrescriptionRecord"))

            val statesBySlot = mutableMapOf<String, String>()
            db.query("SELECT `slotId`, `memoryState` FROM `RoutineOccurrence`").use { c ->
                while (c.moveToNext()) {
                    statesBySlot[c.getString(0)] = c.getString(1)
                }
            }
            assertEquals("TAKEN_CONFIRMED", statesBySlot["s_confirmed"])
            assertEquals("SKIPPED", statesBySlot["s_skipped"])
            assertEquals("DUE", statesBySlot["s_unconfirmed"])
        }
    }

    private fun countRows(db: SupportSQLiteDatabase, tableName: String): Int {
        db.query("SELECT COUNT(*) FROM `$tableName`").use { c ->
            assertTrue(c.moveToFirst())
            return c.getInt(0)
        }
    }

    companion object {
        private const val TEST_DB = "migration-v9-to-v13-test"
    }
}
