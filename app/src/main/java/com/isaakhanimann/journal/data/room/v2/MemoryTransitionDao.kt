package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryTransitionDao {
    @Query("SELECT * FROM MemoryStateTransition WHERE occurrenceId = :occurrenceId ORDER BY createdAt ASC, id ASC")
    fun getTransitionsForOccurrenceFlow(occurrenceId: Int): Flow<List<MemoryStateTransition>>

    @Query("SELECT * FROM MemoryStateTransition WHERE occurrenceId = :occurrenceId ORDER BY createdAt ASC, id ASC")
    suspend fun getTransitionsForOccurrence(occurrenceId: Int): List<MemoryStateTransition>

    @Query("SELECT * FROM MemoryStateTransition WHERE isArchived = 0 ORDER BY createdAt DESC, id DESC")
    suspend fun getActiveTransitions(): List<MemoryStateTransition>

    @Query("SELECT * FROM MemoryStateTransition ORDER BY id ASC")
    suspend fun getAllTransitions(): List<MemoryStateTransition>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(transition: MemoryStateTransition): Long

    @Query("UPDATE MemoryStateTransition SET isArchived = 1 WHERE isArchived = 0 AND createdAt < :cutoffEpochMillis")
    suspend fun archiveBefore(cutoffEpochMillis: Long): Int

    @Query("DELETE FROM MemoryStateTransition")
    suspend fun deleteAll()
}
