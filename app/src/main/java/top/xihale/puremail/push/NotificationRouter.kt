package top.xihale.puremail.push

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.DigestEnqueueItem
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamRuleIndex
import top.xihale.puremail.core.StreamStateKey
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.runSuspendCatching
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
    private val postReminder: (DueReminder, Account?, UserSettings) -> Boolean = { _, _, _ -> false },
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val noSubjectProvider: () -> String = { "(No subject)" },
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
        noSubjectProvider = { context.applicationContext.getString(R.string.no_subject) },
        postReminder = { reminder, account, settings ->
            notificationHelper.postReminderNotification(
                reminder = reminder,
                account = account,
                settings = settings,
            )
        },
    )

    private data class PendingCoalescedPost(
        val latestMessage: NewMessage,
        val account: Account?,
        val decision: NotificationDecision.CoalesceSummary,
        val recentLines: List<String>,
        val recentThreadIds: List<String>,
    )

    private val routingMutex = Mutex()
    private val reminderMutex = Mutex()
    private val recentBurstThreadIds = LinkedHashMap<Pair<String, String>, ArrayDeque<String>>()

    suspend fun processPendingNotifications(accountId: String? = null) {
        routingMutex.withLock {
            val pending = mailRepository.pendingNotifications(accountId)
            if (pending.isEmpty()) return

            val settings =
                if (settingsRepository.isLoaded.value) {
                    settingsRepository.settings.value
                } else {
                    settingsRepository.settings.value.copy(appLockEnabled = true)
                }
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
                val streamRuleIndex = StreamRuleIndex.from(streamRules)

                val preloadKeys =
                    pending
                        .mapNotNull { message ->
                            val streamKey = NotificationPolicy.canonicalStreamKey(message)
                            if (!streamKey.isNullOrBlank()) {
                                StreamStateKey(
                                    accountId = message.email.accountId,
                                    streamKey = streamKey,
                                )
                            } else {
                                null
                            }
                        }.distinct()
                val streamStatesByKey =
                    LinkedHashMap<Pair<String, String>, StreamNotificationState>(preloadKeys.size)
                if (preloadKeys.isNotEmpty()) {
                    for (state in mailRepository.streamNotificationStates(preloadKeys)) {
                        streamStatesByKey[state.accountId to state.streamKey] = state
                    }
                }

                val dirtyStreamStates = LinkedHashMap<Pair<String, String>, StreamNotificationState>()
                val dirtyBurstEmailIds = HashMap<Pair<String, String>, LinkedHashSet<String>>()
                val pendingCoalescedPosts = LinkedHashMap<Pair<String, String>, PendingCoalescedPost>()
                val digestItemsToEnqueue = mutableListOf<DigestEnqueueItem>()
                val acknowledgedIds = mutableListOf<String>()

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
                            streamStatesByKey[msgAccountId to streamKey]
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
                            streamRuleIndex = streamRuleIndex,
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
                            val stateKey = msgAccountId to stateStreamKey
                            val baseState = existingState ?: streamStatesByKey[stateKey]
                            val subject = message.email.subject?.takeIf { it.isNotBlank() } ?: noSubjectProvider()
                            val recentLines =
                                updateRecentSubjects(
                                    existing = baseState?.recentSubjects.orEmpty(),
                                    subject = subject,
                                    reset = decision.isInitialAlert,
                                )
                            val burstEmailIdSet =
                                dirtyBurstEmailIds.getOrPut(stateKey) {
                                    LinkedHashSet<String>().apply {
                                        if (!decision.isInitialAlert) {
                                            baseState?.burstEmailIds?.let(::addAll)
                                        }
                                    }
                                }
                            if (decision.isInitialAlert) {
                                burstEmailIdSet.clear()
                            }
                            burstEmailIdSet.add(message.email.id)
                            val updatedState =
                                StreamNotificationState(
                                    accountId = msgAccountId,
                                    streamKey = stateStreamKey,
                                    windowStartedAt = decision.windowStartedAtMs,
                                    lastAlertedAt =
                                        if (decision.isInitialAlert) {
                                            nowMs
                                        } else {
                                            baseState?.lastAlertedAt?.takeIf { it > 0L } ?: nowMs
                                        },
                                    burstCount = decision.burstCount,
                                    summaryNotificationId = decision.summaryNotificationId,
                                    recentSubjects = recentLines,
                                    burstEmailIds = emptyList(),
                                )
                            streamStatesByKey[stateKey] = updatedState
                            dirtyStreamStates[stateKey] = updatedState
                            val recentThreadIds =
                                recordRecentThreadId(
                                    accountId = msgAccountId,
                                    streamKey = stateStreamKey,
                                    threadId = message.email.threadId,
                                    reset = decision.isInitialAlert,
                                )
                            val previousPost = pendingCoalescedPosts[stateKey]
                            val mergedDecision =
                                if (previousPost != null && previousPost.decision.isInitialAlert && !decision.isInitialAlert) {
                                    decision.copy(
                                        isInitialAlert = true,
                                        silent = previousPost.decision.silent,
                                    )
                                } else {
                                    decision
                                }
                            pendingCoalescedPosts[stateKey] =
                                PendingCoalescedPost(
                                    latestMessage = message,
                                    account = accountsById[msgAccountId],
                                    decision = mergedDecision,
                                    recentLines = recentLines,
                                    recentThreadIds = recentThreadIds,
                                )
                        }

                        is NotificationDecision.EnqueueDigest -> {
                            digestItemsToEnqueue.add(
                                DigestEnqueueItem(
                                    accountId = msgAccountId,
                                    emailId = message.email.id,
                                    streamKey = decision.streamKey,
                                    threadId = message.email.threadId,
                                    mailboxId = message.mailboxId,
                                    category = message.category,
                                    scheduledFor = decision.scheduledForMs,
                                ),
                            )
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

                if (dirtyStreamStates.isNotEmpty() || digestItemsToEnqueue.isNotEmpty()) {
                    val streamStatesToPersist =
                        dirtyStreamStates.map { (stateKey, state) ->
                            val burstSet = dirtyBurstEmailIds[stateKey]
                            if (burstSet != null) {
                                state.copy(burstEmailIds = burstSet.toList())
                            } else {
                                state
                            }
                        }
                    mailRepository.persistNotificationRoutingBatch(
                        streamStates = streamStatesToPersist,
                        digestItems = digestItemsToEnqueue,
                    )
                }

                for (post in pendingCoalescedPosts.values) {
                    postCoalescedStream(
                        post.latestMessage,
                        post.account,
                        settings,
                        post.decision,
                        post.recentLines,
                        post.recentThreadIds,
                    )
                }

                if (digestItemsToEnqueue.isNotEmpty()) {
                    scheduleDigest(settings)
                }

                if (acknowledgedIds.isNotEmpty()) {
                    mailRepository.acknowledgeNotifications(acknowledgedIds)
                }
            }
        }
    }

    /**
     * Surfaces due snooze and follow-up reminders and posts dedicated reminder notifications
     * directly, bypassing stream digest and burst-coalescing suppression rules.
     *
     * Respects [UserSettings.notificationsEnabled] and Android `POST_NOTIFICATIONS` permission:
     * when permission is missing, reminders remain unacknowledged in SQLite so they alert once
     * permission is granted.
     */
    suspend fun processDueReminders(): List<DueReminder> =
        reminderMutex.withLock {
            val dueReminders = mailRepository.surfaceDueReminderDetails()
            if (dueReminders.isEmpty()) {
                return emptyList()
            }

            val settings =
                if (settingsRepository.isLoaded.value) {
                    settingsRepository.settings.value
                } else {
                    settingsRepository.settings.value.copy(appLockEnabled = true)
                }
            if (!settings.notificationsEnabled) {
                // Master notifications toggle is off: acknowledge so stale reminders don't fire later if re-enabled.
                mailRepository.acknowledgeReminderNotifications(dueReminders.map { it.emailId })
                return dueReminders
            }

            if (!hasNotificationPermission()) {
                Log.w(TAG, "Deferring ${dueReminders.size} due reminder notification(s): missing POST_NOTIFICATIONS permission")
                return dueReminders
            }

            withContext(NonCancellable) {
                val accounts =
                    mailRepository.accounts.value.ifEmpty {
                        runSuspendCatching { mailRepository.gateway.listAccounts() }.getOrDefault(emptyList())
                    }
                val accountsById = accounts.associateBy { it.id }
                val acknowledgedIds = mutableListOf<String>()

                for (reminder in dueReminders) {
                    val posted =
                        postReminder(
                            reminder,
                            accountsById[reminder.accountId],
                            settings,
                        )
                    if (posted) {
                        acknowledgedIds.add(reminder.emailId)
                    }
                }

                if (acknowledgedIds.isNotEmpty()) {
                    mailRepository.acknowledgeReminderNotifications(acknowledgedIds)
                }
            }
            dueReminders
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
    }
}
