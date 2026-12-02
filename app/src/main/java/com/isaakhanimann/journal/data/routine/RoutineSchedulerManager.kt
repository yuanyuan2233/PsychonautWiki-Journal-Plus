package com.isaakhanimann.journal.data.routine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.room.withTransaction
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.AdaptiveColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.experiences.relations.ExperienceWithIngestions
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

@Singleton
class RoutineSchedulerManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val appDatabase: AppDatabase,
    private val routineDao: RoutineDao,
    private val substanceRepository: SubstanceRepository,
    private val userPreferences: UserPreferences,
    private val notificationHelper: RoutineNotificationHelper,
    private val reminderController: MedicationReminderController
) {
    private class SyncLockContextElement : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<SyncLockContextElement>
    }

    private val syncMutex = Mutex()
    private val alarmRegistryLock = Any()
    private val alarmRegistryPrefs by lazy {
        appContext.getSharedPreferences(ALARM_REGISTRY_PREFS, Context.MODE_PRIVATE)
    }
    private val alarmManager: AlarmManager?
        get() = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    private suspend fun <T> withSyncLock(block: suspend () -> T): T {
        if (currentCoroutineContext()[SyncLockContextElement] != null) {
            return block()
        }
        return syncMutex.withLock {
            withContext(SyncLockContextElement()) {
                block()
            }
        }
    }

    fun canScheduleExactAlarms(): Boolean {
        val manager = alarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    suspend fun reconcileAndRescheduleAll(now: Instant = Instant.now()) {
        withSyncLock {
            reconcileAndRescheduleAllLocked(now)
        }
    }

    /**
     * Runs [block] exclusively under [syncMutex] so lifecycle reconciliation or alarm triggers
     * cannot interleave with full-database import, export snapshots, or deletion.
     *
     * Supports same-coroutine reentrancy via [SyncLockContextElement].
     */
    suspend fun <T> runWithSyncLock(
        cancelAlarmsFirst: Boolean = false,
        reconcileAfter: Boolean = false,
        block: suspend () -> T
    ): T {
        return withSyncLock {
            if (cancelAlarmsFirst) {
                cancelAllAlarmsLocked()
            }
            try {
                val result = block()
                if (reconcileAfter) {
                    withContext(NonCancellable) {
                        reconcileAndRescheduleAllLocked()
                    }
                }
                result
            } catch (e: Throwable) {
                if (reconcileAfter) {
                    withContext(NonCancellable) {
                        runCatching { reconcileAndRescheduleAllLocked() }
                    }
                }
                throw e
            }
        }
    }

    private suspend fun reconcileAndRescheduleAllLocked(now: Instant = Instant.now()) {
        val localizedContext = notificationHelper.getLocalizedContext()
        notificationHelper.ensureNotificationChannel(localizedContext)
        val allSchedules = routineDao.getAllSchedulesSorted()
        val catchUpDays = userPreferences.routineCatchUpDaysFlow.first()
        val zoneId = ZoneId.systemDefault()
        for (schedule in allSchedules) {
            if (schedule.isEnabled) {
                reconcileSingleScheduleLocked(
                    schedule = schedule,
                    now = now,
                    catchUpDays = catchUpDays,
                    notifyLiveTargetMillis = null,
                    localizedContext = localizedContext,
                    zoneId = zoneId
                )
            } else {
                cancelAlarmForSchedule(schedule.id)
            }
        }
    }

    suspend fun handleAlarmTrigger(
        scheduleId: Int,
        slotId: String,
        scheduledEpochMillis: Long
    ) {
        withSyncLock {
            val localizedContext = notificationHelper.getLocalizedContext()
            notificationHelper.ensureNotificationChannel(localizedContext)
            val schedule = routineDao.getSchedule(scheduleId)
            if (schedule == null || !schedule.isEnabled) {
                cancelAlarmForSchedule(scheduleId, schedule)
                return@withSyncLock
            }
            val now = maxOf(Instant.now(), Instant.ofEpochMilli(scheduledEpochMillis))
            val catchUpDays = userPreferences.routineCatchUpDaysFlow.first()
            reconcileSingleScheduleLocked(
                schedule = schedule,
                now = now,
                catchUpDays = catchUpDays,
                notifyLiveTargetMillis = scheduledEpochMillis,
                notifyLiveSlotId = slotId,
                localizedContext = localizedContext,
                zoneId = ZoneId.systemDefault()
            )
        }
    }

    suspend fun saveScheduleAndReschedule(schedule: MedicationSchedule): Int {
        return withSyncLock {
            val (savedId, persisted) = appDatabase.withTransaction {
                val id = if (schedule.id == 0) {
                    requireValidRowId(routineDao.insertSchedule(schedule), "insertSchedule")
                } else {
                    routineDao.updateSchedule(schedule)
                    schedule.id
                }
                id to routineDao.getSchedule(id)
            }
            if (persisted != null && persisted.isEnabled) {
                val localizedContext = notificationHelper.getLocalizedContext()
                notificationHelper.ensureNotificationChannel(localizedContext)
                val catchUpDays = userPreferences.routineCatchUpDaysFlow.first()
                reconcileSingleScheduleLocked(
                    schedule = persisted,
                    now = Instant.now(),
                    catchUpDays = catchUpDays,
                    notifyLiveTargetMillis = null,
                    localizedContext = localizedContext,
                    zoneId = ZoneId.systemDefault()
                )
            } else {
                cancelAlarmForSchedule(savedId, persisted ?: schedule)
            }
            savedId
        }
    }

    suspend fun setScheduleEnabled(scheduleId: Int, isEnabled: Boolean) {
        withSyncLock {
            val schedule = appDatabase.withTransaction {
                routineDao.setScheduleEnabled(scheduleId, isEnabled, Instant.now())
                routineDao.getSchedule(scheduleId)
            }
            if (schedule != null && isEnabled) {
                val localizedContext = notificationHelper.getLocalizedContext()
                val catchUpDays = userPreferences.routineCatchUpDaysFlow.first()
                reconcileSingleScheduleLocked(
                    schedule = schedule,
                    now = Instant.now(),
                    catchUpDays = catchUpDays,
                    notifyLiveTargetMillis = null,
                    localizedContext = localizedContext,
                    zoneId = ZoneId.systemDefault()
                )
            } else {
                cancelAlarmForSchedule(scheduleId, schedule)
            }
        }
    }

    suspend fun deleteSchedule(schedule: MedicationSchedule) {
        withSyncLock {
            cancelAlarmForSchedule(schedule.id, schedule)
            appDatabase.withTransaction {
                routineDao.deleteOccurrencesForSchedule(schedule.id)
                routineDao.deleteSchedule(schedule)
            }
        }
    }

    suspend fun confirmDose(ingestionId: Int, notificationId: Int = 0) {
        withSyncLock {
            val cancelTarget = appDatabase.withTransaction {
                val ingestion = routineDao.getIngestionById(ingestionId)
                val occ = routineDao.getOccurrenceByIngestionId(ingestionId)
                if (ingestion != null) {
                    routineDao.setIngestionConfirmed(ingestionId, true)
                }
                if (occ != null) {
                    routineDao.updateOccurrenceStatus(
                        id = occ.id,
                        status = RoutineOccurrenceStatus.CONFIRMED,
                        ingestionId = ingestionId,
                        handledAt = Instant.now()
                    )
                }
                val scheduleId = ingestion?.routineScheduleId
                val scheduledMillis = ingestion?.scheduledEpochMillis
                if (scheduleId != null && scheduledMillis != null) {
                    Triple(scheduleId, scheduledMillis, occ?.slotId.orEmpty())
                } else {
                    null
                }
            }
            if (cancelTarget != null) {
                notificationHelper.cancelNotification(
                    cancelTarget.first,
                    cancelTarget.second,
                    cancelTarget.third
                )
            }
            notificationHelper.cancelNotificationById(notificationId)
        }
    }

    suspend fun markDoseUnconfirmed(ingestionId: Int) {
        withSyncLock {
            appDatabase.withTransaction {
                routineDao.setIngestionConfirmed(ingestionId, false)
                val occ = routineDao.getOccurrenceByIngestionId(ingestionId)
                if (occ != null) {
                    routineDao.updateOccurrenceStatus(
                        id = occ.id,
                        status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                        ingestionId = ingestionId,
                        handledAt = Instant.now()
                    )
                }
            }
        }
    }

    suspend fun skipOrDeleteRoutineIngestion(ingestionId: Int, notificationId: Int = 0) {
        withSyncLock {
            val cancelTarget = appDatabase.withTransaction {
                val ingestion = routineDao.getIngestionById(ingestionId)
                val occ = routineDao.getOccurrenceByIngestionId(ingestionId)
                if (occ != null) {
                    routineDao.updateOccurrenceStatus(
                        id = occ.id,
                        status = RoutineOccurrenceStatus.SKIPPED,
                        ingestionId = null,
                        handledAt = Instant.now()
                    )
                }
                if (ingestion != null) {
                    routineDao.deleteIngestionById(ingestionId)
                    cleanupExperienceIfEmptyRoutineContainerLocked(ingestion.experienceId)
                    val scheduleId = ingestion.routineScheduleId
                    val scheduledMillis = ingestion.scheduledEpochMillis
                    if (scheduleId != null && scheduledMillis != null) {
                        Triple(scheduleId, scheduledMillis, occ?.slotId.orEmpty())
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            if (cancelTarget != null) {
                notificationHelper.cancelNotification(
                    cancelTarget.first,
                    cancelTarget.second,
                    cancelTarget.third
                )
            }
            notificationHelper.cancelNotificationById(notificationId)
        }
    }

    suspend fun onExperienceDeleted(experienceId: Int) {
        withSyncLock {
            val cancelTargets = appDatabase.withTransaction {
                val routineIngestions = routineDao.getRoutineIngestionsByExperienceId(experienceId)
                val now = Instant.now()
                buildList {
                    for (ing in routineIngestions) {
                        val occ = routineDao.getOccurrenceByIngestionId(ing.id)
                        routineDao.markOccurrenceByIngestionId(
                            ingestionId = ing.id,
                            status = RoutineOccurrenceStatus.SKIPPED,
                            handledAt = now
                        )
                        val scheduleId = ing.routineScheduleId
                        val scheduledMillis = ing.scheduledEpochMillis
                        if (scheduleId != null && scheduledMillis != null) {
                            add(Triple(scheduleId, scheduledMillis, occ?.slotId.orEmpty()))
                        }
                    }
                }
            }
            for (target in cancelTargets) {
                notificationHelper.cancelNotification(target.first, target.second, target.third)
            }
        }
    }

    suspend fun confirmAllUnconfirmed() {
        withSyncLock {
            val cancelTargets = appDatabase.withTransaction {
                val unconfirmed = routineDao.getUnconfirmedRoutineIngestions()
                val now = Instant.now()
                buildList {
                    for (ing in unconfirmed) {
                        routineDao.setIngestionConfirmed(ing.id, true)
                        val occ = routineDao.getOccurrenceByIngestionId(ing.id)
                        if (occ != null) {
                            routineDao.updateOccurrenceStatus(
                                id = occ.id,
                                status = RoutineOccurrenceStatus.CONFIRMED,
                                ingestionId = ing.id,
                                handledAt = now
                            )
                        }
                        val scheduleId = ing.routineScheduleId
                        val scheduledMillis = ing.scheduledEpochMillis
                        if (scheduleId != null && scheduledMillis != null) {
                            add(Triple(scheduleId, scheduledMillis, occ?.slotId.orEmpty()))
                        }
                    }
                }
            }
            for (target in cancelTargets) {
                notificationHelper.cancelNotification(target.first, target.second, target.third)
            }
        }
    }

    suspend fun syncRoutineContainersWithExistingExperiences() {
        withSyncLock {
            appDatabase.withTransaction {
                attachRoutineContainerDosesToNonRoutineExperiencesLocked(ZoneId.systemDefault())
            }
        }
    }

    suspend fun cancelAllAlarms() {
        withSyncLock {
            cancelAllAlarmsLocked()
        }
    }

    private suspend fun cancelAllAlarmsLocked() {
        val allSchedules = routineDao.getAllSchedulesSorted()
        for (schedule in allSchedules) {
            cancelAlarmForSchedule(schedule.id, schedule)
        }
    }

    suspend fun getSmartWindowHoursForIngestion(ingestion: Ingestion): Double? {
        val schedule = ingestion.routineScheduleId?.let { routineDao.getSchedule(it) }
        val substance = substanceRepository.getSubstance(ingestion.substanceName)
        return SmartExperienceSelector.resolveSmartWindowHours(
            customHalfLifeHours = schedule?.customHalfLifeHours,
            substance = substance,
            route = ingestion.administrationRoute
        )
    }

    suspend fun getInteractionWashoutHoursForIngestion(ingestion: Ingestion): Double {
        val schedule = ingestion.routineScheduleId?.let { routineDao.getSchedule(it) }
        val substance = substanceRepository.getSubstance(ingestion.substanceName)
        return SmartExperienceSelector.resolveInteractionWashoutHours(
            customHalfLifeHours = schedule?.customHalfLifeHours,
            substance = substance,
            route = ingestion.administrationRoute
        )
    }

    private suspend fun reconcileSingleScheduleLocked(
        schedule: MedicationSchedule,
        now: Instant,
        catchUpDays: Int,
        notifyLiveTargetMillis: Long?,
        notifyLiveSlotId: String? = null,
        localizedContext: Context,
        zoneId: ZoneId
    ) {
        val windowStart = now.minus(Duration.ofDays(catchUpDays.coerceIn(1, 30).toLong()))
        val dueOccurrences = RecurrenceCalculator.getOccurrencesInRange(
            schedule = schedule,
            fromInclusive = windowStart,
            toInclusive = now,
            zoneId = zoneId
        )

        for (occ in dueOccurrences) {
            val isLiveTarget = notifyLiveTargetMillis != null &&
                occ.scheduledEpochMillis == notifyLiveTargetMillis &&
                (notifyLiveSlotId == null || occ.slotId == notifyLiveSlotId)
            val shouldPopup = schedule.notifyOnTrigger && isLiveTarget
            processOccurrenceIdempotentlyLocked(
                schedule = schedule,
                occ = occ,
                showNotification = shouldPopup,
                localizedContext = localizedContext,
                zoneId = zoneId
            )
        }

        val next = RecurrenceCalculator.getNextOccurrenceAfter(
            schedule = schedule,
            afterExclusive = now,
            zoneId = zoneId
        )
        if (next != null) {
            cancelAlarmForSchedule(schedule.id, schedule, keepEntryKey = alarmRegistryKey(next.slotId, next.scheduledEpochMillis))
            scheduleAlarmForOccurrence(schedule.id, next)
        } else {
            cancelAlarmForSchedule(schedule.id, schedule)
        }
    }

    private data class PendingReminderNotification(
        val occurrenceId: Int,
        val ingestionId: Int,
        val experienceId: Int,
        val customUnit: CustomUnit?,
        val nowMillis: Long
    )

    private suspend fun processOccurrenceIdempotentlyLocked(
        schedule: MedicationSchedule,
        occ: ScheduledOccurrence,
        showNotification: Boolean,
        localizedContext: Context,
        zoneId: ZoneId
    ) {
        val pending = appDatabase.withTransaction {
            val existing = routineDao.getOccurrenceByKey(
                scheduleId = schedule.id,
                scheduledEpochMillis = occ.scheduledEpochMillis,
                slotId = occ.slotId
            )
            if (existing != null) return@withTransaction null

            val substance = substanceRepository.getSubstance(schedule.substanceName)
            val windowHours = SmartExperienceSelector.resolveSmartWindowHours(
                customHalfLifeHours = schedule.customHalfLifeHours,
                substance = substance,
                route = schedule.administrationRoute
            )
            val allExperiences = routineDao.getAllExperiencesWithIngestionsSorted()
            val targetExperienceId = selectOrCreateExperienceLocked(
                doseTime = occ.scheduledInstant,
                windowHours = windowHours,
                allExperiences = allExperiences,
                localizedContext = localizedContext,
                zoneId = zoneId
            )

            ensureSubstanceCompanionExistsLocked(schedule.substanceName)
            val customUnit = schedule.customUnitId?.let { routineDao.getCustomUnitById(it) }
            val resolvedUnits = occ.slot.units?.takeIf { it.isNotBlank() }
                ?: customUnit?.unit
            val combinedNote = listOfNotNull(
                occ.slot.notes?.takeIf { it.isNotBlank() },
                schedule.note?.takeIf { it.isNotBlank() }
            ).distinct().joinToString(" · ").takeIf { it.isNotBlank() }

            val newIngestion = Ingestion(
                substanceName = schedule.substanceName,
                time = occ.scheduledInstant,
                endTime = null,
                creationDate = Instant.now(),
                administrationRoute = schedule.administrationRoute,
                dose = occ.slot.dose,
                isDoseAnEstimate = occ.slot.isDoseAnEstimate,
                estimatedDoseStandardDeviation = occ.slot.estimatedDoseStandardDeviation,
                units = resolvedUnits,
                experienceId = targetExperienceId,
                notes = combinedNote,
                stomachFullness = null,
                consumerName = schedule.consumerName?.takeIf { it.isNotBlank() },
                customUnitId = customUnit?.id,
                isConfirmed = false,
                routineScheduleId = schedule.id,
                scheduledEpochMillis = occ.scheduledEpochMillis
            )
            val ingestionId = requireValidRowId(routineDao.insertIngestion(newIngestion), "insertIngestion")
            val nowMillis = System.currentTimeMillis()
            val insertedRowId = routineDao.insertOccurrence(
                RoutineOccurrence(
                    scheduleId = schedule.id,
                    slotId = occ.slotId,
                    scheduledEpochMillis = occ.scheduledEpochMillis,
                    status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                    ingestionId = ingestionId,
                    handledAt = Instant.ofEpochMilli(nowMillis),
                    alarmDeliveredAt = nowMillis
                )
            )
            if (insertedRowId == -1L) {
                routineDao.deleteIngestionById(ingestionId)
                cleanupExperienceIfEmptyRoutineContainerLocked(targetExperienceId)
                return@withTransaction null
            }

            val occurrenceId = requireValidRowId(insertedRowId, "insertOccurrence")
            PendingReminderNotification(
                occurrenceId = occurrenceId,
                ingestionId = ingestionId,
                experienceId = targetExperienceId,
                customUnit = customUnit,
                nowMillis = nowMillis
            )
        } ?: return

        if (showNotification) {
            val isMuted = try {
                reminderController.isReminderMuted(
                    occurrenceId = pending.occurrenceId,
                    scheduleId = schedule.id,
                    profileId = schedule.profileId,
                    nowEpochMillis = pending.nowMillis
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to check reminder mute state; failing closed (muted)", e)
                true
            }
            if (!isMuted) {
                notificationHelper.showReminderNotification(
                    ingestionId = pending.ingestionId,
                    experienceId = pending.experienceId,
                    schedule = schedule,
                    slot = occ.slot,
                    scheduledInstant = occ.scheduledInstant,
                    customUnit = pending.customUnit
                )
            }
        }
    }

    private suspend fun attachRoutineContainerDosesToNonRoutineExperiencesLocked(zoneId: ZoneId) {
        val allExperiences = routineDao.getAllExperiencesWithIngestionsSorted()
        val nonRoutine = allExperiences.filter { !it.experience.isRoutineOnly }
        if (nonRoutine.isEmpty()) return

        val routineContainers = allExperiences.filter { it.experience.isRoutineOnly }
        for (container in routineContainers) {
            for (ing in container.ingestions) {
                val scheduleId = ing.routineScheduleId ?: continue
                val schedule = routineDao.getSchedule(scheduleId)
                val substance = substanceRepository.getSubstance(ing.substanceName)
                val windowHours = SmartExperienceSelector.resolveSmartWindowHours(
                    customHalfLifeHours = schedule?.customHalfLifeHours,
                    substance = substance,
                    route = ing.administrationRoute
                )
                val target = SmartExperienceSelector.selectTargetNonRoutineExperience(
                    doseTime = ing.time,
                    windowHours = windowHours,
                    experiences = nonRoutine,
                    zoneId = zoneId
                )
                if (target != null && target.experience.id != container.experience.id) {
                    routineDao.moveIngestionToExperience(ing.id, target.experience.id)
                }
            }
            cleanupExperienceIfEmptyRoutineContainerLocked(container.experience.id)
        }
    }

    private suspend fun selectOrCreateExperienceLocked(
        doseTime: Instant,
        windowHours: Double?,
        allExperiences: List<ExperienceWithIngestions>,
        localizedContext: Context,
        zoneId: ZoneId
    ): Int {
        SmartExperienceSelector.selectTargetNonRoutineExperience(
            doseTime = doseTime,
            windowHours = windowHours,
            experiences = allExperiences,
            zoneId = zoneId
        )?.let { return it.experience.id }

        SmartExperienceSelector.selectSameDayRoutineOnlyExperience(
            doseTime = doseTime,
            experiences = allExperiences,
            zoneId = zoneId
        )?.let { return it.experience.id }

        val dateText = DATE_FORMATTER.format(doseTime.atZone(zoneId).toLocalDate())
        val container = Experience(
            id = 0,
            title = localizedContext.getString(R.string.routine_day_container_title, dateText),
            text = "",
            creationDate = doseTime,
            sortDate = doseTime,
            isFavorite = false,
            location = null,
            isRoutineOnly = true
        )
        return requireValidRowId(routineDao.insertExperience(container), "insertExperience")
    }

    private suspend fun cleanupExperienceIfEmptyRoutineContainerLocked(experienceId: Int) {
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

    private suspend fun ensureSubstanceCompanionExistsLocked(substanceName: String) {
        val existing = routineDao.getAllSubstanceCompanions()
        if (existing.any { it.substanceName == substanceName }) return
        val usedColors = existing.map { it.color.adaptiveColor }.toSet()
        val preferredColor = AdaptiveColor.entries
            .firstOrNull { it.isPreferred && it !in usedColors }
            ?: AdaptiveColor.entries.firstOrNull { it !in usedColors }
            ?: AdaptiveColor.entries.first()
        routineDao.insertSubstanceCompanion(
            SubstanceCompanion(substanceName = substanceName, color = preferredColor)
        )
    }

    private fun scheduleAlarmForOccurrence(scheduleId: Int, occ: ScheduledOccurrence) {
        val manager = alarmManager ?: return
        val pendingIntent = buildAlarmPendingIntent(
            scheduleId = scheduleId,
            slotId = occ.slotId,
            scheduledEpochMillis = occ.scheduledEpochMillis,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        recordScheduledAlarmKey(scheduleId, occ.slotId, occ.scheduledEpochMillis)
        val triggerAtMillis = occ.scheduledEpochMillis
        if (canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            } catch (_: SecurityException) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } else {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    private fun cancelAlarmForSchedule(
        scheduleId: Int,
        schedule: MedicationSchedule? = null,
        keepEntryKey: String? = null
    ) {
        val manager = alarmManager ?: return
        val trackedEntries = synchronized(alarmRegistryLock) {
            val prefKey = alarmPrefsKey(scheduleId)
            val current = alarmRegistryPrefs.getStringSet(prefKey, emptySet()).orEmpty()
            val toCancel = if (keepEntryKey == null) current else current.filterNot { it == keepEntryKey }
            if (keepEntryKey == null) {
                alarmRegistryPrefs.edit().remove(prefKey).apply()
            } else {
                val retained = current.filterTo(LinkedHashSet()) { it == keepEntryKey }
                alarmRegistryPrefs.edit().apply {
                    if (retained.isEmpty()) remove(prefKey) else putStringSet(prefKey, retained)
                }.apply()
            }
            toCancel
        }

        for (entry in trackedEntries) {
            val sep = entry.indexOf('|')
            if (sep <= 0) continue
            val epochMillis = entry.substring(0, sep).toLongOrNull() ?: continue
            val slotId = entry.substring(sep + 1)
            cancelPendingAlarmIntent(manager, scheduleId, slotId, epochMillis)
        }

        // 兼容取消尚未录入注册表的 slot 兜底槽位
        if (keepEntryKey == null) {
            val slotIds = buildSet {
                add("")
                schedule?.decodedSlots()?.forEach { add(it.id) }
            }
            for (slotId in slotIds) {
                cancelPendingAlarmIntent(manager, scheduleId, slotId, 0L)
            }
        }
    }

    private fun cancelPendingAlarmIntent(
        manager: AlarmManager,
        scheduleId: Int,
        slotId: String,
        scheduledEpochMillis: Long
    ) {
        val pendingIntent = buildAlarmPendingIntent(
            scheduleId = scheduleId,
            slotId = slotId,
            scheduledEpochMillis = scheduledEpochMillis,
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        manager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    private fun buildAlarmPendingIntent(
        scheduleId: Int,
        slotId: String,
        scheduledEpochMillis: Long,
        flags: Int
    ): PendingIntent? {
        val intent = Intent(appContext, RoutineAlarmReceiver::class.java).apply {
            action = RoutineNotificationHelper.ACTION_TRIGGER_SCHEDULE
            data = Uri.parse(
                "routine://alarm/$scheduleId/${Uri.encode(slotId)}/$scheduledEpochMillis"
            )
            putExtra(RoutineNotificationHelper.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(RoutineNotificationHelper.EXTRA_SLOT_ID, slotId)
            putExtra(RoutineNotificationHelper.EXTRA_SCHEDULED_MILLIS, scheduledEpochMillis)
        }
        return PendingIntent.getBroadcast(
            appContext,
            buildAlarmRequestCode(scheduleId, slotId, scheduledEpochMillis),
            intent,
            flags
        )
    }

    private fun buildAlarmRequestCode(
        scheduleId: Int,
        slotId: String,
        scheduledEpochMillis: Long
    ): Int {
        // 固定映射到 [0x1000_0000, 0x1FFF_FFFF] 正区间，避免与通知栏 ID 区间及 Int 溢出冲突
        val mixed = (scheduleId.toLong() * 0x9E37_79B9L) xor
            (slotId.hashCode().toLong() * 0x85EB_CA6BL) xor
            scheduledEpochMillis
        val masked = (mixed xor (mixed ushr 32)).toInt() and ALARM_REQUEST_CODE_MASK
        return ALARM_REQUEST_CODE_BASE or masked
    }

    private fun recordScheduledAlarmKey(
        scheduleId: Int,
        slotId: String,
        scheduledEpochMillis: Long
    ) {
        val entry = alarmRegistryKey(slotId, scheduledEpochMillis)
        synchronized(alarmRegistryLock) {
            val prefKey = alarmPrefsKey(scheduleId)
            val updated = alarmRegistryPrefs.getStringSet(prefKey, emptySet())
                .orEmpty()
                .toMutableSet()
            updated.add(entry)
            alarmRegistryPrefs.edit().putStringSet(prefKey, updated).apply()
        }
    }

    private fun alarmPrefsKey(scheduleId: Int): String = "sched_$scheduleId"

    private fun alarmRegistryKey(slotId: String, scheduledEpochMillis: Long): String =
        "$scheduledEpochMillis|$slotId"

    private fun requireValidRowId(rowId: Long, label: String): Int {
        require(rowId in 1L..Int.MAX_VALUE.toLong()) {
            "$label returned invalid or overflowed rowId: $rowId"
        }
        return rowId.toInt()
    }

    companion object {
        private const val TAG = "RoutineSchedulerMgr"
        private const val ALARM_REGISTRY_PREFS = "routine_alarm_registry"
        private const val ALARM_REQUEST_CODE_BASE = 0x1000_0000
        private const val ALARM_REQUEST_CODE_MASK = 0x0FFF_FFFF
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    }
}
