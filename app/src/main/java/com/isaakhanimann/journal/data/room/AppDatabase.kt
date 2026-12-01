/*
 * Copyright (c) 2022-2023. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.data.room

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.isaakhanimann.journal.data.room.experiences.ExperienceDao
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.ColorConverter
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.InstantConverter
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.ShulginRating
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.experiences.entities.TimedNote
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutboxDao
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import com.isaakhanimann.journal.data.room.v2.SavedPharmacy
import com.isaakhanimann.journal.data.room.v2.SavedPharmacyDao
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao

@TypeConverters(InstantConverter::class, ColorConverter::class, RoutineTypeConverters::class)
@Database(
    version = 12,
    entities = [
        Experience::class,
        Ingestion::class,
        SubstanceCompanion::class,
        CustomSubstance::class,
        ShulginRating::class,
        TimedNote::class,
        CustomUnit::class,
        MedicationSchedule::class,
        RoutineOccurrence::class,
        UserProfile::class,
        InventoryBatch::class,
        InventoryTransaction::class,
        InventoryReplenishmentPolicy::class,
        MemoryStateTransition::class,
        SavedPharmacy::class,
        AnonymousContributionOutbox::class
    ],
    autoMigrations = [
        AutoMigration (from = 1, to = 2),
        AutoMigration (from = 2, to = 3),
        AutoMigration (from = 3, to = 4),
        AutoMigration (from = 4, to = 5),
        AutoMigration (from = 5, to = 6),
        AutoMigration (from = 6, to = 7),
        AutoMigration (from = 7, to = 8),
        AutoMigration (from = 8, to = 9),
    ]
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun experienceDao(): ExperienceDao
    abstract fun routineDao(): RoutineDao
    abstract fun userProfileDao(): UserProfileDao
    abstract fun inventoryDao(): InventoryDao
    abstract fun memoryTransitionDao(): MemoryTransitionDao
    abstract fun savedPharmacyDao(): SavedPharmacyDao
    abstract fun anonymousContributionOutboxDao(): AnonymousContributionOutboxDao

    companion object {
        const val SEED_SELF_PROFILE_SQL: String =
            "INSERT OR IGNORE INTO `UserProfile` (`profileId`, `displayName`, `isDefault`, `globalReminderMutedUntilEpochMillis`, `createdAt`, `updatedAt`) VALUES ('self', '本人', 1, NULL, 0, 0)"
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "DELETE FROM `CustomSubstance` WHERE `id` NOT IN (SELECT MIN(`id`) FROM `CustomSubstance` GROUP BY `name`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_CustomSubstance_name` ON `CustomSubstance` (`name`)"
                )

                db.execSQL(
                    "UPDATE `MedicationSchedule` SET `customUnitId` = NULL WHERE `customUnitId` IS NOT NULL AND `customUnitId` NOT IN (SELECT `id` FROM `CustomUnit`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `MedicationSchedule_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `substanceName` TEXT NOT NULL, `administrationRoute` TEXT NOT NULL, `customUnitId` INTEGER, `consumerName` TEXT, `isEnabled` INTEGER NOT NULL, `notifyOnTrigger` INTEGER NOT NULL, `recurrenceType` TEXT NOT NULL, `daysOfWeekMask` INTEGER NOT NULL, `intervalDays` INTEGER NOT NULL, `intervalMinutes` INTEGER NOT NULL, `cycleOnDays` INTEGER NOT NULL, `cycleOffDays` INTEGER NOT NULL, `timeSlotsJson` TEXT NOT NULL, `anchorEpochMillis` INTEGER NOT NULL, `startEpochDay` INTEGER, `endEpochDay` INTEGER, `maxOccurrences` INTEGER, `customHalfLifeHours` REAL, `note` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`customUnitId`) REFERENCES `CustomUnit`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "INSERT INTO `MedicationSchedule_new` (`id`, `substanceName`, `administrationRoute`, `customUnitId`, `consumerName`, `isEnabled`, `notifyOnTrigger`, `recurrenceType`, `daysOfWeekMask`, `intervalDays`, `intervalMinutes`, `cycleOnDays`, `cycleOffDays`, `timeSlotsJson`, `anchorEpochMillis`, `startEpochDay`, `endEpochDay`, `maxOccurrences`, `customHalfLifeHours`, `note`, `createdAt`, `updatedAt`) SELECT `id`, `substanceName`, `administrationRoute`, `customUnitId`, `consumerName`, `isEnabled`, `notifyOnTrigger`, `recurrenceType`, `daysOfWeekMask`, `intervalDays`, `intervalMinutes`, `cycleOnDays`, `cycleOffDays`, `timeSlotsJson`, `anchorEpochMillis`, `startEpochDay`, `endEpochDay`, `maxOccurrences`, `customHalfLifeHours`, `note`, `createdAt`, `updatedAt` FROM `MedicationSchedule`"
                )
                db.execSQL("DROP TABLE `MedicationSchedule`")
                db.execSQL("ALTER TABLE `MedicationSchedule_new` RENAME TO `MedicationSchedule`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MedicationSchedule_customUnitId` ON `MedicationSchedule` (`customUnitId`)"
                )

                db.execSQL(
                    "DELETE FROM `Ingestion` WHERE `experienceId` NOT IN (SELECT `id` FROM `Experience`)"
                )
                db.execSQL(
                    "UPDATE `Ingestion` SET `customUnitId` = NULL WHERE `customUnitId` IS NOT NULL AND `customUnitId` NOT IN (SELECT `id` FROM `CustomUnit`)"
                )
                db.execSQL(
                    "UPDATE `Ingestion` SET `routineScheduleId` = NULL WHERE `routineScheduleId` IS NOT NULL AND `routineScheduleId` NOT IN (SELECT `id` FROM `MedicationSchedule`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `Ingestion_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `substanceName` TEXT NOT NULL, `time` INTEGER NOT NULL, `endTime` INTEGER, `creationDate` INTEGER, `administrationRoute` TEXT NOT NULL, `dose` REAL, `isDoseAnEstimate` INTEGER NOT NULL, `estimatedDoseStandardDeviation` REAL, `units` TEXT, `experienceId` INTEGER NOT NULL, `notes` TEXT, `stomachFullness` TEXT, `consumerName` TEXT, `customUnitId` INTEGER, `isConfirmed` INTEGER NOT NULL DEFAULT 1, `routineScheduleId` INTEGER, `scheduledEpochMillis` INTEGER, FOREIGN KEY(`experienceId`) REFERENCES `Experience`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`customUnitId`) REFERENCES `CustomUnit`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL , FOREIGN KEY(`routineScheduleId`) REFERENCES `MedicationSchedule`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "INSERT INTO `Ingestion_new` (`id`, `substanceName`, `time`, `endTime`, `creationDate`, `administrationRoute`, `dose`, `isDoseAnEstimate`, `estimatedDoseStandardDeviation`, `units`, `experienceId`, `notes`, `stomachFullness`, `consumerName`, `customUnitId`, `isConfirmed`, `routineScheduleId`, `scheduledEpochMillis`) SELECT `id`, `substanceName`, `time`, `endTime`, `creationDate`, `administrationRoute`, `dose`, `isDoseAnEstimate`, `estimatedDoseStandardDeviation`, `units`, `experienceId`, `notes`, `stomachFullness`, `consumerName`, `customUnitId`, `isConfirmed`, `routineScheduleId`, `scheduledEpochMillis` FROM `Ingestion`"
                )
                db.execSQL("DROP TABLE `Ingestion`")
                db.execSQL("ALTER TABLE `Ingestion_new` RENAME TO `Ingestion`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_Ingestion_experienceId` ON `Ingestion` (`experienceId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_Ingestion_customUnitId` ON `Ingestion` (`customUnitId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_Ingestion_routineScheduleId` ON `Ingestion` (`routineScheduleId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_Ingestion_substanceName_time` ON `Ingestion` (`substanceName`, `time`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_Ingestion_time` ON `Ingestion` (`time`)"
                )

                db.execSQL(
                    "DELETE FROM `ShulginRating` WHERE `experienceId` NOT IN (SELECT `id` FROM `Experience`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ShulginRating_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `time` INTEGER, `creationDate` INTEGER, `option` TEXT NOT NULL, `experienceId` INTEGER NOT NULL, FOREIGN KEY(`experienceId`) REFERENCES `Experience`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "INSERT INTO `ShulginRating_new` (`id`, `time`, `creationDate`, `option`, `experienceId`) SELECT `id`, `time`, `creationDate`, `option`, `experienceId` FROM `ShulginRating`"
                )
                db.execSQL("DROP TABLE `ShulginRating`")
                db.execSQL("ALTER TABLE `ShulginRating_new` RENAME TO `ShulginRating`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ShulginRating_experienceId` ON `ShulginRating` (`experienceId`)"
                )

                db.execSQL(
                    "DELETE FROM `TimedNote` WHERE `experienceId` NOT IN (SELECT `id` FROM `Experience`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `TimedNote_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `creationDate` INTEGER NOT NULL, `time` INTEGER NOT NULL, `note` TEXT NOT NULL, `color` TEXT NOT NULL, `experienceId` INTEGER NOT NULL, `isPartOfTimeline` INTEGER NOT NULL, FOREIGN KEY(`experienceId`) REFERENCES `Experience`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "INSERT INTO `TimedNote_new` (`id`, `creationDate`, `time`, `note`, `color`, `experienceId`, `isPartOfTimeline`) SELECT `id`, `creationDate`, `time`, `note`, `color`, `experienceId`, `isPartOfTimeline` FROM `TimedNote`"
                )
                db.execSQL("DROP TABLE `TimedNote`")
                db.execSQL("ALTER TABLE `TimedNote_new` RENAME TO `TimedNote`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_TimedNote_experienceId` ON `TimedNote` (`experienceId`)"
                )

                db.execSQL(
                    "DELETE FROM `RoutineOccurrence` WHERE `scheduleId` NOT IN (SELECT `id` FROM `MedicationSchedule`)"
                )
                db.execSQL(
                    "UPDATE `RoutineOccurrence` SET `ingestionId` = NULL WHERE `ingestionId` IS NOT NULL AND `ingestionId` NOT IN (SELECT `id` FROM `Ingestion`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `RoutineOccurrence_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `scheduleId` INTEGER NOT NULL, `slotId` TEXT NOT NULL, `scheduledEpochMillis` INTEGER NOT NULL, `status` TEXT NOT NULL, `ingestionId` INTEGER, `handledAt` INTEGER NOT NULL, FOREIGN KEY(`scheduleId`) REFERENCES `MedicationSchedule`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`ingestionId`) REFERENCES `Ingestion`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "INSERT INTO `RoutineOccurrence_new` (`id`, `scheduleId`, `slotId`, `scheduledEpochMillis`, `status`, `ingestionId`, `handledAt`) SELECT `id`, `scheduleId`, `slotId`, `scheduledEpochMillis`, `status`, `ingestionId`, `handledAt` FROM `RoutineOccurrence`"
                )
                db.execSQL("DROP TABLE `RoutineOccurrence`")
                db.execSQL("ALTER TABLE `RoutineOccurrence_new` RENAME TO `RoutineOccurrence`")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_RoutineOccurrence_scheduleId_scheduledEpochMillis_slotId` ON `RoutineOccurrence` (`scheduleId`, `scheduledEpochMillis`, `slotId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_RoutineOccurrence_ingestionId` ON `RoutineOccurrence` (`ingestionId`)"
                )
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `halfLifeHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `tMaxHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `washoutHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `bioavailabilityFraction` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `pkRole` TEXT")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `commonDose` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `activeMetaboliteName` TEXT")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `activeMetaboliteHalfLifeHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `onsetHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `peakHours` REAL")
                db.execSQL("ALTER TABLE `CustomSubstance` ADD COLUMN `totalDurationHours` REAL")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. 创建 7 张 v2 新表及其索引
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `UserProfile` (`profileId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `isDefault` INTEGER NOT NULL, `globalReminderMutedUntilEpochMillis` INTEGER, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryBatch` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` TEXT NOT NULL, `substanceName` TEXT NOT NULL, `conceptId` TEXT, `variantId` TEXT, `lotNumber` TEXT, `expiryEpochDay` INTEGER, `expirySyncStatus` TEXT NOT NULL, `codeType` TEXT NOT NULL, `rawCode` TEXT, `traceCode20` TEXT, `gs1Serial` TEXT, `initialQuantity` REAL NOT NULL, `remainingQuantity` REAL NOT NULL, `unit` TEXT NOT NULL, `isArchived` INTEGER NOT NULL, `openedAtEpochMillis` INTEGER, `notes` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`profileId`) REFERENCES `UserProfile`(`profileId`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_profileId` ON `InventoryBatch` (`profileId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_profileId_conceptId_isArchived_expiryEpochDay` ON `InventoryBatch` (`profileId`, `conceptId`, `isArchived`, `expiryEpochDay`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_traceCode20` ON `InventoryBatch` (`traceCode20`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryTransaction` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `batchId` INTEGER NOT NULL, `profileId` TEXT NOT NULL, `txType` TEXT NOT NULL, `deltaQuantity` REAL NOT NULL, `balanceAfter` REAL NOT NULL, `relatedIngestionId` INTEGER, `relatedOccurrenceId` INTEGER, `revertedFromTxId` INTEGER, `reasonNote` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`batchId`) REFERENCES `InventoryBatch`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`relatedIngestionId`) REFERENCES `Ingestion`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL , FOREIGN KEY(`relatedOccurrenceId`) REFERENCES `RoutineOccurrence`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_batchId` ON `InventoryTransaction` (`batchId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_profileId` ON `InventoryTransaction` (`profileId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_relatedIngestionId` ON `InventoryTransaction` (`relatedIngestionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_relatedOccurrenceId` ON `InventoryTransaction` (`relatedOccurrenceId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryReplenishmentPolicy` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` TEXT NOT NULL, `targetKey` TEXT NOT NULL, `conceptId` TEXT, `substanceName` TEXT NOT NULL, `baselineMode` TEXT NOT NULL, `targetStockQuantity` REAL, `thresholdPercent` REAL NOT NULL, `leadTimeDays` INTEGER NOT NULL, `rateMode` TEXT NOT NULL, `prnWindowDays` INTEGER NOT NULL, `isAlertEnabled` INTEGER NOT NULL, `snoozedUntilEpochMillis` INTEGER, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`profileId`) REFERENCES `UserProfile`(`profileId`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_InventoryReplenishmentPolicy_profileId_targetKey` ON `InventoryReplenishmentPolicy` (`profileId`, `targetKey`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryReplenishmentPolicy_conceptId` ON `InventoryReplenishmentPolicy` (`conceptId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `MemoryStateTransition` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `occurrenceId` INTEGER NOT NULL, `profileId` TEXT NOT NULL, `fromState` TEXT, `toState` TEXT NOT NULL, `triggerSource` TEXT NOT NULL, `relatedIngestionId` INTEGER, `note` TEXT, `transitionedAt` INTEGER NOT NULL, FOREIGN KEY(`occurrenceId`) REFERENCES `RoutineOccurrence`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`relatedIngestionId`) REFERENCES `Ingestion`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_occurrenceId` ON `MemoryStateTransition` (`occurrenceId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_profileId` ON `MemoryStateTransition` (`profileId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_relatedIngestionId` ON `MemoryStateTransition` (`relatedIngestionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_transitionedAt` ON `MemoryStateTransition` (`transitionedAt`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `SavedPharmacy` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` TEXT NOT NULL, `pharmacyId` TEXT NOT NULL, `regionCode` TEXT NOT NULL, `nameSnapshotZh` TEXT NOT NULL, `addressSnapshotZh` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `coordinateCrs` TEXT NOT NULL, `isMedicalInsurance` INTEGER NOT NULL, `userNote` TEXT, `savedAt` INTEGER NOT NULL, FOREIGN KEY(`profileId`) REFERENCES `UserProfile`(`profileId`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_SavedPharmacy_profileId_pharmacyId` ON `SavedPharmacy` (`profileId`, `pharmacyId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_SavedPharmacy_regionCode` ON `SavedPharmacy` (`regionCode`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `AnonymousContributionOutbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `clientDraftUuid` TEXT NOT NULL, `contributionType` TEXT NOT NULL, `regionCode` TEXT NOT NULL, `pharmacyId` TEXT, `conceptId` TEXT, `variantId` TEXT, `payloadJson` TEXT NOT NULL, `status` TEXT NOT NULL, `createdAtEpochDay` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_AnonymousContributionOutbox_clientDraftUuid` ON `AnonymousContributionOutbox` (`clientDraftUuid`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_AnonymousContributionOutbox_status` ON `AnonymousContributionOutbox` (`status`)"
                )

                // 2. 幂等播种默认成员 'self'
                db.execSQL(SEED_SELF_PROFILE_SQL)

                // 3. 对 3 张存量表纯追加列及索引（零表重建、无 SQL ForeignKey）
                db.execSQL("ALTER TABLE `Ingestion` ADD COLUMN `profileId` TEXT NOT NULL DEFAULT 'self'")
                db.execSQL("ALTER TABLE `Ingestion` ADD COLUMN `conceptId` TEXT")
                db.execSQL("ALTER TABLE `Ingestion` ADD COLUMN `variantId` TEXT")
                db.execSQL("ALTER TABLE `Ingestion` ADD COLUMN `inventoryDeductedUnits` REAL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Ingestion_profileId` ON `Ingestion` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Ingestion_conceptId` ON `Ingestion` (`conceptId`)")

                db.execSQL("ALTER TABLE `MedicationSchedule` ADD COLUMN `profileId` TEXT NOT NULL DEFAULT 'self'")
                db.execSQL("ALTER TABLE `MedicationSchedule` ADD COLUMN `conceptId` TEXT")
                db.execSQL("ALTER TABLE `MedicationSchedule` ADD COLUMN `preferredVariantId` TEXT")
                db.execSQL("ALTER TABLE `MedicationSchedule` ADD COLUMN `reminderMutedUntilEpochMillis` INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_MedicationSchedule_profileId` ON `MedicationSchedule` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_MedicationSchedule_conceptId` ON `MedicationSchedule` (`conceptId`)")

                db.execSQL("ALTER TABLE `RoutineOccurrence` ADD COLUMN `profileId` TEXT NOT NULL DEFAULT 'self'")
                db.execSQL("ALTER TABLE `RoutineOccurrence` ADD COLUMN `memoryState` TEXT NOT NULL DEFAULT 'SCHEDULED'")
                db.execSQL("ALTER TABLE `RoutineOccurrence` ADD COLUMN `reminderMuted` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_RoutineOccurrence_profileId` ON `RoutineOccurrence` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_RoutineOccurrence_memoryState` ON `RoutineOccurrence` (`memoryState`)")

                // 4. 幂等回填旧版 RoutineOccurrence.memoryState
                db.execSQL(
                    """
                    UPDATE `RoutineOccurrence`
                    SET `memoryState` = CASE `status`
                        WHEN 'CONFIRMED' THEN 'TAKEN_ON_TIME'
                        WHEN 'SKIPPED' THEN 'SKIPPED_INTENTIONAL'
                        WHEN 'RECORDED_UNCONFIRMED' THEN 'DUE_NOTIFIED'
                        ELSE 'DUE_NOTIFIED'
                    END
                    WHERE `memoryState` = 'SCHEDULED'
                    """.trimIndent()
                )
            }
        }
    }
}