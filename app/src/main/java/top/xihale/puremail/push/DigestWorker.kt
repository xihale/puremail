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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.core.DigestItem
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.runSuspendCatching
import java.time.Instant
import java.time.ZoneId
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
            withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                container.settingsRepository.isLoaded.first { it }
            }
            val settings =
                if (container.settingsRepository.isLoaded.value) {
                    container.settingsRepository.settings.value
                } else {
                    container.settingsRepository.settings.value
                        .copy(appLockEnabled = true)
                }
            if (!shouldKeepDigestScheduled(settings)) {
                DigestAlarmReceiver.cancel(applicationContext)
                cancel(applicationContext)
                return Result.success()
            }

            val nowMs = System.currentTimeMillis()
            val currentHour =
                Instant
                    .ofEpochMilli(nowMs)
                    .atZone(ZoneId.systemDefault())
                    .hour
            val hasPermission = container.notificationHelper.hasNotificationPermission()
            if (shouldDeferDrain(hasPermission = hasPermission, settings = settings, currentHour = currentHour)) {
                val quietNow = NotificationPolicy.isSilentNow(settings, currentHour)
                Log.i(
                    TAG,
                    "work=$id deferring digest drain (hasPermission=$hasPermission, quietHours=$quietNow)",
                )
                if (shouldKeepDigestScheduled(settings)) {
                    val triggerAtMs =
                        if (quietNow) {
                            NotificationPolicy.advancePastQuietHours(nowMs, settings)
                        } else {
                            NotificationPolicy.nextDigestTriggerMillis(settings, nowMs)
                        }
                    DigestAlarmReceiver.scheduleNext(
                        context = applicationContext,
                        settings = settings,
                        nowMs = nowMs,
                        triggerAtMs = triggerAtMs,
                    )
                } else {
                    DigestAlarmReceiver.cancel(applicationContext)
                    cancel(applicationContext)
                }
                return Result.success()
            }

            if (!container.mailRepository.isBooted.value) {
                container.mailRepository.boot(prefetchUi = false)
            }

            val dueItems = container.mailRepository.drainDueDigestItems(nowMs)
            Log.i(TAG, "work=$id drained ${dueItems.size} due digest item(s)")

            if (dueItems.isNotEmpty()) {
                val groupedByAccount = filterDeliverableDigestItems(dueItems, settings)
                if (groupedByAccount.isNotEmpty()) {
                    withContext(NonCancellable) {
                        val accounts =
                            container.mailRepository.accounts.value.ifEmpty {
                                container.mailRepository.gateway.listAccounts()
                            }
                        val accountsById = accounts.associateBy { it.id }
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
            }

            if (shouldKeepDigestScheduled(settings)) {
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
        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L
        const val ONE_TIME_WORK_NAME = "puremail_digest_drain"
        const val PERIODIC_WORK_NAME = "puremail_digest_periodic_fallback"
        private const val FALLBACK_INTERVAL_HOURS = 6L

        internal fun shouldKeepDigestScheduled(settings: UserSettings): Boolean = settings.notificationsEnabled && settings.notificationDigestEnabled

        internal fun shouldDeferDrain(
            hasPermission: Boolean,
            settings: UserSettings,
            currentHour: Int,
        ): Boolean = !hasPermission || NotificationPolicy.isSilentNow(settings, currentHour)

        internal fun filterDeliverableDigestItems(
            items: List<DigestItem>,
            settings: UserSettings,
        ): Map<String, List<DigestItem>> =
            items
                .filterNot { it.message.email.accountId in settings.silencedAccountIds }
                .groupBy { it.message.email.accountId }

        fun enqueueImmediate(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<DigestWorker>()
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun schedulePeriodicFallback(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<DigestWorker>(
                    repeatInterval = FALLBACK_INTERVAL_HOURS,
                    repeatIntervalTimeUnit = TimeUnit.HOURS,
                ).setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                ).build()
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
