package top.xihale.puremail.push

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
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
        ) = ExactAlarmScheduler.reconcile(context, ScheduledSendAlarmReceiver::class.java, REQUEST_CODE, nextScheduledAtMs, nowMs, ScheduledSendWorker::scheduleDelayed, ScheduledSendWorker::cancel)

        fun scheduleAt(
            context: Context,
            triggerAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
        ) = ExactAlarmScheduler.scheduleAt(context, ScheduledSendAlarmReceiver::class.java, REQUEST_CODE, triggerAtMs, nowMs, ScheduledSendWorker::scheduleDelayed)

        fun cancel(context: Context) = ExactAlarmScheduler.cancel(context, ScheduledSendAlarmReceiver::class.java, REQUEST_CODE, ScheduledSendWorker::cancel)

        internal fun canUseExactAlarms(alarmManager: AlarmManager): Boolean = ExactAlarmScheduler.canUseExactAlarms(alarmManager)
    }
}
