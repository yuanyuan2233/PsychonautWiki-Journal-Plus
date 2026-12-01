package com.isaakhanimann.journal.ui.tabs.journal.routine.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.memory.LateTakeReferenceHint
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTransitionDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

enum class MemoryTimelineFilter {
    ALL,
    PENDING,
    UNCERTAIN,
    FINISHED
}

data class RoutineMemoryTimelineUiState(
    val currentState: MedicationMemoryState = MedicationMemoryState.SCHEDULED,
    val transitions: List<MemoryStateTransition> = emptyList(),
    val lateTakeHint: LateTakeReferenceHint? = null,
    val isOccurrenceMuted: Boolean = false,
    val scheduleMutedUntilEpochMillis: Long? = null,
    val profileMutedUntilEpochMillis: Long? = null,
    val isDiscreetNotificationEnabled: Boolean = false,
    val nowEpochMillis: Long = 0L
) {
    val isScheduleMuteActive: Boolean
        get() = scheduleMutedUntilEpochMillis != null && scheduleMutedUntilEpochMillis > nowEpochMillis

    val isProfileMuteActive: Boolean
        get() = profileMutedUntilEpochMillis != null && profileMutedUntilEpochMillis > nowEpochMillis

    fun filteredTransitions(filter: MemoryTimelineFilter): List<MemoryStateTransition> {
        return when (filter) {
            MemoryTimelineFilter.ALL -> transitions
            MemoryTimelineFilter.PENDING -> transitions.filter { it.toState in PENDING_STATES }
            MemoryTimelineFilter.UNCERTAIN -> transitions.filter {
                it.toState == MedicationMemoryState.UNCERTAIN_MEMORY ||
                    it.fromState == MedicationMemoryState.UNCERTAIN_MEMORY
            }
            MemoryTimelineFilter.FINISHED -> transitions.filter { it.toState in FINISHED_STATES }
        }
    }

    companion object {
        private val PENDING_STATES = setOf(
            MedicationMemoryState.SCHEDULED,
            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED
        )
        private val FINISHED_STATES = setOf(
            MedicationMemoryState.TAKEN_CONFIRMED,
            MedicationMemoryState.LATE_TAKEN,
            MedicationMemoryState.SKIPPED,
            MedicationMemoryState.MISSED_WINDOW
        )
    }
}

@HiltViewModel
class RoutineMemoryTimelineViewModel private constructor(
    private val memoryTransitionDao: MemoryTransitionDao,
    private val routineDao: RoutineDao,
    private val memoryEngine: DefaultMedicationMemoryEngine,
    private val reminderController: DefaultMedicationReminderController,
    private val clock: Clock
) : ViewModel() {

    @Inject
    constructor(
        memoryTransitionDao: MemoryTransitionDao,
        routineDao: RoutineDao,
        memoryEngine: DefaultMedicationMemoryEngine,
        reminderController: DefaultMedicationReminderController
    ) : this(
        memoryTransitionDao = memoryTransitionDao,
        routineDao = routineDao,
        memoryEngine = memoryEngine,
        reminderController = reminderController,
        clock = Clock.systemDefaultZone()
    )

    internal constructor(
        memoryTransitionDao: MemoryTransitionDao,
        routineDao: RoutineDao,
        memoryEngine: DefaultMedicationMemoryEngine,
        reminderController: DefaultMedicationReminderController,
        clock: Clock,
        forTest: Boolean
    ) : this(
        memoryTransitionDao = memoryTransitionDao,
        routineDao = routineDao,
        memoryEngine = memoryEngine,
        reminderController = reminderController,
        clock = clock
    )

    fun observeTimelineState(
        occurrenceId: Int,
        scheduleId: Int,
        profileId: String
    ): Flow<RoutineMemoryTimelineUiState> {
        val muteFlow = combine(
            reminderController.observeScheduleMutedUntil(scheduleId),
            reminderController.observeProfileMutedUntil(profileId),
            reminderController.isDiscreetNotificationEnabledFlow,
            reminderController.stateVersion
        ) { scheduleMutedUntil, profileMutedUntil, discreetEnabled, _ ->
            MuteSnapshot(
                scheduleMutedUntil = scheduleMutedUntil,
                profileMutedUntil = profileMutedUntil,
                discreetEnabled = discreetEnabled
            )
        }

        return combine(
            memoryTransitionDao.getTransitionsForOccurrenceFlow(occurrenceId),
            routineDao.getScheduleFlow(scheduleId),
            muteFlow
        ) { transitions, schedule, muteSnapshot ->
            val now = clock.instant()
            val nowMillis = now.toEpochMilli()
            val occ = routineDao.getOccurrencesForSchedule(scheduleId)
                .firstOrNull { it.id == occurrenceId }
                ?: routineDao.getAllOccurrencesSorted().firstOrNull { it.id == occurrenceId }

            val rawState = occ?.memoryState
                ?: transitions.lastOrNull()?.toState
                ?: MedicationMemoryState.SCHEDULED

            val nextScheduledMillis = if (occ != null && schedule != null) {
                memoryEngine.resolveNextScheduledEpochMillis(
                    schedule = schedule,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    zoneId = clock.zone
                )
            } else {
                null
            }

            val effectiveState = if (occ != null) {
                memoryEngine.resolveEffectiveState(
                    currentState = rawState,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    snoozeUntilEpochMillis = occ.snoozeUntil,
                    graceWindowEndEpochMillis = occ.graceWindowEnd,
                    now = now
                )
            } else {
                rawState
            }

            val showHint = occ != null &&
                nowMillis > occ.scheduledEpochMillis &&
                effectiveState in HINT_ELIGIBLE_STATES
            val lateTakeHint = if (showHint && occ != null) {
                memoryEngine.buildNonDirectiveLateTakeHint(
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    nextScheduledEpochMillis = nextScheduledMillis,
                    minIntervalHoursRef = null,
                    actionTime = now
                )
            } else {
                null
            }

            RoutineMemoryTimelineUiState(
                currentState = effectiveState,
                transitions = transitions,
                lateTakeHint = lateTakeHint,
                isOccurrenceMuted = occ?.reminderMuted == true,
                scheduleMutedUntilEpochMillis = muteSnapshot.scheduleMutedUntil,
                profileMutedUntilEpochMillis = muteSnapshot.profileMutedUntil,
                isDiscreetNotificationEnabled = muteSnapshot.discreetEnabled,
                nowEpochMillis = nowMillis
            )
        }
    }

    fun toggleOccurrenceMute(occurrenceId: Int, muted: Boolean) {
        viewModelScope.launch {
            executeToggleOccurrenceMute(occurrenceId, muted)
        }
    }

    fun muteScheduleForHours(scheduleId: Int, hours: Long?) {
        viewModelScope.launch {
            executeMuteScheduleForHours(scheduleId, hours)
        }
    }

    fun muteProfileGloballyForHours(profileId: String, hours: Long?) {
        viewModelScope.launch {
            executeMuteProfileGloballyForHours(profileId, hours)
        }
    }

    fun setDiscreetNotificationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            executeSetDiscreetNotificationEnabled(enabled)
        }
    }

    internal suspend fun executeToggleOccurrenceMute(occurrenceId: Int, muted: Boolean) {
        reminderController.muteOccurrence(occurrenceId, muted)
    }

    internal suspend fun executeMuteScheduleForHours(scheduleId: Int, hours: Long?) {
        val until = hours?.let { clock.instant().plusSeconds(it * 3600L).toEpochMilli() }
        reminderController.muteScheduleUntil(scheduleId, until)
    }

    internal suspend fun executeMuteProfileGloballyForHours(profileId: String, hours: Long?) {
        val until = hours?.let { clock.instant().plusSeconds(it * 3600L).toEpochMilli() }
        reminderController.muteProfileGloballyUntil(profileId, until)
    }

    internal suspend fun executeSetDiscreetNotificationEnabled(enabled: Boolean) {
        reminderController.setDiscreetNotificationEnabled(enabled)
    }

    private data class MuteSnapshot(
        val scheduleMutedUntil: Long?,
        val profileMutedUntil: Long?,
        val discreetEnabled: Boolean
    )

    companion object {
        private val HINT_ELIGIBLE_STATES = setOf(
            MedicationMemoryState.DUE,
            MedicationMemoryState.SNOOZED,
            MedicationMemoryState.UNCERTAIN_MEMORY,
            MedicationMemoryState.LATE_TAKEN,
            MedicationMemoryState.MISSED_WINDOW
        )
    }
}
