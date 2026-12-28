package top.xihale.puremail.push

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkRequest
import java.util.concurrent.TimeUnit

internal object ExactAlarmScheduler {
    fun reconcile(
        context: Context,
        receiverClass: Class<out BroadcastReceiver>,
        requestCode: Int,
        triggerAtMs: Long?,
        nowMs: Long,
        scheduleDelayedWork: (Context, Long) -> Unit,
        cancelWork: (Context) -> Unit,
    ) {
        if (triggerAtMs == null) {
            cancel(context, receiverClass, requestCode, cancelWork)
        } else {
            scheduleAt(context, receiverClass, requestCode, triggerAtMs, nowMs, scheduleDelayedWork)
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleAt(
        context: Context,
        receiverClass: Class<out BroadcastReceiver>,
        requestCode: Int,
        triggerAtMs: Long,
        nowMs: Long,
        scheduleDelayedWork: (Context, Long) -> Unit,
    ) {
        val appContext = context.applicationContext
        val clampedTriggerMs = triggerAtMs.coerceAtLeast(nowMs)
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        if (alarmManager != null) {
            val operation = pendingIntent(appContext, receiverClass, requestCode)
            val scheduledExact =
                canUseExactAlarms(alarmManager) &&
                    try {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, clampedTriggerMs, operation)
                        true
                    } catch (_: SecurityException) {
                        false
                    }
            if (!scheduledExact) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, clampedTriggerMs, operation)
            }
        }
        scheduleDelayedWork(appContext, (clampedTriggerMs - nowMs).coerceAtLeast(0L))
    }

    fun cancel(
        context: Context,
        receiverClass: Class<out BroadcastReceiver>,
        requestCode: Int,
        cancelWork: (Context) -> Unit,
    ) {
        val appContext = context.applicationContext
        appContext.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(appContext, receiverClass, requestCode))
        cancelWork(appContext)
    }

    fun canUseExactAlarms(alarmManager: AlarmManager): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    private fun pendingIntent(
        context: Context,
        receiverClass: Class<out BroadcastReceiver>,
        requestCode: Int,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, receiverClass),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

internal object UniqueOneTimeWorkScheduler {
    fun enqueueImmediate(
        context: Context,
        workerClass: Class<out ListenableWorker>,
        workName: String,
        constraints: Constraints,
    ) = enqueue(context, workerClass, workName, constraints, initialDelayMs = null)

    fun scheduleDelayed(
        context: Context,
        workerClass: Class<out ListenableWorker>,
        workName: String,
        delayMs: Long,
        constraints: Constraints,
    ) = enqueue(context, workerClass, workName, constraints, initialDelayMs = delayMs.coerceAtLeast(0L))

    fun cancel(
        context: Context,
        immediateWorkName: String,
        delayedWorkName: String,
    ) {
        val wm = WorkManager.getInstance(context.applicationContext)
        wm.cancelUniqueWork(immediateWorkName)
        wm.cancelUniqueWork(delayedWorkName)
    }

    private fun enqueue(
        context: Context,
        workerClass: Class<out ListenableWorker>,
        workName: String,
        constraints: Constraints,
        initialDelayMs: Long?,
    ) {
        val builder = OneTimeWorkRequest.Builder(workerClass)
        if (initialDelayMs != null) builder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
        val request =
            builder
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
                .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, request)
    }
}
