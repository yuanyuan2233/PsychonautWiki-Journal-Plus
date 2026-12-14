package com.isaakhanimann.journal.data.coordinator

import android.util.Log
import androidx.room.withTransaction
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.prescription.PrescriptionSnapshotCodec
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleSlotCodec
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import com.isaakhanimann.journal.data.room.v2.PrescriptionDao
import com.isaakhanimann.journal.data.room.v2.PrescriptionRecord
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.room.v2.TimeAnchorMode
import com.isaakhanimann.journal.data.room.v2.TraceSyncState
import com.isaakhanimann.journal.data.routine.RoutineNotificationHelper
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.min

/**
 * S2.2 跨领域原子事务协调器真实实现：
 * - 统一协调 Experience / Ingestion / RoutineOccurrence / MemoryStateTransition / InventoryBatch / InventoryTransaction；
 * - 锁序铁律：外层 RoutineSchedulerManager.runWithSyncLock（不重入）→ 内层 AppDatabase.withTransaction；
 * - FEFO 扣减自动跳过已过期和已归档批次，支持跨盒扣减；库存不足时不阻塞服药记录；
 * - REVERT 完整冲销对应 CONSUME 流水，已因扣空自动归档的批次会对称恢复活跃。
 */
@Singleton
class DefaultMedicationActionCoordinator @Inject constructor(
    private val appDatabase: AppDatabase,
    private val routineDao: RoutineDao,
    private val inventoryDao: InventoryDao,
    private val memoryTransitionDao: MemoryTransitionDao,
    private val prescriptionDao: PrescriptionDao,
    private val memoryEngine: MedicationMemoryEngine,
    private val schedulerManager: RoutineSchedulerManager,
    private val notificationHelper: RoutineNotificationHelper
) : MedicationActionCoordinator {

    override suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            validateInboundRequest(request)?.let { error ->
                return@withContext CoordinatorActionResult.Rejected(
                    reason = error,
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }

            try {
                schedulerManager.runWithSyncLock {
                    appDatabase.withTransaction {
                        val inserted = insertBatchAndPurchaseLocked(request)
                        CoordinatorActionResult.Success(
                            affectedRecordId = inserted.batchId,
                            summary = "Added ${request.initialQty} ${request.qtyUnit.trim()} to inventory",
                            code = DomainMessageCode.COORDINATOR_INBOUND_SUCCESS
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DuplicateTraceCodeException) {
                CoordinatorActionResult.Rejected(
                    reason = e.message ?: "Duplicate trace code",
                    code = DomainMessageCode.COORDINATOR_DUPLICATE_TRACE_CODE
                )
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Inbound failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun inboundPrescriptionBatch(request: InboundPrescriptionRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            if (request.items.isEmpty()) {
                return@withContext CoordinatorActionResult.Rejected(
                    reason = "Select at least 1 medication item to add",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
            for (item in request.items) {
                validateInboundRequest(item.inboundRequest)?.let { error ->
                    return@withContext CoordinatorActionResult.Rejected(
                        reason = error,
                        code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                    )
                }
            }

            val needsScheduleSync = request.items.any { it.createRoutineSchedule }
            val runTx: suspend () -> CoordinatorActionResult = {
                appDatabase.withTransaction {
                    val now = System.currentTimeMillis()
                    val createdBatchUids = ArrayList<String>(request.items.size)
                    val effectivePrescriptionUid = request.existingPrescriptionUid?.takeIf { it.isNotBlank() }
                        ?: request.prescriptionUid

                    for (item in request.items) {
                        val batchReq = item.inboundRequest.copy(
                            profileId = request.profileId,
                            codeType = BatchCodeType.OCR_PRESCRIPTION,
                            metaJson = item.inboundRequest.metaJson
                                ?: buildJsonObject {
                                    put("sourcePrescriptionUid", JsonPrimitive(effectivePrescriptionUid))
                                }.toString()
                        )
                        val inserted = insertBatchAndPurchaseLocked(batchReq, now = now)
                        createdBatchUids += inserted.batchUid

                        val dailyQty = item.prescribedDailyQty?.takeIf { it.isFinite() && it > 0.0 }
                        if (dailyQty != null || !item.prescribedSigText.isNullOrBlank()) {
                            upsertPrescriptionReplenishmentPolicyLocked(
                                profileId = request.profileId,
                                groupKey = batchReq.groupKey.trim(),
                                dailyQty = dailyQty,
                                qtyUnit = batchReq.qtyUnit.trim(),
                                sigText = item.prescribedSigText,
                                prescriptionUid = effectivePrescriptionUid,
                                now = now
                            )
                        }

                        if (item.createRoutineSchedule) {
                            val slots = item.routineTimeSlots.ifEmpty {
                                listOf(
                                    ScheduleTimeSlot(
                                        id = "rx_morning",
                                        hour = 8,
                                        minute = 0,
                                        dose = 1.0,
                                        units = batchReq.qtyUnit.trim()
                                    )
                                )
                            }
                            val substanceName = batchReq.legacyName?.takeIf { it.isNotBlank() }
                                ?: batchReq.groupKey.trim()
                            val instantNow = Instant.ofEpochMilli(now)
                            routineDao.insertSchedule(
                                MedicationSchedule(
                                    substanceName = substanceName,
                                    administrationRoute = item.routineRoute,
                                    isEnabled = true,
                                    notifyOnTrigger = true,
                                    recurrenceType = RecurrenceType.DAILY,
                                    daysOfWeekMask = MedicationSchedule.ALL_DAYS_MASK,
                                    timeSlotsJson = ScheduleSlotCodec.encodeSlots(slots),
                                    anchorEpochMillis = now,
                                    note = item.prescribedSigText?.takeIf { it.isNotBlank() },
                                    createdAt = instantNow,
                                    updatedAt = instantNow,
                                    profileId = request.profileId,
                                    formulationId = batchReq.formulationId?.takeIf { it.isNotBlank() },
                                    variantId = batchReq.variantId?.takeIf { it.isNotBlank() },
                                    timeAnchorMode = TimeAnchorMode.LOCAL_WALL_CLOCK
                                )
                            )
                        }
                    }

                    val existingRecord = request.existingPrescriptionUid
                        ?.takeIf { it.isNotBlank() }
                        ?.let { prescriptionDao.getPrescriptionByUid(it) }

                    val recordId = if (existingRecord != null) {
                        val mergedBatchUids = (
                            PrescriptionSnapshotCodec.decodeStringList(existingRecord.linkedBatchUidsJson) +
                                createdBatchUids
                            ).distinct()
                        prescriptionDao.updatePrescription(
                            existingRecord.copy(
                                title = request.title.trim().ifEmpty { existingRecord.title },
                                hospitalName = request.hospitalName?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: existingRecord.hospitalName,
                                prescriptionDateEpochDay = request.prescriptionDateEpochDay
                                    ?: existingRecord.prescriptionDateEpochDay,
                                isFavorite = request.isFavorite,
                                itemsSnapshotJson = request.itemsSnapshotJson.ifBlank { existingRecord.itemsSnapshotJson },
                                linkedBatchUidsJson = PrescriptionSnapshotCodec.encodeStringList(mergedBatchUids),
                                note = request.note?.trim()?.takeIf { it.isNotEmpty() } ?: existingRecord.note,
                                updatedAt = now
                            )
                        )
                        existingRecord.id
                    } else {
                        prescriptionDao.insertPrescription(
                            PrescriptionRecord(
                                uid = request.prescriptionUid,
                                profileId = request.profileId,
                                title = request.title.trim().ifEmpty { "Prescription" },
                                hospitalName = request.hospitalName?.trim()?.takeIf { it.isNotEmpty() },
                                prescriptionDateEpochDay = request.prescriptionDateEpochDay,
                                isFavorite = request.isFavorite,
                                photoFilesJson = PrescriptionSnapshotCodec.encodeStringList(request.photoFileNames),
                                itemsSnapshotJson = request.itemsSnapshotJson.ifBlank { "[]" },
                                linkedBatchUidsJson = PrescriptionSnapshotCodec.encodeStringList(createdBatchUids),
                                contentFingerprint = request.contentFingerprint?.takeIf { it.isNotBlank() },
                                note = request.note?.trim()?.takeIf { it.isNotEmpty() },
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                    }

                    CoordinatorActionResult.Success(
                        affectedRecordId = recordId,
                        summary = "Added ${request.items.size} prescription items to inventory",
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
            }

            try {
                schedulerManager.runWithSyncLock(
                    cancelAlarmsFirst = false,
                    reconcileAfter = needsScheduleSync
                ) {
                    runTx()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DuplicateTraceCodeException) {
                CoordinatorActionResult.Rejected(
                    reason = e.message ?: "Duplicate trace code",
                    code = DomainMessageCode.COORDINATOR_DUPLICATE_TRACE_CODE
                )
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Prescription batch inbound failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    private fun validateInboundRequest(request: InboundBatchRequest): String? {
        if (request.groupKey.isBlank()) {
            return "Missing medication group key (groupKey)"
        }
        if (!request.initialQty.isFinite() || request.initialQty <= 0.0) {
            return "Initial quantity must be greater than 0"
        }
        if (request.qtyUnit.isBlank()) {
            return "Missing quantity unit"
        }
        return null
    }

    private data class InsertedBatchInfo(
        val batchId: Long,
        val batchUid: String
    )

    private suspend fun insertBatchAndPurchaseLocked(
        request: InboundBatchRequest,
        now: Long = System.currentTimeMillis()
    ): InsertedBatchInfo {
        val trimmedTrace = request.traceCode?.trim()?.takeIf { it.isNotEmpty() }
        if (request.codeType == BatchCodeType.CN_TRACE_20 && trimmedTrace != null) {
            val duplicate = inventoryDao.findBatchByTraceCode(
                profileId = request.profileId,
                codeType = BatchCodeType.CN_TRACE_20,
                traceCode = trimmedTrace
            )
            if (duplicate != null && !duplicate.isArchived) {
                throw DuplicateTraceCodeException("This 20-digit drug trace code already exists in active inventory")
            }
        }

        val traceSyncState = if (
            request.codeType == BatchCodeType.CN_TRACE_20 && request.expiryEpochDay == null
        ) {
            TraceSyncState.PENDING
        } else {
            TraceSyncState.NOT_NEEDED
        }

        val batch = InventoryBatch(
            profileId = request.profileId,
            groupKey = request.groupKey.trim(),
            formulationId = request.formulationId?.takeIf { it.isNotBlank() },
            variantId = request.variantId?.takeIf { it.isNotBlank() },
            legacyName = request.legacyName?.takeIf { it.isNotBlank() },
            originType = request.originType.ifBlank { "UNKNOWN" },
            snapshotJson = request.snapshotJson,
            codeType = request.codeType,
            traceCode = trimmedTrace,
            lotNumber = request.lotNumber?.trim()?.takeIf { it.isNotEmpty() },
            expiryEpochDay = request.expiryEpochDay,
            expirySource = request.expirySource,
            traceSyncState = traceSyncState,
            initialQty = request.initialQty,
            currentQty = request.initialQty,
            qtyUnit = request.qtyUnit.trim(),
            strengthPerUnit = request.strengthPerUnit,
            strengthUnit = request.strengthUnit?.takeIf { it.isNotBlank() },
            pharmacyId = request.pharmacyId?.takeIf { it.isNotBlank() },
            pharmacyName = request.pharmacyName?.trim()?.takeIf { it.isNotEmpty() },
            isArchived = false,
            createdAt = now,
            updatedAt = now,
            metaJson = request.metaJson
        )
        val batchId = inventoryDao.insertBatch(batch)

        inventoryDao.insertTransaction(
            InventoryTransaction(
                profileId = request.profileId,
                batchId = batchId,
                ingestionId = null,
                txType = InventoryTxType.PURCHASE,
                deltaQty = request.initialQty,
                balanceAfter = request.initialQty,
                reasonCode = "INBOUND_${request.codeType.name}",
                note = request.note?.takeIf { it.isNotBlank() },
                createdAt = now
            )
        )

        return InsertedBatchInfo(batchId = batchId, batchUid = batch.uid)
    }

    private suspend fun upsertPrescriptionReplenishmentPolicyLocked(
        profileId: String,
        groupKey: String,
        dailyQty: Double?,
        qtyUnit: String,
        sigText: String?,
        prescriptionUid: String,
        now: Long
    ) {
        val existing = inventoryDao.getPolicy(
            profileId = profileId,
            scope = ReplenishScope.GROUP,
            targetKey = groupKey
        )
        val nextMetaJson = PolicyMetaCodec.mergePrescribedDailyQty(
            existingMetaJson = existing?.metaJson,
            dailyQty = dailyQty,
            unit = qtyUnit,
            sigText = sigText,
            prescriptionUid = prescriptionUid
        )
        if (existing != null) {
            inventoryDao.upsertPolicy(
                existing.copy(
                    notifyEnabled = true,
                    updatedAt = now,
                    metaJson = nextMetaJson
                )
            )
        } else {
            inventoryDao.upsertPolicy(
                InventoryReplenishmentPolicy(
                    profileId = profileId,
                    targetScope = ReplenishScope.GROUP,
                    targetKey = groupKey,
                    baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                    lowPercent = 20.0,
                    lowDays = 7,
                    lookbackDays = 30,
                    expiryWarnDays = 30,
                    notifyEnabled = true,
                    updatedAt = now,
                    metaJson = nextMetaJson
                )
            )
        }
    }

    private class DuplicateTraceCodeException(message: String) : RuntimeException(message)

    override suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult =
        confirmDoseInternal(
            profileId = request.profileId,
            occurrenceId = request.occurrenceId,
            scheduleId = request.scheduleId,
            formulationId = request.formulationId,
            legacySubstanceName = request.legacySubstanceName,
            doseUnitsToDeduct = request.doseUnitsToDeduct,
            actionTime = request.actionTime,
            targetState = MedicationMemoryState.TAKEN_CONFIRMED,
            note = request.note
        )

    override suspend fun confirmLateTakeDose(request: LateTakeDoseRequest): CoordinatorActionResult =
        confirmDoseInternal(
            profileId = request.profileId,
            occurrenceId = request.occurrenceId,
            scheduleId = request.scheduleId,
            formulationId = request.formulationId,
            legacySubstanceName = request.legacySubstanceName,
            doseUnitsToDeduct = request.doseUnitsToDeduct,
            actionTime = request.actionTime,
            targetState = MedicationMemoryState.LATE_TAKEN,
            note = request.note,
            acknowledgedReferenceWarning = request.acknowledgedReferenceWarning
        )

    private suspend fun confirmDoseInternal(
        profileId: String,
        occurrenceId: Int,
        scheduleId: Int,
        formulationId: String?,
        legacySubstanceName: String,
        doseUnitsToDeduct: Double?,
        actionTime: Instant,
        targetState: MedicationMemoryState,
        note: String?,
        acknowledgedReferenceWarning: Boolean = false
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                var cancelScheduledMillis: Long? = null
                var cancelSlotId: String? = null
                val result = appDatabase.withTransaction {
                    val occurrences = routineDao.getOccurrencesForSchedule(scheduleId)
                    val occurrence = occurrences.firstOrNull { it.id == occurrenceId }
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication occurrence not found (#$occurrenceId)",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                    val schedule = routineDao.getSchedule(scheduleId)
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication schedule not found (#$scheduleId)",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )

                    val nextScheduled = occurrences
                        .firstOrNull { it.scheduledEpochMillis > occurrence.scheduledEpochMillis }
                        ?.scheduledEpochMillis

                    val decision = memoryEngine.evaluateTransition(
                        fromState = occurrence.memoryState,
                        targetState = targetState,
                        scheduledEpochMillis = occurrence.scheduledEpochMillis,
                        nextScheduledEpochMillis = nextScheduled,
                        minIntervalHoursRef = null,
                        actionTime = actionTime
                    )
                    if (!decision.allowed) {
                        return@withTransaction CoordinatorActionResult.Rejected(
                            reason = decision.rejectionReason ?: "Transition not allowed (${occurrence.memoryState} -> $targetState)",
                            code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                        )
                    }

                    val effectiveFormulationId = formulationId?.takeIf { it.isNotBlank() }
                        ?: schedule.formulationId?.takeIf { it.isNotBlank() }
                    val slot = schedule.decodedSlots().firstOrNull { it.id == occurrence.slotId }
                        ?: schedule.decodedSlots().firstOrNull()

                    val ingestionId: Int = if (occurrence.ingestionId != null) {
                        val existing = routineDao.getIngestionById(occurrence.ingestionId)
                        if (existing != null) {
                            routineDao.setIngestionConfirmed(existing.id, true)
                            existing.id
                        } else {
                            insertRoutineExperienceAndIngestion(
                                schedule = schedule,
                                slot = slot,
                                profileId = profileId,
                                formulationId = effectiveFormulationId,
                                legacySubstanceName = legacySubstanceName,
                                scheduledEpochMillis = occurrence.scheduledEpochMillis,
                                actionTime = actionTime,
                                note = note
                            )
                        }
                    } else {
                        insertRoutineExperienceAndIngestion(
                            schedule = schedule,
                            slot = slot,
                            profileId = profileId,
                            formulationId = effectiveFormulationId,
                            legacySubstanceName = legacySubstanceName,
                            scheduledEpochMillis = occurrence.scheduledEpochMillis,
                            actionTime = actionTime,
                            note = note
                        )
                    }

                    val updatedRows = routineDao.updateOccurrenceMemoryState(
                        id = occurrence.id,
                        expectedVersion = occurrence.stateVersion,
                        memoryState = targetState,
                        status = RoutineOccurrenceStatus.CONFIRMED,
                        snoozeUntil = null,
                        alarmDeliveredAt = occurrence.alarmDeliveredAt,
                        graceWindowEnd = occurrence.graceWindowEnd,
                        handledAt = actionTime
                    )
                    if (updatedRows == 0) {
                        throw OptimisticLockConflictException("Concurrent state update conflict")
                    }
                    routineDao.updateOccurrenceStatus(
                        id = occurrence.id,
                        status = RoutineOccurrenceStatus.CONFIRMED,
                        ingestionId = ingestionId,
                        handledAt = actionTime
                    )

                    val requestedDeduct = (doseUnitsToDeduct ?: slot?.dose)?.takeIf { it.isFinite() && it > 0.0 }
                    val deduction = if (requestedDeduct != null) {
                        deductFefoLocked(
                            profileId = profileId,
                            formulationId = effectiveFormulationId,
                            legacySubstanceName = legacySubstanceName,
                            ingestionId = ingestionId,
                            targetDeductQty = requestedDeduct,
                            actionTime = actionTime,
                            note = note
                        )
                    } else {
                        FefoDeductionResult(0.0, null)
                    }

                    memoryTransitionDao.insert(
                        MemoryStateTransition(
                            profileId = profileId,
                            scheduleId = scheduleId,
                            occurrenceId = occurrence.id,
                            ingestionId = ingestionId,
                            inventoryTxId = deduction.firstTxId,
                            fromState = occurrence.memoryState,
                            toState = targetState,
                            eventType = if (targetState == MedicationMemoryState.LATE_TAKEN) "LATE_TAKE" else "CONFIRM_DOSE",
                            triggerSource = MemoryTriggerSource.USER,
                            createdAt = actionTime.toEpochMilli(),
                            metaJson = if (targetState == MedicationMemoryState.LATE_TAKEN) {
                                """{"acknowledgedReferenceWarning":$acknowledgedReferenceWarning}"""
                            } else {
                                null
                            }
                        )
                    )

                    cancelScheduledMillis = occurrence.scheduledEpochMillis
                    cancelSlotId = occurrence.slotId

                    val summary = if (deduction.deductedQty > 0.0) {
                        "Dose confirmed; deducted ${formatQty(deduction.deductedQty)} from inventory"
                    } else {
                        "Dose confirmed"
                    }
                    CoordinatorActionResult.Success(
                        affectedRecordId = ingestionId.toLong(),
                        summary = summary,
                        code = if (targetState == MedicationMemoryState.LATE_TAKEN) {
                            DomainMessageCode.COORDINATOR_LATE_TAKE_SUCCESS
                        } else {
                            DomainMessageCode.COORDINATOR_DEDUCT_SUCCESS
                        }
                    )
                }
                if (result is CoordinatorActionResult.Success && cancelScheduledMillis != null && cancelSlotId != null) {
                    notificationHelper.cancelNotification(
                        scheduleId = scheduleId,
                        scheduledEpochMillis = cancelScheduledMillis!!,
                        slotId = cancelSlotId!!
                    )
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OptimisticLockConflictException) {
            CoordinatorActionResult.Rejected(
                reason = e.reason,
                code = DomainMessageCode.COORDINATOR_CONCURRENT_CONFLICT
            )
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Dose confirmation failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    override suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    appDatabase.withTransaction {
                        val occurrence = routineDao.getOccurrenceById(request.occurrenceId)
                            ?: return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Occurrence to revert not found (#${request.occurrenceId})",
                                code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                            )

                        val fromState = occurrence.memoryState
                        val targetState = MedicationMemoryState.DUE
                        val decision = memoryEngine.evaluateTransition(
                            fromState = fromState,
                            targetState = targetState,
                            scheduledEpochMillis = occurrence.scheduledEpochMillis,
                            nextScheduledEpochMillis = null,
                            minIntervalHoursRef = null,
                            actionTime = request.actionTime
                        )
                        if (!decision.allowed) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = decision.rejectionReason ?: "Revert not allowed in current state ($fromState)",
                                code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                            )
                        }

                        val nowMillis = request.actionTime.toEpochMilli()
                        var firstRevertTxId: Long? = null
                        var totalRevertedQty = 0.0
                        var skippedDeletedBatchCount = 0

                        val ingestionId = occurrence.ingestionId
                        if (ingestionId != null) {
                            val txs = inventoryDao.getTransactionsForIngestion(ingestionId)
                            val netByBatch = computeNetRevertQtyByBatch(txs)
                            for ((batchId, netToRestore) in netByBatch) {
                                if (netToRestore <= EPSILON) continue
                                val batch = inventoryDao.getBatchById(batchId)
                                if (batch == null) {
                                    skippedDeletedBatchCount++
                                    Log.w(TAG, "revertConfirmedDose: batch #$batchId not found for ingestion #$ingestionId")
                                    continue
                                }
                                val newBalance = batch.currentQty + netToRestore
                                // 若上次因扣空自动归档，撤回冲销时对称恢复为活跃批次
                                val shouldUnarchive = batch.isArchived && batch.currentQty <= EPSILON
                                inventoryDao.updateBatchQty(
                                    batchId = batch.id,
                                    currentQty = newBalance,
                                    isArchived = if (shouldUnarchive) false else batch.isArchived,
                                    updatedAt = nowMillis
                                )
                                val revertTxId = inventoryDao.insertTransaction(
                                    InventoryTransaction(
                                        profileId = request.profileId,
                                        batchId = batch.id,
                                        ingestionId = ingestionId,
                                        txType = InventoryTxType.REVERT,
                                        deltaQty = netToRestore,
                                        balanceAfter = newBalance,
                                        reasonCode = "REVERT_OCCURRENCE_${occurrence.id}",
                                        note = request.reason?.takeIf { it.isNotBlank() },
                                        createdAt = nowMillis
                                    )
                                )
                                if (firstRevertTxId == null) firstRevertTxId = revertTxId
                                totalRevertedQty += netToRestore
                            }
                            routineDao.setIngestionConfirmed(ingestionId, false)
                        }

                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occurrence.id,
                            expectedVersion = occurrence.stateVersion,
                            memoryState = targetState,
                            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                            snoozeUntil = null,
                            alarmDeliveredAt = occurrence.alarmDeliveredAt,
                            graceWindowEnd = occurrence.graceWindowEnd,
                            handledAt = request.actionTime
                        )
                        if (updatedRows == 0) {
                            throw OptimisticLockConflictException("Record state changed; please refresh and retry")
                        }

                        memoryTransitionDao.insert(
                            MemoryStateTransition(
                                profileId = request.profileId,
                                scheduleId = occurrence.scheduleId,
                                occurrenceId = occurrence.id,
                                ingestionId = ingestionId,
                                inventoryTxId = firstRevertTxId,
                                fromState = fromState,
                                toState = targetState,
                                eventType = "REVERT_DOSE",
                                triggerSource = MemoryTriggerSource.USER,
                                createdAt = nowMillis
                            )
                        )

                        val summary = buildString {
                            if (totalRevertedQty > 0.0) {
                                append("Dose reverted and restored ${formatQty(totalRevertedQty)} to inventory")
                            } else {
                                append("Dose confirmation reverted")
                            }
                            if (skippedDeletedBatchCount > 0) {
                                append(" ($skippedDeletedBatchCount linked batch(es) no longer exist)")
                            }
                        }
                        CoordinatorActionResult.Success(
                            affectedRecordId = occurrence.id.toLong(),
                            summary = summary,
                            code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OptimisticLockConflictException) {
                CoordinatorActionResult.Rejected(
                    reason = e.reason,
                    code = DomainMessageCode.COORDINATOR_CONCURRENT_CONFLICT
                )
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Revert failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun adjustBatchQuantity(request: AdjustBatchRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            if (!request.targetCurrentQty.isFinite() || request.targetCurrentQty < 0.0) {
                return@withContext CoordinatorActionResult.Rejected(
                    reason = "Adjusted remaining quantity cannot be negative",
                    code = DomainMessageCode.COORDINATOR_NEGATIVE_QTY
                )
            }
            try {
                appDatabase.withTransaction {
                    val batch = inventoryDao.getBatchById(request.batchId)
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication batch not found (#${request.batchId})",
                            code = DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND
                        )
                    val delta = request.targetCurrentQty - batch.currentQty
                    val nowMillis = request.actionTime.toEpochMilli()
                    val shouldArchive = request.targetCurrentQty <= EPSILON
                    inventoryDao.updateBatchQty(
                        batchId = batch.id,
                        currentQty = request.targetCurrentQty,
                        isArchived = shouldArchive,
                        updatedAt = nowMillis
                    )
                    val txId = inventoryDao.insertTransaction(
                        InventoryTransaction(
                            profileId = request.profileId,
                            batchId = batch.id,
                            ingestionId = null,
                            txType = InventoryTxType.ADJUST,
                            deltaQty = delta,
                            balanceAfter = request.targetCurrentQty,
                            reasonCode = "MANUAL_ADJUST",
                            note = request.reason?.takeIf { it.isNotBlank() },
                            createdAt = nowMillis
                        )
                    )
                    CoordinatorActionResult.Success(
                        affectedRecordId = txId,
                        summary = "Adjusted remaining quantity to ${formatQty(request.targetCurrentQty)} ${batch.qtyUnit}",
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Batch adjustment failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun discardExpiredBatch(request: DiscardBatchRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                appDatabase.withTransaction {
                    val batch = inventoryDao.getBatchById(request.batchId)
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication batch not found (#${request.batchId})",
                            code = DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND
                        )
                    val nowMillis = request.actionTime.toEpochMilli()
                    val discardedQty = batch.currentQty.coerceAtLeast(0.0)
                    inventoryDao.updateBatchQty(
                        batchId = batch.id,
                        currentQty = 0.0,
                        isArchived = true,
                        updatedAt = nowMillis
                    )
                    val txId = inventoryDao.insertTransaction(
                        InventoryTransaction(
                            profileId = request.profileId,
                            batchId = batch.id,
                            ingestionId = null,
                            txType = InventoryTxType.DISCARD,
                            deltaQty = -discardedQty,
                            balanceAfter = 0.0,
                            reasonCode = "DISCARD_BATCH",
                            note = request.reason?.takeIf { it.isNotBlank() },
                            createdAt = nowMillis
                        )
                    )
                    CoordinatorActionResult.Success(
                        affectedRecordId = txId,
                        summary = "Discarded and archived batch (cleared ${formatQty(discardedQty)} ${batch.qtyUnit})",
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Batch discard failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    private suspend fun insertRoutineExperienceAndIngestion(
        schedule: com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule,
        slot: com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot?,
        profileId: String,
        formulationId: String?,
        legacySubstanceName: String,
        scheduledEpochMillis: Long,
        actionTime: Instant,
        note: String?
    ): Int {
        // 严守外键顺序：先插父表 Experience，再插子表 Ingestion
        val expId = routineDao.insertExperience(
            Experience(
                id = 0,
                title = legacySubstanceName.ifBlank { schedule.substanceName },
                text = "",
                creationDate = actionTime,
                sortDate = actionTime,
                isFavorite = false,
                location = null,
                isRoutineOnly = true
            )
        ).toInt()

        return routineDao.insertIngestion(
            Ingestion(
                id = 0,
                substanceName = legacySubstanceName.ifBlank { schedule.substanceName },
                time = actionTime,
                endTime = null,
                creationDate = actionTime,
                administrationRoute = schedule.administrationRoute,
                dose = slot?.dose,
                isDoseAnEstimate = slot?.isDoseAnEstimate ?: false,
                estimatedDoseStandardDeviation = slot?.estimatedDoseStandardDeviation,
                units = slot?.units,
                experienceId = expId,
                notes = note?.takeIf { it.isNotBlank() } ?: slot?.notes ?: schedule.note,
                stomachFullness = null,
                consumerName = schedule.consumerName,
                customUnitId = schedule.customUnitId,
                isConfirmed = true,
                routineScheduleId = schedule.id,
                scheduledEpochMillis = scheduledEpochMillis,
                profileId = profileId,
                formulationId = formulationId,
                variantId = schedule.variantId
            )
        ).toInt()
    }

    private data class FefoDeductionResult(
        val deductedQty: Double,
        val firstTxId: Long?
    )

    private suspend fun deductFefoLocked(
        profileId: String,
        formulationId: String?,
        legacySubstanceName: String,
        ingestionId: Int,
        targetDeductQty: Double,
        actionTime: Instant,
        note: String?
    ): FefoDeductionResult {
        val todayEpochDay = actionTime.atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val rawCandidates: List<InventoryBatch> = if (!formulationId.isNullOrBlank()) {
            inventoryDao.getFefoCandidates(profileId, formulationId)
        } else {
            val normalizedName = legacySubstanceName.trim().lowercase(Locale.ROOT)
            if (normalizedName.isEmpty()) {
                emptyList()
            } else {
                inventoryDao.getFefoCandidatesByLegacyName(profileId, normalizedName)
            }
        }

        // FEFO 铁律：自动跳过已过期药盒
        val eligible = rawCandidates.filter { batch ->
            val exp = batch.expiryEpochDay
            exp == null || exp >= todayEpochDay
        }

        var remaining = targetDeductQty
        var totalDeducted = 0.0
        var firstTxId: Long? = null
        val nowMillis = actionTime.toEpochMilli()

        for (batch in eligible) {
            if (remaining <= EPSILON) break
            val available = batch.currentQty
            if (available <= EPSILON) continue

            val consume = min(available, remaining)
            val nextQty = (available - consume).coerceAtLeast(0.0)
            val autoArchive = nextQty <= EPSILON
            inventoryDao.updateBatchQty(
                batchId = batch.id,
                currentQty = nextQty,
                isArchived = autoArchive,
                updatedAt = nowMillis
            )
            val txId = inventoryDao.insertTransaction(
                InventoryTransaction(
                    profileId = profileId,
                    batchId = batch.id,
                    ingestionId = ingestionId,
                    txType = InventoryTxType.CONSUME,
                    deltaQty = -consume,
                    balanceAfter = nextQty,
                    reasonCode = "FEFO_CONSUME",
                    note = note?.takeIf { it.isNotBlank() },
                    createdAt = nowMillis
                )
            )
            if (firstTxId == null) firstTxId = txId
            remaining -= consume
            totalDeducted += consume
        }

        return FefoDeductionResult(
            deductedQty = totalDeducted,
            firstTxId = firstTxId
        )
    }

    private fun formatQty(qty: Double): String {
        val rounded = qty.toLong()
        return if (abs(qty - rounded.toDouble()) < 1e-6) rounded.toString() else "%.2f".format(qty)
    }

    private class OptimisticLockConflictException(val reason: String) : RuntimeException(reason)

    companion object {
        private const val TAG = "MedicationActionCoord"
        private const val EPSILON = 1e-6

        internal fun computeNetRevertQtyByBatch(txs: List<InventoryTransaction>): Map<Long, Double> {
            val netByBatch = LinkedHashMap<Long, Double>()
            for (tx in txs) {
                val delta = tx.deltaQty
                if (!delta.isFinite()) continue
                when (tx.txType) {
                    InventoryTxType.CONSUME -> if (delta < 0.0) {
                        netByBatch[tx.batchId] = (netByBatch[tx.batchId] ?: 0.0) + abs(delta)
                    }
                    InventoryTxType.REVERT -> if (delta > 0.0) {
                        netByBatch[tx.batchId] = (netByBatch[tx.batchId] ?: 0.0) - delta
                    }
                    else -> Unit
                }
            }
            return netByBatch.filterValues { it.isFinite() && it > EPSILON }
        }
    }
}
