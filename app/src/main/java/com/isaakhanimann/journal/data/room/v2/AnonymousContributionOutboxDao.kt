package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AnonymousContributionOutboxDao {
    @Query("SELECT * FROM AnonymousContributionOutbox ORDER BY updatedAt DESC, id DESC")
    fun getAllFlow(): Flow<List<AnonymousContributionOutbox>>

    @Query("SELECT * FROM AnonymousContributionOutbox ORDER BY updatedAt DESC, id DESC")
    suspend fun getAll(): List<AnonymousContributionOutbox>

    @Query("SELECT * FROM AnonymousContributionOutbox WHERE status = :status ORDER BY updatedAt ASC")
    suspend fun getByStatus(status: OutboxStatus): List<AnonymousContributionOutbox>

    @Query("SELECT COUNT(*) FROM AnonymousContributionOutbox WHERE status != 'UPLOADED'")
    fun getPendingCountFlow(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: AnonymousContributionOutbox): Long

    @Query(
        "UPDATE AnonymousContributionOutbox SET status = :status, retryCount = :retryCount, " +
            "lastError = :lastError, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun updateStatus(
        id: Long,
        status: OutboxStatus,
        retryCount: Int,
        lastError: String?,
        updatedAt: Long
    )

    @Query("DELETE FROM AnonymousContributionOutbox WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM AnonymousContributionOutbox")
    suspend fun deleteAll()
}
