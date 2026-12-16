package com.soluce.openmailbox.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.soluce.openmailbox.OpenMailboxApp
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.Keyword
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline notification actions (Mark Read, Archive) without opening the UI.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID) ?: return
        val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID)
        val notificationId = intent.getIntExtra(
            NotificationHelper.EXTRA_NOTIFICATION_ID,
            NotificationHelper.notificationIdForEmail(emailId),
        )

        val app = context.applicationContext as? OpenMailboxApp ?: return
        val container = app.container
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot()
                }
                when (intent.action) {
                    ACTION_MARK_READ -> {
                        container.mailRepository.setKeywords(
                            emailIds = listOf(emailId),
                            add = listOf(Keyword.SEEN),
                        )
                    }
                    ACTION_ARCHIVE -> {
                        if (mailboxId != null) {
                            container.mailRepository.gateway.moveEmails(
                                emailIds = listOf(emailId),
                                fromMailboxId = mailboxId,
                                destination = Destination.Archive,
                                holdMs = 0,
                            )
                        }
                    }
                }
                container.notificationHelper.cancelNotification(notificationId)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_READ = "com.soluce.openmailbox.NOTIFICATION_MARK_READ"
        const val ACTION_ARCHIVE = "com.soluce.openmailbox.NOTIFICATION_ARCHIVE"
    }
}
