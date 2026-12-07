package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PrescriptionDao {
    @Query(
        "SELECT * FROM PrescriptionRecord WHERE profileId = :profileId " +
            "ORDER BY isFavorite DESC, createdAt DESC, id DESC"
    )
    fun getPrescriptionsFlow(profileId: String = UserProfile.DEFAULT_ID): Flow<List<PrescriptionRecord>>

    @Query("SELECT * FROM PrescriptionRecord WHERE uid = :uid LIMIT 1")
    fun getPrescriptionByUidFlow(uid: String): Flow<PrescriptionRecord?>

    @Query("SELECT * FROM PrescriptionRecord WHERE uid = :uid LIMIT 1")
    suspend fun getPrescriptionByUid(uid: String): PrescriptionRecord?

    @Query("SELECT * FROM PrescriptionRecord ORDER BY createdAt ASC, id ASC")
    suspend fun getAllPrescriptions(): List<PrescriptionRecord>

    @Query(
        "SELECT * FROM PrescriptionRecord WHERE profileId = :profileId " +
            "AND contentFingerprint = :fingerprint ORDER BY createdAt DESC, id DESC"
    )
    suspend fun findByFingerprint(
        profileId: String,
        fingerprint: String
    ): List<PrescriptionRecord>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPrescription(record: PrescriptionRecord): Long

    @Update
    suspend fun updatePrescription(record: PrescriptionRecord)

    @Query(
        "UPDATE PrescriptionRecord SET isFavorite = :isFavorite, updatedAt = :updatedAt WHERE uid = :uid"
    )
    suspend fun setFavorite(uid: String, isFavorite: Boolean, updatedAt: Long)

    @Query("DELETE FROM PrescriptionRecord WHERE uid = :uid")
    suspend fun deleteByUid(uid: String)

    @Query("DELETE FROM PrescriptionRecord")
    suspend fun deleteAllPrescriptions()
}
