package top.xihale.puremail.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import top.xihale.puremail.MainActivity
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetUpdater

/**
 * Pure Android native foreground service that keeps IMAP IDLE / background watch alive
 * and posts notifications when new mail arrives. No push server or HeadlessJS required.
 */
class PushService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var collectorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        ensurePushChannel(this)
        ServiceCompat.startForeground(
            this,
            FOREGROUND_NOTIFICATION_ID,
            buildOngoingNotification(this),
            foregroundType(),
        )

        if (!PushPreferences.isEnabled(this)) {
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        val nm = getSystemService(NotificationManager::class.java)
        nm.cancel(STOPPED_NOTIFICATION_ID)
        PushAlarmReceiver.cancel(this)

        startNativeMailWatch()
        return START_STICKY
    }

    override fun onDestroy() {
        val app = applicationContext as? PureMailApp
        app?.container?.mailRepository?.setBackgroundWatch(false)
        collectorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startNativeMailWatch() {
        if (collectorJob?.isActive == true) return
        val app = applicationContext as? PureMailApp ?: return
        val container = app.container

        collectorJob =
            serviceScope.launch {
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot(prefetchUi = false)
                }
                container.mailRepository.setBackgroundWatch(true)
                container.notificationRouter.processPendingNotifications()
                runSuspendCatching {
                    container.notificationRouter.processDueReminders()
                    container.reconcileReminderAlarm()
                }
                container.mailRepository.newMailEvents.collect {
                    container.notificationRouter.processPendingNotifications()
                    runSuspendCatching {
                        container.notificationRouter.processDueReminders()
                        container.reconcileReminderAlarm()
                    }
                    PureMailWidgetUpdater.requestUpdate(this@PushService)
                }
            }
    }

    private fun stopForegroundAndSelf() {
        PushAlarmReceiver.cancel(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID = 1001
        const val STOPPED_NOTIFICATION_ID = 1002

        fun foregroundType(): Int =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }

                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }

                else -> {
                    0
                }
            }

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, PushService::class.java)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            PushAlarmReceiver.cancel(context)
            val intent = Intent(context.applicationContext, PushService::class.java)
            context.applicationContext.stopService(intent)
        }

        fun notifyStopped(context: Context) {
            val appContext = context.applicationContext
            val nm = appContext.getSystemService(NotificationManager::class.java)
            val channelId =
                if (nm.getNotificationChannel(NotificationHelper.CHANNEL_NEW_MAIL) != null) {
                    NotificationHelper.CHANNEL_NEW_MAIL
                } else {
                    ensurePushChannel(appContext)
                    NotificationHelper.CHANNEL_PUSH_SERVICE
                }

            val openIntent =
                Intent(appContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            val openPending =
                PendingIntent.getActivity(
                    appContext,
                    STOPPED_NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val notification =
                NotificationCompat
                    .Builder(appContext, channelId)
                    .setSmallIcon(R.drawable.ic_stat_puremail)
                    .setContentTitle(appContext.getString(R.string.push_service_title))
                    .setContentText(appContext.getString(R.string.push_service_stopped_text))
                    .setAutoCancel(true)
                    .setContentIntent(openPending)
                    .build()

            nm.notify(STOPPED_NOTIFICATION_ID, notification)
        }

        private fun ensurePushChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(NotificationHelper.CHANNEL_PUSH_SERVICE) == null) {
                val channel =
                    NotificationChannel(
                        NotificationHelper.CHANNEL_PUSH_SERVICE,
                        context.getString(R.string.channel_push_service_name),
                        NotificationManager.IMPORTANCE_MIN,
                    ).apply {
                        setShowBadge(false)
                    }
                nm.createNotificationChannel(channel)
            }
        }

        private fun buildOngoingNotification(context: Context): Notification {
            val openIntent =
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            val pending =
                PendingIntent.getActivity(
                    context,
                    FOREGROUND_NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            return NotificationCompat
                .Builder(context, NotificationHelper.CHANNEL_PUSH_SERVICE)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(context.getString(R.string.push_service_title))
                .setContentText(context.getString(R.string.push_service_text))
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pending)
                .build()
        }
    }
}
