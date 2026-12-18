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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.core.NewMessage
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
            runCatching {
                val startMs = System.currentTimeMillis()
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot()
                }
                val newMessages = container.mailRepository.checkNewMail(budgetMs = 15_000)
                val elapsedMs = System.currentTimeMillis() - startMs
                val settings = container.settingsRepository.settings.value
                Log.i(
                    TAG,
                    "work=${id} checkNewMail returned ${newMessages.size} message(s) in ${elapsedMs}ms; " +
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
                        container.notificationHelper.notifyNewMail(
                            messages = toNotify,
                            accounts = accountsById,
                            settings = settings,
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

        fun enqueueImmediate(context: Context) {
            SyncScheduler(context.applicationContext).triggerImmediateSync()
        }
    }
}

class SyncScheduler(private val context: Context) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context.applicationContext)

    fun schedulePeriodicSync(
        intervalMinutes: Long = 15L,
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

    fun triggerImmediateSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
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
}
