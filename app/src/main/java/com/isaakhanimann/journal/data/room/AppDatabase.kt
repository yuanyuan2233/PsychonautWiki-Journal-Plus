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
import com.isaakhanimann.journal.data.room.v2.PrescriptionDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionRecord
import com.isaakhanimann.journal.data.room.v2.SavedPharmacy
import com.isaakhanimann.journal.data.room.v2.SavedPharmacyDao
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao

@TypeConverters(InstantConverter::class, ColorConverter::class, RoutineTypeConverters::class)
@Database(
    version = 13,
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
        AnonymousContributionOutbox::class,
        PrescriptionRecord::class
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
    abstract fun prescriptionDao(): PrescriptionDao

    companion object {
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
                db.execSQL("DROP TABLE IF EXISTS `MedicationSchedule_new`")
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
                db.execSQL("DROP TABLE IF EXISTS `Ingestion_new`")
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
                db.execSQL("DROP TABLE IF EXISTS `ShulginRating_new`")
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
                db.execSQL("DROP TABLE IF EXISTS `TimedNote_new`")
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
                db.execSQL("DROP TABLE IF EXISTS `RoutineOccurrence_new`")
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
                addColumnIfMissing(db, "CustomSubstance", "halfLifeHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "tMaxHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "washoutHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "bioavailabilityFraction", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "pkRole", "TEXT")
                addColumnIfMissing(db, "CustomSubstance", "commonDose", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "activeMetaboliteName", "TEXT")
                addColumnIfMissing(db, "CustomSubstance", "activeMetaboliteHalfLifeHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "onsetHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "peakHours", "REAL")
                addColumnIfMissing(db, "CustomSubstance", "totalDurationHours", "REAL")
            }
        }

        const val SEED_DEFAULT_PROFILE_SQL =
            "INSERT OR IGNORE INTO `UserProfile` " +
                "(`id`, `displayName`, `avatarColor`, `isDefault`, `isArchived`, `createdAt`, `metaJson`) " +
                "VALUES ('self', '本人', NULL, 1, 0, 0, NULL)"

        /**
         * v11 -> v12 纯追加、零表重建迁移（全程纯 SQL 字面量，严禁引用 App 枚举或 DAO）。
         *
         * 架构说明（profileId 逻辑外键策略）：
         * - 存量旧表（Ingestion / MedicationSchedule / RoutineOccurrence）为保证零表重建安全升级，
         *   严禁追加 SQL ForeignKey（由 RoomSchemaAdditiveGateTest 强制门禁）；
         * - UserProfile 采用软归档（isArchived）生命周期且由 MIGRATION_11_12 与 AppModule.onOpen
         *   双重幂等保证默认 'self' 存在，因此各业务表 profileId 统一采用逻辑外键约定。
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. 新增 7 张独立表与索引
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `UserProfile` (" +
                        "`id` TEXT NOT NULL, " +
                        "`displayName` TEXT NOT NULL, " +
                        "`avatarColor` TEXT, " +
                        "`isDefault` INTEGER NOT NULL DEFAULT 0, " +
                        "`isArchived` INTEGER NOT NULL DEFAULT 0, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`metaJson` TEXT, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(SEED_DEFAULT_PROFILE_SQL)

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryBatch` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`profileId` TEXT NOT NULL DEFAULT 'self', " +
                        "`groupKey` TEXT NOT NULL, " +
                        "`formulationId` TEXT, " +
                        "`variantId` TEXT, " +
                        "`legacyName` TEXT, " +
                        "`originType` TEXT NOT NULL DEFAULT 'UNKNOWN', " +
                        "`snapshotJson` TEXT, " +
                        "`codeType` TEXT NOT NULL DEFAULT 'OCR_BOX', " +
                        "`traceCode` TEXT, " +
                        "`lotNumber` TEXT, " +
                        "`expiryEpochDay` INTEGER, " +
                        "`expirySource` TEXT NOT NULL DEFAULT 'MANUAL', " +
                        "`traceSyncState` TEXT NOT NULL DEFAULT 'NOT_NEEDED', " +
                        "`initialQty` REAL NOT NULL, " +
                        "`currentQty` REAL NOT NULL, " +
                        "`qtyUnit` TEXT NOT NULL, " +
                        "`strengthPerUnit` REAL, " +
                        "`strengthUnit` TEXT, " +
                        "`pharmacyId` TEXT, " +
                        "`pharmacyName` TEXT, " +
                        "`isArchived` INTEGER NOT NULL DEFAULT 0, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "`metaJson` TEXT)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_InventoryBatch_uid` ON `InventoryBatch` (`uid`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_profileId_isArchived_groupKey` " +
                        "ON `InventoryBatch` (`profileId`, `isArchived`, `groupKey`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_profileId_formulationId_isArchived_expiryEpochDay` " +
                        "ON `InventoryBatch` (`profileId`, `formulationId`, `isArchived`, `expiryEpochDay`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryBatch_profileId_codeType_traceCode` " +
                        "ON `InventoryBatch` (`profileId`, `codeType`, `traceCode`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryTransaction` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`profileId` TEXT NOT NULL DEFAULT 'self', " +
                        "`batchId` INTEGER NOT NULL, " +
                        "`ingestionId` INTEGER, " +
                        "`txType` TEXT NOT NULL, " +
                        "`deltaQty` REAL NOT NULL, " +
                        "`balanceAfter` REAL NOT NULL, " +
                        "`reasonCode` TEXT, " +
                        "`note` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`metaJson` TEXT, " +
                        "FOREIGN KEY(`batchId`) REFERENCES `InventoryBatch`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`ingestionId`) REFERENCES `Ingestion`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_InventoryTransaction_uid` ON `InventoryTransaction` (`uid`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_batchId_createdAt` " +
                        "ON `InventoryTransaction` (`batchId`, `createdAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_ingestionId` " +
                        "ON `InventoryTransaction` (`ingestionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_InventoryTransaction_profileId_createdAt` " +
                        "ON `InventoryTransaction` (`profileId`, `createdAt`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `InventoryReplenishmentPolicy` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`profileId` TEXT NOT NULL DEFAULT 'self', " +
                        "`targetScope` TEXT NOT NULL DEFAULT 'GROUP', " +
                        "`targetKey` TEXT NOT NULL, " +
                        "`baselineMode` TEXT NOT NULL DEFAULT 'ACTIVE_BATCHES_INITIAL', " +
                        "`targetQty` REAL, " +
                        "`lowPercent` REAL NOT NULL DEFAULT 20.0, " +
                        "`lowDays` INTEGER NOT NULL DEFAULT 7, " +
                        "`lookbackDays` INTEGER NOT NULL DEFAULT 30, " +
                        "`lowAbsQty` REAL, " +
                        "`expiryWarnDays` INTEGER NOT NULL DEFAULT 30, " +
                        "`notifyEnabled` INTEGER NOT NULL DEFAULT 1, " +
                        "`mutedUntil` INTEGER, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "`metaJson` TEXT)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_InventoryReplenishmentPolicy_uid` " +
                        "ON `InventoryReplenishmentPolicy` (`uid`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_InventoryReplenishmentPolicy_profileId_targetScope_targetKey` " +
                        "ON `InventoryReplenishmentPolicy` (`profileId`, `targetScope`, `targetKey`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `MemoryStateTransition` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`profileId` TEXT NOT NULL DEFAULT 'self', " +
                        "`scheduleId` INTEGER NOT NULL, " +
                        "`occurrenceId` INTEGER NOT NULL, " +
                        "`ingestionId` INTEGER, " +
                        "`inventoryTxId` INTEGER, " +
                        "`fromState` TEXT, " +
                        "`toState` TEXT NOT NULL, " +
                        "`eventType` TEXT NOT NULL, " +
                        "`triggerSource` TEXT NOT NULL, " +
                        "`warningSnapshotJson` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`isArchived` INTEGER NOT NULL DEFAULT 0, " +
                        "`metaJson` TEXT, " +
                        "FOREIGN KEY(`scheduleId`) REFERENCES `MedicationSchedule`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`occurrenceId`) REFERENCES `RoutineOccurrence`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`ingestionId`) REFERENCES `Ingestion`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL , " +
                        "FOREIGN KEY(`inventoryTxId`) REFERENCES `InventoryTransaction`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_MemoryStateTransition_uid` " +
                        "ON `MemoryStateTransition` (`uid`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_scheduleId` " +
                        "ON `MemoryStateTransition` (`scheduleId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_occurrenceId_createdAt` " +
                        "ON `MemoryStateTransition` (`occurrenceId`, `createdAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_ingestionId` " +
                        "ON `MemoryStateTransition` (`ingestionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_inventoryTxId` " +
                        "ON `MemoryStateTransition` (`inventoryTxId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MemoryStateTransition_createdAt_isArchived` " +
                        "ON `MemoryStateTransition` (`createdAt`, `isArchived`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `SavedPharmacy` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`pharmacyId` TEXT NOT NULL, " +
                        "`cityCode` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`address` TEXT NOT NULL, " +
                        "`lat` REAL NOT NULL, " +
                        "`lng` REAL NOT NULL, " +
                        "`coordCrs` TEXT NOT NULL DEFAULT 'WGS84', " +
                        "`isMedInsurance` INTEGER NOT NULL DEFAULT 0, " +
                        "`note` TEXT, " +
                        "`lastPurchasedAt` INTEGER, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`metaJson` TEXT)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_SavedPharmacy_uid` ON `SavedPharmacy` (`uid`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_SavedPharmacy_pharmacyId` ON `SavedPharmacy` (`pharmacyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_SavedPharmacy_cityCode` ON `SavedPharmacy` (`cityCode`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `AnonymousContributionOutbox` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`reportType` TEXT NOT NULL, " +
                        "`targetKey` TEXT, " +
                        "`payloadJson` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL DEFAULT 'DRAFT', " +
                        "`retryCount` INTEGER NOT NULL DEFAULT 0, " +
                        "`lastError` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_AnonymousContributionOutbox_uid` " +
                        "ON `AnonymousContributionOutbox` (`uid`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_AnonymousContributionOutbox_status_updatedAt` " +
                        "ON `AnonymousContributionOutbox` (`status`, `updatedAt`)"
                )

                // 2. 3 张旧表幂等纯追加列（无表重建、无跨表 SQL 外键）
                addColumnIfMissing(db, "Ingestion", "profileId", "TEXT NOT NULL DEFAULT 'self'")
                addColumnIfMissing(db, "Ingestion", "formulationId", "TEXT")
                addColumnIfMissing(db, "Ingestion", "variantId", "TEXT")
                addColumnIfMissing(db, "Ingestion", "snapshotJson", "TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Ingestion_profileId_time` ON `Ingestion` (`profileId`, `time`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Ingestion_formulationId_time` ON `Ingestion` (`formulationId`, `time`)")

                addColumnIfMissing(db, "MedicationSchedule", "profileId", "TEXT NOT NULL DEFAULT 'self'")
                addColumnIfMissing(db, "MedicationSchedule", "formulationId", "TEXT")
                addColumnIfMissing(db, "MedicationSchedule", "variantId", "TEXT")
                addColumnIfMissing(db, "MedicationSchedule", "timeAnchorMode", "TEXT NOT NULL DEFAULT 'LOCAL_WALL_CLOCK'")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_MedicationSchedule_profileId_isEnabled` " +
                        "ON `MedicationSchedule` (`profileId`, `isEnabled`)"
                )

                addColumnIfMissing(db, "RoutineOccurrence", "memoryState", "TEXT NOT NULL DEFAULT 'DUE'")
                addColumnIfMissing(db, "RoutineOccurrence", "snoozeUntil", "INTEGER")
                addColumnIfMissing(db, "RoutineOccurrence", "alarmDeliveredAt", "INTEGER")
                addColumnIfMissing(db, "RoutineOccurrence", "graceWindowEnd", "INTEGER")
                addColumnIfMissing(db, "RoutineOccurrence", "reminderMuted", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "RoutineOccurrence", "stateVersion", "INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_RoutineOccurrence_memoryState` ON `RoutineOccurrence` (`memoryState`)")

                // 3. 幂等回填旧 RoutineOccurrence.status -> memoryState（保留未知状态不被盲目覆写）
                db.execSQL(
                    "UPDATE `RoutineOccurrence` " +
                        "SET `memoryState` = CASE `status` " +
                        "WHEN 'CONFIRMED' THEN 'TAKEN_CONFIRMED' " +
                        "WHEN 'SKIPPED' THEN 'SKIPPED' " +
                        "WHEN 'RECORDED_UNCONFIRMED' THEN 'DUE' " +
                        "ELSE `memoryState` END " +
                        "WHERE `memoryState` = 'DUE'"
                )

                // 4. 逻辑外键收敛：确保空或悬空 profileId 统一归属默认档案 'self'
                db.execSQL(
                    "UPDATE `Ingestion` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
                db.execSQL(
                    "UPDATE `MedicationSchedule` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
                db.execSQL(
                    "UPDATE `InventoryBatch` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
                db.execSQL(
                    "UPDATE `InventoryTransaction` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
                db.execSQL(
                    "UPDATE `InventoryReplenishmentPolicy` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
                db.execSQL(
                    "UPDATE `MemoryStateTransition` SET `profileId` = 'self' " +
                        "WHERE TRIM(`profileId`) = '' OR `profileId` NOT IN (SELECT `id` FROM `UserProfile`)"
                )
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `PrescriptionRecord` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, " +
                        "`profileId` TEXT NOT NULL DEFAULT 'self', " +
                        "`title` TEXT NOT NULL, " +
                        "`hospitalName` TEXT, " +
                        "`prescriptionDateEpochDay` INTEGER, " +
                        "`isFavorite` INTEGER NOT NULL DEFAULT 0, " +
                        "`photoFilesJson` TEXT NOT NULL, " +
                        "`itemsSnapshotJson` TEXT NOT NULL, " +
                        "`linkedBatchUidsJson` TEXT NOT NULL, " +
                        "`contentFingerprint` TEXT, " +
                        "`note` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_PrescriptionRecord_uid` " +
                        "ON `PrescriptionRecord` (`uid`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_PrescriptionRecord_profileId_isFavorite_createdAt` " +
                        "ON `PrescriptionRecord` (`profileId`, `isFavorite`, `createdAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_PrescriptionRecord_profileId_contentFingerprint` " +
                        "ON `PrescriptionRecord` (`profileId`, `contentFingerprint`)"
                )
            }
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            tableName: String,
            columnName: String,
            columnDefinition: String
        ) {
            val exists = db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(1).equals(columnName, ignoreCase = true)) {
                        found = true
                        break
                    }
                }
                found
            }
            if (!exists) {
                db.execSQL("ALTER TABLE `$tableName` ADD COLUMN `$columnName` $columnDefinition")
            }
        }
    }
}