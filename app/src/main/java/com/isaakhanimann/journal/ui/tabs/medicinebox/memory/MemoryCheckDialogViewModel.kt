package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.coordinator.ConfirmDoseRequest
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.LateTakeDoseRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.coordinator.RevertDoseRequest
import com.isaakhanimann.journal.data.memory.LateTakeReferenceHint
import com.isaakhanimann.journal.data.memory.MEDICATION_MEMORY_TRANSITION_MATRIX
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.memory.impl.MemorySafetyGuardHelper
import com.isaakhanimann.journal.data.memory.impl.MemorySafetyGuardSummary
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.time.Clock
import java.time.Instant
import java.util.Locale
import javax.inject.Inject

sealed interface MemoryCheckActionFeedback {
    data object None : MemoryCheckActionFeedback
    data class StubCoordinatorNotice(val rawReason: String) : MemoryCheckActionFeedback
    data class Rejected(val reason: String) : MemoryCheckActionFeedback
}

data class MemoryCheckDialogUiState(
    val isLoading: Boolean = true,
    val isSubmitting: Boolean = false,
    val occurrence: RoutineOccurrence? = null,
    val schedule: MedicationSchedule? = null,
    val effectiveState: MedicationMemoryState = MedicationMemoryState.DUE,
    val scheduledEpochMillis: Long = 0L,
    val nextScheduledEpochMillis: Long? = null,
    val snoozeUntilEpochMillis: Long? = null,
    val isWithinOnTimeWindow: Boolean = true,
    val lateTakeHint: LateTakeReferenceHint? = null,
    val safetyGuardSummary: MemorySafetyGuardSummary? = null,
    val matchingBatches: List<InventoryBatch> = emptyList(),
    val recentConsumeTransactions: List<InventoryTransaction> = emptyList(),
    val totalRemainingQuantity: Double = 0.0,
    val primaryUnit: String = "",
    val allowedTargets: Set<MedicationMemoryState> = emptySet(),
    val isSingleMuted: Boolean = false,
    val requiresHighRiskAck: Boolean = false,
    val acknowledgedHighRisk: Boolean = false,
    val isDiscreetModeEnabled: Boolean = false
) {
    val primaryBatch: InventoryBatch?
        get() = matchingBatches.firstOrNull()

    val canSnooze: Boolean
        get() = MedicationMemoryState.SNOOZED in allowedTargets ||
            effectiveState == MedicationMemoryState.SNOOZED

    val shouldShowSafetyReference: Boolean
        get() = safetyGuardSummary?.hasAnyWarning == true ||
            (lateTakeHint != null && (
                !isWithinOnTimeWindow ||
                    effectiveState == MedicationMemoryState.UNCERTAIN_MEMORY ||
                    effectiveState == MedicationMemoryState.MISSED_WINDOW
                ))
}

@HiltViewModel
class MemoryCheckDialogViewModel private constructor(
    private val routineDao: RoutineDao,
    private val inventoryDao: InventoryDao,
    private val memoryTransitionDao: MemoryTransitionDao,
    private val memoryEngine: DefaultMedicationMemoryEngine,
    private val reminderController: DefaultMedicationReminderController,
    private val safetyGuardHelper: MemorySafetyGuardHelper,
    private val actionCoordinator: MedicationActionCoordinator,
    private val clock: Clock
) : ViewModel() {

    @Inject
    constructor(
        routineDao: RoutineDao,
        inventoryDao: InventoryDao,
        memoryTransitionDao: MemoryTransitionDao,
        memoryEngine: DefaultMedicationMemoryEngine,
        reminderController: DefaultMedicationReminderController,
        safetyGuardHelper: MemorySafetyGuardHelper,
        actionCoordinator: MedicationActionCoordinator
    ) : this(
        routineDao = routineDao,
        inventoryDao = inventoryDao,
        memoryTransitionDao = memoryTransitionDao,
        memoryEngine = memoryEngine,
        reminderController = reminderController,
        safetyGuardHelper = safetyGuardHelper,
        actionCoordinator = actionCoordinator,
        clock = Clock.systemDefaultZone()
    )

    internal constructor(
        routineDao: RoutineDao,
        inventoryDao: InventoryDao,
        memoryTransitionDao: MemoryTransitionDao,
        memoryEngine: DefaultMedicationMemoryEngine,
        reminderController: DefaultMedicationReminderController,
        safetyGuardHelper: MemorySafetyGuardHelper,
        actionCoordinator: MedicationActionCoordinator,
        clock: Clock,
        forTest: Boolean
    ) : this(
        routineDao = routineDao,
        inventoryDao = inventoryDao,
        memoryTransitionDao = memoryTransitionDao,
        memoryEngine = memoryEngine,
        reminderController = reminderController,
        safetyGuardHelper = safetyGuardHelper,
        actionCoordinator = actionCoordinator,
        clock = clock
    )

    private val actionMutex = Mutex()
    private val _isSubmitting = MutableStateFlow(false)
    private val _highRiskAckByOccurrence = MutableStateFlow<Map<Int, Boolean>>(emptyMap())

    private val _feedback = MutableStateFlow<MemoryCheckActionFeedback>(MemoryCheckActionFeedback.None)
    val feedback: StateFlow<MemoryCheckActionFeedback> = _feedback.asStateFlow()

    fun clearFeedback() {
        _feedback.value = MemoryCheckActionFeedback.None
    }

    fun setHighRiskWarningAcknowledged(occurrenceId: Int, acknowledged: Boolean) {
        _highRiskAckByOccurrence.update { current ->
            current + (occurrenceId to acknowledged)
        }
    }

    fun clearHighRiskAck(occurrenceId: Int) {
        _highRiskAckByOccurrence.update { current ->
            if (occurrenceId in current) current - occurrenceId else current
        }
    }

    fun observeDialogState(pendingItem: MedicationMemoryPendingItem): Flow<MemoryCheckDialogUiState> {
        val controlsFlow = combine(
            _isSubmitting,
            _highRiskAckByOccurrence,
            reminderController.isDiscreetNotificationEnabledFlow
        ) { submitting, ackMap, discreet ->
            Triple(submitting, ackMap[pendingItem.occurrenceId] == true, discreet)
        }
        return combine(
            inventoryDao.getActiveBatchesFlow(pendingItem.profileId),
            routineDao.getScheduleFlow(pendingItem.scheduleId),
            reminderController.stateVersion,
            controlsFlow
        ) { activeBatches, schedule, _, controls ->
            val (isSubmitting, acknowledgedHighRisk, isDiscreetEnabled) = controls
            val now = clock.instant()
            val occ = routineDao.getOccurrenceByIdAndSchedule(
                id = pendingItem.occurrenceId,
                scheduleId = pendingItem.scheduleId
            )

            val scheduledMillis = occ?.scheduledEpochMillis ?: pendingItem.scheduledEpochMillis
            val nextScheduledMillis = schedule?.let {
                memoryEngine.resolveNextScheduledEpochMillis(
                    schedule = it,
                    scheduledEpochMillis = scheduledMillis,
                    zoneId = clock.zone
                )
            } ?: pendingItem.nextScheduledEpochMillis

            val effectiveState = if (occ != null) {
                memoryEngine.resolveEffectiveState(
                    currentState = occ.memoryState,
                    scheduledEpochMillis = scheduledMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    snoozeUntilEpochMillis = occ.snoozeUntil,
                    graceWindowEndEpochMillis = occ.graceWindowEnd,
                    now = now
                )
            } else {
                pendingItem.currentState
            }

            val formulationId = schedule?.formulationId ?: pendingItem.formulationId
            val substanceName = schedule?.substanceName ?: pendingItem.substanceName
            val matchedBatches = matchBatchesForPendingItem(
                activeBatches = activeBatches,
                formulationId = formulationId,
                substanceName = substanceName
            )
            val matchedBatchIds = matchedBatches.map { it.id }.take(500)
            val recentConsumeTxs = if (matchedBatchIds.isNotEmpty()) {
                inventoryDao.getRecentTransactionsForBatches(
                    profileId = pendingItem.profileId,
                    batchIds = matchedBatchIds,
                    txType = InventoryTxType.CONSUME,
                    sinceEpochMillis = 0L,
                    limit = RECENT_CONSUME_LIMIT
                )
            } else {
                emptyList()
            }

            val matchingSlot = if (occ != null && schedule != null) {
                schedule.decodedSlots().firstOrNull { it.id == occ.slotId }
            } else {
                schedule?.decodedSlots()?.firstOrNull()
            }

            val safetySummary = safetyGuardHelper.evaluateForPendingDose(
                profileId = pendingItem.profileId,
                formulationId = formulationId,
                substanceName = substanceName,
                candidateDoseValue = matchingSlot?.dose,
                candidateUnits = matchingSlot?.units,
                actionTime = now,
                excludeIngestionId = occ?.ingestionId
            )

            val isWithinOnTime = memoryEngine.isWithinOnTimeGraceWindow(
                scheduledEpochMillis = scheduledMillis,
                actionTime = now
            )

            val lateTakeHint = if (
                !isWithinOnTime ||
                effectiveState == MedicationMemoryState.UNCERTAIN_MEMORY ||
                effectiveState == MedicationMemoryState.MISSED_WINDOW ||
                safetySummary?.minIntervalHoursRef != null
            ) {
                memoryEngine.buildNonDirectiveLateTakeHint(
                    scheduledEpochMillis = scheduledMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    minIntervalHoursRef = safetySummary?.minIntervalHoursRef,
                    actionTime = now
                )
            } else {
                null
            }

            val totalRemaining = matchedBatches.sumOf {
                it.currentQty.takeIf { q -> q.isFinite() && q > 0.0 } ?: 0.0
            }
            val primaryUnit = matchedBatches.firstOrNull { it.qtyUnit.isNotBlank() }?.qtyUnit.orEmpty()

            val hasSafetyAlert = safetySummary?.safetyReport?.hasAnyAlert == true
            val hasHighSeverityDdi = safetySummary?.interactionReport?.findings?.any {
                it.severityLevel == InteractionSeverityLevel.UNSAFE ||
                    it.severityLevel == InteractionSeverityLevel.DANGEROUS
            } == true
            val requiresHighRiskAck = hasSafetyAlert || hasHighSeverityDdi

            MemoryCheckDialogUiState(
                isLoading = false,
                isSubmitting = isSubmitting,
                occurrence = occ,
                schedule = schedule,
                effectiveState = effectiveState,
                scheduledEpochMillis = scheduledMillis,
                nextScheduledEpochMillis = nextScheduledMillis,
                snoozeUntilEpochMillis = occ?.snoozeUntil,
                isWithinOnTimeWindow = isWithinOnTime,
                lateTakeHint = lateTakeHint,
                safetyGuardSummary = safetySummary,
                matchingBatches = matchedBatches,
                recentConsumeTransactions = recentConsumeTxs,
                totalRemainingQuantity = totalRemaining,
                primaryUnit = primaryUnit,
                allowedTargets = MEDICATION_MEMORY_TRANSITION_MATRIX[effectiveState].orEmpty(),
                isSingleMuted = occ?.reminderMuted ?: pendingItem.reminderMuted,
                requiresHighRiskAck = requiresHighRiskAck,
                acknowledgedHighRisk = acknowledgedHighRisk,
                isDiscreetModeEnabled = isDiscreetEnabled
            )
        }
    }

    fun confirmOnTime(pendingItem: MedicationMemoryPendingItem, onResolved: () -> Unit) {
        viewModelScope.launch {
            executeConfirmOnTime(pendingItem, onResolved)
        }
    }

    fun confirmLateTake(pendingItem: MedicationMemoryPendingItem, onResolved: () -> Unit) {
        viewModelScope.launch {
            executeConfirmLateTake(pendingItem, onResolved)
        }
    }

    fun snooze(pendingItem: MedicationMemoryPendingItem, snoozeMinutes: Long, onResolved: () -> Unit) {
        viewModelScope.launch {
            executeSnooze(pendingItem, snoozeMinutes, onResolved)
        }
    }

    fun markUncertain(pendingItem: MedicationMemoryPendingItem) {
        viewModelScope.launch {
            executeMarkUncertain(pendingItem)
        }
    }

    fun skipDose(pendingItem: MedicationMemoryPendingItem, onResolved: () -> Unit) {
        viewModelScope.launch {
            executeSkipDose(pendingItem, onResolved)
        }
    }

    fun revertDose(pendingItem: MedicationMemoryPendingItem, onResolved: () -> Unit) {
        viewModelScope.launch {
            executeRevertDose(pendingItem, onResolved)
        }
    }

    fun toggleSingleMute(occurrenceId: Int, muted: Boolean) {
        viewModelScope.launch {
            executeToggleSingleMute(occurrenceId, muted)
        }
    }

    internal suspend fun executeConfirmOnTime(
        pendingItem: MedicationMemoryPendingItem,
        onResolved: () -> Unit
    ) = runWithActionGuard {
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val decision = memoryEngine.evaluateTransition(
            fromState = context.effectiveState,
            targetState = MedicationMemoryState.TAKEN_CONFIRMED,
            scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
            nextScheduledEpochMillis = context.nextScheduledMillis,
            actionTime = clock.instant()
        )
        if (!decision.allowed) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(
                decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
            )
            return@runWithActionGuard
        }

        val result = actionCoordinator.confirmDoseOnTime(
            ConfirmDoseRequest(
                profileId = pendingItem.profileId,
                occurrenceId = context.occurrence.id,
                scheduleId = context.occurrence.scheduleId,
                formulationId = context.schedule?.formulationId ?: pendingItem.formulationId,
                legacySubstanceName = context.schedule?.substanceName ?: pendingItem.substanceName,
                actionTime = clock.instant()
            )
        )
        handleCoordinatorResult(result, onResolved)
    }

    internal suspend fun executeConfirmLateTake(
        pendingItem: MedicationMemoryPendingItem,
        onResolved: () -> Unit,
        acknowledgedReferenceWarning: Boolean = _highRiskAckByOccurrence.value[pendingItem.occurrenceId] == true
    ) = runWithActionGuard {
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val decision = memoryEngine.evaluateTransition(
            fromState = context.effectiveState,
            targetState = MedicationMemoryState.LATE_TAKEN,
            scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
            nextScheduledEpochMillis = context.nextScheduledMillis,
            actionTime = clock.instant()
        )
        if (!decision.allowed) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(
                decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
            )
            return@runWithActionGuard
        }

        val result = actionCoordinator.confirmLateTakeDose(
            LateTakeDoseRequest(
                profileId = pendingItem.profileId,
                occurrenceId = context.occurrence.id,
                scheduleId = context.occurrence.scheduleId,
                formulationId = context.schedule?.formulationId ?: pendingItem.formulationId,
                legacySubstanceName = context.schedule?.substanceName ?: pendingItem.substanceName,
                actionTime = clock.instant(),
                acknowledgedReferenceWarning = acknowledgedReferenceWarning
            )
        )
        handleCoordinatorResult(result, onResolved)
    }

    internal suspend fun executeRevertDose(
        pendingItem: MedicationMemoryPendingItem,
        onResolved: () -> Unit
    ) = runWithActionGuard {
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val decision = memoryEngine.evaluateTransition(
            fromState = context.effectiveState,
            targetState = MedicationMemoryState.DUE,
            scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
            nextScheduledEpochMillis = context.nextScheduledMillis,
            actionTime = clock.instant()
        )
        if (!decision.allowed) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(
                decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
            )
            return@runWithActionGuard
        }

        val result = actionCoordinator.revertConfirmedDose(
            RevertDoseRequest(
                profileId = pendingItem.profileId,
                occurrenceId = context.occurrence.id,
                actionTime = clock.instant()
            )
        )
        handleCoordinatorResult(result, onResolved)
    }

    internal suspend fun executeSnooze(
        pendingItem: MedicationMemoryPendingItem,
        snoozeMinutes: Long,
        onResolved: () -> Unit
    ) = runWithActionGuard {
        if (snoozeMinutes <= 0L) {
            _feedback.value = MemoryCheckActionFeedback.Rejected("Invalid snooze duration")
            return@runWithActionGuard
        }
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val now = clock.instant()
        val snoozeUntilMillis = now.plusSeconds(snoozeMinutes * 60L).toEpochMilli()

        val isResnooze = context.effectiveState == MedicationMemoryState.SNOOZED
        if (!isResnooze) {
            val decision = memoryEngine.evaluateTransition(
                fromState = context.effectiveState,
                targetState = MedicationMemoryState.SNOOZED,
                scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
                nextScheduledEpochMillis = context.nextScheduledMillis,
                actionTime = now
            )
            if (!decision.allowed) {
                _feedback.value = MemoryCheckActionFeedback.Rejected(
                    decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
                )
                return@runWithActionGuard
            }
        }

        val updated = routineDao.updateOccurrenceMemoryState(
            id = context.occurrence.id,
            expectedVersion = context.occurrence.stateVersion,
            memoryState = MedicationMemoryState.SNOOZED,
            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
            snoozeUntil = snoozeUntilMillis,
            alarmDeliveredAt = context.occurrence.alarmDeliveredAt,
            graceWindowEnd = context.occurrence.graceWindowEnd,
            handledAt = now
        )
        if (updated <= 0) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(FEEDBACK_CODE_CONFLICT)
            return@runWithActionGuard
        }

        val profileId = context.schedule?.profileId ?: pendingItem.profileId
        if (isResnooze) {
            // 保持审计链符合无自环矩阵：SNOOZED -> DUE -> SNOOZED
            memoryTransitionDao.insert(
                MemoryStateTransition(
                    profileId = profileId,
                    scheduleId = context.occurrence.scheduleId,
                    occurrenceId = context.occurrence.id,
                    fromState = MedicationMemoryState.SNOOZED,
                    toState = MedicationMemoryState.DUE,
                    eventType = "USER_RESNOOZE_RESET",
                    triggerSource = MemoryTriggerSource.USER,
                    createdAt = now.toEpochMilli()
                )
            )
        }
        memoryTransitionDao.insert(
            MemoryStateTransition(
                profileId = profileId,
                scheduleId = context.occurrence.scheduleId,
                occurrenceId = context.occurrence.id,
                fromState = if (isResnooze) MedicationMemoryState.DUE else context.effectiveState,
                toState = MedicationMemoryState.SNOOZED,
                eventType = "USER_SNOOZE_${snoozeMinutes}M",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = now.toEpochMilli()
            )
        )
        reminderController.notifyChanged()
        _feedback.value = MemoryCheckActionFeedback.None
        onResolved()
    }

    internal suspend fun executeMarkUncertain(pendingItem: MedicationMemoryPendingItem) = runWithActionGuard {
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val now = clock.instant()
        val decision = memoryEngine.evaluateTransition(
            fromState = context.effectiveState,
            targetState = MedicationMemoryState.UNCERTAIN_MEMORY,
            scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
            nextScheduledEpochMillis = context.nextScheduledMillis,
            actionTime = now
        )
        if (!decision.allowed) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(
                decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
            )
            return@runWithActionGuard
        }

        val updated = routineDao.updateOccurrenceMemoryState(
            id = context.occurrence.id,
            expectedVersion = context.occurrence.stateVersion,
            memoryState = MedicationMemoryState.UNCERTAIN_MEMORY,
            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
            snoozeUntil = null,
            alarmDeliveredAt = context.occurrence.alarmDeliveredAt,
            graceWindowEnd = context.occurrence.graceWindowEnd,
            handledAt = now
        )
        if (updated <= 0) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(FEEDBACK_CODE_CONFLICT)
            return@runWithActionGuard
        }

        memoryTransitionDao.insert(
            MemoryStateTransition(
                profileId = context.schedule?.profileId ?: pendingItem.profileId,
                scheduleId = context.occurrence.scheduleId,
                occurrenceId = context.occurrence.id,
                fromState = context.effectiveState,
                toState = MedicationMemoryState.UNCERTAIN_MEMORY,
                eventType = "USER_MARK_UNCERTAIN",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = now.toEpochMilli()
            )
        )
        reminderController.notifyChanged()
        _feedback.value = MemoryCheckActionFeedback.None
    }

    internal suspend fun executeSkipDose(
        pendingItem: MedicationMemoryPendingItem,
        onResolved: () -> Unit
    ) = runWithActionGuard {
        val context = loadContext(pendingItem) ?: return@runWithActionGuard
        val now = clock.instant()
        val decision = memoryEngine.evaluateTransition(
            fromState = context.effectiveState,
            targetState = MedicationMemoryState.SKIPPED,
            scheduledEpochMillis = context.occurrence.scheduledEpochMillis,
            nextScheduledEpochMillis = context.nextScheduledMillis,
            actionTime = now
        )
        if (!decision.allowed) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(
                decision.rejectionReason ?: FEEDBACK_CODE_ILLEGAL_TRANSITION
            )
            return@runWithActionGuard
        }

        val updated = routineDao.updateOccurrenceMemoryState(
            id = context.occurrence.id,
            expectedVersion = context.occurrence.stateVersion,
            memoryState = MedicationMemoryState.SKIPPED,
            status = RoutineOccurrenceStatus.SKIPPED,
            snoozeUntil = null,
            alarmDeliveredAt = context.occurrence.alarmDeliveredAt,
            graceWindowEnd = context.occurrence.graceWindowEnd,
            handledAt = now
        )
        if (updated <= 0) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(FEEDBACK_CODE_CONFLICT)
            return@runWithActionGuard
        }

        memoryTransitionDao.insert(
            MemoryStateTransition(
                profileId = context.schedule?.profileId ?: pendingItem.profileId,
                scheduleId = context.occurrence.scheduleId,
                occurrenceId = context.occurrence.id,
                fromState = context.effectiveState,
                toState = MedicationMemoryState.SKIPPED,
                eventType = "USER_SKIP_NO_DEDUCT",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = now.toEpochMilli()
            )
        )
        reminderController.notifyChanged()
        _feedback.value = MemoryCheckActionFeedback.None
        onResolved()
    }

    internal suspend fun executeToggleSingleMute(occurrenceId: Int, muted: Boolean) = runWithActionGuard {
        reminderController.muteOccurrence(occurrenceId, muted)
    }

    private suspend inline fun runWithActionGuard(crossinline block: suspend () -> Unit) {
        if (!actionMutex.tryLock()) return
        _isSubmitting.value = true
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(FEEDBACK_CODE_GENERIC)
        } finally {
            _isSubmitting.value = false
            actionMutex.unlock()
        }
    }

    private fun handleCoordinatorResult(
        result: CoordinatorActionResult,
        onResolved: () -> Unit
    ) {
        when (result) {
            is CoordinatorActionResult.Success -> {
                reminderController.notifyChanged()
                _feedback.value = MemoryCheckActionFeedback.None
                onResolved()
            }

            is CoordinatorActionResult.Rejected -> {
                _feedback.value = if (result.reason == STAGE_0_STUB_REASON) {
                    MemoryCheckActionFeedback.StubCoordinatorNotice(result.reason)
                } else {
                    MemoryCheckActionFeedback.Rejected(result.reason)
                }
            }
        }
    }

    private suspend fun loadContext(pendingItem: MedicationMemoryPendingItem): LoadedContext? {
        val occ = routineDao.getOccurrenceByIdAndSchedule(
            id = pendingItem.occurrenceId,
            scheduleId = pendingItem.scheduleId
        )
        if (occ == null) {
            _feedback.value = MemoryCheckActionFeedback.Rejected(FEEDBACK_CODE_NOT_FOUND)
            return null
        }
        val schedule = routineDao.getSchedule(occ.scheduleId)
        val nextScheduledMillis = schedule?.let {
            memoryEngine.resolveNextScheduledEpochMillis(
                schedule = it,
                scheduledEpochMillis = occ.scheduledEpochMillis,
                zoneId = clock.zone
            )
        } ?: pendingItem.nextScheduledEpochMillis

        val effectiveState = memoryEngine.resolveEffectiveState(
            currentState = occ.memoryState,
            scheduledEpochMillis = occ.scheduledEpochMillis,
            nextScheduledEpochMillis = nextScheduledMillis,
            snoozeUntilEpochMillis = occ.snoozeUntil,
            graceWindowEndEpochMillis = occ.graceWindowEnd,
            now = clock.instant()
        )
        return LoadedContext(
            occurrence = occ,
            schedule = schedule,
            effectiveState = effectiveState,
            nextScheduledMillis = nextScheduledMillis
        )
    }

    private fun matchBatchesForPendingItem(
        activeBatches: List<InventoryBatch>,
        formulationId: String?,
        substanceName: String
    ): List<InventoryBatch> {
        val cleanFormId = formulationId?.takeIf(String::isNotBlank)
        val normSubstance = substanceName.trim().lowercase(Locale.ROOT)
        return activeBatches.filter { batch ->
            when {
                cleanFormId != null && !batch.formulationId.isNullOrBlank() ->
                    batch.formulationId == cleanFormId
                cleanFormId != null ->
                    batch.groupKey.equals(cleanFormId, ignoreCase = true) ||
                        batch.legacyName?.trim()?.lowercase(Locale.ROOT) == normSubstance
                else ->
                    batch.legacyName?.trim()?.lowercase(Locale.ROOT) == normSubstance ||
                        batch.groupKey.trim().lowercase(Locale.ROOT) == normSubstance
            }
        }.sortedWith(
            compareBy<InventoryBatch> { it.expiryEpochDay == null }
                .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )
    }

    private data class LoadedContext(
        val occurrence: RoutineOccurrence,
        val schedule: MedicationSchedule?,
        val effectiveState: MedicationMemoryState,
        val nextScheduledMillis: Long?
    )

    companion object {
        const val SNOOZE_15_MIN: Long = 15L
        const val SNOOZE_30_MIN: Long = 30L
        const val SNOOZE_60_MIN: Long = 60L
        internal const val FEEDBACK_CODE_CONFLICT = "ERR_CONCURRENT_CONFLICT"
        internal const val FEEDBACK_CODE_ILLEGAL_TRANSITION = "ERR_ILLEGAL_TRANSITION"
        internal const val FEEDBACK_CODE_NOT_FOUND = "ERR_NOT_FOUND"
        internal const val FEEDBACK_CODE_HIGH_RISK_ACK = "ERR_HIGH_RISK_ACK"
        internal const val FEEDBACK_CODE_GENERIC = "ERR_GENERIC"
        private const val RECENT_CONSUME_LIMIT: Int = 2
        private const val STAGE_0_STUB_REASON = "Stage 0 Stub"
    }
}
