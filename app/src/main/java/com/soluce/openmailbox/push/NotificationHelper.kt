package com.soluce.openmailbox.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.soluce.openmailbox.MainActivity
import com.soluce.openmailbox.R
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.NewMessage
import com.soluce.openmailbox.data.UserSettings

/**
 * Manages Android notification channels and rich new-mail / reminder notifications
 * with inline Mark Read, Archive, and Reply actions.
 */
class NotificationHelper(private val context: Context) {

    private val appContext = context.applicationContext
    private val notificationManager: NotificationManager =
        appContext.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        val newMailChannel = NotificationChannel(
            CHANNEL_NEW_MAIL,
            appContext.getString(R.string.channel_new_mail_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.channel_new_mail_description)
        }

        val pushServiceChannel = NotificationChannel(
            CHANNEL_PUSH_SERVICE,
            PushPreferences.channelName(appContext),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = appContext.getString(R.string.channel_push_service_description)
            setShowBadge(false)
        }

        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            appContext.getString(R.string.channel_reminders_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.channel_reminders_description)
        }

        notificationManager.createNotificationChannels(
            listOf(newMailChannel, pushServiceChannel, remindersChannel),
        )
    }

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    fun notifyNewMail(
        messages: List<NewMessage>,
        accounts: Map<String, Account>,
        settings: UserSettings,
    ) {
        if (!settings.notificationsEnabled || !hasNotificationPermission()) return
        ensureChannels()

        val eligible = messages.filter { msg ->
            msg.email.accountId !in settings.silencedAccountIds &&
                msg.category in settings.notificationCategories
        }
        if (eligible.isEmpty()) return

        for (message in eligible) {
            postMessageNotification(message, accounts[message.email.accountId])
        }

        if (eligible.size > 1) {
            val summary = NotificationCompat.Builder(appContext, CHANNEL_NEW_MAIL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(appContext.getString(R.string.app_name))
                .setContentText("${eligible.size} new messages")
                .setGroup(GROUP_NEW_MAIL)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(SUMMARY_NOTIFICATION_ID, summary)
        }
    }

    private fun postMessageNotification(message: NewMessage, account: Account?) {
        val email = message.email
        val sender = email.from.firstOrNull()?.let { addr ->
            addr.name?.takeIf { it.isNotBlank() } ?: addr.email
        } ?: appContext.getString(R.string.unknown_sender)
        val subject = email.subject?.takeIf { it.isNotBlank() }
            ?: appContext.getString(R.string.no_subject)
        val preview = email.preview?.takeIf { it.isNotBlank() } ?: ""
        val notificationId = notificationIdForEmail(email.id)

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_OPEN_THREAD
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THREAD_ID, email.threadId)
            putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
            putExtra(EXTRA_EMAIL_ID, email.id)
        }
        val openPending = PendingIntent.getActivity(
            appContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val markReadIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_READ
            putExtra(EXTRA_EMAIL_ID, email.id)
            putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val markReadPending = PendingIntent.getBroadcast(
            appContext,
            notificationId + 1,
            markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val archiveIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_ARCHIVE
            putExtra(EXTRA_EMAIL_ID, email.id)
            putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val archivePending = PendingIntent.getBroadcast(
            appContext,
            notificationId + 2,
            archiveIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val replyIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_REPLY_EMAIL
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_EMAIL_ID, email.id)
            putExtra(EXTRA_THREAD_ID, email.threadId)
            putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
        }
        val replyPending = PendingIntent.getActivity(
            appContext,
            notificationId + 3,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val bigText = if (preview.isNotEmpty()) "$subject\n$preview" else subject
        val builder = NotificationCompat.Builder(appContext, CHANNEL_NEW_MAIL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(sender)
            .setContentText(subject)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setGroup(GROUP_NEW_MAIL)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, appContext.getString(R.string.action_mark_read), markReadPending)
            .addAction(0, appContext.getString(R.string.action_archive), archivePending)
            .addAction(0, appContext.getString(R.string.action_reply), replyPending)

        if (account != null) {
            builder.setSubText(account.email)
        }

        notificationManager.notify(notificationId, builder.build())
    }

    fun notifyReminder(
        threadId: String,
        mailboxId: String,
        subject: String,
        sender: String,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val notificationId = notificationIdForReminder(threadId)
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_OPEN_THREAD
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THREAD_ID, threadId)
            putExtra(EXTRA_MAILBOX_ID, mailboxId)
        }
        val openPending = PendingIntent.getActivity(
            appContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Reminder: $sender")
            .setContentText(subject.ifBlank { appContext.getString(R.string.no_subject) })
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()

        notificationManager.notify(notificationId, notification)
    }

    fun cancelNotification(notificationId: Int) {
        notificationManager.cancel(notificationId)
    }

    fun cancelEmailNotification(emailId: String) {
        notificationManager.cancel(notificationIdForEmail(emailId))
    }

    companion object {
        const val CHANNEL_NEW_MAIL = "new-mail"
        const val CHANNEL_PUSH_SERVICE = "push-service"
        const val CHANNEL_REMINDERS = "reminders"

        const val GROUP_NEW_MAIL = "com.soluce.openmailbox.NEW_MAIL"
        const val SUMMARY_NOTIFICATION_ID = 2000

        const val ACTION_OPEN_THREAD = "com.soluce.openmailbox.ACTION_OPEN_THREAD"
        const val ACTION_REPLY_EMAIL = "com.soluce.openmailbox.ACTION_REPLY_EMAIL"

        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_MAILBOX_ID = "extra_mailbox_id"
        const val EXTRA_EMAIL_ID = "extra_email_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

        fun notificationIdForEmail(emailId: String): Int =
            10_000 + (emailId.hashCode() and 0x7FFF)

        fun notificationIdForReminder(threadId: String): Int =
            50_000 + (threadId.hashCode() and 0x7FFF)
    }
}
