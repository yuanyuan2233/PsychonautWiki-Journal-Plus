package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryTransitionDao {
    @Query("SELECT * FROM MemoryStateTransition WHERE occurrenceId = :occurrenceId ORDER BY transitionedAt ASC, id ASC")
    fun getTransitionsForOccurrenceFlow(occurrenceId: Int): Flow<List<MemoryStateTransition>>

    @Query("SELECT * FROM MemoryStateTransition WHERE occurrenceId = :occurrenceId ORDER BY transitionedAt ASC, id ASC")
    suspend fun getTransitionsForOccurrence(occurrenceId: Int): List<MemoryStateTransition>

    @Query("SELECT * FROM MemoryStateTransition ORDER BY id ASC")
    suspend fun getAllTransitions(): List<MemoryStateTransition>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransition(transition: MemoryStateTransition): Long

    @Query("DELETE FROM MemoryStateTransition")
    suspend fun deleteAllTransitions()
}
