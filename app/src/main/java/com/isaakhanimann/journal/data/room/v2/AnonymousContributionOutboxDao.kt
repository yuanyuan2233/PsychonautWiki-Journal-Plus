package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AnonymousContributionOutboxDao {
    @Query("SELECT * FROM AnonymousContributionOutbox ORDER BY updatedAt DESC, id DESC")
    fun getAllOutboxItemsFlow(): Flow<List<AnonymousContributionOutbox>>

    @Query("SELECT * FROM AnonymousContributionOutbox WHERE status = :status ORDER BY updatedAt ASC, id ASC")
    suspend fun getItemsByStatus(status: String): List<AnonymousContributionOutbox>

    @Query("SELECT * FROM AnonymousContributionOutbox WHERE clientDraftUuid = :clientDraftUuid LIMIT 1")
    suspend fun getByDraftUuid(clientDraftUuid: String): AnonymousContributionOutbox?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: AnonymousContributionOutbox): Long

    @Query("UPDATE AnonymousContributionOutbox SET status = :status, updatedAt = :updatedAtEpochSeconds WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, updatedAtEpochSeconds: Long)

    @Query("DELETE FROM AnonymousContributionOutbox WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM AnonymousContributionOutbox")
    suspend fun deleteAll()
}
