package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import java.time.Instant

data class InboundBatchRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val groupKey: String,
    val formulationId: String? = null,
    val variantId: String? = null,
    val legacyName: String? = null,
    val originType: String = "UNKNOWN",
    val snapshotJson: String? = null,
    val codeType: BatchCodeType = BatchCodeType.OCR_BOX,
    val traceCode: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val expirySource: ExpirySource = ExpirySource.MANUAL,
    val initialQty: Double,
    val qtyUnit: String,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val pharmacyId: String? = null,
    val pharmacyName: String? = null,
    val note: String? = null,
    val metaJson: String? = null
)

data class InboundPrescriptionItemRequest(
    val inboundRequest: InboundBatchRequest,
    val prescribedDailyQty: Double? = null,
    val prescribedSigText: String? = null,
    val createRoutineSchedule: Boolean = false,
    val routineTimeSlots: List<ScheduleTimeSlot> = emptyList(),
    val routineRoute: AdministrationRoute = AdministrationRoute.ORAL
)

data class InboundPrescriptionRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val prescriptionUid: String,
    val existingPrescriptionUid: String? = null,
    val title: String,
    val hospitalName: String? = null,
    val prescriptionDateEpochDay: Long? = null,
    val isFavorite: Boolean = false,
    val photoFileNames: List<String> = emptyList(),
    val itemsSnapshotJson: String = "[]",
    val contentFingerprint: String? = null,
    val note: String? = null,
    val items: List<InboundPrescriptionItemRequest>
)

data class ConfirmDoseRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val scheduleId: Int,
    val formulationId: String? = null,
    val legacySubstanceName: String,
    val doseUnitsToDeduct: Double? = null,
    val actionTime: Instant = Instant.now(),
    val note: String? = null
)

data class LateTakeDoseRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val scheduleId: Int,
    val formulationId: String? = null,
    val legacySubstanceName: String,
    val doseUnitsToDeduct: Double? = null,
    val actionTime: Instant = Instant.now(),
    val acknowledgedReferenceWarning: Boolean = false,
    val note: String? = null
)

data class RevertDoseRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val reason: String? = null,
    val actionTime: Instant = Instant.now()
)

data class SnoozeOccurrenceRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val scheduleId: Int,
    val snoozeMinutes: Long,
    val actionTime: Instant = Instant.now()
)

data class MarkOccurrenceUncertainRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val scheduleId: Int,
    val actionTime: Instant = Instant.now()
)

data class SkipOccurrenceRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val occurrenceId: Int,
    val scheduleId: Int,
    val actionTime: Instant = Instant.now()
)

data class AdjustBatchRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val batchId: Long,
    val targetCurrentQty: Double,
    val reason: String? = null,
    val actionTime: Instant = Instant.now()
)

data class DiscardBatchRequest(
    val profileId: String = UserProfile.DEFAULT_ID,
    val batchId: Long,
    val reason: String? = null,
    val actionTime: Instant = Instant.now()
)

data class RecordManualIngestionRequest(
    val ingestion: Ingestion,
    val substanceCompanion: SubstanceCompanion,
    val newExperience: Experience? = null,
    val actionTime: Instant = Instant.now()
)

data class UpdateIngestionRequest(
    val updatedIngestion: Ingestion,
    val actionTime: Instant = Instant.now()
)

sealed interface CoordinatorActionResult {
    data class Success(
        val affectedRecordId: Long? = null,
        val summary: String? = null,
        val code: DomainMessageCode? = null
    ) : CoordinatorActionResult

    data class Rejected(
        val reason: String,
        val code: DomainMessageCode? = null
    ) : CoordinatorActionResult
}

/**
 * 跨领域原子事务协调器契约：
 * - 统一协调 Ingestion / RoutineOccurrence / MemoryStateTransition / InventoryBatch / InventoryTransaction；
 * - 严格遵守 RoutineSchedulerManager.runWithSyncLock 不可重入约束（锁内严禁重入调用其公开重调度入口）；
 * - FEFO 扣减必须自动跳过已过期或已归档药盒并支持跨盒扣减与 REVERT 完整冲销。
 */
interface MedicationActionCoordinator {
    suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult
    suspend fun inboundPrescriptionBatch(request: InboundPrescriptionRequest): CoordinatorActionResult
    suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult
    suspend fun confirmLateTakeDose(request: LateTakeDoseRequest): CoordinatorActionResult
    suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult
    suspend fun snoozeOccurrence(request: SnoozeOccurrenceRequest): CoordinatorActionResult
    suspend fun markOccurrenceUncertain(request: MarkOccurrenceUncertainRequest): CoordinatorActionResult
    suspend fun skipPendingOccurrence(request: SkipOccurrenceRequest): CoordinatorActionResult
    suspend fun adjustBatchQuantity(request: AdjustBatchRequest): CoordinatorActionResult
    suspend fun discardExpiredBatch(request: DiscardBatchRequest): CoordinatorActionResult
    suspend fun recordManualIngestion(request: RecordManualIngestionRequest): CoordinatorActionResult
    suspend fun updateIngestionWithInventory(request: UpdateIngestionRequest): CoordinatorActionResult
    suspend fun deleteIngestionWithInventory(
        ingestionId: Int,
        reason: String? = null,
        actionTime: Instant = Instant.now()
    ): CoordinatorActionResult
    suspend fun deleteExperienceWithInventory(
        experienceId: Int,
        reason: String? = null,
        actionTime: Instant = Instant.now()
    ): CoordinatorActionResult
    suspend fun confirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant = Instant.now()
    ): CoordinatorActionResult
    suspend fun unconfirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant = Instant.now()
    ): CoordinatorActionResult
    suspend fun confirmAllUnconfirmedRoutineIngestions(
        actionTime: Instant = Instant.now()
    ): CoordinatorActionResult
}
