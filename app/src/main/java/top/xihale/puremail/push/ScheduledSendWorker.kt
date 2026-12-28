package top.xihale.puremail.push

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.WorkerParameters
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.util.runSuspendCatching

/**
 * WorkManager worker that boots the Rust mail engine if needed, drains due scheduled
 * send operations over SMTP + IMAP AppendSent, and re-arms the next scheduled wakeup.
 *
 * Requires [NetworkType.CONNECTED] so messages whose target time arrives while offline
 * automatically dispatch as soon as connectivity returns.
 */
class ScheduledSendWorker(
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
            container.mailRepository.drainDueSends(budgetMs = DRAIN_BUDGET_MS)
            container.reconcileScheduledSendAlarm()
            Log.i(TAG, "work=$id drained due scheduled sends")
            Result.success()
        }.getOrElse { err ->
            Log.w(TAG, "work=$id failed (${err::class.simpleName}), scheduling retry")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ScheduledSendWorker"
        private const val DRAIN_BUDGET_MS = 30_000
        const val IMMEDIATE_WORK_NAME = "puremail_scheduled_send_immediate"
        const val DELAYED_WORK_NAME = "puremail_scheduled_send_delayed"

        private val networkConstraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        fun enqueueImmediate(context: Context) = UniqueOneTimeWorkScheduler.enqueueImmediate(context, ScheduledSendWorker::class.java, IMMEDIATE_WORK_NAME, networkConstraints)

        fun scheduleDelayed(
            context: Context,
            delayMs: Long,
        ) = UniqueOneTimeWorkScheduler.scheduleDelayed(context, ScheduledSendWorker::class.java, DELAYED_WORK_NAME, delayMs, networkConstraints)

        fun cancel(context: Context) = UniqueOneTimeWorkScheduler.cancel(context, IMMEDIATE_WORK_NAME, DELAYED_WORK_NAME)
    }
}
