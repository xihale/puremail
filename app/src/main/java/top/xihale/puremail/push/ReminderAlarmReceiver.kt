package top.xihale.puremail.push

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Doze-friendly wakeup receiver for snooze and follow-up reminders.
 * Uses [AlarmManager.setExactAndAllowWhileIdle] when exact-alarm permission is available
 * and degrades gracefully to [AlarmManager.setAndAllowWhileIdle] plus a delayed
 * [ReminderWorker] fallback when exact alarms are denied.
 */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val appContext = context.applicationContext
        Log.i(TAG, "Reminder alarm fired; enqueueing worker")
        ReminderWorker.enqueueImmediate(appContext)
    }

    companion object {
        private const val TAG = "ReminderAlarm"
        private const val REQUEST_CODE = 1006

        fun reconcile(
            context: Context,
            nextReminderAtMs: Long?,
            nowMs: Long = System.currentTimeMillis(),
        ) = ExactAlarmScheduler.reconcile(context, ReminderAlarmReceiver::class.java, REQUEST_CODE, nextReminderAtMs, nowMs, ReminderWorker::scheduleDelayed, ReminderWorker::cancel)

        fun scheduleAt(
            context: Context,
            triggerAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
        ) = ExactAlarmScheduler.scheduleAt(context, ReminderAlarmReceiver::class.java, REQUEST_CODE, triggerAtMs, nowMs, ReminderWorker::scheduleDelayed)

        fun cancel(context: Context) = ExactAlarmScheduler.cancel(context, ReminderAlarmReceiver::class.java, REQUEST_CODE, ReminderWorker::cancel)

        internal fun canUseExactAlarms(alarmManager: AlarmManager): Boolean = ExactAlarmScheduler.canUseExactAlarms(alarmManager)
    }
}
