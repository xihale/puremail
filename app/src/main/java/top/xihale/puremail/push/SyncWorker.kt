package top.xihale.puremail.push

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetUpdater
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager background sync worker that checks for new mail
 * and surfaces due reminders when the foreground push service is not running.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? PureMailApp ?: return Result.failure()
        val container = app.container
        return syncMutex.withLock {
            runSuspendCatching {
                val startMs = System.currentTimeMillis()
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot(prefetchUi = false)
                }
                val targetAccountId = inputData.getString(KEY_TARGET_ACCOUNT_ID)?.takeIf { it.isNotBlank() }
                val targetMailbox = inputData.getString(KEY_TARGET_MAILBOX)?.takeIf { it.isNotBlank() }
                val targetUid = inputData.getLong(KEY_TARGET_UID, -1L).takeIf { it >= 0L }
                val newMessages = if (targetAccountId != null) {
                    container.mailRepository.checkNewMailForAccount(
                        accountId = targetAccountId,
                        budgetMs = 15_000,
                    )
                } else {
                    container.mailRepository.checkNewMail(budgetMs = 15_000)
                }
                val elapsedMs = System.currentTimeMillis() - startMs
                val settings = container.settingsRepository.settings.value
                Log.i(
                    TAG,
                    "work=${id} checkNewMail returned ${newMessages.size} message(s) in ${elapsedMs}ms " +
                        "(targetAccount=${targetAccountId != null}, mailbox=${targetMailbox ?: "*"}, uid=${targetUid ?: -1}); " +
                        "notificationsEnabled=${settings.notificationsEnabled}, " +
                        "hasPermission=${container.notificationHelper.hasNotificationPermission()}",
                )
                if (newMessages.isNotEmpty()) {
                    pendingNewMailQueue.enqueue(newMessages)
                }
                val toNotify = pendingNewMailQueue.snapshot()
                if (toNotify.isNotEmpty()) {
                    // Retain unacknowledged messages until notifyNewMail succeeds so retries
                    // never silently drop notifications after checkNewMail advances core state.
                    withContext(NonCancellable) {
                        val accounts = container.mailRepository.accounts.value.ifEmpty {
                            container.mailRepository.gateway.listAccounts()
                        }
                        val accountsById = accounts.associateBy { it.id }
                        val streamRules = runCatching { container.mailRepository.listStreamRules() }
                            .getOrDefault(emptyList())
                        container.notificationHelper.notifyNewMail(
                            messages = toNotify,
                            accounts = accountsById,
                            settings = settings,
                            streamRules = streamRules,
                        )
                        pendingNewMailQueue.acknowledge(toNotify.map { it.email.id }.toSet())
                    }
                }
                container.mailRepository.surfaceDueReminders()
                PureMailWidgetUpdater.requestUpdate(applicationContext)
                Result.success()
            }.getOrElse { err ->
                Log.w(TAG, "work=${id} failed (${err::class.simpleName}), scheduling retry")
                Result.retry()
            }
        }
    }

    internal class PendingNewMailQueue(
        private val maxEntries: Int = 50,
    ) {
        private val pending = LinkedHashMap<String, NewMessage>()

        @Synchronized
        fun enqueue(messages: List<NewMessage>) {
            for (msg in messages) {
                pending[msg.email.id] = msg
            }
            while (pending.size > maxEntries) {
                val oldestKey = pending.keys.firstOrNull() ?: break
                pending.remove(oldestKey)
            }
        }

        @Synchronized
        fun snapshot(): List<NewMessage> = pending.values.toList()

        @Synchronized
        fun acknowledge(emailIds: Set<String>) {
            for (id in emailIds) {
                pending.remove(id)
            }
        }
    }

    companion object {
        private const val TAG = "SyncWorker"
        private val syncMutex = Mutex()
        private val pendingNewMailQueue = PendingNewMailQueue()
        const val PERIODIC_WORK_NAME = "puremail_periodic_sync"
        const val ONE_TIME_WORK_NAME = "puremail_immediate_sync"
        const val KEY_TARGET_ACCOUNT_ID = "target_account_id"
        const val KEY_TARGET_MAILBOX = "target_mailbox"
        const val KEY_TARGET_UID = "target_uid"

        fun enqueueImmediate(
            context: Context,
            targetAccountId: String? = null,
            targetMailbox: String? = null,
            targetUid: Long? = null,
        ) {
            SyncScheduler(context.applicationContext).triggerImmediateSync(
                targetAccountId = targetAccountId,
                targetMailbox = targetMailbox,
                targetUid = targetUid,
            )
        }
    }
}

class SyncScheduler(private val context: Context) {
    private val appContext: Context = context.applicationContext

    private val workManager: WorkManager
        get() = WorkManager.getInstance(appContext)

    /**
     * Single source of truth for background mail delivery mode.
     * Ensures at most one active wakeup mechanism is scheduled so Doze/battery aren't drained:
     * - Notifications disabled -> stop FGS, disable IDLE watch, cancel periodic sync.
     * - UnifiedPush / PushRelay active -> stop FGS, disable IDLE watch, 6h safety fallback only.
     * - Instant Push (IMAP IDLE FGS) -> sync PushPreferences, start FGS, enable IDLE watch, cancel periodic sync.
     * - Polling mode (backgroundSyncEnabled) -> stop FGS, disable IDLE watch, 30m battery-friendly periodic sync.
     * - Manual only -> stop FGS, disable IDLE watch, cancel periodic sync.
     */
    fun reconcile(
        settings: UserSettings,
        mailRepository: MailRepository? = null,
    ) {
        PushAlarmReceiver.cancel(appContext)

        when (resolveBackgroundDeliveryMode(settings)) {
            BackgroundDeliveryMode.UNIFIED_PUSH -> {
                PushPreferences.setEnabled(appContext, false)
                PushService.stop(appContext)
                mailRepository?.setBackgroundWatch(false)
                schedulePeriodicSync(
                    intervalMinutes = PUSH_RELAY_FALLBACK_INTERVAL_MINUTES,
                    forceUpdate = true,
                )
            }
            BackgroundDeliveryMode.INSTANT_PUSH -> {
                PushPreferences.setEnabled(appContext, true)
                try {
                    PushService.start(appContext)
                } catch (_: IllegalStateException) {
                    PushService.notifyStopped(appContext)
                }
                mailRepository?.setBackgroundWatch(true)
                cancelPeriodicSync()
            }
            BackgroundDeliveryMode.PERIODIC_POLL -> {
                PushPreferences.setEnabled(appContext, false)
                PushService.stop(appContext)
                mailRepository?.setBackgroundWatch(false)
                val intervalMinutes = settings.backgroundSyncIntervalMinutes.coerceIn(1, 60).toLong()
                if (intervalMinutes < WORK_MANAGER_MIN_INTERVAL_MINUTES) {
                    cancelPeriodicSync()
                    PushAlarmReceiver.schedule(appContext, intervalMinutes)
                } else {
                    schedulePeriodicSync(
                        intervalMinutes = intervalMinutes,
                        forceUpdate = true,
                    )
                }
            }
            BackgroundDeliveryMode.OFF -> {
                PushPreferences.setEnabled(appContext, false)
                PushService.stop(appContext)
                mailRepository?.setBackgroundWatch(false)
                cancelPeriodicSync()
            }
        }
    }

    fun schedulePeriodicSync(
        intervalMinutes: Long = DEFAULT_POLLING_INTERVAL_MINUTES,
        forceUpdate: Boolean = false,
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<SyncWorker>(
            repeatInterval = intervalMinutes.coerceAtLeast(15L),
            repeatIntervalTimeUnit = TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS,
            )
            .build()

        workManager.enqueueUniquePeriodicWork(
            SyncWorker.PERIODIC_WORK_NAME,
            if (forceUpdate) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancelPeriodicSync() {
        workManager.cancelUniqueWork(SyncWorker.PERIODIC_WORK_NAME)
    }

    fun triggerImmediateSync(
        targetAccountId: String? = null,
        targetMailbox: String? = null,
        targetUid: Long? = null,
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val data = workDataOf(
            SyncWorker.KEY_TARGET_ACCOUNT_ID to targetAccountId,
            SyncWorker.KEY_TARGET_MAILBOX to targetMailbox,
            SyncWorker.KEY_TARGET_UID to (targetUid ?: -1L),
        )
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS,
            )
            .build()
        workManager.enqueueUniqueWork(
            SyncWorker.ONE_TIME_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }

    companion object {
        const val WORK_MANAGER_MIN_INTERVAL_MINUTES = 15L
        const val DEFAULT_POLLING_INTERVAL_MINUTES = 30L
        const val PUSH_RELAY_FALLBACK_INTERVAL_MINUTES = 360L

        fun reconcile(
            context: Context,
            settings: UserSettings,
            mailRepository: MailRepository? = null,
        ) {
            SyncScheduler(context.applicationContext).reconcile(
                settings = settings,
                mailRepository = mailRepository,
            )
        }
    }
}
