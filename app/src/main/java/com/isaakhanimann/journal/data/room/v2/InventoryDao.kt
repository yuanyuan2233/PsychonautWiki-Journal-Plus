package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface InventoryDao {
    // --- InventoryBatch ---
    @Query("SELECT * FROM InventoryBatch WHERE profileId = :profileId AND isArchived = 0 ORDER BY expiryEpochDay IS NULL, expiryEpochDay ASC, id ASC")
    fun getActiveBatchesFlow(profileId: String = UserProfile.DEFAULT_PROFILE_ID): Flow<List<InventoryBatch>>

    @Query("SELECT * FROM InventoryBatch ORDER BY id ASC")
    suspend fun getAllBatches(): List<InventoryBatch>

    @Query("SELECT * FROM InventoryBatch WHERE id = :batchId LIMIT 1")
    suspend fun getBatchById(batchId: Long): InventoryBatch?

    @Query("SELECT * FROM InventoryBatch WHERE traceCode20 = :traceCode20 ORDER BY createdAt DESC")
    suspend fun findBatchesByTraceCode(traceCode20: String): List<InventoryBatch>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(batch: InventoryBatch): Long

    @Update
    suspend fun updateBatch(batch: InventoryBatch)

    @Query("DELETE FROM InventoryBatch WHERE id = :batchId")
    suspend fun deleteBatchById(batchId: Long)

    @Query("DELETE FROM InventoryBatch")
    suspend fun deleteAllBatches()

    // --- InventoryTransaction ---
    @Query("SELECT * FROM InventoryTransaction WHERE batchId = :batchId ORDER BY createdAt DESC, id DESC")
    fun getTransactionsForBatchFlow(batchId: Long): Flow<List<InventoryTransaction>>

    @Query("SELECT * FROM InventoryTransaction WHERE profileId = :profileId ORDER BY createdAt DESC, id DESC")
    fun getTransactionsForProfileFlow(profileId: String = UserProfile.DEFAULT_PROFILE_ID): Flow<List<InventoryTransaction>>

    @Query("SELECT * FROM InventoryTransaction ORDER BY id ASC")
    suspend fun getAllTransactions(): List<InventoryTransaction>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransaction(transaction: InventoryTransaction): Long

    @Query("DELETE FROM InventoryTransaction")
    suspend fun deleteAllTransactions()

    // --- InventoryReplenishmentPolicy ---
    @Query("SELECT * FROM InventoryReplenishmentPolicy WHERE profileId = :profileId ORDER BY substanceName ASC")
    fun getReplenishmentPoliciesFlow(profileId: String = UserProfile.DEFAULT_PROFILE_ID): Flow<List<InventoryReplenishmentPolicy>>

    @Query("SELECT * FROM InventoryReplenishmentPolicy ORDER BY id ASC")
    suspend fun getAllReplenishmentPolicies(): List<InventoryReplenishmentPolicy>

    @Query("SELECT * FROM InventoryReplenishmentPolicy WHERE profileId = :profileId AND targetKey = :targetKey LIMIT 1")
    suspend fun getPolicyByTargetKey(profileId: String, targetKey: String): InventoryReplenishmentPolicy?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPolicy(policy: InventoryReplenishmentPolicy): Long

    @Query("DELETE FROM InventoryReplenishmentPolicy WHERE id = :policyId")
    suspend fun deletePolicyById(policyId: Long)

    @Query("DELETE FROM InventoryReplenishmentPolicy")
    suspend fun deleteAllPolicies()
}
