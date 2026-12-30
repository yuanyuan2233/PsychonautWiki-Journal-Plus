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
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import dagger.Lazy
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.DistinctColorSelector
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.room.experiences.entities.TimeAnchorMode
import com.isaakhanimann.journal.data.room.experiences.relations.ExperienceWithIngestions
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.data.room.v2.MemoryTriggerSource
import com.isaakhanimann.journal.data.substances.UnifiedSubstanceResolver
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
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

@Singleton
class RoutineSchedulerManager private constructor(
    private val appContext: Context,
    private val appDatabase: AppDatabase,
    private val routineDao: RoutineDao,
    private val substanceRepository: SubstanceRepository,
    private val userPreferences: UserPreferences,
    private val notificationHelper: RoutineNotificationHelper,
    private val reminderController: MedicationReminderController,
    private val actionCoordinator: Lazy<MedicationActionCoordinator>,
    private val formulationLookup: suspend (String) -> ClinicalFormulationDto?,
    private val unifiedSubstanceResolver: UnifiedSubstanceResolver? = null,
) {
    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        appDatabase: AppDatabase,
        routineDao: RoutineDao,
        substanceRepository: SubstanceRepository,
        userPreferences: UserPreferences,
        notificationHelper: RoutineNotificationHelper,
        reminderController: MedicationReminderController,
        actionCoordinator: Lazy<MedicationActionCoordinator>,
        clinicalCatalogReader: ClinicalDrugCatalogReader,
        unifiedSubstanceResolver: UnifiedSubstanceResolver,
    ) : this(
        appContext = appContext,
        appDatabase = appDatabase,
        routineDao = routineDao,
        substanceRepository = substanceRepository,
        userPreferences = userPreferences,
        notificationHelper = notificationHelper,
        reminderController = reminderController,
        actionCoordinator = actionCoordinator,
        formulationLookup = { fid ->
            try {
                clinicalCatalogReader.getFormulationById(fid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        },
        unifiedSubstanceResolver = unifiedSubstanceResolver,
    )

    constructor(
        appContext: Context,
        appDatabase: AppDatabase,
        routineDao: RoutineDao,
        substanceRepository: SubstanceRepository,
        userPreferences: UserPreferences,
        notificationHelper: RoutineNotificationHelper,
        reminderController: MedicationReminderController,
        actionCoordinator: Lazy<MedicationActionCoordinator>,
    ) : this(
        appContext = appContext,
        appDatabase = appDatabase,
        routineDao = routineDao,
        substanceRepository = substanceRepository,
        userPreferences = userPreferences,
        notificationHelper = notificationHelper,
        reminderController = reminderController,
        actionCoordinator = actionCoordinator,
        formulationLookup = { null },
    )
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
            actionCoordinator.get().confirmRoutineIngestionById(ingestionId)
            notificationHelper.cancelNotificationById(notificationId)
        }
    }

    suspend fun markDoseUnconfirmed(ingestionId: Int) {
        withSyncLock {
            actionCoordinator.get().unconfirmRoutineIngestionById(ingestionId)
        }
    }

    suspend fun skipOrDeleteRoutineIngestion(ingestionId: Int, notificationId: Int = 0) {
        withSyncLock {
            actionCoordinator.get().deleteIngestionWithInventory(ingestionId)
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
            actionCoordinator.get().confirmAllUnconfirmedRoutineIngestions()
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

    suspend fun refreshAlarmsForSchedule(scheduleId: Int, now: Instant = Instant.now()) {
        withSyncLock {
            val schedule = routineDao.getSchedule(scheduleId)
            if (schedule == null || !schedule.isEnabled) {
                cancelAlarmForSchedule(scheduleId, schedule)
                return@withSyncLock
            }
            val localizedContext = notificationHelper.getLocalizedContext()
            notificationHelper.ensureNotificationChannel(localizedContext)
            val catchUpDays = userPreferences.routineCatchUpDaysFlow.first()
            reconcileSingleScheduleLocked(
                schedule = schedule,
                now = now,
                catchUpDays = catchUpDays,
                notifyLiveTargetMillis = null,
                localizedContext = localizedContext,
                zoneId = ZoneId.systemDefault()
            )
        }
    }

    private suspend fun cancelAllAlarmsLocked() {
        val allSchedules = routineDao.getAllSchedulesSorted()
        for (schedule in allSchedules) {
            cancelAlarmForSchedule(schedule.id, schedule)
        }
    }

    private fun resolveEffectiveZoneId(
        schedule: MedicationSchedule,
        systemZone: ZoneId = ZoneId.systemDefault()
    ): ZoneId {
        return when (schedule.timeAnchorMode) {
            TimeAnchorMode.LOCAL_WALL_CLOCK -> systemZone
            TimeAnchorMode.FIXED_INTERVAL_UTC -> {
                if (schedule.recurrenceType == RecurrenceType.EVERY_N_MINUTES) {
                    ZoneOffset.UTC
                } else {
                    systemZone.rules.getOffset(schedule.createdAt)
                }
            }
        }
    }

    private suspend fun resolveSubstanceForIngestion(
        substanceName: String,
        scheduleCustomHalfLifeHours: Double?
    ) = if (unifiedSubstanceResolver != null) {
        val customSubstances = runCatching {
            appDatabase.experienceDao().getAllCustomSubstances()
        }.getOrDefault(emptyList())
        unifiedSubstanceResolver.resolveSubstance(
            substanceName = substanceName,
            customSubstances = customSubstances,
            scheduleCustomHalfLifeHours = scheduleCustomHalfLifeHours
        ) ?: substanceRepository.getSubstance(substanceName)
    } else {
        substanceRepository.getSubstance(substanceName)
    }

    suspend fun getSmartWindowHoursForIngestion(ingestion: Ingestion): Double? {
        val schedule = ingestion.routineScheduleId?.let { routineDao.getSchedule(it) }
        val substance = resolveSubstanceForIngestion(
            substanceName = ingestion.substanceName,
            scheduleCustomHalfLifeHours = schedule?.customHalfLifeHours
        )
        return SmartExperienceSelector.resolveSmartWindowHours(
            customHalfLifeHours = schedule?.customHalfLifeHours,
            substance = substance,
            route = ingestion.administrationRoute
        )
    }

    suspend fun getInteractionWashoutHoursForIngestion(ingestion: Ingestion): Double {
        val schedule = ingestion.routineScheduleId?.let { routineDao.getSchedule(it) }
        val substance = resolveSubstanceForIngestion(
            substanceName = ingestion.substanceName,
            scheduleCustomHalfLifeHours = schedule?.customHalfLifeHours
        )
        val baseWashout = SmartExperienceSelector.resolveInteractionWashoutHours(
            customHalfLifeHours = schedule?.customHalfLifeHours,
            substance = substance,
            route = ingestion.administrationRoute
        )
        val explicitFormId = ingestion.formulationId?.trim()?.takeIf { it.isNotEmpty() }
            ?: schedule?.formulationId?.trim()?.takeIf { it.isNotEmpty() }
        val clinicalForm = explicitFormId?.let { fid ->
            formulationLookup(fid)
        } ?: return baseWashout
        val relExtra = clinicalForm.releaseDurationHours.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val hasUserHalfLifeOverride = (schedule?.customHalfLifeHours?.takeIf { it.isFinite() && it > 0.0 } != null) ||
            (unifiedSubstanceResolver?.hasCustomPkHalfLife(ingestion.substanceName) == true)
        if (hasUserHalfLifeOverride) {
            // 用户显式自定义半衰期（包括主动调短）时，仅累加剂型释药时长，不再用临床默认半衰期覆盖
            return (baseWashout + relExtra).coerceAtMost(SmartExperienceSelector.MAX_INTERACTION_WASHOUT_HOURS)
        }
        val hlWashout = clinicalForm.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }?.let { it * 5.0 } ?: 0.0
        val formWashout = (relExtra + hlWashout).coerceAtMost(SmartExperienceSelector.MAX_INTERACTION_WASHOUT_HOURS)
        return maxOf(baseWashout, formWashout)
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
        val effectiveZone = resolveEffectiveZoneId(schedule, zoneId)
        val windowStart = now.minus(Duration.ofDays(catchUpDays.coerceIn(1, 30).toLong()))
        val dueOccurrences = RecurrenceCalculator.getOccurrencesInRange(
            schedule = schedule,
            fromInclusive = windowStart,
            toInclusive = now,
            zoneId = effectiveZone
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
                zoneId = effectiveZone
            )
        }

        // 处理已推迟（SNOOZED）的待核对提醒：已过窗口推进至 MISSED_WINDOW 不弹窗；未过期且到点则 CAS 恢复 DUE 写审计链并按非陈旧窗口唤醒
        val nowMillis = now.toEpochMilli()
        val earliestFutureSnooze = processSnoozedOccurrencesLocked(
            schedule = schedule,
            now = now,
            nowMillis = nowMillis,
            notifyLiveTargetMillis = notifyLiveTargetMillis,
            zoneId = effectiveZone
        )

        val next = RecurrenceCalculator.getNextOccurrenceAfter(
            schedule = schedule,
            afterExclusive = now,
            zoneId = effectiveZone
        )
        val nextAlarmTarget: Pair<String, Long>? = selectEarlierAlarmTarget(
            nextRecurrenceSlotId = next?.slotId,
            nextRecurrenceEpochMillis = next?.scheduledEpochMillis,
            earliestSnoozeSlotId = earliestFutureSnooze?.slotId,
            earliestSnoozeUntilMillis = earliestFutureSnooze?.snoozeUntil
        )
        if (nextAlarmTarget != null) {
            val (targetSlotId, targetMillis) = nextAlarmTarget
            cancelAlarmForSchedule(
                schedule.id,
                schedule,
                keepEntryKey = alarmRegistryKey(targetSlotId, targetMillis)
            )
            scheduleAlarmAt(schedule.id, targetSlotId, targetMillis)
        } else {
            cancelAlarmForSchedule(schedule.id, schedule)
        }
    }

    private suspend fun processSnoozedOccurrencesLocked(
        schedule: MedicationSchedule,
        now: Instant,
        nowMillis: Long,
        notifyLiveTargetMillis: Long?,
        zoneId: ZoneId
    ): RoutineOccurrence? {
        val snoozed = routineDao.getOccurrencesForSchedule(schedule.id).filter { occ ->
            occ.memoryState == MedicationMemoryState.SNOOZED &&
                occ.status == RoutineOccurrenceStatus.RECORDED_UNCONFIRMED &&
                occ.snoozeUntil != null
        }
        if (snoozed.isEmpty()) return null

        val decodedSlots = schedule.decodedSlots()
        val transitionDao = appDatabase.memoryTransitionDao()
        var earliestFuture: RoutineOccurrence? = null
        for (occ in snoozed) {
            val snoozeUntil = occ.snoozeUntil ?: continue
            val nextScheduledMillis = RecurrenceCalculator.getNextOccurrenceAfter(
                schedule = schedule,
                afterExclusive = Instant.ofEpochMilli(occ.scheduledEpochMillis),
                zoneId = zoneId
            )?.scheduledEpochMillis
            val expireAtMillis = nextScheduledMillis
                ?.takeIf { it > occ.scheduledEpochMillis }
                ?: (occ.scheduledEpochMillis + DEFAULT_SNOOZE_EXPIRE_WINDOW_MILLIS)

            // 1. 已跨过下一班或 24h 过期边界：静默推进至 MISSED_WINDOW，杜绝过期幽灵弹窗与二次确认扣库存
            if (nowMillis >= expireAtMillis) {
                appDatabase.withTransaction {
                    val updatedRows = routineDao.updateOccurrenceMemoryState(
                        id = occ.id,
                        expectedVersion = occ.stateVersion,
                        memoryState = MedicationMemoryState.MISSED_WINDOW,
                        status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                        snoozeUntil = null,
                        alarmDeliveredAt = occ.alarmDeliveredAt,
                        graceWindowEnd = occ.graceWindowEnd,
                        handledAt = now
                    )
                    if (updatedRows > 0) {
                        transitionDao.insert(
                            MemoryStateTransition(
                                profileId = schedule.profileId,
                                scheduleId = schedule.id,
                                occurrenceId = occ.id,
                                ingestionId = occ.ingestionId,
                                fromState = MedicationMemoryState.SNOOZED,
                                toState = MedicationMemoryState.MISSED_WINDOW,
                                eventType = "SNOOZE_WINDOW_EXPIRED",
                                triggerSource = MemoryTriggerSource.SYSTEM,
                                createdAt = nowMillis
                            )
                        )
                    }
                }
                continue
            }

            if (snoozeUntil <= nowMillis) {
                val renotifyInfo = appDatabase.withTransaction {
                    val updatedRows = routineDao.updateOccurrenceMemoryState(
                        id = occ.id,
                        expectedVersion = occ.stateVersion,
                        memoryState = MedicationMemoryState.DUE,
                        status = RoutineOccurrenceStatus.RECORDED_UNCONFIRMED,
                        snoozeUntil = null,
                        alarmDeliveredAt = nowMillis,
                        graceWindowEnd = occ.graceWindowEnd,
                        handledAt = now
                    )
                    if (updatedRows <= 0) return@withTransaction null
                    transitionDao.insert(
                        MemoryStateTransition(
                            profileId = schedule.profileId,
                            scheduleId = schedule.id,
                            occurrenceId = occ.id,
                            ingestionId = occ.ingestionId,
                            fromState = MedicationMemoryState.SNOOZED,
                            toState = MedicationMemoryState.DUE,
                            eventType = "SNOOZE_WAKEUP",
                            triggerSource = MemoryTriggerSource.SYSTEM,
                            createdAt = nowMillis
                        )
                    )
                    val ing = occ.ingestionId?.let { routineDao.getIngestionById(it) }
                    val customUnit = (ing?.customUnitId ?: schedule.customUnitId)
                        ?.let { routineDao.getCustomUnitById(it) }
                    val slot = decodedSlots.firstOrNull { it.id == occ.slotId }
                        ?: decodedSlots.firstOrNull()
                        ?: ScheduleTimeSlot(id = occ.slotId, hour = 0, minute = 0)
                    if (ing != null) {
                        Triple(ing, slot, customUnit)
                    } else {
                        null
                    }
                }
                val isLiveOrFreshWakeup = (notifyLiveTargetMillis != null && notifyLiveTargetMillis == snoozeUntil) ||
                    (nowMillis - snoozeUntil in 0L..SNOOZE_FRESH_NOTIFY_WINDOW_MILLIS)
                if (renotifyInfo != null && schedule.notifyOnTrigger && isLiveOrFreshWakeup) {
                    val (ing, slot, customUnit) = renotifyInfo
                    val isMuted = try {
                        reminderController.isReminderMuted(
                            occurrenceId = occ.id,
                            scheduleId = schedule.id,
                            profileId = schedule.profileId,
                            nowEpochMillis = nowMillis
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to check mute state on snooze wakeup; failing closed", e)
                        true
                    }
                    if (!isMuted) {
                        notificationHelper.showReminderNotification(
                            ingestionId = ing.id,
                            experienceId = ing.experienceId,
                            schedule = schedule,
                            slot = slot,
                            scheduledInstant = Instant.ofEpochMilli(occ.scheduledEpochMillis),
                            customUnit = customUnit
                        )
                    }
                }
            } else {
                val currentBest = earliestFuture?.snoozeUntil
                if (currentBest == null || snoozeUntil < currentBest) {
                    earliestFuture = occ
                }
            }
        }
        return earliestFuture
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
                scheduledEpochMillis = occ.scheduledEpochMillis,
                profileId = schedule.profileId,
                formulationId = schedule.formulationId,
                variantId = schedule.variantId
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
        val distinctColor = DistinctColorSelector.pickMostDistinctColor(
            usedColors = existing.map { it.color },
            preferPreferredColors = true
        )
        routineDao.insertSubstanceCompanion(
            SubstanceCompanion(substanceName = substanceName, color = distinctColor)
        )
    }

    private fun scheduleAlarmAt(scheduleId: Int, slotId: String, triggerAtMillis: Long) {
        val manager = alarmManager ?: return
        val pendingIntent = buildAlarmPendingIntent(
            scheduleId = scheduleId,
            slotId = slotId,
            scheduledEpochMillis = triggerAtMillis,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        recordScheduledAlarmKey(scheduleId, slotId, triggerAtMillis)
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
        private const val DEFAULT_SNOOZE_EXPIRE_WINDOW_MILLIS = 24L * 3600L * 1000L
        private const val SNOOZE_FRESH_NOTIFY_WINDOW_MILLIS = 15L * 60L * 1000L
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

        internal fun selectEarlierAlarmTarget(
            nextRecurrenceSlotId: String?,
            nextRecurrenceEpochMillis: Long?,
            earliestSnoozeSlotId: String?,
            earliestSnoozeUntilMillis: Long?
        ): Pair<String, Long>? {
            val hasNext = nextRecurrenceSlotId != null && nextRecurrenceEpochMillis != null
            val hasSnooze = earliestSnoozeSlotId != null && earliestSnoozeUntilMillis != null
            return when {
                hasSnooze && hasNext -> {
                    if (earliestSnoozeUntilMillis!! < nextRecurrenceEpochMillis!!) {
                        earliestSnoozeSlotId!! to earliestSnoozeUntilMillis
                    } else {
                        nextRecurrenceSlotId!! to nextRecurrenceEpochMillis
                    }
                }
                hasSnooze -> earliestSnoozeSlotId!! to earliestSnoozeUntilMillis!!
                hasNext -> nextRecurrenceSlotId!! to nextRecurrenceEpochMillis!!
                else -> null
            }
        }
    }
}
