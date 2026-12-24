package top.xihale.puremail.push

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import java.time.Instant
import java.time.ZoneId

/**
 * Unified notification delivery router shared by Instant Push ([PushService]),
 * UnifiedPush ([UnifiedPushReceiver] -> [SyncWorker]), and periodic polling ([SyncWorker]).
 *
 * Drains durable pending items from SQLite `notification_queue`, routes each through
 * [NotificationPolicy.decideNotification], persists coalesced burst state or digest rows
 * in SQLite, and acknowledges delivered email IDs only after delivery/queuing succeeds.
 */
class NotificationRouter internal constructor(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val hasNotificationPermission: () -> Boolean,
    private val postRoutedMessage: (NewMessage, Account?, UserSettings, Boolean) -> Boolean,
    private val postCoalescedStream: (
        NewMessage,
        Account?,
        UserSettings,
        NotificationDecision.CoalesceSummary,
        List<String>,
        List<String>,
    ) -> Unit,
    private val scheduleDigest: (UserSettings) -> Unit,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        mailRepository: MailRepository,
        settingsRepository: SettingsRepository,
        notificationHelper: NotificationHelper,
    ) : this(
        mailRepository = mailRepository,
        settingsRepository = settingsRepository,
        hasNotificationPermission = { notificationHelper.hasNotificationPermission() },
        postRoutedMessage = { message, account, settings, silent ->
            notificationHelper.postRoutedMessageNotification(
                message = message,
                account = account,
                settings = settings,
                silent = silent,
            )
        },
        postCoalescedStream = { message, account, settings, decision, recentLines, recentThreadIds ->
            notificationHelper.postCoalescedStreamSummaryNotification(
                message = message,
                account = account,
                settings = settings,
                decision = decision,
                recentLines = recentLines,
                recentThreadIds = recentThreadIds,
            )
        },
        scheduleDigest = { settings ->
            DigestAlarmReceiver.scheduleNext(context.applicationContext, settings)
        },
    )

    private val routingMutex = Mutex()
    private val recentBurstThreadIds = LinkedHashMap<Pair<String, String>, ArrayDeque<String>>()

    suspend fun processPendingNotifications(accountId: String? = null) {
        routingMutex.withLock {
            val pending = mailRepository.pendingNotifications(accountId)
            if (pending.isEmpty()) return

            val settings = settingsRepository.settings.value
            if (!settings.notificationsEnabled) {
                // Notifications disabled: acknowledge so stale items don't fire later if re-enabled.
                mailRepository.acknowledgeNotifications(pending.map { it.email.id })
                return
            }

            if (!hasNotificationPermission()) {
                Log.w(TAG, "Deferring ${pending.size} pending notification(s): missing POST_NOTIFICATIONS permission")
                return
            }

            withContext(NonCancellable) {
                val accounts =
                    mailRepository.accounts.value.ifEmpty {
                        mailRepository.gateway.listAccounts()
                    }
                val accountsById = accounts.associateBy { it.id }
                val streamRules = mailRepository.listStreamRules(accountId = null)
                val acknowledgedIds = mutableListOf<String>()
                var scheduledAnyDigest = false

                for (message in pending) {
                    val nowMs = nowMsProvider()
                    val currentHour =
                        Instant
                            .ofEpochMilli(nowMs)
                            .atZone(ZoneId.systemDefault())
                            .hour
                    val msgAccountId = message.email.accountId
                    val streamKey = NotificationPolicy.canonicalStreamKey(message)
                    val existingState =
                        if (!streamKey.isNullOrBlank()) {
                            mailRepository.streamNotificationState(msgAccountId, streamKey)
                        } else {
                            null
                        }

                    val decision =
                        NotificationPolicy.decideNotification(
                            message = message,
                            settings = settings,
                            streamState = existingState,
                            nowMs = nowMs,
                            currentHour = currentHour,
                            sdkInt = Build.VERSION.SDK_INT,
                            streamRules = streamRules,
                        )

                    when (decision) {
                        is NotificationDecision.PromotedLiveUpdate -> {
                            postRoutedMessage(
                                message,
                                accountsById[msgAccountId],
                                settings,
                                decision.silent,
                            )
                        }

                        is NotificationDecision.ImmediateAlert -> {
                            postRoutedMessage(
                                message,
                                accountsById[msgAccountId],
                                settings,
                                decision.silent,
                            )
                        }

                        is NotificationDecision.CoalesceSummary -> {
                            val stateStreamKey =
                                decision.streamKey.ifBlank {
                                    NotificationPolicy.senderEmailFor(message.email) ?: message.email.threadId
                                }
                            val subject = message.email.subject?.takeIf { it.isNotBlank() } ?: "(No subject)"
                            val recentLines =
                                updateRecentSubjects(
                                    existing = existingState?.recentSubjects.orEmpty(),
                                    subject = subject,
                                    reset = decision.isInitialAlert,
                                )
                            val burstEmailIds =
                                updateBurstEmailIds(
                                    existing = existingState?.burstEmailIds.orEmpty(),
                                    emailId = message.email.id,
                                    reset = decision.isInitialAlert,
                                )
                            val updatedState =
                                StreamNotificationState(
                                    accountId = msgAccountId,
                                    streamKey = stateStreamKey,
                                    windowStartedAt = decision.windowStartedAtMs,
                                    lastAlertedAt =
                                        if (decision.isInitialAlert) {
                                            nowMs
                                        } else {
                                            existingState?.lastAlertedAt?.takeIf { it > 0L } ?: nowMs
                                        },
                                    burstCount = decision.burstCount,
                                    summaryNotificationId = decision.summaryNotificationId,
                                    recentSubjects = recentLines,
                                    burstEmailIds = burstEmailIds,
                                )
                            mailRepository.upsertStreamNotificationState(updatedState)
                            val recentThreadIds =
                                recordRecentThreadId(
                                    accountId = msgAccountId,
                                    streamKey = stateStreamKey,
                                    threadId = message.email.threadId,
                                    reset = decision.isInitialAlert,
                                )
                            postCoalescedStream(
                                message,
                                accountsById[msgAccountId],
                                settings,
                                decision,
                                recentLines,
                                recentThreadIds,
                            )
                        }

                        is NotificationDecision.EnqueueDigest -> {
                            mailRepository.enqueueDigestItem(
                                accountId = msgAccountId,
                                emailId = message.email.id,
                                streamKey = decision.streamKey,
                                threadId = message.email.threadId,
                                mailboxId = message.mailboxId,
                                category = message.category,
                                scheduledFor = decision.scheduledForMs,
                            )
                            scheduledAnyDigest = true
                        }

                        is NotificationDecision.SuppressSilent -> {
                            Log.d(
                                TAG,
                                "Suppressed notification email=${message.email.id} stream=${decision.streamKey} reason=${decision.reason}",
                            )
                        }
                    }

                    acknowledgedIds.add(message.email.id)
                }

                if (scheduledAnyDigest) {
                    scheduleDigest(settings)
                }

                if (acknowledgedIds.isNotEmpty()) {
                    mailRepository.acknowledgeNotifications(acknowledgedIds)
                }
            }
        }
    }

    private fun recordRecentThreadId(
        accountId: String,
        streamKey: String,
        threadId: String,
        reset: Boolean,
    ): List<String> {
        val key = accountId to streamKey
        val deque =
            if (reset) {
                ArrayDeque<String>().also { recentBurstThreadIds[key] = it }
            } else {
                recentBurstThreadIds.getOrPut(key) { ArrayDeque() }
            }
        val normalized = threadId.trim()
        if (normalized.isNotEmpty()) {
            deque.remove(normalized)
            deque.addFirst(normalized)
            while (deque.size > NotificationHelper.MAX_DIGEST_INTENT_THREAD_IDS) {
                deque.removeLast()
            }
        }
        if (recentBurstThreadIds.size > MAX_CACHED_STREAMS) {
            val oldestKey = recentBurstThreadIds.keys.firstOrNull()
            if (oldestKey != null && oldestKey != key) {
                recentBurstThreadIds.remove(oldestKey)
            }
        }
        return deque.toList()
    }

    companion object {
        private const val TAG = "NotificationRouter"
        internal const val MAX_RECENT_SUBJECTS = 6
        private const val MAX_CACHED_STREAMS = 64

        internal fun updateRecentSubjects(
            existing: List<String>,
            subject: String,
            reset: Boolean,
        ): List<String> =
            if (reset) {
                listOf(subject)
            } else {
                (listOf(subject) + existing).take(MAX_RECENT_SUBJECTS)
            }

        internal fun updateBurstEmailIds(
            existing: List<String>,
            emailId: String,
            reset: Boolean,
        ): List<String> =
            if (reset) {
                listOf(emailId)
            } else {
                (existing + emailId).distinct()
            }
    }
}
