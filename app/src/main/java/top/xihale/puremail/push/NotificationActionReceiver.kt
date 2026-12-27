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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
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

        if (intent.hasExtra(NotificationHelper.EXTRA_FAILURE_NOTIFICATION_ID)) {
            val failureNotificationId = intent.getIntExtra(NotificationHelper.EXTRA_FAILURE_NOTIFICATION_ID, -1)
            if (failureNotificationId >= 0) {
                val app = context.applicationContext as? PureMailApp
                app?.container?.notificationHelper?.cancelNotification(failureNotificationId)
            }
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
                streamLabel = intent.getStringExtra(NotificationHelper.EXTRA_STREAM_LABEL),
                notificationId =
                    if (intent.hasExtra(NotificationHelper.EXTRA_NOTIFICATION_ID)) {
                        intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, -1).takeIf { it >= 0 }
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

        internal const val KEY_ACTION = "action"
        internal const val KEY_EMAIL_ID = "email_id"
        internal const val KEY_MAILBOX_ID = "mailbox_id"
        internal const val KEY_NOTIFICATION_ID = "notification_id"
        internal const val KEY_ACCOUNT_ID = "account_id"
        internal const val KEY_STREAM_KEY = "stream_key"
        internal const val KEY_STREAM_LABEL = "stream_label"
        internal const val KEY_THREAD_ID = "thread_id"
        internal const val KEY_SENDER_EMAIL = "sender_email"
        internal const val KEY_SENDER_NAME = "sender_name"
        internal const val KEY_SUBJECT = "subject"
        internal const val KEY_REPLY_TEXT = "reply_text"

        internal fun resolveWorkerInputData(
            action: String,
            emailId: String? = null,
            mailboxId: String? = null,
            accountId: String? = null,
            streamKey: String? = null,
            streamLabel: String? = null,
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
                    streamLabel = streamLabel,
                    notificationId =
                        notificationId
                            ?: NotificationPolicy.streamSummaryNotificationId(resolvedAccountId, resolvedStreamKey),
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

        internal fun buildStreamModeWorkData(
            action: String,
            accountId: String,
            streamKey: String,
            notificationId: Int,
            streamLabel: String? = null,
        ): Data =
            workDataOf(
                KEY_ACTION to action,
                KEY_ACCOUNT_ID to accountId,
                KEY_STREAM_KEY to streamKey,
                KEY_STREAM_LABEL to streamLabel,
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
            val streamLabel =
                inputData
                    .getString(NotificationActionReceiver.KEY_STREAM_LABEL)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: streamKey
            val notificationId =
                inputData.getInt(
                    NotificationActionReceiver.KEY_NOTIFICATION_ID,
                    NotificationPolicy.streamSummaryNotificationId(accountId, streamKey),
                )
            return executeStreamActionAttempt(
                action = action,
                accountId = accountId,
                streamKey = streamKey,
                streamLabel = streamLabel,
                runAttemptCount = runAttemptCount,
                performAction = {
                    executeStreamAction(
                        action = action,
                        accountId = accountId,
                        streamKey = streamKey,
                        notificationId = notificationId,
                        mailRepository = container.mailRepository,
                        settingsRepository = container.settingsRepository,
                        scheduleNextDigest = { settings ->
                            DigestAlarmReceiver.scheduleNext(applicationContext, settings)
                        },
                        cancelNotification = {},
                    )
                },
                cancelNotification = {
                    container.notificationHelper.cancelNotification(notificationId)
                },
                notifyFailure = { label ->
                    val retryIntent =
                        NotificationHelper.buildStreamActionRetryIntent(
                            context = applicationContext,
                            action = action,
                            accountId = accountId,
                            streamKey = streamKey,
                            streamLabel = label,
                            notificationId = notificationId,
                        )
                    container.notificationHelper.notifyActionFailed(
                        action = action,
                        targetId = "$accountId:$streamKey",
                        targetLabel = label,
                        retryIntent = retryIntent,
                    )
                },
            )
        }

        val emailId = inputData.getString(NotificationActionReceiver.KEY_EMAIL_ID) ?: return Result.failure()
        val mailboxId = inputData.getString(NotificationActionReceiver.KEY_MAILBOX_ID)
        val threadId = inputData.getString(NotificationActionReceiver.KEY_THREAD_ID)
        val accountId = inputData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID)
        val subject = inputData.getString(NotificationActionReceiver.KEY_SUBJECT)
        val notificationId =
            inputData.getInt(
                NotificationActionReceiver.KEY_NOTIFICATION_ID,
                NotificationHelper.notificationIdForEmail(emailId),
            )

        if (action == NotificationActionReceiver.ACTION_MARK_READ ||
            action == NotificationActionReceiver.ACTION_ARCHIVE ||
            action == NotificationActionReceiver.ACTION_DELETE
        ) {
            var resolvedSubject = subject?.trim()?.takeIf { it.isNotEmpty() }
            var resolvedMailboxId = mailboxId?.trim()?.takeIf { it.isNotEmpty() }
            return executeEmailActionAttempt(
                action = action,
                emailId = emailId,
                mailboxId = resolvedMailboxId,
                subject = resolvedSubject,
                runAttemptCount = runAttemptCount,
                ensureBooted = {
                    if (!container.mailRepository.isBooted.value) {
                        container.mailRepository.boot()
                    }
                },
                resolveMissingMailboxId = {
                    val recovered =
                        resolveMissingMailboxId(
                            mailRepository = container.mailRepository,
                            emailId = emailId,
                            threadId = threadId,
                            accountId = accountId,
                        )
                    if (resolvedSubject.isNullOrBlank()) {
                        resolvedSubject = recovered.subject
                    }
                    resolvedMailboxId = recovered.mailboxId
                    recovered.mailboxId
                },
                markRead = { id ->
                    container.mailRepository.setKeywords(
                        emailIds = listOf(id),
                        add = listOf(Keyword.SEEN),
                    )
                },
                moveEmail = { id, fromMailboxId, destination ->
                    container.mailRepository.moveEmails(
                        emailIds = listOf(id),
                        fromMailboxId = fromMailboxId,
                        destination = destination,
                        holdMs = 0,
                    )
                },
                cancelNotification = {
                    container.notificationHelper.cancelNotification(notificationId)
                },
                notifyFailure = { label, allowRetry ->
                    val retryIntent =
                        if (allowRetry) {
                            NotificationHelper.buildEmailActionRetryIntent(
                                context = applicationContext,
                                action = action,
                                emailId = emailId,
                                mailboxId = resolvedMailboxId,
                                threadId = threadId,
                                accountId = accountId,
                                subject = label ?: resolvedSubject,
                                notificationId = notificationId,
                            )
                        } else {
                            null
                        }
                    container.notificationHelper.notifyActionFailed(
                        action = action,
                        targetId = emailId,
                        targetLabel = label ?: resolvedSubject,
                        retryIntent = retryIntent,
                    )
                },
            )
        }

        if (action != NotificationActionReceiver.ACTION_INLINE_REPLY) {
            return Result.failure()
        }

        return executeInlineReplyAttempt(
            emailId = emailId,
            runAttemptCount = runAttemptCount,
            prepareReply = {
                if (!container.mailRepository.isBooted.value) {
                    container.mailRepository.boot()
                }
                val replyText =
                    inputData
                        .getString(NotificationActionReceiver.KEY_REPLY_TEXT)
                        ?.trim()
                        .orEmpty()
                if (replyText.isEmpty()) {
                    return@executeInlineReplyAttempt null
                }

                var resolvedAccountId = accountId
                var senderEmail = inputData.getString(NotificationActionReceiver.KEY_SENDER_EMAIL)
                var senderName = inputData.getString(NotificationActionReceiver.KEY_SENDER_NAME)
                var resolvedSubject = subject.orEmpty()

                if (resolvedAccountId.isNullOrBlank() || senderEmail.isNullOrBlank()) {
                    if (!threadId.isNullOrBlank()) {
                        val emails =
                            runCatching {
                                container.mailRepository.threadEmails(threadId, mailboxId)
                            }.getOrDefault(emptyList())
                        val ref = emails.firstOrNull { it.id == emailId } ?: emails.lastOrNull()
                        if (ref != null) {
                            resolvedAccountId = resolvedAccountId ?: ref.accountId
                            val addr = ref.replyTo.firstOrNull() ?: ref.from.firstOrNull()
                            senderEmail = senderEmail ?: addr?.email
                            senderName = senderName ?: addr?.name
                            if (resolvedSubject.isBlank()) resolvedSubject = ref.subject.orEmpty()
                        }
                    }
                }

                if (resolvedAccountId.isNullOrBlank() || senderEmail.isNullOrBlank()) {
                    return@executeInlineReplyAttempt null
                }

                PreparedInlineReply(
                    draft =
                        buildInlineReplyDraft(
                            accountId = resolvedAccountId,
                            senderName = senderName,
                            senderEmail = senderEmail,
                            subject = resolvedSubject,
                            replyText = replyText,
                            inReplyToEmailId = emailId,
                        ),
                    recipient = senderName?.takeIf { it.isNotBlank() } ?: senderEmail,
                )
            },
            send = { draft -> container.mailRepository.send(draft) },
            markReplied = {
                container.mailRepository.setKeywords(
                    emailIds = listOf(emailId),
                    add = listOf(Keyword.SEEN, Keyword.ANSWERED),
                )
            },
            cancelNotification = {
                container.notificationHelper.cancelNotification(notificationId)
            },
            onFailureLog = { err ->
                Log.w(TAG, "NotificationActionWorker failed for action=$action (attempt=$runAttemptCount)", err)
            },
            fallbackDraft = { buildDraftFromInputData(emailId, inputData) },
            fallbackRecipient = {
                inputData.getString(NotificationActionReceiver.KEY_SENDER_NAME)?.takeIf { it.isNotBlank() }
                    ?: inputData.getString(NotificationActionReceiver.KEY_SENDER_EMAIL).orEmpty()
            },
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

    internal data class PreparedInlineReply(
        val draft: Draft,
        val recipient: String,
    )

    companion object {
        private const val TAG = "NotificationActionWkr"
        internal const val MAX_RETRIES = 3

        internal data class ResolvedMailboxMetadata(
            val mailboxId: String?,
            val subject: String? = null,
        )

        internal suspend fun resolveMissingMailboxId(
            mailRepository: top.xihale.puremail.data.MailRepository,
            emailId: String,
            threadId: String?,
            accountId: String?,
        ): ResolvedMailboxMetadata {
            val normalizedThreadId =
                threadId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return ResolvedMailboxMetadata(mailboxId = null)
            val emails =
                runCatching {
                    mailRepository.threadEmails(normalizedThreadId, null)
                }.getOrDefault(emptyList())
            val ref = emails.firstOrNull { it.id == emailId } ?: emails.lastOrNull()
            val resolvedAccountId =
                accountId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ref?.accountId?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedSubject = ref?.subject?.trim()?.takeIf { it.isNotEmpty() }
            val summary =
                runCatching {
                    mailRepository.gateway.threadSummariesByIds(
                        threadIds = listOf(normalizedThreadId),
                        accountId = resolvedAccountId,
                        preferredMailboxId = null,
                    )
                }.getOrDefault(emptyList())
                    .let { summaries ->
                        summaries.firstOrNull { it.threadId == normalizedThreadId } ?: summaries.firstOrNull()
                    }
            return ResolvedMailboxMetadata(
                mailboxId = summary?.mailboxId?.trim()?.takeIf { it.isNotEmpty() },
                subject =
                    resolvedSubject ?: summary
                        ?.latest
                        ?.subject
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() },
            )
        }

        internal suspend fun executeStreamActionAttempt(
            action: String,
            accountId: String,
            streamKey: String,
            streamLabel: String?,
            runAttemptCount: Int,
            performAction: suspend () -> Unit,
            cancelNotification: () -> Unit,
            notifyFailure: (label: String) -> Unit,
        ): Result {
            val resolvedLabel = streamLabel?.trim()?.takeIf { it.isNotEmpty() } ?: streamKey
            return runCatching {
                performAction()
                cancelNotification()
                Result.success()
            }.getOrElse { err ->
                runCatching {
                    Log.w(
                        TAG,
                        "NotificationActionWorker failed for stream action=$action accountId=$accountId " +
                            "(attempt=$runAttemptCount)",
                        err,
                    )
                }
                if (runAttemptCount < MAX_RETRIES) {
                    Result.retry()
                } else {
                    notifyFailure(resolvedLabel)
                    Result.failure()
                }
            }
        }

        internal suspend fun executeEmailActionAttempt(
            action: String,
            emailId: String,
            mailboxId: String?,
            subject: String?,
            runAttemptCount: Int,
            ensureBooted: suspend () -> Unit = {},
            resolveMissingMailboxId: suspend () -> String? = { null },
            markRead: suspend (emailId: String) -> Unit,
            moveEmail: suspend (emailId: String, fromMailboxId: String, destination: Destination) -> Unit,
            cancelNotification: () -> Unit,
            notifyFailure: (subject: String?, allowRetry: Boolean) -> Unit,
        ): Result =
            runCatching {
                ensureBooted()
                when (action) {
                    NotificationActionReceiver.ACTION_MARK_READ -> {
                        markRead(emailId)
                    }

                    NotificationActionReceiver.ACTION_ARCHIVE,
                    NotificationActionReceiver.ACTION_DELETE,
                    -> {
                        val resolvedMailboxId =
                            mailboxId?.trim()?.takeIf { it.isNotEmpty() }
                                ?: resolveMissingMailboxId()?.trim()?.takeIf { it.isNotEmpty() }
                        if (resolvedMailboxId == null) {
                            notifyFailure(subject, false)
                            return Result.failure()
                        }
                        val destination =
                            if (action == NotificationActionReceiver.ACTION_DELETE) {
                                Destination.Trash
                            } else {
                                Destination.Archive
                            }
                        moveEmail(emailId, resolvedMailboxId, destination)
                    }

                    else -> {
                        return Result.failure()
                    }
                }
                cancelNotification()
                Result.success()
            }.getOrElse { err ->
                runCatching {
                    Log.w(TAG, "NotificationActionWorker failed for action=$action (attempt=$runAttemptCount)", err)
                }
                if (runAttemptCount < MAX_RETRIES) {
                    Result.retry()
                } else {
                    notifyFailure(subject, true)
                    Result.failure()
                }
            }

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
            draft: Draft? = null,
            recipient: String = "",
            runAttemptCount: Int,
            prepareReply: suspend () -> PreparedInlineReply? = {
                draft?.let { PreparedInlineReply(draft = it, recipient = recipient) }
            },
            send: suspend (Draft) -> Unit,
            markReplied: suspend () -> Unit,
            cancelNotification: () -> Unit = {},
            onFailureLog: (Throwable) -> Unit = { err ->
                runCatching {
                    Log.w(
                        TAG,
                        "NotificationActionWorker failed for action=${NotificationActionReceiver.ACTION_INLINE_REPLY} " +
                            "(attempt=$runAttemptCount)",
                        err,
                    )
                }
            },
            fallbackDraft: () -> Draft? = { draft },
            fallbackRecipient: () -> String = { recipient },
            saveDraft: suspend (Draft) -> Unit,
            notifyFailure: (emailId: String, recipient: String, subject: String, draftSaved: Boolean) -> Unit,
        ): Result {
            var prepared: PreparedInlineReply? = null
            var sent = false
            return runCatching {
                prepared = prepareReply()
                val activeReply = prepared
                if (activeReply != null) {
                    send(activeReply.draft)
                    sent = true
                    markReplied()
                }
                cancelNotification()
                Result.success()
            }.getOrElse { err ->
                onFailureLog(err)
                if (runAttemptCount < MAX_RETRIES) {
                    Result.retry()
                } else {
                    if (!sent) {
                        recoverExhaustedInlineReply(
                            emailId = emailId,
                            draft = prepared?.draft ?: fallbackDraft(),
                            recipient = prepared?.recipient ?: fallbackRecipient(),
                            saveDraft = saveDraft,
                            notifyFailure = notifyFailure,
                        )
                    }
                    Result.failure()
                }
            }
        }

        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L

        internal suspend fun executeStreamAction(
            action: String,
            accountId: String,
            streamKey: String,
            notificationId: Int,
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            scheduleNextDigest: (UserSettings) -> Unit,
            cancelNotification: (Int) -> Unit,
        ) {
            if (!mailRepository.isBooted.value) {
                mailRepository.boot(prefetchUi = false)
            }
            val targetMode =
                if (action == NotificationActionReceiver.ACTION_STREAM_TO_DIGEST) {
                    DeliveryMode.SCHEDULED_DIGEST
                } else {
                    DeliveryMode.SILENT_IN_INBOX
                }
            mailRepository.setStreamRule(
                accountId = accountId,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = targetMode,
            )
            if (targetMode == DeliveryMode.SCHEDULED_DIGEST) {
                withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                    settingsRepository.isLoaded.first { it }
                }
                if (!settingsRepository.settings.value.notificationDigestEnabled) {
                    settingsRepository.setNotificationDigestEnabled(true)
                }
                val settings = settingsRepository.settings.value
                if (settings.notificationsEnabled && settings.notificationDigestEnabled) {
                    scheduleNextDigest(settings)
                }
            }
            cancelNotification(notificationId)
        }
    }
}
