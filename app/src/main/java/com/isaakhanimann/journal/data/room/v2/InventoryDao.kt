package com.isaakhanimann.journal.data.room.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface InventoryDao {
    // --- InventoryBatch ---
    @Query(
        "SELECT * FROM InventoryBatch WHERE profileId = :profileId AND isArchived = 0 " +
            "ORDER BY groupKey ASC, CASE WHEN expiryEpochDay IS NULL THEN 1 ELSE 0 END ASC, expiryEpochDay ASC, id ASC"
    )
    fun getActiveBatchesFlow(profileId: String = UserProfile.DEFAULT_ID): Flow<List<InventoryBatch>>

    @Query(
        "SELECT * FROM InventoryBatch WHERE profileId = :profileId AND formulationId = :formulationId " +
            "AND isArchived = 0 AND currentQty > 0 " +
            "ORDER BY CASE WHEN expiryEpochDay IS NULL THEN 1 ELSE 0 END ASC, expiryEpochDay ASC, id ASC"
    )
    suspend fun getFefoCandidates(
        profileId: String,
        formulationId: String
    ): List<InventoryBatch>

    @Query(
        "SELECT * FROM InventoryBatch WHERE profileId = :profileId " +
            "AND isArchived = 0 AND currentQty > 0 " +
            "AND LOWER(TRIM(legacyName)) = :normalizedLegacyName " +
            "ORDER BY CASE WHEN expiryEpochDay IS NULL THEN 1 ELSE 0 END ASC, expiryEpochDay ASC, id ASC"
    )
    suspend fun getFefoCandidatesByLegacyName(
        profileId: String,
        normalizedLegacyName: String
    ): List<InventoryBatch>

    @Query(
        "SELECT * FROM InventoryBatch WHERE profileId = :profileId " +
            "AND isArchived = 0 AND currentQty > 0 " +
            "ORDER BY CASE WHEN expiryEpochDay IS NULL THEN 1 ELSE 0 END ASC, expiryEpochDay ASC, id ASC"
    )
    suspend fun getActivePositiveBatchesFefo(
        profileId: String
    ): List<InventoryBatch>

    @Query("SELECT * FROM InventoryBatch WHERE id = :batchId LIMIT 1")
    suspend fun getBatchById(batchId: Long): InventoryBatch?

    @Query("SELECT * FROM InventoryBatch WHERE profileId = :profileId AND codeType = :codeType AND traceCode = :traceCode LIMIT 1")
    suspend fun findBatchByTraceCode(
        profileId: String,
        codeType: BatchCodeType,
        traceCode: String
    ): InventoryBatch?

    @Query("SELECT * FROM InventoryBatch ORDER BY id ASC")
    suspend fun getAllBatches(): List<InventoryBatch>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBatch(batch: InventoryBatch): Long

    @Query(
        "UPDATE InventoryBatch SET currentQty = :currentQty, isArchived = :isArchived, updatedAt = :updatedAt WHERE id = :batchId"
    )
    suspend fun updateBatchQty(
        batchId: Long,
        currentQty: Double,
        isArchived: Boolean,
        updatedAt: Long
    )

    @Query(
        "UPDATE InventoryBatch SET lotNumber = :lotNumber, expiryEpochDay = :expiryEpochDay, " +
            "expirySource = :expirySource, traceSyncState = :traceSyncState, updatedAt = :updatedAt WHERE id = :batchId"
    )
    suspend fun updateBatchExpirySync(
        batchId: Long,
        lotNumber: String?,
        expiryEpochDay: Long?,
        expirySource: ExpirySource,
        traceSyncState: TraceSyncState,
        updatedAt: Long
    )

    // --- InventoryTransaction ---
    @Query("SELECT * FROM InventoryTransaction WHERE batchId = :batchId ORDER BY createdAt DESC, id DESC")
    fun getTransactionsForBatchFlow(batchId: Long): Flow<List<InventoryTransaction>>

    @Query("SELECT * FROM InventoryTransaction WHERE profileId = :profileId ORDER BY id ASC")
    fun getTransactionsForProfileFlow(profileId: String = UserProfile.DEFAULT_ID): Flow<List<InventoryTransaction>>

    @Query("SELECT * FROM InventoryTransaction WHERE ingestionId = :ingestionId ORDER BY id ASC")
    suspend fun getTransactionsForIngestion(ingestionId: Int): List<InventoryTransaction>

    @Query(
        "SELECT * FROM InventoryTransaction WHERE profileId = :profileId " +
            "AND batchId IN (:batchIds) AND txType = :txType " +
            "AND createdAt >= :sinceEpochMillis ORDER BY createdAt DESC, id DESC LIMIT :limit"
    )
    suspend fun getRecentTransactionsForBatches(
        profileId: String,
        batchIds: List<Long>,
        txType: InventoryTxType = InventoryTxType.CONSUME,
        sinceEpochMillis: Long = 0L,
        limit: Int = 2
    ): List<InventoryTransaction>

    @Query("SELECT * FROM InventoryTransaction ORDER BY id ASC")
    suspend fun getAllTransactions(): List<InventoryTransaction>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(tx: InventoryTransaction): Long

    // --- InventoryReplenishmentPolicy ---
    @Query("SELECT * FROM InventoryReplenishmentPolicy WHERE profileId = :profileId ORDER BY targetKey ASC")
    fun getPoliciesFlow(profileId: String = UserProfile.DEFAULT_ID): Flow<List<InventoryReplenishmentPolicy>>

    @Query(
        "SELECT * FROM InventoryReplenishmentPolicy WHERE profileId = :profileId " +
            "AND targetScope = :scope AND targetKey = :targetKey LIMIT 1"
    )
    suspend fun getPolicy(
        profileId: String,
        scope: ReplenishScope,
        targetKey: String
    ): InventoryReplenishmentPolicy?

    @Query("SELECT * FROM InventoryReplenishmentPolicy ORDER BY id ASC")
    suspend fun getAllPolicies(): List<InventoryReplenishmentPolicy>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPolicy(policy: InventoryReplenishmentPolicy): Long

    @Query("DELETE FROM InventoryReplenishmentPolicy WHERE id = :policyId")
    suspend fun deletePolicy(policyId: Long)

    @Query(
        "UPDATE InventoryBatch SET legacyName = :newName, groupKey = :newLegacyGroupKey, updatedAt = :updatedAt " +
            "WHERE formulationId IS NULL AND (LOWER(TRIM(legacyName)) = LOWER(TRIM(:oldName)) OR groupKey = :oldLegacyGroupKey)"
    )
    suspend fun renameLegacyBatches(
        oldName: String,
        newName: String,
        oldLegacyGroupKey: String,
        newLegacyGroupKey: String,
        updatedAt: Long
    )

    @Query(
        "UPDATE InventoryReplenishmentPolicy SET targetKey = :newLegacyGroupKey, updatedAt = :updatedAt " +
            "WHERE targetScope = 'GROUP' AND targetKey = :oldLegacyGroupKey " +
            "AND NOT EXISTS (" +
            "  SELECT 1 FROM InventoryReplenishmentPolicy AS p2 " +
            "  WHERE p2.profileId = InventoryReplenishmentPolicy.profileId " +
            "    AND p2.targetScope = InventoryReplenishmentPolicy.targetScope " +
            "    AND p2.targetKey = :newLegacyGroupKey" +
            ")"
    )
    suspend fun renameLegacyPolicyTargetKey(
        oldLegacyGroupKey: String,
        newLegacyGroupKey: String,
        updatedAt: Long
    )

    @Query(
        "DELETE FROM InventoryReplenishmentPolicy " +
            "WHERE targetScope = 'GROUP' AND targetKey = :oldLegacyGroupKey"
    )
    suspend fun deleteLegacyPolicyByTargetKey(oldLegacyGroupKey: String)

    @Query("DELETE FROM InventoryTransaction")
    suspend fun deleteAllTransactions()

    @Query("DELETE FROM InventoryBatch")
    suspend fun deleteAllBatches()

    @Query("DELETE FROM InventoryReplenishmentPolicy")
    suspend fun deleteAllPolicies()
}
