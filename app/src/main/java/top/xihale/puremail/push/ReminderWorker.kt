package top.xihale.puremail.push

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetUpdater
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker that boots the Rust mail engine if needed, surfaces due snooze and
 * follow-up reminders, posts reminder notifications, and re-arms the next wakeup alarm.
 *
 * Runs with [NetworkType.NOT_REQUIRED] so due reminders alert reliably even while offline.
 */
class ReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? PureMailApp ?: return Result.failure()
        val container = app.container
        return runSuspendCatching {
            if (!container.mailRepository.isBooted.value) {
                container.mailRepository.boot(prefetchUi = false)
            }
            val due = container.notificationRouter.processDueReminders()
            container.reconcileReminderAlarm(minDelayIfPastMs = PAST_DUE_REARM_FLOOR_MS)
            if (due.isNotEmpty()) {
                PureMailWidgetUpdater.requestUpdate(applicationContext)
            }
            Log.i(TAG, "work=$id processed ${due.size} due reminder(s)")
            Result.success()
        }.getOrElse { err ->
            Log.w(TAG, "work=$id failed (${err::class.simpleName}), scheduling retry")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ReminderWorker"
        internal const val PAST_DUE_REARM_FLOOR_MS = 15L * 60_000L
        const val IMMEDIATE_WORK_NAME = "puremail_reminder_immediate"
        const val DELAYED_WORK_NAME = "puremail_reminder_delayed"

        internal val offlineConstraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()

        fun enqueueImmediate(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<ReminderWorker>()
                    .setConstraints(offlineConstraints)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun scheduleDelayed(
            context: Context,
            delayMs: Long,
        ) {
            val request =
                OneTimeWorkRequestBuilder<ReminderWorker>()
                    .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .setConstraints(offlineConstraints)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                DELAYED_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
            wm.cancelUniqueWork(DELAYED_WORK_NAME)
        }
    }
}
