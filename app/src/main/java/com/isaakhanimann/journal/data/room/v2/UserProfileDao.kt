package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface UserProfileDao {
    @Query("SELECT * FROM UserProfile WHERE isArchived = 0 ORDER BY isDefault DESC, createdAt ASC")
    fun getActiveProfilesFlow(): Flow<List<UserProfile>>

    @Query("SELECT * FROM UserProfile ORDER BY isDefault DESC, createdAt ASC")
    suspend fun getAllProfiles(): List<UserProfile>

    @Query("SELECT * FROM UserProfile WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): UserProfile?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(profile: UserProfile): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: UserProfile)

    @Query("DELETE FROM UserProfile")
    suspend fun deleteAll()
}
