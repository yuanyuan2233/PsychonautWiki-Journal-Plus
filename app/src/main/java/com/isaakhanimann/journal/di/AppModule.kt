/*
 * Copyright (c) 2022. Isaak Hanimann.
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

package com.isaakhanimann.journal.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.DatabaseOpenStateHolder
import com.isaakhanimann.journal.data.room.SafeMigrationOpenHelperFactory
import com.isaakhanimann.journal.data.room.experiences.ExperienceDao
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutboxDao
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionDao
import com.isaakhanimann.journal.data.room.v2.SavedPharmacyDao
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Singleton
    @Provides
    fun provideExperiencesDao(appDatabase: AppDatabase): ExperienceDao =
        appDatabase.experienceDao()

    @Singleton
    @Provides
    fun provideRoutineDao(appDatabase: AppDatabase): RoutineDao =
        appDatabase.routineDao()

    @Singleton
    @Provides
    fun provideUserProfileDao(appDatabase: AppDatabase): UserProfileDao =
        appDatabase.userProfileDao()

    @Singleton
    @Provides
    fun provideInventoryDao(appDatabase: AppDatabase): InventoryDao =
        appDatabase.inventoryDao()

    @Singleton
    @Provides
    fun provideMemoryTransitionDao(appDatabase: AppDatabase): MemoryTransitionDao =
        appDatabase.memoryTransitionDao()

    @Singleton
    @Provides
    fun provideSavedPharmacyDao(appDatabase: AppDatabase): SavedPharmacyDao =
        appDatabase.savedPharmacyDao()

    @Singleton
    @Provides
    fun provideAnonymousContributionOutboxDao(appDatabase: AppDatabase): AnonymousContributionOutboxDao =
        appDatabase.anonymousContributionOutboxDao()

    @Singleton
    @Provides
    fun providePrescriptionDao(appDatabase: AppDatabase): PrescriptionDao =
        appDatabase.prescriptionDao()

    /**
     * 提供主库 Room 实例；onOpen 仅在非只读模式下幂等注入默认档案。
     * 说明：SQLCipher 全库静态加密（含存量明文迁移与救援页解密）拆为独立后续里程碑。
     */
    @Singleton
    @Provides
    fun provideAppDatabase(
        @ApplicationContext context: Context,
        openStateHolder: DatabaseOpenStateHolder
    ): AppDatabase =
        Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "experiences_db"
        )
            .openHelperFactory(
                SafeMigrationOpenHelperFactory(
                    appContext = context,
                    openStateHolder = openStateHolder
                )
            )
            .addMigrations(
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13
            )
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    if (!db.isReadOnly) {
                        db.execSQL(AppDatabase.SEED_DEFAULT_PROFILE_SQL)
                    }
                }
            })
            .build()

    @Singleton
    @Provides
    fun providePreferencesDataStore(@ApplicationContext appContext: Context): DataStore<Preferences> {
        return PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler(
                produceNewData = { emptyPreferences() }
            ),
            produceFile = { appContext.preferencesDataStoreFile("user_preferences") }
        )
    }
}