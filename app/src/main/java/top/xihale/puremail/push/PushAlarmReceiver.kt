package top.xihale.puremail.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp

/**
 * Wake-up broadcast receiver used when the user explicitly chooses a short (< 15 minute)
 * background auto-refresh interval, since WorkManager enforces a 15-minute minimum period.
 * Uses Doze-friendly `setAndAllowWhileIdle` (no `SCHEDULE_EXACT_ALARM` permission required).
 */
class PushAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val appContext = context.applicationContext
        val app =
            appContext as? PureMailApp ?: run {
                cancel(appContext)
                return
            }
        val pending = goAsync()
        scope.launch {
            try {
                val container = app.container
                withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                    container.settingsRepository.isLoaded.first { it }
                }
                val settings = container.settingsRepository.settings.value
                val intervalMinutes = settings.backgroundSyncIntervalMinutes
                val shouldRun =
                    settings.setupGuideCompleted &&
                        resolveBackgroundDeliveryMode(settings) == BackgroundDeliveryMode.PERIODIC_POLL &&
                        intervalMinutes < SyncScheduler.WORK_MANAGER_MIN_INTERVAL_MINUTES
                if (!shouldRun) {
                    cancel(appContext)
                    return@launch
                }
                SyncWorker.enqueueImmediate(appContext)
                schedule(appContext, intervalMinutes.toLong())
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val REQUEST_CODE = 1003
        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun schedule(
            context: Context,
            intervalMinutes: Long,
        ) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            val clampedMinutes = intervalMinutes.coerceIn(1L, 14L)
            val triggerAt = SystemClock.elapsedRealtime() + clampedMinutes * 60_000L
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                pendingIntent(appContext),
            )
        }

        fun cancel(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.cancel(pendingIntent(appContext))
        }

        private fun pendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, PushAlarmReceiver::class.java)
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
