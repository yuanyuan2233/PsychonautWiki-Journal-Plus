package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface UserProfileDao {
    @Query("SELECT * FROM UserProfile ORDER BY isDefault DESC, createdAt ASC")
    fun getAllProfilesFlow(): Flow<List<UserProfile>>

    @Query("SELECT * FROM UserProfile ORDER BY isDefault DESC, createdAt ASC")
    suspend fun getAllProfiles(): List<UserProfile>

    @Query("SELECT * FROM UserProfile WHERE profileId = :profileId LIMIT 1")
    suspend fun getProfileById(profileId: String): UserProfile?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(profile: UserProfile): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: UserProfile)

    @Update
    suspend fun update(profile: UserProfile)

    @Query("DELETE FROM UserProfile WHERE profileId = :profileId AND isDefault = 0")
    suspend fun deleteNonDefaultById(profileId: String): Int

    @Query("DELETE FROM UserProfile")
    suspend fun deleteAll()
}
