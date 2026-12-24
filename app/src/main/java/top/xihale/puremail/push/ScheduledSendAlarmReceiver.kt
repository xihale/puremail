package top.xihale.puremail.push

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Doze-friendly wakeup receiver for local-first scheduled email sends.
 * Uses [AlarmManager.setExactAndAllowWhileIdle] when exact-alarm permission is available
 * and degrades gracefully to [AlarmManager.setAndAllowWhileIdle] plus a delayed
 * [ScheduledSendWorker] fallback when exact alarms are denied.
 */
class ScheduledSendAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val appContext = context.applicationContext
        Log.i(TAG, "Scheduled send alarm fired; enqueueing worker")
        ScheduledSendWorker.enqueueImmediate(appContext)
    }

    companion object {
        private const val TAG = "ScheduledSendAlarm"
        private const val REQUEST_CODE = 1005

        fun reconcile(
            context: Context,
            nextScheduledAtMs: Long?,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            if (nextScheduledAtMs == null) {
                cancel(context)
            } else {
                scheduleAt(context, nextScheduledAtMs, nowMs)
            }
        }

        @SuppressLint("ScheduleExactAlarm")
        fun scheduleAt(
            context: Context,
            triggerAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            val appContext = context.applicationContext
            val clampedTriggerMs = triggerAtMs.coerceAtLeast(nowMs)
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
            if (alarmManager != null) {
                val operation = pendingIntent(appContext)
                val useExact = canUseExactAlarms(alarmManager)
                if (useExact) {
                    try {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            clampedTriggerMs,
                            operation,
                        )
                    } catch (_: SecurityException) {
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            clampedTriggerMs,
                            operation,
                        )
                    }
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        clampedTriggerMs,
                        operation,
                    )
                }
            }
            val delayMs = (clampedTriggerMs - nowMs).coerceAtLeast(0L)
            ScheduledSendWorker.scheduleDelayed(appContext, delayMs)
        }

        fun cancel(context: Context) {
            val appContext = context.applicationContext
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
            alarmManager?.cancel(pendingIntent(appContext))
            ScheduledSendWorker.cancel(appContext)
        }

        internal fun canUseExactAlarms(alarmManager: AlarmManager): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

        private fun pendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, ScheduledSendAlarmReceiver::class.java)
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
