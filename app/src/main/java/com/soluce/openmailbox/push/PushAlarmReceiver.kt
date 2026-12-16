package com.soluce.openmailbox.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * 15-minute watchdog alarm that restarts [PushService] if the OS terminated it,
 * or notifies the user if Android background foreground-service restrictions block restart.
 */
class PushAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!PushPreferences.isEnabled(context)) {
            cancel(context)
            return
        }
        try {
            PushService.start(context)
        } catch (_: IllegalStateException) {
            PushService.notifyStopped(context)
        }
        schedule(context)
    }

    companion object {
        private const val INTERVAL_MS = 15L * 60L * 1000L
        private const val REQUEST_CODE = 1003

        fun schedule(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
            val triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                pendingIntent(appContext),
            )
        }

        fun cancel(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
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
