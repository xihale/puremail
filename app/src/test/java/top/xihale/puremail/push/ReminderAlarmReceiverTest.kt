package top.xihale.puremail.push

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReminderAlarmReceiverTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, Configuration.Builder().build())
        }
    }

    @Test
    fun reconcile_schedulesExactAlarmAndOfflineDelayedWorkerWhenExactAllowed() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val nowMs = 1_700_000_000_000L
        val triggerAtMs = nowMs + 600_000L
        ReminderAlarmReceiver.reconcile(app, triggerAtMs, nowMs = nowMs)

        val scheduled = requireNotNull(shadowAlarm.nextScheduledAlarm)
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.type)
        assertEquals(triggerAtMs, scheduled.triggerAtTime)
        assertTrue(scheduled.allowWhileIdle)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ReminderWorker.DELAYED_WORK_NAME)
                .get()
        assertEquals(1, delayedWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, delayedWork[0].state)
        assertEquals(NetworkType.NOT_REQUIRED, delayedWork[0].constraints.requiredNetworkType)
    }

    @Test
    fun reconcile_degradesToInexactAlarmAndOfflineWorkerWhenExactDenied() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)

        val nowMs = 1_700_000_000_000L
        val triggerAtMs = nowMs + 900_000L
        ReminderAlarmReceiver.reconcile(app, triggerAtMs, nowMs = nowMs)

        assertFalse(ReminderAlarmReceiver.canUseExactAlarms(alarmManager))
        val scheduled = requireNotNull(shadowAlarm.nextScheduledAlarm)
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.type)
        assertEquals(triggerAtMs, scheduled.triggerAtTime)
        assertTrue(scheduled.allowWhileIdle)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ReminderWorker.DELAYED_WORK_NAME)
                .get()
        assertEquals(1, delayedWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, delayedWork[0].state)
        assertEquals(NetworkType.NOT_REQUIRED, delayedWork[0].constraints.requiredNetworkType)
    }

    @Test
    fun reconcile_withNullCancelsAlarmAndWorkManagerJobs() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val nowMs = 1_700_000_000_000L
        ReminderAlarmReceiver.reconcile(app, nowMs + 60_000L, nowMs = nowMs)
        assertNotNull(shadowAlarm.nextScheduledAlarm)

        ReminderAlarmReceiver.reconcile(app, null, nowMs = nowMs)
        assertNull(shadowAlarm.nextScheduledAlarm)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ReminderWorker.DELAYED_WORK_NAME)
                .get()
        assertTrue(delayedWork.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun onReceive_enqueuesImmediateOfflineReminderWorker() {
        val receiver = ReminderAlarmReceiver()
        receiver.onReceive(app, Intent(app, ReminderAlarmReceiver::class.java))

        val immediateWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ReminderWorker.IMMEDIATE_WORK_NAME)
                .get()
        assertEquals(1, immediateWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, immediateWork[0].state)
        assertEquals(NetworkType.NOT_REQUIRED, immediateWork[0].constraints.requiredNetworkType)
    }
}
