package top.xihale.puremail.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.data.UserSettings

/**
 * Doze-friendly scheduled digest wake-up receiver using [AlarmManager.setAndAllowWhileIdle]
 * (no `SCHEDULE_EXACT_ALARM` permission required).
 */
class DigestAlarmReceiver : BroadcastReceiver() {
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
                if (!settings.notificationsEnabled || !settings.notificationDigestEnabled) {
                    cancel(appContext)
                    DigestWorker.cancel(appContext)
                    return@launch
                }
                DigestWorker.enqueueImmediate(appContext)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val REQUEST_CODE = 1004
        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun scheduleNext(
            context: Context,
            settings: UserSettings,
            nowMs: Long = System.currentTimeMillis(),
            triggerAtMs: Long = NotificationPolicy.nextDigestTriggerMillis(settings, nowMs),
        ) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMs,
                pendingIntent(appContext),
            )
            DigestWorker.schedulePeriodicFallback(appContext)
        }

        fun cancel(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.cancel(pendingIntent(appContext))
        }

        private fun pendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, DigestAlarmReceiver::class.java)
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
