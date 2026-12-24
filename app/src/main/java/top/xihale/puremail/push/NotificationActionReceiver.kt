package top.xihale.puremail.push

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import android.widget.Toast
import androidx.core.app.RemoteInput
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.StreamScopeKind
import java.util.concurrent.TimeUnit

/**
 * Handles inline notification actions (Copy OTP, Mark Read, Archive, Direct Inline Reply)
 * without opening the UI.
 *
 * Fast clipboard actions execute synchronously; heavy repository/network actions are offloaded
 * to [NotificationActionWorker] via [WorkManager] to avoid `BroadcastReceiver` ANR timeouts.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action ?: return
        if (action == ACTION_COPY_OTP) {
            handleCopyOtp(context, intent)
            return
        }

        val replyText =
            if (action == ACTION_INLINE_REPLY) {
                RemoteInput
                    .getResultsFromIntent(intent)
                    ?.getCharSequence(NotificationHelper.KEY_TEXT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
            } else {
                null
            }

        val inputData =
            resolveWorkerInputData(
                action = action,
                emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID),
                mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID),
                accountId = intent.getStringExtra(NotificationHelper.EXTRA_ACCOUNT_ID),
                streamKey = intent.getStringExtra(NotificationHelper.EXTRA_STREAM_KEY),
                streamEmailIds = intent.getStringArrayExtra(NotificationHelper.EXTRA_STREAM_EMAIL_IDS),
                notificationId =
                    if (intent.hasExtra(NotificationHelper.EXTRA_NOTIFICATION_ID)) {
                        intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, NotificationHelper.SUMMARY_NOTIFICATION_ID)
                    } else {
                        null
                    },
                threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID),
                senderEmail = intent.getStringExtra(NotificationHelper.EXTRA_SENDER_EMAIL),
                senderName = intent.getStringExtra(NotificationHelper.EXTRA_SENDER_NAME),
                subject = intent.getStringExtra(NotificationHelper.EXTRA_SUBJECT),
                replyText = replyText,
            ) ?: return

        enqueueWorker(context, action, inputData)
    }

    private fun enqueueWorker(
        context: Context,
        action: String,
        inputData: Data,
    ) {
        runCatching {
            val request =
                OneTimeWorkRequestBuilder<NotificationActionWorker>()
                    .setInputData(inputData)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        WorkRequest.MIN_BACKOFF_MILLIS,
                        TimeUnit.MILLISECONDS,
                    ).build()
            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }.onFailure { err ->
            Log.w(TAG, "Failed to enqueue NotificationActionWorker for action=$action", err)
        }
    }

    private fun handleCopyOtp(
        context: Context,
        intent: Intent,
    ) {
        runCatching {
            val code = intent.getStringExtra(NotificationHelper.EXTRA_VERIFICATION_CODE)
            if (!code.isNullOrBlank()) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText(context.getString(R.string.notif_otp_label), code)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras =
                        PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                }
                clipboard?.setPrimaryClip(clip)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    Toast
                        .makeText(
                            context,
                            context.getString(R.string.notif_otp_copied, code),
                            Toast.LENGTH_SHORT,
                        ).show()
                }
            }
            val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID)
            val notificationId =
                intent.getIntExtra(
                    NotificationHelper.EXTRA_NOTIFICATION_ID,
                    emailId?.let { NotificationHelper.notificationIdForEmail(it) } ?: -1,
                )
            if (notificationId >= 0) {
                val app = context.applicationContext as? PureMailApp
                app?.container?.notificationHelper?.cancelNotification(notificationId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed handling ACTION_COPY_OTP", err)
        }
    }

    companion object {
        private const val TAG = "NotificationActionRcvr"

        const val ACTION_MARK_READ = "top.xihale.puremail.NOTIFICATION_MARK_READ"
        const val ACTION_ARCHIVE = "top.xihale.puremail.NOTIFICATION_ARCHIVE"
        const val ACTION_DELETE = "top.xihale.puremail.NOTIFICATION_DELETE"
        const val ACTION_INLINE_REPLY = "top.xihale.puremail.NOTIFICATION_INLINE_REPLY"
        const val ACTION_COPY_OTP = "top.xihale.puremail.NOTIFICATION_COPY_OTP"
        const val ACTION_STREAM_TO_DIGEST = "top.xihale.puremail.NOTIFICATION_STREAM_TO_DIGEST"
        const val ACTION_STREAM_TO_SILENT = "top.xihale.puremail.NOTIFICATION_STREAM_TO_SILENT"
        const val ACTION_DIGEST_STREAM = "top.xihale.puremail.NOTIFICATION_DIGEST_STREAM"
        const val ACTION_MARK_STREAM_READ = "top.xihale.puremail.NOTIFICATION_MARK_STREAM_READ"

        internal const val KEY_ACTION = "action"
        internal const val KEY_EMAIL_ID = "email_id"
        internal const val KEY_MAILBOX_ID = "mailbox_id"
        internal const val KEY_NOTIFICATION_ID = "notification_id"
        internal const val KEY_ACCOUNT_ID = "account_id"
        internal const val KEY_STREAM_KEY = "stream_key"
        internal const val KEY_THREAD_ID = "thread_id"
        internal const val KEY_SENDER_EMAIL = "sender_email"
        internal const val KEY_SENDER_NAME = "sender_name"
        internal const val KEY_SUBJECT = "subject"
        internal const val KEY_REPLY_TEXT = "reply_text"
        internal const val KEY_EMAIL_IDS = "email_ids"

        internal fun resolveWorkerInputData(
            action: String,
            emailId: String? = null,
            mailboxId: String? = null,
            accountId: String? = null,
            streamKey: String? = null,
            streamEmailIds: Array<String>? = null,
            notificationId: Int? = null,
            threadId: String? = null,
            senderEmail: String? = null,
            senderName: String? = null,
            subject: String? = null,
            replyText: String? = null,
        ): Data? {
            if (action == ACTION_STREAM_TO_DIGEST || action == ACTION_STREAM_TO_SILENT) {
                val resolvedAccountId = accountId ?: return null
                val resolvedStreamKey = streamKey ?: return null
                return buildStreamModeWorkData(
                    action = action,
                    accountId = resolvedAccountId,
                    streamKey = resolvedStreamKey,
                    notificationId =
                        notificationId
                            ?: NotificationPolicy.streamSummaryNotificationId(resolvedAccountId, resolvedStreamKey),
                )
            }

            if (action == ACTION_DIGEST_STREAM || action == ACTION_MARK_STREAM_READ) {
                val filteredIds =
                    streamEmailIds
                        ?.filter { it.isNotBlank() }
                        ?.toTypedArray()
                        ?: emptyArray()
                if (action == ACTION_DIGEST_STREAM && streamKey.isNullOrBlank()) return null
                if (action == ACTION_MARK_STREAM_READ && filteredIds.isEmpty()) return null
                return buildStreamWorkData(
                    action = action,
                    accountId = accountId,
                    streamKey = streamKey,
                    emailIds = filteredIds,
                    notificationId = notificationId ?: NotificationHelper.SUMMARY_NOTIFICATION_ID,
                )
            }

            val resolvedEmailId = emailId ?: return null
            if (action == ACTION_INLINE_REPLY && replyText.isNullOrEmpty()) return null
            return buildWorkData(
                action = action,
                emailId = resolvedEmailId,
                mailboxId = mailboxId,
                notificationId = notificationId ?: NotificationHelper.notificationIdForEmail(resolvedEmailId),
                accountId = accountId,
                threadId = threadId,
                senderEmail = senderEmail,
                senderName = senderName,
                subject = subject,
                replyText = replyText,
            )
        }

        internal fun buildStreamWorkData(
            action: String,
            accountId: String?,
            streamKey: String?,
            emailIds: Array<String>,
            notificationId: Int,
        ): Data =
            workDataOf(
                KEY_ACTION to action,
                KEY_ACCOUNT_ID to accountId,
                KEY_STREAM_KEY to streamKey,
                KEY_EMAIL_IDS to emailIds,
                KEY_NOTIFICATION_ID to notificationId,
            )

        internal fun buildStreamModeWorkData(
            action: String,
            accountId: String,
            streamKey: String,
            notificationId: Int,
        ): Data =
            workDataOf(
                KEY_ACTION to action,
                KEY_ACCOUNT_ID to accountId,
                KEY_STREAM_KEY to streamKey,
                KEY_NOTIFICATION_ID to notificationId,
            )

        internal fun buildWorkData(
            action: String,
            emailId: String,
            mailboxId: String?,
            notificationId: Int,
            accountId: String?,
            threadId: String?,
            senderEmail: String?,
            senderName: String?,
            subject: String?,
            replyText: String?,
        ): Data =
            workDataOf(
                KEY_ACTION to action,
                KEY_EMAIL_ID to emailId,
                KEY_MAILBOX_ID to mailboxId,
                KEY_NOTIFICATION_ID to notificationId,
                KEY_ACCOUNT_ID to accountId,
                KEY_THREAD_ID to threadId,
                KEY_SENDER_EMAIL to senderEmail,
                KEY_SENDER_NAME to senderName,
                KEY_SUBJECT to subject,
                KEY_REPLY_TEXT to replyText,
            )
    }
}

/**
 * WorkManager worker executing Mark Read, Archive, and Direct Inline Reply actions offloaded
 * from [NotificationActionReceiver].
 */
class NotificationActionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? PureMailApp ?: return Result.failure()
        val container = app.container
        val action = inputData.getString(NotificationActionReceiver.KEY_ACTION) ?: return Result.failure()

        if (action == NotificationActionReceiver.ACTION_STREAM_TO_DIGEST ||
            action == NotificationActionReceiver.ACTION_STREAM_TO_SILENT
        ) {
            val accountId =
                inputData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID)
                    ?: return Result.failure()
            val streamKey =
                inputData
                    .getString(NotificationActionReceiver.KEY_STREAM_KEY)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return Result.failure()
            val notificationId =
                inputData.getInt(
                    NotificationActionReceiver.KEY_NOTIFICATION_ID,
                    NotificationPolicy.streamSummaryNotificationId(accountId, streamKey),
                )
            return runCatching {
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot(prefetchUi = false)
                }
                val targetMode =
                    if (action == NotificationActionReceiver.ACTION_STREAM_TO_DIGEST) {
                        DeliveryMode.SCHEDULED_DIGEST
                    } else {
                        DeliveryMode.SILENT_IN_INBOX
                    }
                container.mailRepository.setStreamRule(
                    accountId = accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamKey,
                    deliveryMode = targetMode,
                )
                if (targetMode == DeliveryMode.SCHEDULED_DIGEST) {
                    val settings = container.settingsRepository.settings.value
                    if (settings.notificationsEnabled && settings.notificationDigestEnabled) {
                        DigestAlarmReceiver.scheduleNext(applicationContext, settings)
                    }
                }
                container.notificationHelper.cancelNotification(notificationId)
                Result.success()
            }.getOrElse { err ->
                Log.w("NotificationAction", "NotificationActionWorker failed for stream action=$action (attempt=$runAttemptCount)", err)
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        }
        if (action == NotificationActionReceiver.ACTION_DIGEST_STREAM ||
            action == NotificationActionReceiver.ACTION_MARK_STREAM_READ
        ) {
            val streamKey =
                inputData
                    .getString(NotificationActionReceiver.KEY_STREAM_KEY)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            val accountId = inputData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID)
            val emailIds =
                inputData
                    .getNullableStringArray(NotificationActionReceiver.KEY_EMAIL_IDS)
                    ?.filterNotNull()
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
            val notificationId =
                inputData.getInt(
                    NotificationActionReceiver.KEY_NOTIFICATION_ID,
                    NotificationHelper.SUMMARY_NOTIFICATION_ID,
                )

            return runCatching {
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot()
                }
                when (action) {
                    NotificationActionReceiver.ACTION_DIGEST_STREAM -> {
                        if (!streamKey.isNullOrBlank()) {
                            container.mailRepository.setStreamRule(
                                accountId = accountId,
                                scopeKind = StreamScopeKind.STREAM,
                                scopeValue = streamKey,
                                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                            )
                            val settings = container.settingsRepository.settings.value
                            if (settings.notificationsEnabled && settings.notificationDigestEnabled) {
                                DigestAlarmReceiver.scheduleNext(applicationContext, settings)
                            }
                        }
                    }

                    NotificationActionReceiver.ACTION_MARK_STREAM_READ -> {
                        if (emailIds.isNotEmpty()) {
                            container.mailRepository.setKeywords(
                                emailIds = emailIds,
                                add = listOf(Keyword.SEEN),
                            )
                        }
                    }
                }
                container.notificationHelper.cancelNotification(notificationId)
                emailIds.forEach { id ->
                    container.notificationHelper.cancelEmailNotification(id)
                }
                Result.success()
            }.getOrElse { err ->
                Log.w(TAG, "NotificationActionWorker failed for action=$action (attempt=$runAttemptCount)", err)
                if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
            }
        }

        val emailId = inputData.getString(NotificationActionReceiver.KEY_EMAIL_ID) ?: return Result.failure()
        val mailboxId = inputData.getString(NotificationActionReceiver.KEY_MAILBOX_ID)
        val notificationId =
            inputData.getInt(
                NotificationActionReceiver.KEY_NOTIFICATION_ID,
                NotificationHelper.notificationIdForEmail(emailId),
            )

        var pendingReplyDraft: Draft? = null
        var replyRecipientLabel: String? = null
        var replySent = false

        return runCatching {
            if (!container.mailRepository.isBooted.value) {
                container.mailRepository.boot()
            }
            when (action) {
                NotificationActionReceiver.ACTION_MARK_READ -> {
                    container.mailRepository.setKeywords(
                        emailIds = listOf(emailId),
                        add = listOf(Keyword.SEEN),
                    )
                }

                NotificationActionReceiver.ACTION_ARCHIVE -> {
                    if (mailboxId != null) {
                        container.mailRepository.moveEmails(
                            emailIds = listOf(emailId),
                            fromMailboxId = mailboxId,
                            destination = Destination.Archive,
                        )
                    }
                }

                NotificationActionReceiver.ACTION_DELETE -> {
                    if (mailboxId != null) {
                        container.mailRepository.gateway.moveEmails(
                            emailIds = listOf(emailId),
                            fromMailboxId = mailboxId,
                            destination = Destination.Trash,
                            holdMs = 0,
                        )
                    }
                }

                NotificationActionReceiver.ACTION_INLINE_REPLY -> {
                    val replyText =
                        inputData
                            .getString(NotificationActionReceiver.KEY_REPLY_TEXT)
                            ?.trim()
                            .orEmpty()
                    if (replyText.isNotEmpty()) {
                        var accountId = inputData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID)
                        var senderEmail = inputData.getString(NotificationActionReceiver.KEY_SENDER_EMAIL)
                        var senderName = inputData.getString(NotificationActionReceiver.KEY_SENDER_NAME)
                        var subject = inputData.getString(NotificationActionReceiver.KEY_SUBJECT).orEmpty()

                        if (accountId.isNullOrBlank() || senderEmail.isNullOrBlank()) {
                            val threadId = inputData.getString(NotificationActionReceiver.KEY_THREAD_ID)
                            if (!threadId.isNullOrBlank()) {
                                val emails =
                                    runCatching {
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
                            val draft =
                                buildInlineReplyDraft(
                                    accountId = accountId,
                                    senderName = senderName,
                                    senderEmail = senderEmail,
                                    subject = subject,
                                    replyText = replyText,
                                    inReplyToEmailId = emailId,
                                )
                            pendingReplyDraft = draft
                            replyRecipientLabel = senderName?.takeIf { it.isNotBlank() } ?: senderEmail
                            container.mailRepository.send(draft)
                            replySent = true
                            container.mailRepository.setKeywords(
                                emailIds = listOf(emailId),
                                add = listOf(Keyword.SEEN, Keyword.ANSWERED),
                            )
                        }
                    }
                }
            }
            container.notificationHelper.cancelNotification(notificationId)
            Result.success()
        }.getOrElse { err ->
            Log.w(TAG, "NotificationActionWorker failed for action=$action (attempt=$runAttemptCount)", err)
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                if (action == NotificationActionReceiver.ACTION_INLINE_REPLY && !replySent) {
                    val fallbackDraft = pendingReplyDraft ?: buildDraftFromInputData(emailId, inputData)
                    val recipient =
                        replyRecipientLabel
                            ?: inputData.getString(NotificationActionReceiver.KEY_SENDER_NAME)?.takeIf { it.isNotBlank() }
                            ?: inputData.getString(NotificationActionReceiver.KEY_SENDER_EMAIL).orEmpty()
                    recoverExhaustedInlineReply(
                        emailId = emailId,
                        draft = fallbackDraft,
                        recipient = recipient,
                        saveDraft = { draft -> container.mailRepository.saveDraft(draft) },
                        notifyFailure = { id, rec, subj, saved ->
                            container.notificationHelper.notifyInlineReplyFailed(
                                emailId = id,
                                recipient = rec,
                                subject = subj,
                                draftSaved = saved,
                            )
                        },
                    )
                }
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "NotificationActionWkr"
        internal const val MAX_RETRIES = 3

        internal fun buildInlineReplyDraft(
            accountId: String,
            senderName: String?,
            senderEmail: String,
            subject: String,
            replyText: String,
            inReplyToEmailId: String,
        ): Draft {
            val replySubject =
                if (subject.startsWith("Re:", ignoreCase = true)) {
                    subject
                } else if (subject.isBlank()) {
                    "Re:"
                } else {
                    "Re: $subject"
                }
            return Draft(
                accountId = accountId,
                to = listOf(Address(name = senderName, email = senderEmail)),
                subject = replySubject,
                bodyText = replyText,
                inReplyToEmailId = inReplyToEmailId,
            )
        }

        internal fun buildDraftFromInputData(
            emailId: String,
            inputData: Data,
        ): Draft? {
            val replyText = inputData.getString(NotificationActionReceiver.KEY_REPLY_TEXT)?.trim().orEmpty()
            val accountId = inputData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID)
            val senderEmail = inputData.getString(NotificationActionReceiver.KEY_SENDER_EMAIL)
            if (replyText.isEmpty() || accountId.isNullOrBlank() || senderEmail.isNullOrBlank()) {
                return null
            }
            return buildInlineReplyDraft(
                accountId = accountId,
                senderName = inputData.getString(NotificationActionReceiver.KEY_SENDER_NAME),
                senderEmail = senderEmail,
                subject = inputData.getString(NotificationActionReceiver.KEY_SUBJECT).orEmpty(),
                replyText = replyText,
                inReplyToEmailId = emailId,
            )
        }

        internal suspend fun recoverExhaustedInlineReply(
            emailId: String,
            draft: Draft?,
            recipient: String,
            saveDraft: suspend (Draft) -> Unit,
            notifyFailure: (emailId: String, recipient: String, subject: String, draftSaved: Boolean) -> Unit,
        ) {
            val draftSaved =
                if (draft != null) {
                    runCatching { saveDraft(draft) }
                        .onFailure { saveErr ->
                            runCatching {
                                Log.w(TAG, "Failed to persist inline reply draft for emailId=$emailId", saveErr)
                            }
                        }.isSuccess
                } else {
                    false
                }
            notifyFailure(emailId, recipient, draft?.subject.orEmpty(), draftSaved)
        }

        internal suspend fun executeInlineReplyAttempt(
            emailId: String,
            draft: Draft,
            recipient: String,
            runAttemptCount: Int,
            send: suspend (Draft) -> Unit,
            markReplied: suspend () -> Unit,
            saveDraft: suspend (Draft) -> Unit,
            notifyFailure: (emailId: String, recipient: String, subject: String, draftSaved: Boolean) -> Unit,
        ): Result {
            var sent = false
            return runCatching {
                send(draft)
                sent = true
                markReplied()
                Result.success()
            }.getOrElse {
                if (runAttemptCount < MAX_RETRIES) {
                    Result.retry()
                } else {
                    if (!sent) {
                        recoverExhaustedInlineReply(
                            emailId = emailId,
                            draft = draft,
                            recipient = recipient,
                            saveDraft = saveDraft,
                            notifyFailure = notifyFailure,
                        )
                    }
                    Result.failure()
                }
            }
        }
    }
}
