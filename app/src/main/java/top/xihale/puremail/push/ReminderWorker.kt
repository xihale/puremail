package top.xihale.puremail.push

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetUpdater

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
            withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                container.settingsRepository.isLoaded.first { it }
            }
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
        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L
        internal const val PAST_DUE_REARM_FLOOR_MS = 15L * 60_000L
        const val IMMEDIATE_WORK_NAME = "puremail_reminder_immediate"
        const val DELAYED_WORK_NAME = "puremail_reminder_delayed"

        internal val offlineConstraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()

        fun enqueueImmediate(context: Context) = UniqueOneTimeWorkScheduler.enqueueImmediate(context, ReminderWorker::class.java, IMMEDIATE_WORK_NAME, offlineConstraints)

        fun scheduleDelayed(
            context: Context,
            delayMs: Long,
        ) = UniqueOneTimeWorkScheduler.scheduleDelayed(context, ReminderWorker::class.java, DELAYED_WORK_NAME, delayMs, offlineConstraints)

        fun cancel(context: Context) = UniqueOneTimeWorkScheduler.cancel(context, IMMEDIATE_WORK_NAME, DELAYED_WORK_NAME)
    }
}
