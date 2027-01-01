package com.isaakhanimann.journal.data.coordinator

import android.util.Log
import androidx.room.withTransaction
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.prescription.PrescriptionSnapshotCodec
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.ExperienceDao
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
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
import com.isaakhanimann.journal.data.routine.RecurrenceCalculator
import com.isaakhanimann.journal.data.routine.RoutineNotificationHelper
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupKeyResolver
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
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
    private val experienceDao: ExperienceDao,
    private val routineDao: RoutineDao,
    private val inventoryDao: InventoryDao,
    private val memoryTransitionDao: MemoryTransitionDao,
    private val prescriptionDao: PrescriptionDao,
    private val catalogReader: ClinicalDrugCatalogReader,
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
                var shouldRefreshScheduleAlarms = false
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

                    val nextScheduled = resolveNextScheduledMillis(schedule, occurrence.scheduledEpochMillis)
                        ?: occurrences
                            .firstOrNull { it.scheduledEpochMillis > occurrence.scheduledEpochMillis }
                            ?.scheduledEpochMillis
                    val effectiveState = resolveEffectiveMemoryStateLocked(
                        occurrence = occurrence,
                        schedule = schedule,
                        now = actionTime
                    )

                    val decision = memoryEngine.evaluateTransition(
                        fromState = effectiveState,
                        targetState = targetState,
                        scheduledEpochMillis = occurrence.scheduledEpochMillis,
                        nextScheduledEpochMillis = nextScheduled,
                        minIntervalHoursRef = null,
                        actionTime = actionTime
                    )
                    if (!decision.allowed) {
                        return@withTransaction CoordinatorActionResult.Rejected(
                            reason = decision.rejectionReason ?: "Transition not allowed ($effectiveState -> $targetState)",
                            code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                        )
                    }

                    val effectiveFormulationId = formulationId?.takeIf { it.isNotBlank() }
                        ?: schedule.formulationId?.takeIf { it.isNotBlank() }
                    val slot = schedule.decodedSlots().firstOrNull { it.id == occurrence.slotId }
                        ?: schedule.decodedSlots().firstOrNull()

                    val existingIngestion = occurrence.ingestionId?.let { routineDao.getIngestionById(it) }
                    val ingestionId: Int = if (existingIngestion != null) {
                        routineDao.setIngestionConfirmed(existingIngestion.id, true)
                        existingIngestion.id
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

                    val requestedDeduct = (doseUnitsToDeduct ?: existingIngestion?.dose ?: slot?.dose)
                        ?.takeIf { it.isFinite() && it > 0.0 }
                    val requestedUnit = existingIngestion?.units ?: slot?.units
                    val requestedCustomUnitId = existingIngestion?.customUnitId ?: schedule.customUnitId
                    val hasExistingNetConsume = computeNetRevertQtyByBatch(
                        inventoryDao.getTransactionsForIngestion(ingestionId)
                    ).isNotEmpty()
                    val deduction = if (requestedDeduct != null && !hasExistingNetConsume) {
                        deductFefoLocked(
                            profileId = profileId,
                            formulationId = effectiveFormulationId,
                            legacySubstanceName = legacySubstanceName,
                            ingestionId = ingestionId,
                            doseValue = requestedDeduct,
                            doseUnit = requestedUnit,
                            customUnitId = requestedCustomUnitId,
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
                            fromState = effectiveState,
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
                    if (occurrence.memoryState == MedicationMemoryState.SNOOZED || occurrence.snoozeUntil != null) {
                        shouldRefreshScheduleAlarms = true
                    }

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
                if (result is CoordinatorActionResult.Success && shouldRefreshScheduleAlarms) {
                    schedulerManager.refreshAlarmsForSchedule(scheduleId, now = actionTime)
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
                        val ingestionId = occurrence.ingestionId
                        val revertOutcome = if (ingestionId != null) {
                            val outcome = revertIngestionInventoryLocked(
                                profileId = request.profileId,
                                ingestionId = ingestionId,
                                reasonCode = "REVERT_OCCURRENCE_${occurrence.id}",
                                note = request.reason,
                                nowMillis = nowMillis
                            )
                            routineDao.setIngestionConfirmed(ingestionId, false)
                            outcome
                        } else {
                            RevertInventoryResult(0.0, null, 0)
                        }
                        val firstRevertTxId = revertOutcome.firstRevertTxId
                        val totalRevertedQty = revertOutcome.totalRevertedQty
                        val skippedDeletedBatchCount = revertOutcome.skippedDeletedBatchCount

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

    override suspend fun snoozeOccurrence(request: SnoozeOccurrenceRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            if (request.snoozeMinutes <= 0L) {
                return@withContext CoordinatorActionResult.Rejected(
                    reason = "Invalid snooze duration",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
            try {
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    var cancelTarget: Triple<Int, Long, String>? = null
                    var scheduleIdToRefresh: Int? = null
                    val result = appDatabase.withTransaction {
                        val occurrence = routineDao.getOccurrenceByIdAndSchedule(
                            id = request.occurrenceId,
                            scheduleId = request.scheduleId
                        ) ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication occurrence not found (#${request.occurrenceId})",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                        val schedule = routineDao.getSchedule(occurrence.scheduleId)
                        val effectiveState = resolveEffectiveMemoryStateLocked(
                            occurrence = occurrence,
                            schedule = schedule,
                            now = request.actionTime
                        )
                        val nextScheduled = resolveNextScheduledMillis(schedule, occurrence.scheduledEpochMillis)
                        val isResnooze = effectiveState == MedicationMemoryState.SNOOZED
                        if (!isResnooze) {
                            val decision = memoryEngine.evaluateTransition(
                                fromState = effectiveState,
                                targetState = MedicationMemoryState.SNOOZED,
                                scheduledEpochMillis = occurrence.scheduledEpochMillis,
                                nextScheduledEpochMillis = nextScheduled,
                                actionTime = request.actionTime
                            )
                            if (!decision.allowed) {
                                return@withTransaction CoordinatorActionResult.Rejected(
                                    reason = decision.rejectionReason ?: "Transition not allowed ($effectiveState -> SNOOZED)",
                                    code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                                )
                            }
                        }

                        val actionMillis = request.actionTime.toEpochMilli()
                        val expireAtMillis = nextScheduled
                            ?.takeIf { it > occurrence.scheduledEpochMillis }
                            ?: (occurrence.scheduledEpochMillis + DEFAULT_OCCURRENCE_EXPIRE_WINDOW_MILLIS)
                        if (actionMillis >= expireAtMillis) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Medication reminder window has already expired",
                                code = DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                            )
                        }
                        val rawSnoozeUntilMillis = request.actionTime
                            .plusSeconds(request.snoozeMinutes * 60L)
                            .toEpochMilli()
                        val snoozeUntilMillis = minOf(rawSnoozeUntilMillis, expireAtMillis - 1L)
                        if (snoozeUntilMillis <= actionMillis) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Snooze window exceeds next scheduled dose boundary",
                                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                            )
                        }
                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occurrence.id,
                            expectedVersion = occurrence.stateVersion,
                            memoryState = MedicationMemoryState.SNOOZED,
                            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                            snoozeUntil = snoozeUntilMillis,
                            alarmDeliveredAt = occurrence.alarmDeliveredAt,
                            graceWindowEnd = occurrence.graceWindowEnd,
                            handledAt = request.actionTime
                        )
                        if (updatedRows == 0) {
                            throw OptimisticLockConflictException("Concurrent state update conflict")
                        }

                        val profileId = schedule?.profileId ?: request.profileId
                        val nowMillis = request.actionTime.toEpochMilli()
                        if (isResnooze) {
                            // 保持审计链符合无自环矩阵：SNOOZED -> DUE -> SNOOZED
                            memoryTransitionDao.insert(
                                MemoryStateTransition(
                                    profileId = profileId,
                                    scheduleId = occurrence.scheduleId,
                                    occurrenceId = occurrence.id,
                                    fromState = MedicationMemoryState.SNOOZED,
                                    toState = MedicationMemoryState.DUE,
                                    eventType = "USER_RESNOOZE_RESET",
                                    triggerSource = MemoryTriggerSource.USER,
                                    createdAt = nowMillis
                                )
                            )
                        }
                        memoryTransitionDao.insert(
                            MemoryStateTransition(
                                profileId = profileId,
                                scheduleId = occurrence.scheduleId,
                                occurrenceId = occurrence.id,
                                fromState = if (isResnooze) MedicationMemoryState.DUE else effectiveState,
                                toState = MedicationMemoryState.SNOOZED,
                                eventType = "USER_SNOOZE_${request.snoozeMinutes}M",
                                triggerSource = MemoryTriggerSource.USER,
                                createdAt = nowMillis
                            )
                        )
                        cancelTarget = Triple(occurrence.scheduleId, occurrence.scheduledEpochMillis, occurrence.slotId)
                        scheduleIdToRefresh = occurrence.scheduleId
                        CoordinatorActionResult.Success(
                            affectedRecordId = occurrence.id.toLong(),
                            summary = "Snoozed reminder by ${request.snoozeMinutes} minutes",
                            code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                        )
                    }
                    if (result is CoordinatorActionResult.Success) {
                        cancelTarget?.let { target ->
                            notificationHelper.cancelNotification(target.first, target.second, target.third)
                        }
                        scheduleIdToRefresh?.let { schedId ->
                            schedulerManager.refreshAlarmsForSchedule(schedId, now = request.actionTime)
                        }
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
                    reason = "Snooze failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun markOccurrenceUncertain(request: MarkOccurrenceUncertainRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    var scheduleIdToRefresh: Int? = null
                    val result = appDatabase.withTransaction {
                        val occurrence = routineDao.getOccurrenceByIdAndSchedule(
                            id = request.occurrenceId,
                            scheduleId = request.scheduleId
                        ) ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication occurrence not found (#${request.occurrenceId})",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                        val schedule = routineDao.getSchedule(occurrence.scheduleId)
                        val effectiveState = resolveEffectiveMemoryStateLocked(
                            occurrence = occurrence,
                            schedule = schedule,
                            now = request.actionTime
                        )
                        val nextScheduled = resolveNextScheduledMillis(schedule, occurrence.scheduledEpochMillis)
                        val decision = memoryEngine.evaluateTransition(
                            fromState = effectiveState,
                            targetState = MedicationMemoryState.UNCERTAIN_MEMORY,
                            scheduledEpochMillis = occurrence.scheduledEpochMillis,
                            nextScheduledEpochMillis = nextScheduled,
                            actionTime = request.actionTime
                        )
                        if (!decision.allowed) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = decision.rejectionReason ?: "Transition not allowed ($effectiveState -> UNCERTAIN_MEMORY)",
                                code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                            )
                        }

                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occurrence.id,
                            expectedVersion = occurrence.stateVersion,
                            memoryState = MedicationMemoryState.UNCERTAIN_MEMORY,
                            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                            snoozeUntil = null,
                            alarmDeliveredAt = occurrence.alarmDeliveredAt,
                            graceWindowEnd = occurrence.graceWindowEnd,
                            handledAt = request.actionTime
                        )
                        if (updatedRows == 0) {
                            throw OptimisticLockConflictException("Concurrent state update conflict")
                        }

                        memoryTransitionDao.insert(
                            MemoryStateTransition(
                                profileId = schedule?.profileId ?: request.profileId,
                                scheduleId = occurrence.scheduleId,
                                occurrenceId = occurrence.id,
                                fromState = effectiveState,
                                toState = MedicationMemoryState.UNCERTAIN_MEMORY,
                                eventType = "USER_MARK_UNCERTAIN",
                                triggerSource = MemoryTriggerSource.USER,
                                createdAt = request.actionTime.toEpochMilli()
                            )
                        )
                        if (occurrence.memoryState == MedicationMemoryState.SNOOZED || occurrence.snoozeUntil != null) {
                            scheduleIdToRefresh = occurrence.scheduleId
                        }
                        CoordinatorActionResult.Success(
                            affectedRecordId = occurrence.id.toLong(),
                            summary = "Marked dose memory as uncertain",
                            code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                        )
                    }
                    if (result is CoordinatorActionResult.Success) {
                        scheduleIdToRefresh?.let { sid ->
                            schedulerManager.refreshAlarmsForSchedule(sid, now = request.actionTime)
                        }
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
                    reason = "Mark uncertain failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun skipPendingOccurrence(request: SkipOccurrenceRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    var cancelTarget: Triple<Int, Long, String>? = null
                    var scheduleIdToRefresh: Int? = null
                    val result = appDatabase.withTransaction {
                        val occurrence = routineDao.getOccurrenceByIdAndSchedule(
                            id = request.occurrenceId,
                            scheduleId = request.scheduleId
                        ) ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Medication occurrence not found (#${request.occurrenceId})",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                        val schedule = routineDao.getSchedule(occurrence.scheduleId)
                        val effectiveState = resolveEffectiveMemoryStateLocked(
                            occurrence = occurrence,
                            schedule = schedule,
                            now = request.actionTime
                        )
                        val nextScheduled = resolveNextScheduledMillis(schedule, occurrence.scheduledEpochMillis)
                        val decision = memoryEngine.evaluateTransition(
                            fromState = effectiveState,
                            targetState = MedicationMemoryState.SKIPPED,
                            scheduledEpochMillis = occurrence.scheduledEpochMillis,
                            nextScheduledEpochMillis = nextScheduled,
                            actionTime = request.actionTime
                        )
                        if (!decision.allowed) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = decision.rejectionReason ?: "Transition not allowed ($effectiveState -> SKIPPED)",
                                code = decision.rejectionCode ?: DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION
                            )
                        }

                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occurrence.id,
                            expectedVersion = occurrence.stateVersion,
                            memoryState = MedicationMemoryState.SKIPPED,
                            status = RoutineOccurrenceStatus.SKIPPED,
                            snoozeUntil = null,
                            alarmDeliveredAt = occurrence.alarmDeliveredAt,
                            graceWindowEnd = occurrence.graceWindowEnd,
                            handledAt = request.actionTime
                        )
                        if (updatedRows == 0) {
                            throw OptimisticLockConflictException("Concurrent state update conflict")
                        }

                        val linkedIngestion = occurrence.ingestionId?.let { routineDao.getIngestionById(it) }
                        if (linkedIngestion != null && !linkedIngestion.isConfirmed) {
                            routineDao.updateOccurrenceStatus(
                                id = occurrence.id,
                                status = RoutineOccurrenceStatus.SKIPPED,
                                ingestionId = null,
                                handledAt = request.actionTime
                            )
                            routineDao.deleteIngestionById(linkedIngestion.id)
                            cleanupEmptyRoutineExperienceLocked(linkedIngestion.experienceId)
                        }

                        memoryTransitionDao.insert(
                            MemoryStateTransition(
                                profileId = schedule?.profileId ?: request.profileId,
                                scheduleId = occurrence.scheduleId,
                                occurrenceId = occurrence.id,
                                ingestionId = null,
                                fromState = effectiveState,
                                toState = MedicationMemoryState.SKIPPED,
                                eventType = "USER_SKIP_NO_DEDUCT",
                                triggerSource = MemoryTriggerSource.USER,
                                createdAt = request.actionTime.toEpochMilli()
                            )
                        )
                        cancelTarget = Triple(occurrence.scheduleId, occurrence.scheduledEpochMillis, occurrence.slotId)
                        if (occurrence.memoryState == MedicationMemoryState.SNOOZED || occurrence.snoozeUntil != null) {
                            scheduleIdToRefresh = occurrence.scheduleId
                        }
                        CoordinatorActionResult.Success(
                            affectedRecordId = occurrence.id.toLong(),
                            summary = "Skipped scheduled dose",
                            code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                        )
                    }
                    if (result is CoordinatorActionResult.Success) {
                        cancelTarget?.let { target ->
                            notificationHelper.cancelNotification(target.first, target.second, target.third)
                        }
                        scheduleIdToRefresh?.let { sid ->
                            schedulerManager.refreshAlarmsForSchedule(sid, now = request.actionTime)
                        }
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
                    reason = "Skip dose failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    private fun resolveNextScheduledMillis(
        schedule: MedicationSchedule?,
        scheduledEpochMillis: Long
    ): Long? {
        if (schedule == null) return null
        return if (memoryEngine is DefaultMedicationMemoryEngine) {
            memoryEngine.resolveNextScheduledEpochMillis(
                schedule = schedule,
                scheduledEpochMillis = scheduledEpochMillis,
                zoneId = ZoneId.systemDefault()
            )
        } else {
            RecurrenceCalculator.getNextOccurrenceAfter(
                schedule = schedule,
                afterExclusive = Instant.ofEpochMilli(scheduledEpochMillis),
                zoneId = ZoneId.systemDefault()
            )?.scheduledEpochMillis
        }
    }

    private fun resolveEffectiveMemoryStateLocked(
        occurrence: RoutineOccurrence,
        schedule: MedicationSchedule?,
        now: Instant
    ): MedicationMemoryState {
        val nextScheduledMillis = resolveNextScheduledMillis(schedule, occurrence.scheduledEpochMillis)
        return if (memoryEngine is DefaultMedicationMemoryEngine) {
            memoryEngine.resolveEffectiveState(
                currentState = occurrence.memoryState,
                scheduledEpochMillis = occurrence.scheduledEpochMillis,
                nextScheduledEpochMillis = nextScheduledMillis,
                snoozeUntilEpochMillis = occurrence.snoozeUntil,
                graceWindowEndEpochMillis = occurrence.graceWindowEnd,
                now = now
            )
        } else {
            memoryEngine.evaluateTimeWindowState(
                currentState = occurrence.memoryState,
                scheduledEpochMillis = occurrence.scheduledEpochMillis,
                nextScheduledEpochMillis = nextScheduledMillis,
                now = now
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
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    appDatabase.withTransaction {
                        val batch = inventoryDao.getBatchById(request.batchId)
                            ?: return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Medication batch not found (#${request.batchId})",
                                code = DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND
                            )
                        if (batch.profileId != request.profileId) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Medication batch does not belong to profile (${request.profileId})",
                                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                            )
                        }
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
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    appDatabase.withTransaction {
                        val batch = inventoryDao.getBatchById(request.batchId)
                            ?: return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Medication batch not found (#${request.batchId})",
                                code = DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND
                            )
                        if (batch.profileId != request.profileId) {
                            return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Medication batch does not belong to profile (${request.profileId})",
                                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                            )
                        }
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

    override suspend fun recordManualIngestion(request: RecordManualIngestionRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                val resolvedFormulationId = request.ingestion.formulationId?.takeIf { it.isNotBlank() }
                    ?: runCatching { catalogReader.resolveLegacySubstanceName(request.ingestion.substanceName)?.formulationId }
                        .getOrNull()

                val result = schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    appDatabase.withTransaction {
                        // 严守外键顺序：若需新建 Experience，强制 id=0 走 ABORT 拿数据库自增 ID，杜绝 INSERT OR REPLACE 撞 ID 级联删旧体验
                        val experienceId = if (request.newExperience != null) {
                            experienceDao.insertNewExperience(request.newExperience.copy(id = 0)).toInt()
                        } else {
                            request.ingestion.experienceId
                        }

                        val preparedIngestion = request.ingestion.copy(
                            experienceId = experienceId,
                            formulationId = resolvedFormulationId
                        )
                        val insertedIngestionId = experienceDao.insertIngestionReturningId(preparedIngestion).toInt()
                        experienceDao.insert(request.substanceCompanion)

                        val shouldDeduct = preparedIngestion.isConfirmed &&
                            preparedIngestion.consumerName.isNullOrBlank() &&
                            preparedIngestion.dose != null &&
                            preparedIngestion.dose!! > EPSILON

                        val deduction = if (shouldDeduct) {
                            deductFefoLocked(
                                profileId = preparedIngestion.profileId,
                                formulationId = preparedIngestion.formulationId,
                                legacySubstanceName = preparedIngestion.substanceName,
                                ingestionId = insertedIngestionId,
                                doseValue = preparedIngestion.dose,
                                doseUnit = preparedIngestion.units,
                                customUnitId = preparedIngestion.customUnitId,
                                actionTime = request.actionTime,
                                note = preparedIngestion.notes
                            )
                        } else {
                            FefoDeductionResult(0.0, null)
                        }

                        val summary = if (deduction.deductedQty > 0.0) {
                            "Recorded ingestion; deducted ${formatQty(deduction.deductedQty)} from inventory"
                        } else {
                            "Recorded ingestion"
                        }
                        CoordinatorActionResult.Success(
                            affectedRecordId = insertedIngestionId.toLong(),
                            summary = summary,
                            code = DomainMessageCode.COORDINATOR_DEDUCT_SUCCESS
                        )
                    }
                }
                schedulerManager.syncRoutineContainersWithExistingExperiences()
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Record ingestion failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun updateIngestionWithInventory(request: UpdateIngestionRequest): CoordinatorActionResult =
        withContext(Dispatchers.IO) {
            try {
                schedulerManager.runWithSyncLock(reconcileAfter = false) {
                    var cancelTarget: Triple<Int, Long, String>? = null
                    var scheduleIdToRefresh: Int? = null
                    val result = appDatabase.withTransaction {
                        val updated = request.updatedIngestion
                        val previous = routineDao.getIngestionById(updated.id)
                            ?: return@withTransaction CoordinatorActionResult.Rejected(
                                reason = "Ingestion not found (#${updated.id})",
                                code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                            )

                        val substanceOrDoseChanged =
                            previous.substanceName != updated.substanceName ||
                                previous.dose != updated.dose ||
                                !previous.units.orEmpty().equals(updated.units.orEmpty(), ignoreCase = true) ||
                                previous.customUnitId != updated.customUnitId ||
                                previous.administrationRoute != updated.administrationRoute
                        val resolvedFormulationId = updated.formulationId?.takeIf { it.isNotBlank() }
                            ?: previous.formulationId?.takeIf { it.isNotBlank() }
                            ?: if (substanceOrDoseChanged) {
                                runCatching { catalogReader.resolveLegacySubstanceName(updated.substanceName)?.formulationId }
                                    .getOrNull()
                            } else {
                                null
                            }
                        val toPersist = updated.copy(formulationId = resolvedFormulationId)
                        experienceDao.update(toPersist)

                        val inventoryAffectingChanged =
                            previous.dose != toPersist.dose ||
                                previous.units != toPersist.units ||
                                previous.customUnitId != toPersist.customUnitId ||
                                previous.substanceName != toPersist.substanceName ||
                                previous.formulationId != toPersist.formulationId ||
                                previous.isConfirmed != toPersist.isConfirmed ||
                                previous.consumerName != toPersist.consumerName ||
                                previous.profileId != toPersist.profileId

                        val nowMillis = request.actionTime.toEpochMilli()
                        var firstInventoryTxId: Long? = null
                        if (inventoryAffectingChanged) {
                            val revertOutcome = revertIngestionInventoryLocked(
                                profileId = previous.profileId,
                                ingestionId = toPersist.id,
                                reasonCode = "UPDATE_INGESTION_REBALANCE",
                                note = toPersist.notes,
                                nowMillis = nowMillis
                            )
                            firstInventoryTxId = revertOutcome.firstRevertTxId

                            val shouldDeduct = toPersist.isConfirmed &&
                                toPersist.consumerName.isNullOrBlank() &&
                                toPersist.dose != null &&
                                toPersist.dose!! > EPSILON
                            if (shouldDeduct) {
                                val deduction = deductFefoLocked(
                                    profileId = toPersist.profileId,
                                    formulationId = toPersist.formulationId,
                                    legacySubstanceName = toPersist.substanceName,
                                    ingestionId = toPersist.id,
                                    doseValue = toPersist.dose,
                                    doseUnit = toPersist.units,
                                    customUnitId = toPersist.customUnitId,
                                    actionTime = request.actionTime,
                                    note = toPersist.notes
                                )
                                if (deduction.firstTxId != null) {
                                    firstInventoryTxId = deduction.firstTxId
                                }
                            }
                        }

                        val occ = routineDao.getOccurrenceByIngestionId(toPersist.id)
                        if (toPersist.routineScheduleId != null && occ != null && previous.isConfirmed != toPersist.isConfirmed) {
                            val targetMemState = if (toPersist.isConfirmed) {
                                MedicationMemoryState.TAKEN_CONFIRMED
                            } else {
                                MedicationMemoryState.DUE
                            }
                            val targetOccStatus = if (toPersist.isConfirmed) {
                                RoutineOccurrenceStatus.CONFIRMED
                            } else {
                                RoutineOccurrenceStatus.RECORDED_UNCONFIRMED
                            }
                            val updatedRows = routineDao.updateOccurrenceMemoryState(
                                id = occ.id,
                                expectedVersion = occ.stateVersion,
                                memoryState = targetMemState,
                                status = targetOccStatus,
                                snoozeUntil = null,
                                alarmDeliveredAt = occ.alarmDeliveredAt,
                                graceWindowEnd = occ.graceWindowEnd,
                                handledAt = request.actionTime
                            )
                            if (updatedRows > 0 && occ.memoryState != targetMemState) {
                                memoryTransitionDao.insert(
                                    MemoryStateTransition(
                                        profileId = toPersist.profileId,
                                        scheduleId = occ.scheduleId,
                                        occurrenceId = occ.id,
                                        ingestionId = toPersist.id,
                                        inventoryTxId = firstInventoryTxId,
                                        fromState = occ.memoryState,
                                        toState = targetMemState,
                                        eventType = if (toPersist.isConfirmed) "EDIT_CONFIRM_DOSE" else "EDIT_UNCONFIRM_DOSE",
                                        triggerSource = MemoryTriggerSource.USER,
                                        createdAt = nowMillis
                                    )
                                )
                            }
                            val schedMillis = toPersist.scheduledEpochMillis
                            if (toPersist.isConfirmed && schedMillis != null) {
                                cancelTarget = Triple(toPersist.routineScheduleId!!, schedMillis, occ.slotId)
                            }
                        }

                        CoordinatorActionResult.Success(
                            affectedRecordId = toPersist.id.toLong(),
                            summary = "Updated ingestion and synced inventory",
                            code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                        )
                    }
                    if (cancelTarget != null) {
                        notificationHelper.cancelNotification(
                            cancelTarget!!.first,
                            cancelTarget!!.second,
                            cancelTarget!!.third
                        )
                    }
                    result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoordinatorActionResult.Rejected(
                    reason = "Update ingestion failed: ${e.message ?: e::class.java.simpleName}",
                    code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
                )
            }
        }

    override suspend fun deleteIngestionWithInventory(
        ingestionId: Int,
        reason: String?,
        actionTime: Instant
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                var cancelTarget: Triple<Int, Long, String>? = null
                var scheduleIdToRefresh: Int? = null
                val result = appDatabase.withTransaction {
                    val ingestion = routineDao.getIngestionById(ingestionId)
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Ingestion not found (#$ingestionId)",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                    val nowMillis = actionTime.toEpochMilli()

                    // 关键顺序：必须在删除 Ingestion 前先完成 REVERT 冲销，否则外键 ON DELETE SET NULL 会抹掉 ingestionId
                    val revertOutcome = revertIngestionInventoryLocked(
                        profileId = ingestion.profileId,
                        ingestionId = ingestion.id,
                        reasonCode = "DELETE_INGESTION_REVERT",
                        note = reason,
                        nowMillis = nowMillis
                    )

                    val occ = routineDao.getOccurrenceByIngestionId(ingestion.id)
                    if (occ != null) {
                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occ.id,
                            expectedVersion = occ.stateVersion,
                            memoryState = MedicationMemoryState.SKIPPED,
                            status = RoutineOccurrenceStatus.SKIPPED,
                            snoozeUntil = null,
                            alarmDeliveredAt = occ.alarmDeliveredAt,
                            graceWindowEnd = occ.graceWindowEnd,
                            handledAt = actionTime
                        )
                        routineDao.updateOccurrenceStatus(
                            id = occ.id,
                            status = RoutineOccurrenceStatus.SKIPPED,
                            ingestionId = null,
                            handledAt = actionTime
                        )
                        if (updatedRows > 0 && occ.memoryState != MedicationMemoryState.SKIPPED) {
                            memoryTransitionDao.insert(
                                MemoryStateTransition(
                                    profileId = ingestion.profileId,
                                    scheduleId = occ.scheduleId,
                                    occurrenceId = occ.id,
                                    ingestionId = null,
                                    inventoryTxId = revertOutcome.firstRevertTxId,
                                    fromState = occ.memoryState,
                                    toState = MedicationMemoryState.SKIPPED,
                                    eventType = "DELETE_OR_SKIP_INGESTION",
                                    triggerSource = MemoryTriggerSource.USER,
                                    createdAt = nowMillis
                                )
                            )
                        }
                    }

                    routineDao.deleteIngestionById(ingestion.id)
                    cleanupEmptyRoutineExperienceLocked(ingestion.experienceId)

                    val schedId = ingestion.routineScheduleId
                    val schedMillis = ingestion.scheduledEpochMillis
                    if (schedId != null && schedMillis != null) {
                        cancelTarget = Triple(schedId, schedMillis, occ?.slotId.orEmpty())
                    }
                    if (occ != null && (occ.memoryState == MedicationMemoryState.SNOOZED || occ.snoozeUntil != null)) {
                        scheduleIdToRefresh = occ.scheduleId
                    }

                    val summary = if (revertOutcome.totalRevertedQty > 0.0) {
                        "Deleted ingestion and restored ${formatQty(revertOutcome.totalRevertedQty)} to inventory"
                    } else {
                        "Deleted ingestion"
                    }
                    CoordinatorActionResult.Success(
                        affectedRecordId = ingestion.id.toLong(),
                        summary = summary,
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
                if (cancelTarget != null) {
                    notificationHelper.cancelNotification(
                        cancelTarget!!.first,
                        cancelTarget!!.second,
                        cancelTarget!!.third
                    )
                }
                scheduleIdToRefresh?.let { sid ->
                    schedulerManager.refreshAlarmsForSchedule(sid, now = actionTime)
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Delete ingestion failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    override suspend fun deleteExperienceWithInventory(
        experienceId: Int,
        reason: String?,
        actionTime: Instant
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                val cancelTargets = ArrayList<Triple<Int, Long, String>>()
                val refreshScheduleIds = LinkedHashSet<Int>()
                val result = appDatabase.withTransaction {
                    val ingestions = routineDao.getIngestionsByExperienceId(experienceId)
                    val nowMillis = actionTime.toEpochMilli()
                    var totalReverted = 0.0

                    // 关键顺序：删除 Experience 会级联删除所有 Ingestion，必须先逐条冲销库存并更新日程
                    for (ing in ingestions) {
                        val revertOutcome = revertIngestionInventoryLocked(
                            profileId = ing.profileId,
                            ingestionId = ing.id,
                            reasonCode = "DELETE_EXPERIENCE_REVERT",
                            note = reason,
                            nowMillis = nowMillis
                        )
                        totalReverted += revertOutcome.totalRevertedQty

                        if (ing.routineScheduleId != null) {
                            val occ = routineDao.getOccurrenceByIngestionId(ing.id)
                            routineDao.markOccurrenceByIngestionId(
                                ingestionId = ing.id,
                                status = RoutineOccurrenceStatus.SKIPPED,
                                handledAt = actionTime
                            )
                            if (occ != null) {
                                val updatedRows = routineDao.updateOccurrenceMemoryState(
                                    id = occ.id,
                                    expectedVersion = occ.stateVersion,
                                    memoryState = MedicationMemoryState.SKIPPED,
                                    status = RoutineOccurrenceStatus.SKIPPED,
                                    snoozeUntil = null,
                                    alarmDeliveredAt = occ.alarmDeliveredAt,
                                    graceWindowEnd = occ.graceWindowEnd,
                                    handledAt = actionTime
                                )
                                if (updatedRows > 0 && occ.memoryState != MedicationMemoryState.SKIPPED) {
                                    memoryTransitionDao.insert(
                                        MemoryStateTransition(
                                            profileId = ing.profileId,
                                            scheduleId = occ.scheduleId,
                                            occurrenceId = occ.id,
                                            ingestionId = null,
                                            inventoryTxId = revertOutcome.firstRevertTxId,
                                            fromState = occ.memoryState,
                                            toState = MedicationMemoryState.SKIPPED,
                                            eventType = "DELETE_EXPERIENCE",
                                            triggerSource = MemoryTriggerSource.USER,
                                            createdAt = nowMillis
                                        )
                                    )
                                }
                                if (occ.memoryState == MedicationMemoryState.SNOOZED || occ.snoozeUntil != null) {
                                    refreshScheduleIds += occ.scheduleId
                                }
                            }
                            val schedMillis = ing.scheduledEpochMillis
                            if (schedMillis != null) {
                                cancelTargets += Triple(ing.routineScheduleId!!, schedMillis, occ?.slotId.orEmpty())
                            }
                        }
                    }

                    experienceDao.deleteEverythingOfExperience(experienceId)
                    CoordinatorActionResult.Success(
                        affectedRecordId = experienceId.toLong(),
                        summary = if (totalReverted > 0.0) {
                            "Deleted experience and restored ${formatQty(totalReverted)} to inventory"
                        } else {
                            "Deleted experience"
                        },
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
                for (target in cancelTargets) {
                    notificationHelper.cancelNotification(target.first, target.second, target.third)
                }
                for (sid in refreshScheduleIds) {
                    schedulerManager.refreshAlarmsForSchedule(sid, now = actionTime)
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Delete experience failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    override suspend fun confirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                var cancelTarget: Triple<Int, Long, String>? = null
                var refreshScheduleId: Int? = null
                val result = appDatabase.withTransaction {
                    val outcome = confirmSingleRoutineIngestionLocked(
                        ingestionId = ingestionId,
                        actionTime = actionTime
                    )
                    cancelTarget = outcome.cancelTarget
                    refreshScheduleId = outcome.refreshScheduleId
                    outcome.result
                }
                if (cancelTarget != null) {
                    notificationHelper.cancelNotification(
                        cancelTarget!!.first,
                        cancelTarget!!.second,
                        cancelTarget!!.third
                    )
                }
                refreshScheduleId?.let { sid ->
                    schedulerManager.refreshAlarmsForSchedule(sid, now = actionTime)
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Confirm routine ingestion failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    override suspend fun unconfirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                appDatabase.withTransaction {
                    val ingestion = routineDao.getIngestionById(ingestionId)
                        ?: return@withTransaction CoordinatorActionResult.Rejected(
                            reason = "Ingestion not found (#$ingestionId)",
                            code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                        )
                    val nowMillis = actionTime.toEpochMilli()
                    val revertOutcome = revertIngestionInventoryLocked(
                        profileId = ingestion.profileId,
                        ingestionId = ingestion.id,
                        reasonCode = "UNCONFIRM_ROUTINE_INGESTION",
                        note = null,
                        nowMillis = nowMillis
                    )
                    routineDao.setIngestionConfirmed(ingestion.id, false)

                    val occ = routineDao.getOccurrenceByIngestionId(ingestion.id)
                    if (occ != null) {
                        val updatedRows = routineDao.updateOccurrenceMemoryState(
                            id = occ.id,
                            expectedVersion = occ.stateVersion,
                            memoryState = MedicationMemoryState.DUE,
                            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                            snoozeUntil = null,
                            alarmDeliveredAt = occ.alarmDeliveredAt,
                            graceWindowEnd = occ.graceWindowEnd,
                            handledAt = actionTime
                        )
                        routineDao.updateOccurrenceStatus(
                            id = occ.id,
                            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                            ingestionId = ingestion.id,
                            handledAt = actionTime
                        )
                        if (updatedRows > 0 && occ.memoryState != MedicationMemoryState.DUE) {
                            memoryTransitionDao.insert(
                                MemoryStateTransition(
                                    profileId = ingestion.profileId,
                                    scheduleId = occ.scheduleId,
                                    occurrenceId = occ.id,
                                    ingestionId = ingestion.id,
                                    inventoryTxId = revertOutcome.firstRevertTxId,
                                    fromState = occ.memoryState,
                                    toState = MedicationMemoryState.DUE,
                                    eventType = "UNCONFIRM_DOSE",
                                    triggerSource = MemoryTriggerSource.USER,
                                    createdAt = nowMillis
                                )
                            )
                        }
                    }

                    CoordinatorActionResult.Success(
                        affectedRecordId = ingestion.id.toLong(),
                        summary = if (revertOutcome.totalRevertedQty > 0.0) {
                            "Marked unconfirmed and restored ${formatQty(revertOutcome.totalRevertedQty)} to inventory"
                        } else {
                            "Marked unconfirmed"
                        },
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Unconfirm routine ingestion failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    override suspend fun confirmAllUnconfirmedRoutineIngestions(
        actionTime: Instant
    ): CoordinatorActionResult = withContext(Dispatchers.IO) {
        try {
            schedulerManager.runWithSyncLock(reconcileAfter = false) {
                val cancelTargets = ArrayList<Triple<Int, Long, String>>()
                val refreshScheduleIds = LinkedHashSet<Int>()
                val result = appDatabase.withTransaction {
                    val unconfirmed = routineDao.getUnconfirmedRoutineIngestions()
                    var confirmedCount = 0
                    for (ing in unconfirmed) {
                        val outcome = confirmSingleRoutineIngestionLocked(
                            ingestionId = ing.id,
                            actionTime = actionTime
                        )
                        if (outcome.result is CoordinatorActionResult.Success) {
                            confirmedCount++
                        }
                        outcome.cancelTarget?.let { cancelTargets += it }
                        outcome.refreshScheduleId?.let { refreshScheduleIds += it }
                    }
                    CoordinatorActionResult.Success(
                        affectedRecordId = confirmedCount.toLong(),
                        summary = "Confirmed $confirmedCount routine dose(s)",
                        code = DomainMessageCode.COORDINATOR_BATCH_SUCCESS
                    )
                }
                for (target in cancelTargets) {
                    notificationHelper.cancelNotification(target.first, target.second, target.third)
                }
                for (sid in refreshScheduleIds) {
                    schedulerManager.refreshAlarmsForSchedule(sid, now = actionTime)
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoordinatorActionResult.Rejected(
                reason = "Batch confirm routine ingestions failed: ${e.message ?: e::class.java.simpleName}",
                code = DomainMessageCode.COORDINATOR_VALIDATION_FAILED
            )
        }
    }

    private data class ConfirmByIdOutcome(
        val result: CoordinatorActionResult,
        val cancelTarget: Triple<Int, Long, String>?,
        val refreshScheduleId: Int? = null
    )

    private suspend fun confirmSingleRoutineIngestionLocked(
        ingestionId: Int,
        actionTime: Instant
    ): ConfirmByIdOutcome {
        val ingestion = routineDao.getIngestionById(ingestionId)
            ?: return ConfirmByIdOutcome(
                result = CoordinatorActionResult.Rejected(
                    reason = "Ingestion not found (#$ingestionId)",
                    code = DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND
                ),
                cancelTarget = null
            )

        val occ = routineDao.getOccurrenceByIngestionId(ingestionId)
        val schedule = ingestion.routineScheduleId?.let { routineDao.getSchedule(it) }
        val effectiveFormulationId = ingestion.formulationId?.takeIf { it.isNotBlank() }
            ?: schedule?.formulationId?.takeIf { it.isNotBlank() }
        val slot = if (schedule != null && occ != null) {
            schedule.decodedSlots().firstOrNull { it.id == occ.slotId }
        } else {
            schedule?.decodedSlots()?.firstOrNull()
        }

        val alreadyConfirmed = ingestion.isConfirmed &&
            (occ == null || occ.status == RoutineOccurrenceStatus.CONFIRMED)
        val hasExistingNetConsume = computeNetRevertQtyByBatch(
            inventoryDao.getTransactionsForIngestion(ingestionId)
        ).isNotEmpty()

        routineDao.setIngestionConfirmed(ingestionId, true)

        val deduction = if (!hasExistingNetConsume && ingestion.consumerName.isNullOrBlank()) {
            val doseValue = ingestion.dose ?: slot?.dose
            val doseUnit = ingestion.units ?: slot?.units
            val customUnitId = ingestion.customUnitId ?: schedule?.customUnitId
            deductFefoLocked(
                profileId = ingestion.profileId,
                formulationId = effectiveFormulationId,
                legacySubstanceName = ingestion.substanceName,
                ingestionId = ingestionId,
                doseValue = doseValue,
                doseUnit = doseUnit,
                customUnitId = customUnitId,
                actionTime = actionTime,
                note = ingestion.notes
            )
        } else {
            FefoDeductionResult(0.0, null)
        }

        if (occ != null) {
            val targetState = if (occ.memoryState == MedicationMemoryState.LATE_TAKEN) {
                MedicationMemoryState.LATE_TAKEN
            } else {
                MedicationMemoryState.TAKEN_CONFIRMED
            }
            val updatedRows = routineDao.updateOccurrenceMemoryState(
                id = occ.id,
                expectedVersion = occ.stateVersion,
                memoryState = targetState,
                status = RoutineOccurrenceStatus.CONFIRMED,
                snoozeUntil = null,
                alarmDeliveredAt = occ.alarmDeliveredAt,
                graceWindowEnd = occ.graceWindowEnd,
                handledAt = actionTime
            )
            routineDao.updateOccurrenceStatus(
                id = occ.id,
                status = RoutineOccurrenceStatus.CONFIRMED,
                ingestionId = ingestionId,
                handledAt = actionTime
            )
            if (updatedRows > 0 && occ.memoryState != targetState) {
                memoryTransitionDao.insert(
                    MemoryStateTransition(
                        profileId = ingestion.profileId,
                        scheduleId = occ.scheduleId,
                        occurrenceId = occ.id,
                        ingestionId = ingestionId,
                        inventoryTxId = deduction.firstTxId,
                        fromState = occ.memoryState,
                        toState = targetState,
                        eventType = "CONFIRM_DOSE",
                        triggerSource = MemoryTriggerSource.USER,
                        createdAt = actionTime.toEpochMilli()
                    )
                )
            }
        }

        val cancelTarget = if (ingestion.routineScheduleId != null && ingestion.scheduledEpochMillis != null) {
            Triple(ingestion.routineScheduleId!!, ingestion.scheduledEpochMillis!!, occ?.slotId.orEmpty())
        } else {
            null
        }

        val refreshScheduleId = if (occ != null &&
            (occ.memoryState == MedicationMemoryState.SNOOZED || occ.snoozeUntil != null)
        ) {
            occ.scheduleId
        } else {
            null
        }

        val summary = when {
            alreadyConfirmed && deduction.deductedQty <= EPSILON -> "Dose already confirmed"
            deduction.deductedQty > EPSILON -> "Dose confirmed; deducted ${formatQty(deduction.deductedQty)} from inventory"
            else -> "Dose confirmed"
        }
        return ConfirmByIdOutcome(
            result = CoordinatorActionResult.Success(
                affectedRecordId = ingestionId.toLong(),
                summary = summary,
                code = DomainMessageCode.COORDINATOR_DEDUCT_SUCCESS
            ),
            cancelTarget = cancelTarget,
            refreshScheduleId = refreshScheduleId
        )
    }

    private suspend fun cleanupEmptyRoutineExperienceLocked(experienceId: Int) {
        val exp = routineDao.getExperienceById(experienceId) ?: return
        if (!exp.isRoutineOnly) return
        val remainingIngestions = routineDao.getIngestionsByExperienceId(experienceId)
        if (remainingIngestions.isNotEmpty()) return
        val ratings = routineDao.getRatingsCountForExperience(experienceId)
        val notes = routineDao.getTimedNotesCountForExperience(experienceId)
        if (ratings == 0 && notes == 0 && exp.text.isBlank()) {
            routineDao.deleteExperienceById(experienceId)
        }
    }

    private data class RevertInventoryResult(
        val totalRevertedQty: Double,
        val firstRevertTxId: Long?,
        val skippedDeletedBatchCount: Int
    )

    private suspend fun revertIngestionInventoryLocked(
        profileId: String,
        ingestionId: Int,
        reasonCode: String,
        note: String?,
        nowMillis: Long
    ): RevertInventoryResult {
        val txs = inventoryDao.getTransactionsForIngestion(ingestionId)
        val netByBatch = computeNetRevertQtyByBatch(txs)
        var firstRevertTxId: Long? = null
        var totalRevertedQty = 0.0
        var skippedDeletedBatchCount = 0

        for ((batchId, netToRestore) in netByBatch) {
            if (netToRestore <= EPSILON) continue
            val batch = inventoryDao.getBatchById(batchId)
            if (batch == null) {
                skippedDeletedBatchCount++
                Log.w(TAG, "revertIngestionInventoryLocked: batch #$batchId not found for ingestion #$ingestionId")
                continue
            }
            val newBalance = batch.currentQty + netToRestore
            val shouldUnarchive = batch.isArchived && batch.currentQty <= EPSILON
            inventoryDao.updateBatchQty(
                batchId = batch.id,
                currentQty = newBalance,
                isArchived = if (shouldUnarchive) false else batch.isArchived,
                updatedAt = nowMillis
            )
            val revertTxId = inventoryDao.insertTransaction(
                InventoryTransaction(
                    profileId = profileId,
                    batchId = batch.id,
                    ingestionId = ingestionId,
                    txType = InventoryTxType.REVERT,
                    deltaQty = netToRestore,
                    balanceAfter = newBalance,
                    reasonCode = reasonCode,
                    note = note?.takeIf { it.isNotBlank() },
                    createdAt = nowMillis
                )
            )
            if (firstRevertTxId == null) firstRevertTxId = revertTxId
            totalRevertedQty += netToRestore
        }

        return RevertInventoryResult(
            totalRevertedQty = totalRevertedQty,
            firstRevertTxId = firstRevertTxId,
            skippedDeletedBatchCount = skippedDeletedBatchCount
        )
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
        val effectiveSubstanceName = legacySubstanceName.ifBlank { schedule.substanceName }
        val existingCompanions = routineDao.getAllSubstanceCompanions()
        if (existingCompanions.none { it.substanceName == effectiveSubstanceName }) {
            val distinctColor = com.isaakhanimann.journal.data.room.experiences.entities.DistinctColorSelector
                .pickMostDistinctColor(
                    usedColors = existingCompanions.map { it.color },
                    preferPreferredColors = true
                )
            routineDao.insertSubstanceCompanion(
                com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion(
                    substanceName = effectiveSubstanceName,
                    color = distinctColor
                )
            )
        }

        // 严守外键顺序：先插父表 Experience，再插子表 Ingestion
        val expId = routineDao.insertExperience(
            Experience(
                id = 0,
                title = effectiveSubstanceName,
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
                substanceName = effectiveSubstanceName,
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
        doseValue: Double?,
        doseUnit: String?,
        customUnitId: Int?,
        actionTime: Instant,
        note: String?
    ): FefoDeductionResult {
        val validDose = doseValue?.takeIf { it.isFinite() && it > EPSILON }
            ?: return FefoDeductionResult(0.0, null)

        val customUnit = customUnitId?.let { routineDao.getCustomUnitById(it) }
        val primaryUnit = doseUnit?.takeIf { it.isNotBlank() } ?: customUnit?.unit
        val secondaryPureDose = customUnit?.dose
            ?.takeIf { it.isFinite() && it > EPSILON }
            ?.let { validDose * it }
        val secondaryPureUnit = customUnit?.originalUnit?.takeIf { it.isNotBlank() }

        val todayEpochDay = actionTime.atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val matchQuery = buildBatchMatchQuery(
            profileId = profileId,
            formulationId = formulationId,
            legacySubstanceName = legacySubstanceName
        )
        val activeBatches = inventoryDao.getActivePositiveBatchesFefo(profileId)
        val eligible = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = activeBatches,
            query = matchQuery,
            todayEpochDay = todayEpochDay
        )
        if (eligible.isEmpty()) {
            return FefoDeductionResult(0.0, null)
        }

        // 按剩余应服比例 remainingFraction (1.0 -> 0.0) 跨盒扣减，支持不同规格药盒无缝衔接
        var remainingFraction = 1.0
        var totalDeducted = 0.0
        var firstTxId: Long? = null
        val nowMillis = actionTime.toEpochMilli()

        for (batch in eligible) {
            if (remainingFraction <= EPSILON) break
            val available = batch.currentQty
            if (!available.isFinite() || available <= EPSILON) continue

            val fullPlan = InventoryDeductionCalculator.calculateDeductionForBatch(
                primaryDose = validDose,
                primaryUnit = primaryUnit,
                batchQtyUnit = batch.qtyUnit,
                batchStrengthPerUnit = batch.strengthPerUnit,
                batchStrengthUnit = batch.strengthUnit,
                secondaryDose = secondaryPureDose,
                secondaryUnit = secondaryPureUnit
            )
            if (!fullPlan.isDeductible) continue

            val neededFromBatch = fullPlan.deductQtyInBatchUnit * remainingFraction
            if (!neededFromBatch.isFinite() || neededFromBatch <= EPSILON) continue

            val consume = min(available, neededFromBatch)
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
            val fractionSatisfied = (consume / fullPlan.deductQtyInBatchUnit).coerceIn(0.0, remainingFraction)
            remainingFraction = (remainingFraction - fractionSatisfied).coerceAtLeast(0.0)
            totalDeducted += consume
        }

        return FefoDeductionResult(
            deductedQty = totalDeducted,
            firstTxId = firstTxId
        )
    }

    private suspend fun buildBatchMatchQuery(
        profileId: String,
        formulationId: String?,
        legacySubstanceName: String
    ): BatchMatchQuery {
        val groupKeys = LinkedHashSet<String>()
        val names = LinkedHashSet<String>()
        val cleanFormId = formulationId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLegacy = legacySubstanceName.trim()
        if (cleanLegacy.isNotEmpty()) {
            names += SubstanceLocalizationHelper.getEquivalentNames(cleanLegacy)
            groupKeys += MedicineBoxGroupKeyResolver.buildLegacyGroupKey(cleanLegacy)
        }

        var isCompound = false
        val detail = when {
            cleanFormId != null -> runCatching { catalogReader.getFormulationDetail(cleanFormId) }.getOrNull()
            cleanLegacy.isNotEmpty() -> runCatching {
                catalogReader.resolveLegacySubstanceName(cleanLegacy)?.let { form ->
                    catalogReader.getFormulationDetail(form.formulationId)
                }
            }.getOrNull()
            else -> null
        }

        if (detail != null) {
            val resolvedKey = MedicineBoxGroupKeyResolver.resolveGroupKey(
                detail = detail,
                fallbackFormulation = detail.formulation,
                fallbackName = cleanLegacy
            )
            groupKeys += resolvedKey
            isCompound = MedicineBoxGroupKeyResolver.isCompoundGroup(resolvedKey, listOf(detail))
            detail.formulation.genericNameZh.takeIf { it.isNotBlank() }?.let { names += it }
            detail.formulation.genericNameEn?.takeIf { it.isNotBlank() }?.let { names += it }
            if (!isCompound) {
                for (moiety in detail.moieties) {
                    moiety.canonicalNameZh.takeIf { it.isNotBlank() }?.let { names += it }
                    moiety.canonicalNameEn?.takeIf { it.isNotBlank() }?.let { names += it }
                    moiety.innName?.takeIf { it.isNotBlank() }?.let { names += it }
                }
            }
        }

        return BatchMatchQuery(
            profileId = profileId,
            formulationId = cleanFormId ?: detail?.formulation?.formulationId,
            groupKeys = groupKeys,
            normalizedNames = names,
            isCompoundQuery = isCompound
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
        private const val DEFAULT_OCCURRENCE_EXPIRE_WINDOW_MILLIS = 24L * 3600L * 1000L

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
