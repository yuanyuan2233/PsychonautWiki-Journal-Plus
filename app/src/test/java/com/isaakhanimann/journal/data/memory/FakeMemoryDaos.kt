package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.coordinator.AdjustBatchRequest
import com.isaakhanimann.journal.data.coordinator.ConfirmDoseRequest
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.DiscardBatchRequest
import com.isaakhanimann.journal.data.coordinator.InboundBatchRequest
import com.isaakhanimann.journal.data.coordinator.InboundPrescriptionRequest
import com.isaakhanimann.journal.data.coordinator.LateTakeDoseRequest
import com.isaakhanimann.journal.data.coordinator.MarkOccurrenceUncertainRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.coordinator.RecordManualIngestionRequest
import com.isaakhanimann.journal.data.coordinator.RevertDoseRequest
import com.isaakhanimann.journal.data.coordinator.SkipOccurrenceRequest
import com.isaakhanimann.journal.data.coordinator.SnoozeOccurrenceRequest
import com.isaakhanimann.journal.data.coordinator.UpdateIngestionRequest
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.experiences.relations.ExperienceWithIngestions
import com.isaakhanimann.journal.data.room.experiences.relations.IngestionWithCompanionAndCustomUnit
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.TraceSyncState
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.util.Locale

internal class FakeRoutineDao : RoutineDao {
    private val schedulesFlow = MutableStateFlow<List<MedicationSchedule>>(emptyList())
    private val occurrencesFlow = MutableStateFlow<List<RoutineOccurrence>>(emptyList())
    private val ingestions = mutableListOf<Ingestion>()
    private val experiences = mutableListOf<Experience>()
    private val companions = mutableListOf<SubstanceCompanion>()
    private val customUnits = mutableListOf<CustomUnit>()
    private var nextScheduleId = 1
    private var nextOccurrenceId = 1
    private var nextIngestionId = 1
    private var nextExperienceId = 1

    fun seedSchedules(vararg items: MedicationSchedule) {
        schedulesFlow.value = items.toList()
        nextScheduleId = (items.maxOfOrNull { it.id } ?: 0) + 1
    }

    fun seedOccurrences(vararg items: RoutineOccurrence) {
        occurrencesFlow.value = items.toList()
        nextOccurrenceId = (items.maxOfOrNull { it.id } ?: 0) + 1
    }

    fun seedIngestions(vararg items: Ingestion) {
        ingestions.clear()
        ingestions.addAll(items)
        nextIngestionId = (items.maxOfOrNull { it.id } ?: 0) + 1
    }

    override fun getAllSchedulesFlow(): Flow<List<MedicationSchedule>> =
        schedulesFlow.map { list ->
            list.sortedWith(compareByDescending<MedicationSchedule> { it.isEnabled }.thenByDescending { it.id })
        }

    override suspend fun getAllSchedulesSorted(): List<MedicationSchedule> =
        schedulesFlow.value.sortedBy { it.id }

    override suspend fun getEnabledSchedules(): List<MedicationSchedule> =
        schedulesFlow.value.filter { it.isEnabled }.sortedBy { it.id }

    override suspend fun getSchedule(id: Int): MedicationSchedule? =
        schedulesFlow.value.firstOrNull { it.id == id }

    override fun getScheduleFlow(id: Int): Flow<MedicationSchedule?> =
        schedulesFlow.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun insertSchedule(schedule: MedicationSchedule): Long {
        val resolved = if (schedule.id <= 0) schedule.copy(id = nextScheduleId++) else schedule
        schedulesFlow.update { list -> list.filterNot { it.id == resolved.id } + resolved }
        return resolved.id.toLong()
    }

    override suspend fun insertSchedules(schedules: List<MedicationSchedule>) {
        schedules.forEach { insertSchedule(it) }
    }

    override suspend fun updateSchedule(schedule: MedicationSchedule) {
        schedulesFlow.update { list -> list.map { if (it.id == schedule.id) schedule else it } }
    }

    override suspend fun deleteSchedule(schedule: MedicationSchedule) {
        schedulesFlow.update { list -> list.filterNot { it.id == schedule.id } }
        occurrencesFlow.update { list -> list.filterNot { it.scheduleId == schedule.id } }
    }

    override suspend fun setScheduleEnabled(scheduleId: Int, isEnabled: Boolean, updatedAt: Instant) {
        schedulesFlow.update { list ->
            list.map { if (it.id == scheduleId) it.copy(isEnabled = isEnabled, updatedAt = updatedAt) else it }
        }
    }

    override suspend fun getAllOccurrencesSorted(): List<RoutineOccurrence> =
        occurrencesFlow.value.sortedBy { it.scheduledEpochMillis }

    override fun getAllOccurrencesSortedFlow(): Flow<List<RoutineOccurrence>> =
        occurrencesFlow.map { list -> list.sortedBy { it.scheduledEpochMillis } }

    override suspend fun getOccurrenceById(id: Int): RoutineOccurrence? =
        occurrencesFlow.value.firstOrNull { it.id == id }

    override suspend fun getOccurrenceByIdAndSchedule(id: Int, scheduleId: Int): RoutineOccurrence? =
        occurrencesFlow.value.firstOrNull { it.id == id && it.scheduleId == scheduleId }

    override suspend fun getAllIngestionIds(): List<Int> =
        ingestions.map { it.id }

    override suspend fun getOccurrencesForSchedule(scheduleId: Int): List<RoutineOccurrence> =
        occurrencesFlow.value.filter { it.scheduleId == scheduleId }.sortedBy { it.scheduledEpochMillis }

    override suspend fun getOccurrenceByKey(
        scheduleId: Int,
        scheduledEpochMillis: Long,
        slotId: String
    ): RoutineOccurrence? = occurrencesFlow.value.firstOrNull {
        it.scheduleId == scheduleId && it.scheduledEpochMillis == scheduledEpochMillis && it.slotId == slotId
    }

    override suspend fun getOccurrenceByIngestionId(ingestionId: Int): RoutineOccurrence? =
        occurrencesFlow.value.firstOrNull { it.ingestionId == ingestionId }

    override suspend fun insertOccurrence(occurrence: RoutineOccurrence): Long {
        val dup = getOccurrenceByKey(occurrence.scheduleId, occurrence.scheduledEpochMillis, occurrence.slotId)
        if (dup != null) return -1L
        val resolved = if (occurrence.id <= 0) occurrence.copy(id = nextOccurrenceId++) else occurrence
        occurrencesFlow.update { it + resolved }
        return resolved.id.toLong()
    }

    override suspend fun insertOccurrences(occurrences: List<RoutineOccurrence>) {
        occurrencesFlow.update { current ->
            val updated = current.toMutableList()
            for (occ in occurrences) {
                val resolved = if (occ.id <= 0) occ.copy(id = nextOccurrenceId++) else occ
                updated.removeAll { it.id == resolved.id }
                updated.add(resolved)
            }
            updated
        }
    }

    override suspend fun updateOccurrenceStatus(
        id: Int,
        status: RoutineOccurrenceStatus,
        ingestionId: Int?,
        handledAt: Instant
    ) {
        occurrencesFlow.update { list ->
            list.map {
                if (it.id == id) {
                    it.copy(status = status, ingestionId = ingestionId, handledAt = handledAt)
                } else {
                    it
                }
            }
        }
    }

    override suspend fun updateOccurrenceMemoryState(
        id: Int,
        expectedVersion: Int,
        memoryState: MedicationMemoryState,
        status: RoutineOccurrenceStatus,
        snoozeUntil: Long?,
        alarmDeliveredAt: Long?,
        graceWindowEnd: Long?,
        handledAt: Instant
    ): Int {
        var updatedCount = 0
        occurrencesFlow.update { list ->
            list.map { current ->
                if (current.id == id && current.stateVersion == expectedVersion) {
                    updatedCount = 1
                    current.copy(
                        memoryState = memoryState,
                        status = status,
                        snoozeUntil = snoozeUntil,
                        alarmDeliveredAt = alarmDeliveredAt,
                        graceWindowEnd = graceWindowEnd,
                        stateVersion = current.stateVersion + 1,
                        handledAt = handledAt
                    )
                } else {
                    current
                }
            }
        }
        return updatedCount
    }

    override suspend fun setOccurrenceReminderMuted(id: Int, muted: Boolean) {
        occurrencesFlow.update { list ->
            list.map { if (it.id == id) it.copy(reminderMuted = muted) else it }
        }
    }

    override suspend fun deleteOccurrencesForSchedule(scheduleId: Int) {
        occurrencesFlow.update { list -> list.filterNot { it.scheduleId == scheduleId } }
    }

    override fun getRoutineIngestionsWithDetailsFlow(): Flow<List<IngestionWithCompanionAndCustomUnit>> =
        MutableStateFlow(emptyList())

    override fun getUnconfirmedRoutineCountFlow(): Flow<Int> =
        MutableStateFlow(ingestions.count { it.routineScheduleId != null && !it.isConfirmed })

    override suspend fun getUnconfirmedRoutineIngestions(): List<Ingestion> =
        ingestions.filter { it.routineScheduleId != null && !it.isConfirmed }

    override suspend fun getRoutineIngestionsByExperienceId(experienceId: Int): List<Ingestion> =
        ingestions.filter { it.experienceId == experienceId && it.routineScheduleId != null }

    override suspend fun markOccurrenceByIngestionId(
        ingestionId: Int,
        status: RoutineOccurrenceStatus,
        handledAt: Instant
    ) {
        occurrencesFlow.update { list ->
            list.map {
                if (it.ingestionId == ingestionId) {
                    it.copy(status = status, ingestionId = null, handledAt = handledAt)
                } else {
                    it
                }
            }
        }
    }

    override suspend fun getIngestionById(id: Int): Ingestion? =
        ingestions.firstOrNull { it.id == id }

    override suspend fun getRoutineIngestionsBetween(fromTime: Instant, toTime: Instant): List<Ingestion> =
        ingestions.filter {
            it.routineScheduleId != null && !it.time.isBefore(fromTime) && !it.time.isAfter(toTime)
        }.sortedByDescending { it.time }

    override suspend fun getIngestionsByExperienceId(experienceId: Int): List<Ingestion> =
        ingestions.filter { it.experienceId == experienceId }

    override suspend fun setIngestionConfirmed(ingestionId: Int, isConfirmed: Boolean) {
        val idx = ingestions.indexOfFirst { it.id == ingestionId }
        if (idx >= 0) ingestions[idx] = ingestions[idx].copy(isConfirmed = isConfirmed)
    }

    override suspend fun moveIngestionToExperience(ingestionId: Int, targetExperienceId: Int) {
        val idx = ingestions.indexOfFirst { it.id == ingestionId }
        if (idx >= 0) ingestions[idx] = ingestions[idx].copy(experienceId = targetExperienceId)
    }

    override suspend fun deleteIngestionById(ingestionId: Int) {
        ingestions.removeAll { it.id == ingestionId }
    }

    override fun getAllExperiencesSimpleFlow(): Flow<List<Experience>> =
        MutableStateFlow(experiences.sortedByDescending { it.sortDate })

    override suspend fun getAllExperiencesWithIngestionsSorted(): List<ExperienceWithIngestions> = emptyList()

    override suspend fun getExperienceById(id: Int): Experience? =
        experiences.firstOrNull { it.id == id }

    override suspend fun getExperienceWithIngestionsById(id: Int): ExperienceWithIngestions? = null

    override suspend fun getRatingsCountForExperience(experienceId: Int): Int = 0

    override suspend fun getTimedNotesCountForExperience(experienceId: Int): Int = 0

    override suspend fun insertExperience(experience: Experience): Long {
        val resolved = if (experience.id <= 0) experience.copy(id = nextExperienceId++) else experience
        experiences.removeAll { it.id == resolved.id }
        experiences.add(resolved)
        return resolved.id.toLong()
    }

    override suspend fun insertIngestion(ingestion: Ingestion): Long {
        val resolved = if (ingestion.id <= 0) ingestion.copy(id = nextIngestionId++) else ingestion
        ingestions.removeAll { it.id == resolved.id }
        ingestions.add(resolved)
        return resolved.id.toLong()
    }

    override suspend fun deleteExperienceById(experienceId: Int) {
        experiences.removeAll { it.id == experienceId }
    }

    override suspend fun setExperienceRoutineOnly(experienceId: Int, isRoutineOnly: Boolean) {
        val idx = experiences.indexOfFirst { it.id == experienceId }
        if (idx >= 0) experiences[idx] = experiences[idx].copy(isRoutineOnly = isRoutineOnly)
    }

    override suspend fun getAllSubstanceCompanions(): List<SubstanceCompanion> = companions.toList()

    override suspend fun insertSubstanceCompanion(companion: SubstanceCompanion) {
        if (companions.none { it.substanceName == companion.substanceName }) {
            companions.add(companion)
        }
    }

    override suspend fun getCustomUnitById(id: Int): CustomUnit? =
        customUnits.firstOrNull { it.id == id }

    override suspend fun deleteAllSchedules() {
        schedulesFlow.value = emptyList()
    }

    override suspend fun deleteAllOccurrences() {
        occurrencesFlow.value = emptyList()
    }
}

internal class FakeInventoryDao : InventoryDao {
    private val batchesFlow = MutableStateFlow<List<InventoryBatch>>(emptyList())
    private val transactionsFlow = MutableStateFlow<List<InventoryTransaction>>(emptyList())
    private val policiesFlow = MutableStateFlow<List<InventoryReplenishmentPolicy>>(emptyList())
    private var nextBatchId = 1L
    private var nextTxId = 1L
    private var nextPolicyId = 1L

    fun seedBatches(vararg items: InventoryBatch) {
        batchesFlow.value = items.toList()
        nextBatchId = (items.maxOfOrNull { it.id } ?: 0L) + 1L
    }

    fun seedTransactions(vararg items: InventoryTransaction) {
        transactionsFlow.value = items.toList()
        nextTxId = (items.maxOfOrNull { it.id } ?: 0L) + 1L
    }

    fun seedPolicies(vararg items: InventoryReplenishmentPolicy) {
        policiesFlow.value = items.toList()
        nextPolicyId = (items.maxOfOrNull { it.id } ?: 0L) + 1L
    }

    override fun getActiveBatchesFlow(profileId: String): Flow<List<InventoryBatch>> =
        batchesFlow.map { list ->
            list.filter { it.profileId == profileId && !it.isArchived }
                .sortedWith(
                    compareBy<InventoryBatch> { it.groupKey }
                        .thenBy { it.expiryEpochDay == null }
                        .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                        .thenBy { it.id }
                )
        }

    override suspend fun getFefoCandidates(profileId: String, formulationId: String): List<InventoryBatch> =
        batchesFlow.value.filter {
            it.profileId == profileId && it.formulationId == formulationId && !it.isArchived && it.currentQty > 0.0
        }.sortedWith(
            compareBy<InventoryBatch> { it.expiryEpochDay == null }
                .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )

    override suspend fun getFefoCandidatesByLegacyName(
        profileId: String,
        normalizedLegacyName: String
    ): List<InventoryBatch> =
        batchesFlow.value.filter {
            it.profileId == profileId &&
                !it.isArchived &&
                it.currentQty > 0.0 &&
                it.legacyName?.trim()?.lowercase() == normalizedLegacyName
        }.sortedWith(
            compareBy<InventoryBatch> { it.expiryEpochDay == null }
                .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )

    override suspend fun getActivePositiveBatchesFefo(profileId: String): List<InventoryBatch> =
        batchesFlow.value.filter {
            it.profileId == profileId && !it.isArchived && it.currentQty > 0.0
        }.sortedWith(
            compareBy<InventoryBatch> { it.expiryEpochDay == null }
                .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )

    override suspend fun getBatchById(batchId: Long): InventoryBatch? =
        batchesFlow.value.firstOrNull { it.id == batchId }

    override suspend fun findBatchByTraceCode(
        profileId: String,
        codeType: BatchCodeType,
        traceCode: String
    ): InventoryBatch? = batchesFlow.value.firstOrNull {
        it.profileId == profileId && it.codeType == codeType && it.traceCode == traceCode
    }

    override suspend fun getAllBatches(): List<InventoryBatch> =
        batchesFlow.value.sortedBy { it.id }

    override suspend fun insertBatch(batch: InventoryBatch): Long {
        val resolved = if (batch.id <= 0L) batch.copy(id = nextBatchId++) else batch
        batchesFlow.update { it + resolved }
        return resolved.id
    }

    override suspend fun updateBatchQty(
        batchId: Long,
        currentQty: Double,
        isArchived: Boolean,
        updatedAt: Long
    ) {
        batchesFlow.update { list ->
            list.map {
                if (it.id == batchId) it.copy(currentQty = currentQty, isArchived = isArchived, updatedAt = updatedAt)
                else it
            }
        }
    }

    override suspend fun updateBatchExpirySync(
        batchId: Long,
        lotNumber: String?,
        expiryEpochDay: Long?,
        expirySource: ExpirySource,
        traceSyncState: TraceSyncState,
        updatedAt: Long
    ) {
        batchesFlow.update { list ->
            list.map {
                if (it.id == batchId) {
                    it.copy(
                        lotNumber = lotNumber,
                        expiryEpochDay = expiryEpochDay,
                        expirySource = expirySource,
                        traceSyncState = traceSyncState,
                        updatedAt = updatedAt
                    )
                } else {
                    it
                }
            }
        }
    }

    override fun getTransactionsForBatchFlow(batchId: Long): Flow<List<InventoryTransaction>> =
        transactionsFlow.map { list ->
            list.filter { it.batchId == batchId }
                .sortedWith(compareByDescending<InventoryTransaction> { it.createdAt }.thenByDescending { it.id })
        }

    override fun getTransactionsForProfileFlow(profileId: String): Flow<List<InventoryTransaction>> =
        transactionsFlow.map { list ->
            list.filter { it.profileId == profileId }.sortedBy { it.id }
        }

    override suspend fun getTransactionsForIngestion(ingestionId: Int): List<InventoryTransaction> =
        transactionsFlow.value.filter { it.ingestionId == ingestionId }.sortedBy { it.id }

    override suspend fun getRecentTransactionsForBatches(
        profileId: String,
        batchIds: List<Long>,
        txType: InventoryTxType,
        sinceEpochMillis: Long,
        limit: Int
    ): List<InventoryTransaction> {
        val batchSet = batchIds.toSet()
        return transactionsFlow.value
            .asSequence()
            .filter { tx ->
                tx.profileId == profileId &&
                    tx.batchId in batchSet &&
                    tx.txType == txType &&
                    tx.createdAt >= sinceEpochMillis
            }
            .sortedWith(compareByDescending<InventoryTransaction> { it.createdAt }.thenByDescending { it.id })
            .take(limit)
            .toList()
    }

    override suspend fun getAllTransactions(): List<InventoryTransaction> =
        transactionsFlow.value.sortedBy { it.id }

    override suspend fun insertTransaction(tx: InventoryTransaction): Long {
        val resolved = if (tx.id <= 0L) tx.copy(id = nextTxId++) else tx
        transactionsFlow.update { it + resolved }
        return resolved.id
    }

    override fun getPoliciesFlow(profileId: String): Flow<List<InventoryReplenishmentPolicy>> =
        policiesFlow.map { list ->
            list.filter { it.profileId == profileId }.sortedBy { it.targetKey }
        }

    override suspend fun getPolicy(
        profileId: String,
        scope: ReplenishScope,
        targetKey: String
    ): InventoryReplenishmentPolicy? = policiesFlow.value.firstOrNull {
        it.profileId == profileId && it.targetScope == scope && it.targetKey == targetKey
    }

    override suspend fun getAllPolicies(): List<InventoryReplenishmentPolicy> =
        policiesFlow.value.sortedBy { it.id }

    override suspend fun upsertPolicy(policy: InventoryReplenishmentPolicy): Long {
        val resolved = if (policy.id <= 0L) policy.copy(id = nextPolicyId++) else policy
        policiesFlow.update { list ->
            list.filterNot {
                it.id == resolved.id || (
                    it.profileId == resolved.profileId &&
                        it.targetScope == resolved.targetScope &&
                        it.targetKey == resolved.targetKey
                    )
            } + resolved
        }
        return resolved.id
    }

    override suspend fun deletePolicy(policyId: Long) {
        policiesFlow.update { list -> list.filterNot { it.id == policyId } }
    }

    override suspend fun renameLegacyBatches(
        oldName: String,
        newName: String,
        oldLegacyGroupKey: String,
        newLegacyGroupKey: String,
        updatedAt: Long
    ) {
        val normOld = oldName.trim().lowercase()
        batchesFlow.update { list ->
            list.map { batch ->
                if (batch.formulationId == null && (
                        batch.legacyName?.trim()?.lowercase() == normOld ||
                            batch.groupKey == oldLegacyGroupKey
                        )
                ) {
                    batch.copy(
                        legacyName = newName,
                        groupKey = newLegacyGroupKey,
                        updatedAt = updatedAt
                    )
                } else {
                    batch
                }
            }
        }
    }

    override suspend fun renameLegacyPolicyTargetKey(
        oldLegacyGroupKey: String,
        newLegacyGroupKey: String,
        updatedAt: Long
    ) {
        policiesFlow.update { list ->
            val existingNewTargets = list
                .filter { it.targetScope == ReplenishScope.GROUP && it.targetKey == newLegacyGroupKey }
                .map { it.profileId }
                .toSet()
            list.map { policy ->
                if (policy.targetScope == ReplenishScope.GROUP &&
                    policy.targetKey == oldLegacyGroupKey &&
                    policy.profileId !in existingNewTargets
                ) {
                    policy.copy(targetKey = newLegacyGroupKey, updatedAt = updatedAt)
                } else {
                    policy
                }
            }
        }
    }

    override suspend fun deleteLegacyPolicyByTargetKey(oldLegacyGroupKey: String) {
        policiesFlow.update { list ->
            list.filterNot { it.targetScope == ReplenishScope.GROUP && it.targetKey == oldLegacyGroupKey }
        }
    }

    override suspend fun deleteAllTransactions() {
        transactionsFlow.value = emptyList()
    }

    override suspend fun deleteAllBatches() {
        batchesFlow.value = emptyList()
    }

    override suspend fun deleteAllPolicies() {
        policiesFlow.value = emptyList()
    }
}

internal class FakeMemoryTransitionDao : MemoryTransitionDao {
    private val transitionsFlow = MutableStateFlow<List<MemoryStateTransition>>(emptyList())
    private var nextId = 1L

    fun currentTransitions(): List<MemoryStateTransition> = transitionsFlow.value

    override fun getTransitionsForOccurrenceFlow(occurrenceId: Int): Flow<List<MemoryStateTransition>> =
        transitionsFlow.map { list ->
            list.filter { it.occurrenceId == occurrenceId }
                .sortedWith(compareBy<MemoryStateTransition> { it.createdAt }.thenBy { it.id })
        }

    override suspend fun getTransitionsForOccurrence(occurrenceId: Int): List<MemoryStateTransition> =
        transitionsFlow.value
            .filter { it.occurrenceId == occurrenceId }
            .sortedWith(compareBy<MemoryStateTransition> { it.createdAt }.thenBy { it.id })

    override suspend fun getActiveTransitions(): List<MemoryStateTransition> =
        transitionsFlow.value
            .filter { !it.isArchived }
            .sortedWith(compareByDescending<MemoryStateTransition> { it.createdAt }.thenByDescending { it.id })

    override suspend fun getAllTransitions(): List<MemoryStateTransition> =
        transitionsFlow.value.sortedBy { it.id }

    override suspend fun insert(transition: MemoryStateTransition): Long {
        val resolved = if (transition.id <= 0L) transition.copy(id = nextId++) else transition
        transitionsFlow.update { it + resolved }
        return resolved.id
    }

    override suspend fun archiveBefore(cutoffEpochMillis: Long): Int {
        var count = 0
        transitionsFlow.update { list ->
            list.map {
                if (!it.isArchived && it.createdAt < cutoffEpochMillis) {
                    count++
                    it.copy(isArchived = true)
                } else {
                    it
                }
            }
        }
        return count
    }

    override suspend fun deleteAll() {
        transitionsFlow.value = emptyList()
    }
}

internal class FakeUserProfileDao : UserProfileDao {
    private val profilesFlow = MutableStateFlow(
        listOf(
            UserProfile(
                id = UserProfile.DEFAULT_ID,
                displayName = "本人",
                isDefault = true
            )
        )
    )

    fun seedProfiles(vararg items: UserProfile) {
        profilesFlow.value = items.toList()
    }

    override fun getActiveProfilesFlow(): Flow<List<UserProfile>> =
        profilesFlow.map { list ->
            list.filter { !it.isArchived }
                .sortedWith(compareByDescending<UserProfile> { it.isDefault }.thenBy { it.createdAt })
        }

    override suspend fun getAllProfiles(): List<UserProfile> =
        profilesFlow.value.sortedWith(compareByDescending<UserProfile> { it.isDefault }.thenBy { it.createdAt })

    override suspend fun getById(id: String): UserProfile? =
        profilesFlow.value.firstOrNull { it.id == id }

    override suspend fun insertIgnore(profile: UserProfile): Long {
        if (profilesFlow.value.any { it.id == profile.id }) return -1L
        profilesFlow.update { it + profile }
        return 1L
    }

    override suspend fun upsert(profile: UserProfile) {
        profilesFlow.update { list -> list.filterNot { it.id == profile.id } + profile }
    }

    override suspend fun deleteAll() {
        profilesFlow.value = emptyList()
    }
}

internal class FakeClinicalDrugCatalogReader(
    private val detailsByFormulationId: Map<String, ClinicalFormulationDetailDto> = emptyMap(),
    private val legacyAliasMap: Map<String, String> = emptyMap(),
    private val interactionRules: List<DrugInteractionRuleDto> = emptyList()
) : ClinicalDrugCatalogReader {

    override suspend fun isReady(): Boolean = true

    override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> =
        detailsByFormulationId.values
            .map { it.formulation }
            .filter {
                it.genericNameZh.contains(query, ignoreCase = true) ||
                    (it.genericNameEn?.contains(query, ignoreCase = true) == true)
            }
            .take(limit)

    override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? =
        detailsByFormulationId[formulationId]

    override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? =
        detailsByFormulationId.values.flatMap { it.variants }.firstOrNull { it.variantId == variantId }

    override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> =
        detailsByFormulationId[formulationId]?.variants.orEmpty()

    override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> =
        emptyList()

    override suspend fun findVariantsByBoxText(
        genericNameQuery: String,
        specQuery: String?,
        manufacturerQuery: String?,
        limit: Int
    ): List<ManufacturedProductVariantDto> = emptyList()

    override suspend fun resolvePackageCode(
        codeType: PackageCodeType,
        codePrefixOrGtin: String
    ): PackageCodeMappingDto? = null

    override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? {
        val norm = substanceName.trim().lowercase(Locale.ROOT)
        val mappedId = legacyAliasMap.entries
            .firstOrNull { it.key.trim().lowercase(Locale.ROOT) == norm }
            ?.value
        if (mappedId != null) {
            return detailsByFormulationId[mappedId]?.formulation
        }
        return detailsByFormulationId.values
            .map { it.formulation }
            .firstOrNull {
                it.genericNameZh.equals(substanceName, ignoreCase = true) ||
                    it.genericNameEn?.equals(substanceName, ignoreCase = true) == true
            }
    }

    override suspend fun findInteractionRules(
        moietyIds: Set<String>,
        pharmaClassCodes: Set<String>,
        cypSubstrateEnzymes: Set<String>
    ): List<DrugInteractionRuleDto> = interactionRules
}

internal class FakeMedicationActionCoordinator(
    var nextResult: CoordinatorActionResult = CoordinatorActionResult.Rejected("Stage 0 Stub"),
    private val routineDao: FakeRoutineDao? = null,
    private val transitionDao: FakeMemoryTransitionDao? = null
) : MedicationActionCoordinator {
    val confirmOnTimeRequests = mutableListOf<ConfirmDoseRequest>()
    val lateTakeRequests = mutableListOf<LateTakeDoseRequest>()
    val revertRequests = mutableListOf<RevertDoseRequest>()
    val snoozeRequests = mutableListOf<SnoozeOccurrenceRequest>()
    val markUncertainRequests = mutableListOf<MarkOccurrenceUncertainRequest>()
    val skipRequests = mutableListOf<SkipOccurrenceRequest>()

    override suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult = nextResult

    override suspend fun inboundPrescriptionBatch(request: InboundPrescriptionRequest): CoordinatorActionResult = nextResult

    override suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult {
        confirmOnTimeRequests += request
        return nextResult
    }

    override suspend fun confirmLateTakeDose(request: LateTakeDoseRequest): CoordinatorActionResult {
        lateTakeRequests += request
        return nextResult
    }

    override suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult {
        revertRequests += request
        return nextResult
    }

    override suspend fun snoozeOccurrence(request: SnoozeOccurrenceRequest): CoordinatorActionResult {
        snoozeRequests += request
        val rDao = routineDao ?: return nextResult
        val occ = rDao.getOccurrenceByIdAndSchedule(request.occurrenceId, request.scheduleId)
            ?: return CoordinatorActionResult.Rejected("Not found")
        val snoozeUntil = request.actionTime.plusSeconds(request.snoozeMinutes * 60L).toEpochMilli()
        val updated = rDao.updateOccurrenceMemoryState(
            id = occ.id,
            expectedVersion = occ.stateVersion,
            memoryState = MedicationMemoryState.SNOOZED,
            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
            snoozeUntil = snoozeUntil,
            alarmDeliveredAt = occ.alarmDeliveredAt,
            graceWindowEnd = occ.graceWindowEnd,
            handledAt = request.actionTime
        )
        if (updated <= 0) return CoordinatorActionResult.Rejected("Conflict")
        transitionDao?.insert(
            MemoryStateTransition(
                profileId = request.profileId,
                scheduleId = occ.scheduleId,
                occurrenceId = occ.id,
                fromState = occ.memoryState,
                toState = MedicationMemoryState.SNOOZED,
                eventType = "USER_SNOOZE_${request.snoozeMinutes}M",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = request.actionTime.toEpochMilli()
            )
        )
        return CoordinatorActionResult.Success(affectedRecordId = occ.id.toLong())
    }

    override suspend fun markOccurrenceUncertain(request: MarkOccurrenceUncertainRequest): CoordinatorActionResult {
        markUncertainRequests += request
        val rDao = routineDao ?: return nextResult
        val occ = rDao.getOccurrenceByIdAndSchedule(request.occurrenceId, request.scheduleId)
            ?: return CoordinatorActionResult.Rejected("Not found")
        val updated = rDao.updateOccurrenceMemoryState(
            id = occ.id,
            expectedVersion = occ.stateVersion,
            memoryState = MedicationMemoryState.UNCERTAIN_MEMORY,
            status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
            snoozeUntil = null,
            alarmDeliveredAt = occ.alarmDeliveredAt,
            graceWindowEnd = occ.graceWindowEnd,
            handledAt = request.actionTime
        )
        if (updated <= 0) return CoordinatorActionResult.Rejected("Conflict")
        transitionDao?.insert(
            MemoryStateTransition(
                profileId = request.profileId,
                scheduleId = occ.scheduleId,
                occurrenceId = occ.id,
                fromState = occ.memoryState,
                toState = MedicationMemoryState.UNCERTAIN_MEMORY,
                eventType = "USER_MARK_UNCERTAIN",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = request.actionTime.toEpochMilli()
            )
        )
        return CoordinatorActionResult.Success(affectedRecordId = occ.id.toLong())
    }

    override suspend fun skipPendingOccurrence(request: SkipOccurrenceRequest): CoordinatorActionResult {
        skipRequests += request
        val rDao = routineDao ?: return nextResult
        val occ = rDao.getOccurrenceByIdAndSchedule(request.occurrenceId, request.scheduleId)
            ?: return CoordinatorActionResult.Rejected("Not found")
        val updated = rDao.updateOccurrenceMemoryState(
            id = occ.id,
            expectedVersion = occ.stateVersion,
            memoryState = MedicationMemoryState.SKIPPED,
            status = RoutineOccurrenceStatus.SKIPPED,
            snoozeUntil = null,
            alarmDeliveredAt = occ.alarmDeliveredAt,
            graceWindowEnd = occ.graceWindowEnd,
            handledAt = request.actionTime
        )
        if (updated <= 0) return CoordinatorActionResult.Rejected("Conflict")
        transitionDao?.insert(
            MemoryStateTransition(
                profileId = request.profileId,
                scheduleId = occ.scheduleId,
                occurrenceId = occ.id,
                fromState = occ.memoryState,
                toState = MedicationMemoryState.SKIPPED,
                eventType = "USER_SKIP_NO_DEDUCT",
                triggerSource = MemoryTriggerSource.USER,
                createdAt = request.actionTime.toEpochMilli()
            )
        )
        return CoordinatorActionResult.Success(affectedRecordId = occ.id.toLong())
    }

    override suspend fun adjustBatchQuantity(request: AdjustBatchRequest): CoordinatorActionResult = nextResult

    override suspend fun discardExpiredBatch(request: DiscardBatchRequest): CoordinatorActionResult = nextResult

    override suspend fun recordManualIngestion(request: RecordManualIngestionRequest): CoordinatorActionResult = nextResult

    override suspend fun updateIngestionWithInventory(request: UpdateIngestionRequest): CoordinatorActionResult = nextResult

    override suspend fun deleteIngestionWithInventory(
        ingestionId: Int,
        reason: String?,
        actionTime: Instant
    ): CoordinatorActionResult = nextResult

    override suspend fun deleteExperienceWithInventory(
        experienceId: Int,
        reason: String?,
        actionTime: Instant
    ): CoordinatorActionResult = nextResult

    override suspend fun confirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant
    ): CoordinatorActionResult = nextResult

    override suspend fun unconfirmRoutineIngestionById(
        ingestionId: Int,
        actionTime: Instant
    ): CoordinatorActionResult = nextResult

    override suspend fun confirmAllUnconfirmedRoutineIngestions(
        actionTime: Instant
    ): CoordinatorActionResult = nextResult
}
