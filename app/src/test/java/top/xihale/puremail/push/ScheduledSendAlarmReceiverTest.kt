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
class ScheduledSendAlarmReceiverTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, Configuration.Builder().build())
        }
    }

    @Test
    fun reconcile_schedulesExactAlarmAndConnectedDelayedWorkerWhenExactAllowed() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val nowMs = 1_700_000_000_000L
        val triggerAtMs = nowMs + 600_000L
        ScheduledSendAlarmReceiver.reconcile(app, triggerAtMs, nowMs = nowMs)

        assertTrue(ScheduledSendAlarmReceiver.canUseExactAlarms(alarmManager))
        val scheduled = requireNotNull(shadowAlarm.nextScheduledAlarm)
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.type)
        assertEquals(triggerAtMs, scheduled.triggerAtTime)
        assertTrue(scheduled.allowWhileIdle)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ScheduledSendWorker.DELAYED_WORK_NAME)
                .get()
        assertEquals(1, delayedWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, delayedWork[0].state)
        assertEquals(NetworkType.CONNECTED, delayedWork[0].constraints.requiredNetworkType)
    }

    @Test
    fun reconcile_degradesToInexactAlarmAndConnectedWorkerWhenExactDenied() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)

        val nowMs = 1_700_000_000_000L
        val triggerAtMs = nowMs + 900_000L
        ScheduledSendAlarmReceiver.reconcile(app, triggerAtMs, nowMs = nowMs)

        assertFalse(ScheduledSendAlarmReceiver.canUseExactAlarms(alarmManager))
        val scheduled = requireNotNull(shadowAlarm.nextScheduledAlarm)
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.type)
        assertEquals(triggerAtMs, scheduled.triggerAtTime)
        assertTrue(scheduled.allowWhileIdle)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ScheduledSendWorker.DELAYED_WORK_NAME)
                .get()
        assertEquals(1, delayedWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, delayedWork[0].state)
        assertEquals(NetworkType.CONNECTED, delayedWork[0].constraints.requiredNetworkType)
    }

    @Test
    fun reconcile_clampsPastTriggerToNow() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val nowMs = 1_700_000_000_000L
        ScheduledSendAlarmReceiver.reconcile(app, nowMs - 30_000L, nowMs = nowMs)

        val scheduled = requireNotNull(shadowAlarm.nextScheduledAlarm)
        assertEquals(nowMs, scheduled.triggerAtTime)
    }

    @Test
    fun reconcile_withNullCancelsAlarmAndWorkManagerJobs() {
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val nowMs = 1_700_000_000_000L
        ScheduledSendAlarmReceiver.reconcile(app, nowMs + 60_000L, nowMs = nowMs)
        assertNotNull(shadowAlarm.nextScheduledAlarm)

        ScheduledSendAlarmReceiver.reconcile(app, null, nowMs = nowMs)
        assertNull(shadowAlarm.nextScheduledAlarm)

        val delayedWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ScheduledSendWorker.DELAYED_WORK_NAME)
                .get()
        assertTrue(delayedWork.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun onReceive_enqueuesImmediateConnectedScheduledSendWorker() {
        val receiver = ScheduledSendAlarmReceiver()
        receiver.onReceive(app, Intent(app, ScheduledSendAlarmReceiver::class.java))

        val immediateWork =
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(ScheduledSendWorker.IMMEDIATE_WORK_NAME)
                .get()
        assertEquals(1, immediateWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, immediateWork[0].state)
        assertEquals(NetworkType.CONNECTED, immediateWork[0].constraints.requiredNetworkType)
    }
}
