package top.xihale.puremail.push

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.core.StreamDeliveryMode
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import java.util.Calendar

/**
 * Unified notification delivery router shared by Instant Push ([PushService]),
 * UnifiedPush ([UnifiedPushReceiver] -> [SyncWorker]), and periodic polling ([SyncWorker]).
 *
 * Drains durable pending items from SQLite `notification_queue`, routes each through
 * [NotificationPolicy.decideNotification], persists coalesced burst state or digest rows
 * in SQLite, and acknowledges delivered email IDs only after delivery/queuing succeeds.
 */
class NotificationRouter(
    private val context: Context,
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: NotificationHelper,
) {
    private val appContext = context.applicationContext
    private val routingMutex = Mutex()
    private val recentBurstSubjects = LinkedHashMap<Pair<String, String>, ArrayDeque<String>>()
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

            if (!notificationHelper.hasNotificationPermission()) {
                Log.w(TAG, "Deferring ${pending.size} pending notification(s): missing POST_NOTIFICATIONS permission")
                return
            }

            withContext(NonCancellable) {
                val accounts = mailRepository.accounts.value.ifEmpty {
                    mailRepository.gateway.listAccounts()
                }
                val accountsById = accounts.associateBy { it.id }
                val acknowledgedIds = mutableListOf<String>()
                var scheduledAnyDigest = false

                for (message in pending) {
                    val nowMs = System.currentTimeMillis()
                    val currentHour = Calendar.getInstance().apply { timeInMillis = nowMs }
                        .get(Calendar.HOUR_OF_DAY)
                    val msgAccountId = message.email.accountId
                    val streamKey = StreamKeyResolver.resolve(message)
                    val existingState = mailRepository.streamNotificationState(msgAccountId, streamKey)

                    val decision = NotificationPolicy.decideNotification(
                        message = message,
                        settings = settings,
                        streamState = existingState,
                        nowMs = nowMs,
                        currentHour = currentHour,
                        sdkInt = Build.VERSION.SDK_INT,
                    )

                    when (decision) {
                        is NotificationDecision.PromotedLiveUpdate -> {
                            notificationHelper.postRoutedMessageNotification(
                                message = message,
                                account = accountsById[msgAccountId],
                                settings = settings,
                                silent = decision.silent,
                            )
                        }
                        is NotificationDecision.ImmediateAlert -> {
                            notificationHelper.postRoutedMessageNotification(
                                message = message,
                                account = accountsById[msgAccountId],
                                settings = settings,
                                silent = decision.silent,
                            )
                        }
                        is NotificationDecision.CoalesceSummary -> {
                            val updatedState = StreamNotificationState(
                                accountId = msgAccountId,
                                streamKey = decision.streamKey,
                                deliveryMode = existingState?.deliveryMode ?: StreamDeliveryMode.BURST_COALESCED,
                                windowStartedAt = decision.windowStartedAtMs,
                                lastAlertedAt = if (decision.isInitialAlert) {
                                    nowMs
                                } else {
                                    existingState?.lastAlertedAt?.takeIf { it > 0L } ?: nowMs
                                },
                                burstCount = decision.burstCount,
                                summaryNotificationId = decision.summaryNotificationId,
                            )
                            mailRepository.upsertStreamNotificationState(updatedState)
                            val recentLines = recordRecentSubject(
                                accountId = msgAccountId,
                                streamKey = decision.streamKey,
                                subject = message.email.subject?.takeIf { it.isNotBlank() } ?: "(No subject)",
                                reset = decision.isInitialAlert,
                            )
                            val recentThreadIds = recordRecentThreadId(
                                accountId = msgAccountId,
                                streamKey = decision.streamKey,
                                threadId = message.email.threadId,
                                reset = decision.isInitialAlert,
                            )
                            notificationHelper.postCoalescedStreamSummaryNotification(
                                message = message,
                                account = accountsById[msgAccountId],
                                settings = settings,
                                decision = decision,
                                recentLines = recentLines,
                                recentThreadIds = recentThreadIds,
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
                    DigestAlarmReceiver.scheduleNext(appContext, settings)
                }

                if (acknowledgedIds.isNotEmpty()) {
                    mailRepository.acknowledgeNotifications(acknowledgedIds)
                }
            }
        }
    }

    private fun recordRecentSubject(
        accountId: String,
        streamKey: String,
        subject: String,
        reset: Boolean,
    ): List<String> {
        val key = accountId to streamKey
        val deque = if (reset) {
            ArrayDeque<String>().also { recentBurstSubjects[key] = it }
        } else {
            recentBurstSubjects.getOrPut(key) { ArrayDeque() }
        }
        deque.addFirst(subject)
        while (deque.size > MAX_RECENT_SUBJECTS) {
            deque.removeLast()
        }
        if (recentBurstSubjects.size > MAX_CACHED_STREAMS) {
            val oldestKey = recentBurstSubjects.keys.firstOrNull()
            if (oldestKey != null && oldestKey != key) {
                recentBurstSubjects.remove(oldestKey)
            }
        }
        return deque.toList()
    }

    private fun recordRecentThreadId(
        accountId: String,
        streamKey: String,
        threadId: String,
        reset: Boolean,
    ): List<String> {
        val key = accountId to streamKey
        val deque = if (reset) {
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
        private const val MAX_RECENT_SUBJECTS = 6
        private const val MAX_CACHED_STREAMS = 64
    }
}
