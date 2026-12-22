package top.xihale.puremail.push

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.util.runSuspendCatching
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker that drains due rows from the SQLite `digest_queue`
 * and posts one quiet grouped digest summary notification per account on `CHANNEL_DIGEST`.
 */
class DigestWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? PureMailApp ?: return Result.failure()
        val container = app.container
        return runSuspendCatching {
            val settings = container.settingsRepository.settings.value
            if (!settings.notificationsEnabled) {
                DigestAlarmReceiver.cancel(applicationContext)
                cancel(applicationContext)
                return Result.success()
            }

            if (!container.mailRepository.isBooted.value) {
                container.mailRepository.boot(prefetchUi = false)
            }

            val nowMs = System.currentTimeMillis()
            val dueItems = container.mailRepository.drainDueDigestItems(nowMs)
            Log.i(TAG, "work=$id drained ${dueItems.size} due digest item(s)")

            if (dueItems.isNotEmpty()) {
                withContext(NonCancellable) {
                    val accounts = container.mailRepository.accounts.value.ifEmpty {
                        container.mailRepository.gateway.listAccounts()
                    }
                    val accountsById = accounts.associateBy { it.id }
                    val groupedByAccount = dueItems.groupBy { it.message.email.accountId }
                    for ((accountId, items) in groupedByAccount) {
                        container.notificationHelper.postDigestSummaryNotification(
                            accountId = accountId,
                            account = accountsById[accountId],
                            items = items,
                            settings = settings,
                        )
                    }
                }
            }

            val keepScheduled = settings.notificationDigestEnabled ||
                container.mailRepository.hasScheduledDigestActivity()
            if (keepScheduled) {
                DigestAlarmReceiver.scheduleNext(applicationContext, settings, nowMs)
            } else {
                DigestAlarmReceiver.cancel(applicationContext)
                cancel(applicationContext)
            }
            Result.success()
        }.getOrElse { err ->
            Log.w(TAG, "work=$id failed (${err::class.simpleName}), scheduling retry")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "DigestWorker"
        const val ONE_TIME_WORK_NAME = "puremail_digest_drain"
        const val PERIODIC_WORK_NAME = "puremail_digest_periodic_fallback"
        private const val FALLBACK_INTERVAL_HOURS = 6L

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<DigestWorker>()
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun schedulePeriodicFallback(context: Context) {
            val request = PeriodicWorkRequestBuilder<DigestWorker>(
                repeatInterval = FALLBACK_INTERVAL_HOURS,
                repeatIntervalTimeUnit = TimeUnit.HOURS,
            )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(ONE_TIME_WORK_NAME)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }
}
