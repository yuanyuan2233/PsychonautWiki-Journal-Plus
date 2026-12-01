package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPharmacyDao {
    @Query("SELECT * FROM SavedPharmacy WHERE profileId = :profileId ORDER BY savedAt DESC, id DESC")
    fun getSavedPharmaciesFlow(profileId: String = UserProfile.DEFAULT_PROFILE_ID): Flow<List<SavedPharmacy>>

    @Query("SELECT * FROM SavedPharmacy ORDER BY id ASC")
    suspend fun getAllSavedPharmacies(): List<SavedPharmacy>

    @Query("SELECT * FROM SavedPharmacy WHERE profileId = :profileId AND pharmacyId = :pharmacyId LIMIT 1")
    suspend fun getSavedPharmacy(profileId: String, pharmacyId: String): SavedPharmacy?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSavedPharmacy(savedPharmacy: SavedPharmacy): Long

    @Query("DELETE FROM SavedPharmacy WHERE profileId = :profileId AND pharmacyId = :pharmacyId")
    suspend fun deleteSavedPharmacy(profileId: String, pharmacyId: String)

    @Query("DELETE FROM SavedPharmacy")
    suspend fun deleteAllSavedPharmacies()
}
