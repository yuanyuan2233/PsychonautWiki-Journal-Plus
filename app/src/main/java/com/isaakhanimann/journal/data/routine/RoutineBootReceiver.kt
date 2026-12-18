package com.isaakhanimann.journal.data.routine

import android.app.AlarmManager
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
class RoutineBootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var schedulerManager: RoutineSchedulerManager

    @Inject
    lateinit var databaseOpenStateHolder: DatabaseOpenStateHolder

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        if (databaseOpenStateHolder.state.value is DatabaseOpenState.Failed) return
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        if (userManager != null && !userManager.isUserUnlocked) return
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                withTimeout(RECONCILE_TIMEOUT_MS) {
                    schedulerManager.reconcileAndRescheduleAll()
                }
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "reconcileAndRescheduleAll timed out after ${RECONCILE_TIMEOUT_MS}ms on action=$action", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "reconcileAndRescheduleAll failed on action=$action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "RoutineBootReceiver"
        internal const val RECONCILE_TIMEOUT_MS = 8_000L
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
        private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "Uncaught exception in RoutineBootReceiver scope", throwable)
        }
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    }
}
