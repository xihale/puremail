package top.xihale.puremail.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Legacy broadcast receiver retained only to cancel any pre-existing 15-minute Doze-breaking
 * alarms left over from older app versions. Periodic background sync is now managed solely by
 * [SyncScheduler.reconcile] via WorkManager or UnifiedPush.
 */
class PushAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        cancel(context)
    }

    companion object {
        private const val REQUEST_CODE = 1003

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
