package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.inventory.DrugCodeType
import com.isaakhanimann.journal.data.room.v2.UserProfile
import java.time.Instant

data class ConfirmDoseRequest(
    val occurrenceId: Int,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val takenAt: Instant = Instant.now(),
    val deductedUnits: Double? = null,
    val preferredBatchId: Long? = null,
    val note: String? = null
)

data class LateTakeDoseRequest(
    val occurrenceId: Int,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val takenAt: Instant = Instant.now(),
    val deductedUnits: Double? = null,
    val preferredBatchId: Long? = null,
    val note: String? = null
)

data class RevertDoseRequest(
    val occurrenceId: Int,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val reasonNote: String? = null
)

data class InboundBatchRequest(
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val substanceName: String,
    val conceptId: String? = null,
    val variantId: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val codeType: DrugCodeType = DrugCodeType.MANUAL,
    val rawCode: String? = null,
    val traceCode20: String? = null,
    val gs1Serial: String? = null,
    val quantity: Double,
    val unit: String,
    val notes: String? = null
)

data class AdjustBatchRequest(
    val batchId: Long,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val newRemainingQuantity: Double,
    val reasonNote: String? = null
)

data class DiscardBatchRequest(
    val batchId: Long,
    val profileId: String = UserProfile.DEFAULT_PROFILE_ID,
    val reasonNote: String? = null
)

sealed interface CoordinatorActionResult {
    data class Success(
        val affectedOccurrenceId: Int? = null,
        val affectedIngestionId: Int? = null,
        val affectedBatchIds: List<Long> = emptyList()
    ) : CoordinatorActionResult

    data class Rejected(val reason: String) : CoordinatorActionResult
}

/**
 * 跨模块原子服药与库存协调器契约。
 *
 * 并发与互斥锁红线：
 * 所有具体实现必须遵守 `RoutineSchedulerManager.runWithSyncLock` 不可重入互斥锁约束，
 * 禁止在持有同步锁的调用链内部嵌套重入同一锁或跨事务死锁；同时保证 Room 外键插入顺序
 * （先父表后子表）与服药状态迁移、库存 FEFO 扣减/冲销的单事务原子性。
 */
interface MedicationActionCoordinator {
    suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult
    suspend fun confirmLateDose(request: LateTakeDoseRequest): CoordinatorActionResult
    suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult
    suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult
    suspend fun adjustBatchQuantity(request: AdjustBatchRequest): CoordinatorActionResult
    suspend fun discardExpiredBatch(request: DiscardBatchRequest): CoordinatorActionResult
}
