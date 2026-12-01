package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPharmacyDao {
    @Query("SELECT * FROM SavedPharmacy ORDER BY COALESCE(lastPurchasedAt, createdAt) DESC, id DESC")
    fun getAllFlow(): Flow<List<SavedPharmacy>>

    @Query("SELECT * FROM SavedPharmacy WHERE cityCode = :cityCode ORDER BY name ASC")
    fun getByCityFlow(cityCode: String): Flow<List<SavedPharmacy>>

    @Query("SELECT * FROM SavedPharmacy ORDER BY id ASC")
    suspend fun getAll(): List<SavedPharmacy>

    @Query("SELECT * FROM SavedPharmacy WHERE pharmacyId = :pharmacyId LIMIT 1")
    suspend fun getByPharmacyId(pharmacyId: String): SavedPharmacy?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pharmacy: SavedPharmacy): Long

    @Query("DELETE FROM SavedPharmacy WHERE pharmacyId = :pharmacyId")
    suspend fun deleteByPharmacyId(pharmacyId: String)

    @Query("DELETE FROM SavedPharmacy")
    suspend fun deleteAll()
}
