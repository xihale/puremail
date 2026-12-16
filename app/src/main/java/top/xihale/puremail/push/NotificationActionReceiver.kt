package top.xihale.puremail.push

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.core.app.RemoteInput
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.Keyword
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline notification actions (Mark Read, Archive, Direct Inline Reply)
 * without opening the UI.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_COPY_OTP) {
            val code = intent.getStringExtra(NotificationHelper.EXTRA_VERIFICATION_CODE)
            if (!code.isNullOrBlank()) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText(context.getString(R.string.notif_otp_label), code)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                clipboard?.setPrimaryClip(clip)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.notif_otp_copied, code),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID)
            val notificationId = intent.getIntExtra(
                NotificationHelper.EXTRA_NOTIFICATION_ID,
                emailId?.let { NotificationHelper.notificationIdForEmail(it) } ?: -1,
            )
            if (notificationId >= 0) {
                val app = context.applicationContext as? PureMailApp
                app?.container?.notificationHelper?.cancelNotification(notificationId)
            }
            return
        }

        val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID) ?: return
        val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID)
        val notificationId = intent.getIntExtra(
            NotificationHelper.EXTRA_NOTIFICATION_ID,
            NotificationHelper.notificationIdForEmail(emailId),
        )

        val app = context.applicationContext as? PureMailApp ?: return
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
                    ACTION_INLINE_REPLY -> {
                        val replyText = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(NotificationHelper.KEY_TEXT_REPLY)
                            ?.toString()
                            ?.trim()
                            .orEmpty()

                        if (replyText.isNotEmpty()) {
                            var accountId = intent.getStringExtra(NotificationHelper.EXTRA_ACCOUNT_ID)
                            var senderEmail = intent.getStringExtra(NotificationHelper.EXTRA_SENDER_EMAIL)
                            var senderName = intent.getStringExtra(NotificationHelper.EXTRA_SENDER_NAME)
                            var subject = intent.getStringExtra(NotificationHelper.EXTRA_SUBJECT).orEmpty()

                            // Fall back to loading the referenced email from the thread if extras are incomplete
                            if (accountId.isNullOrBlank() || senderEmail.isNullOrBlank()) {
                                val threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID)
                                if (!threadId.isNullOrBlank()) {
                                    val emails = runCatching {
                                        container.mailRepository.threadEmails(threadId, mailboxId)
                                    }.getOrDefault(emptyList())
                                    val ref = emails.firstOrNull { it.id == emailId } ?: emails.lastOrNull()
                                    if (ref != null) {
                                        accountId = accountId ?: ref.accountId
                                        val addr = ref.replyTo.firstOrNull() ?: ref.from.firstOrNull()
                                        senderEmail = senderEmail ?: addr?.email
                                        senderName = senderName ?: addr?.name
                                        if (subject.isBlank()) subject = ref.subject.orEmpty()
                                    }
                                }
                            }

                            if (!accountId.isNullOrBlank() && !senderEmail.isNullOrBlank()) {
                                val replySubject = if (subject.startsWith("Re:", ignoreCase = true)) {
                                    subject
                                } else if (subject.isBlank()) {
                                    "Re:"
                                } else {
                                    "Re: $subject"
                                }
                                val draft = Draft(
                                    accountId = accountId,
                                    to = listOf(Address(name = senderName, email = senderEmail)),
                                    subject = replySubject,
                                    bodyText = replyText,
                                    inReplyToEmailId = emailId,
                                )
                                container.mailRepository.send(draft)
                                container.mailRepository.setKeywords(
                                    emailIds = listOf(emailId),
                                    add = listOf(Keyword.SEEN, Keyword.ANSWERED),
                                )
                            }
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
        const val ACTION_MARK_READ = "top.xihale.puremail.NOTIFICATION_MARK_READ"
        const val ACTION_ARCHIVE = "top.xihale.puremail.NOTIFICATION_ARCHIVE"
        const val ACTION_INLINE_REPLY = "top.xihale.puremail.NOTIFICATION_INLINE_REPLY"
        const val ACTION_COPY_OTP = "top.xihale.puremail.NOTIFICATION_COPY_OTP"
    }
}
