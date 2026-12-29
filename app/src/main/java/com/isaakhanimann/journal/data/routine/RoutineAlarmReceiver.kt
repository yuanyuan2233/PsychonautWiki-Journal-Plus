package com.isaakhanimann.journal.data.routine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.isaakhanimann.journal.data.room.DatabaseOpenState
import com.isaakhanimann.journal.data.room.DatabaseOpenStateHolder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

@AndroidEntryPoint
class RoutineAlarmReceiver : BroadcastReceiver() {

    @Inject
    lateinit var schedulerManager: RoutineSchedulerManager

    @Inject
    lateinit var databaseOpenStateHolder: DatabaseOpenStateHolder

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        if (databaseOpenStateHolder.state.value is DatabaseOpenState.Failed) {
            return
        }
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        if (userManager != null && !userManager.isUserUnlocked) return
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                withTimeout(ALARM_HANDLER_TIMEOUT_MS) {
                    when (action) {
                        RoutineNotificationHelper.ACTION_TRIGGER_SCHEDULE -> {
                            val scheduleId = intent.getIntExtra(RoutineNotificationHelper.EXTRA_SCHEDULE_ID, -1)
                            val slotId = intent.getStringExtra(RoutineNotificationHelper.EXTRA_SLOT_ID).orEmpty()
                            val scheduledMillis = intent.getLongExtra(RoutineNotificationHelper.EXTRA_SCHEDULED_MILLIS, -1L)
                            if (scheduleId > 0 && scheduledMillis > 0L) {
                                schedulerManager.handleAlarmTrigger(
                                    scheduleId = scheduleId,
                                    slotId = slotId,
                                    scheduledEpochMillis = scheduledMillis
                                )
                            }
                        }

                        RoutineNotificationHelper.ACTION_CONFIRM_DOSE -> {
                            val ingestionId = intent.getIntExtra(RoutineNotificationHelper.EXTRA_INGESTION_ID, -1)
                            val notificationId = intent.getIntExtra(RoutineNotificationHelper.EXTRA_NOTIFICATION_ID, 0)
                            if (ingestionId > 0) {
                                schedulerManager.confirmDose(ingestionId, notificationId)
                            }
                        }

                        RoutineNotificationHelper.ACTION_SKIP_DOSE -> {
                            val ingestionId = intent.getIntExtra(RoutineNotificationHelper.EXTRA_INGESTION_ID, -1)
                            val notificationId = intent.getIntExtra(RoutineNotificationHelper.EXTRA_NOTIFICATION_ID, 0)
                            if (ingestionId > 0) {
                                schedulerManager.skipOrDeleteRoutineIngestion(ingestionId, notificationId)
                            }
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "RoutineAlarmReceiver timed out after ${ALARM_HANDLER_TIMEOUT_MS}ms on action=$action", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "RoutineAlarmReceiver failed on action=$action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "RoutineAlarmReceiver"
        internal const val ALARM_HANDLER_TIMEOUT_MS = 8_000L
        private val SUPPORTED_ACTIONS = setOf(
            RoutineNotificationHelper.ACTION_TRIGGER_SCHEDULE,
            RoutineNotificationHelper.ACTION_CONFIRM_DOSE,
            RoutineNotificationHelper.ACTION_SKIP_DOSE
        )
        private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "Uncaught exception in RoutineAlarmReceiver scope", throwable)
        }
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    }
}
