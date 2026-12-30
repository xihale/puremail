package top.xihale.puremail.core

sealed class MailCoreException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class Network(
        val detail: String,
        cause: Throwable? = null,
    ) : MailCoreException("network: $detail", cause)

    class Auth(
        cause: Throwable? = null,
    ) : MailCoreException("authentication failed", cause)

    class Server(
        val detail: String,
        cause: Throwable? = null,
    ) : MailCoreException("server: $detail", cause)

    class Storage(
        val detail: String,
        cause: Throwable? = null,
    ) : MailCoreException("storage: $detail", cause)

    class NotFound(
        cause: Throwable? = null,
    ) : MailCoreException("not found", cause)

    class InvalidInput(
        val detail: String,
        cause: Throwable? = null,
    ) : MailCoreException("invalid input: $detail", cause)

    class Cancelled(
        cause: Throwable? = null,
    ) : MailCoreException("cancelled", cause)

    class AccountExists(
        cause: Throwable? = null,
    ) : MailCoreException("account already added", cause)
}

enum class Security {
    TLS,
    START_TLS,
}

data class ServerEndpoint(
    val host: String,
    val port: Int,
    val security: Security,
)

data class ServerConfig(
    val imap: ServerEndpoint,
    val smtp: ServerEndpoint,
    val username: String,
    val smtpUsername: String? = null,
)

enum class ConnectionStageStatus {
    AUTHENTICATED,
    REACHABLE,
    FAILED,
}

enum class ConnectionStageErrorKind {
    AUTH,
    TIMEOUT,
    UNREACHABLE,
    TLS,
    SERVER,
    INVALID_INPUT,
    NETWORK,
}

data class ConnectionStageOutcome(
    val status: ConnectionStageStatus,
    val errorKind: ConnectionStageErrorKind? = null,
    val detail: String? = null,
)

data class ConnectionTestResult(
    val imap: ConnectionStageOutcome,
    val smtp: ConnectionStageOutcome,
    val oauthIssuer: String? = null,
)

data class AccountConfig(
    val email: String,
    val displayName: String,
    val username: String,
    val smtpUsername: String? = null,
    val imap: ServerEndpoint,
    val smtp: ServerEndpoint,
)

enum class Authentication {
    PASSWORD,
    MICROSOFT,
    GOOGLE,
    SERVER,
}

data class SignInRequest(
    val url: String,
    val redirectUri: String,
)

data class Account(
    val id: String,
    val email: String,
    val displayName: String,
    val username: String,
    val smtpUsername: String? = null,
    val imap: ServerEndpoint,
    val smtp: ServerEndpoint,
    val color: Long,
    val authentication: Authentication,
    val syncWindowDays: Int = 30,
)

enum class MailboxRole {
    INBOX,
    SENT,
    DRAFTS,
    TRASH,
    JUNK,
    ARCHIVE,
    ALL,
    FLAGGED,
}

data class Mailbox(
    val id: String,
    val accountId: String,
    val name: String,
    val depth: Int,
    val parentId: String? = null,
    val role: MailboxRole? = null,
    val selectable: Boolean = true,
    val totalCount: Int = 0,
    val unreadCount: Int = 0,
    val remoteUnfetchedUnread: Int = 0,
    val syncInBackground: Boolean = false,
    val notifyNewMail: Boolean = false,
)

data class Address(
    val name: String? = null,
    val email: String,
)

data class BypassSignals(
    val otpCode: Boolean = false,
    val securityAlert: Boolean = false,
    val hasCalendar: Boolean = false,
    val humanCorrespondent: Boolean = false,
    val userRepliedOrStarred: Boolean = false,
) {
    fun any(): Boolean = otpCode || securityAlert || hasCalendar || humanCorrespondent || userRepliedOrStarred
}

enum class AuthStatus {
    PASS,
    FAIL,
    SOFT_FAIL,
    NEUTRAL,
    TEMP_ERROR,
    PERM_ERROR,
    NONE,
}

enum class AuthVerdict {
    VERIFIED,
    UNVERIFIED,
    FAILED,
}

data class SenderAuth(
    val spf: AuthStatus = AuthStatus.NONE,
    val dkim: AuthStatus = AuthStatus.NONE,
    val dmarc: AuthStatus = AuthStatus.NONE,
    val mailedBy: String? = null,
    val signedBy: String? = null,
    val tls: Boolean = false,
    val verdict: AuthVerdict = AuthVerdict.UNVERIFIED,
)

data class EmailSummary(
    val id: String,
    val accountId: String,
    val threadId: String,
    val subject: String? = null,
    val from: List<Address> = emptyList(),
    val to: List<Address> = emptyList(),
    val cc: List<Address> = emptyList(),
    val replyTo: List<Address> = emptyList(),
    val preview: String? = null,
    val receivedAt: Double,
    val isSeen: Boolean = false,
    val isFlagged: Boolean = false,
    val isAnswered: Boolean = false,
    val isDraft: Boolean = false,
    val hasAttachment: Boolean = false,
    val originalSender: String? = null,
    val listId: String? = null,
    val streamKey: String? = null,
    val bypassSignals: BypassSignals = BypassSignals(),
    val category: Category = Category.PRIMARY,
    val senderAuth: SenderAuth? = null,
)

data class SearchHit(
    val email: EmailSummary,
    val mailboxId: String,
)

data class RemoteSearchResult(
    val hits: List<SearchHit>,
    val fetchedCount: Int = 0,
    val failedAccounts: List<String> = emptyList(),
)

enum class Category {
    PRIMARY,
    TRANSACTIONS,
    UPDATES,
    PROMOTIONS,
}

data class ThreadAttachmentPreview(
    val emailId: String = "",
    val index: Int = 0,
    val filename: String,
    val mimeType: String,
    val size: Double = 0.0,
)

enum class ReminderKind {
    SNOOZE,
    FOLLOW_UP,
}

data class ThreadSummary(
    val key: String,
    val threadId: String,
    val mailboxId: String,
    val accountId: String,
    val latest: EmailSummary,
    val messageCount: Int,
    val unreadCount: Int,
    val isFlagged: Boolean,
    val isPinned: Boolean = false,
    val pinnedAt: Double? = null,
    val isMuted: Boolean = false,
    val hasAttachment: Boolean,
    val attachments: List<ThreadAttachmentPreview> = emptyList(),
    val lastReceivedAt: Double,
    val category: Category,
    val remindAt: Double? = null,
    val reminded: Boolean = false,
    val reminderKind: ReminderKind? = null,
    val bypassSignals: BypassSignals = BypassSignals(),
)

data class ThreadReminder(
    val remindAt: Double? = null,
    val reminded: Boolean = false,
    val reminderKind: ReminderKind? = null,
)

data class DueReminder(
    val emailId: String,
    val threadId: String,
    val accountId: String,
    val mailboxId: String,
    val kind: ReminderKind,
    val sender: String? = null,
    val subject: String? = null,
    val snippet: String? = null,
    val remindAt: Long,
)

data class SendingSignals(
    val bulk: Boolean = false,
    val automated: Boolean = false,
    val marketing: Boolean = false,
    val oneClick: Boolean = false,
) {
    fun hasAnyAutomatedSignal(): Boolean = bulk || automated || marketing || oneClick
}

data class StreamStateKey(
    val accountId: String,
    val streamKey: String,
)

data class StreamNotificationState(
    val accountId: String,
    val streamKey: String,
    val windowStartedAt: Long = 0L,
    val lastAlertedAt: Long = 0L,
    val burstCount: Int = 0,
    val summaryNotificationId: Int = 0,
    val recentSubjects: List<String> = emptyList(),
    val burstEmailIds: List<String> = emptyList(),
)

data class DigestEnqueueItem(
    val accountId: String,
    val emailId: String,
    val streamKey: String,
    val threadId: String,
    val mailboxId: String,
    val category: Category,
    val scheduledFor: Long,
)

data class NewMessage(
    val mailboxId: String,
    val email: EmailSummary,
    val category: Category,
    val listId: String? = email.listId,
    val streamKey: String? = email.streamKey,
    val bypassSignals: BypassSignals = email.bypassSignals,
    val signals: SendingSignals = SendingSignals(),
    val isMuted: Boolean = false,
)

data class DigestItem(
    val streamKey: String,
    val enqueuedAt: Long,
    val scheduledFor: Long,
    val message: NewMessage,
)

data class ThreadPage(
    val threads: List<ThreadSummary>,
    val nextCursor: String? = null,
)

data class InstantStreamRule(
    val accountId: String? = null,
    val streamKey: String,
)

data class BurstBundleConfig(
    val windowMs: Double = DEFAULT_WINDOW_MS,
    val minThreads: Int = DEFAULT_MIN_THREADS,
    val unbundledBundleIds: List<String> = emptyList(),
    val instantStreamRules: List<InstantStreamRule> = emptyList(),
) {
    fun isStreamInstant(
        accountId: String,
        streamKey: String,
    ): Boolean =
        instantStreamRules.any { rule ->
            rule.streamKey == streamKey && (rule.accountId == null || rule.accountId == accountId)
        }

    /**
     * Order-independent canonical fingerprint used to key L1 inbox page caches so unbundling
     * a stream or changing stream cadence never serves a stale [InboxListPage].
     */
    fun cacheFingerprint(): String =
        buildString {
            append(windowMs.toLong())
            append('|')
            append(minThreads)
            append('|')
            if (unbundledBundleIds.isNotEmpty()) {
                unbundledBundleIds.sorted().joinTo(this, separator = "\u001F")
            }
            append('|')
            if (instantStreamRules.isNotEmpty()) {
                instantStreamRules
                    .map { rule ->
                        val scope = rule.accountId?.let { "a:$it" } ?: "*"
                        "$scope\u001E${rule.streamKey}"
                    }.sorted()
                    .joinTo(this, separator = "\u001F")
            }
        }

    companion object {
        const val DEFAULT_WINDOW_MS: Double = 30.0 * 60.0 * 1000.0
        const val DEFAULT_MIN_THREADS: Int = 3

        fun streamUnbundleKey(
            accountId: String,
            mailboxId: String,
            streamKey: String,
        ): String = "burst:$accountId:$mailboxId:$streamKey"
    }
}

sealed interface InboxListItem {
    val itemKey: String
    val listKey: String get() = itemKey
    val memberThreads: List<ThreadSummary>

    data class SingleThread(
        val thread: ThreadSummary,
    ) : InboxListItem {
        override val itemKey: String get() = thread.key
        override val memberThreads: List<ThreadSummary> get() = listOf(thread)
    }

    data class BurstBundle(
        val bundleId: String,
        val streamKey: String,
        val streamLabel: String,
        val accountId: String,
        val mailboxId: String,
        val windowStart: Double,
        val windowEnd: Double,
        val unreadCount: Int,
        val totalCount: Int,
        val summaryRollup: String,
        val threads: List<ThreadSummary>,
    ) : InboxListItem {
        override val itemKey: String get() = bundleId
        override val memberThreads: List<ThreadSummary> get() = threads
        val threadCount: Int get() = totalCount
    }
}

data class InboxListPage(
    val items: List<InboxListItem>,
    val nextCursor: String? = null,
    val rawThreadCount: Int = items.sumOf { it.memberThreads.size },
) {
    val threads: List<ThreadSummary>
        get() = items.flatMap { it.memberThreads }
}

data class Attachment(
    val index: Int,
    val filename: String,
    val mimeType: String,
    val size: Double,
)

data class SavedAttachmentResult(
    val index: Int,
    val path: String? = null,
    val error: String? = null,
)

data class Unsubscribe(
    val httpsUrl: String? = null,
    val mailto: String? = null,
    val oneClick: Boolean = false,
)

sealed class UnsubscribeOutcome {
    data object Done : UnsubscribeOutcome()

    data class OpenInBrowser(
        val url: String,
    ) : UnsubscribeOutcome()
}

data class RenderedBody(
    val html: String? = null,
    val text: String,
    val bcc: List<Address> = emptyList(),
    val hasRemoteContent: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val unsubscribe: Unsubscribe? = null,
    val calendar: String? = null,
    val senderAuth: SenderAuth? = null,
)

data class OutgoingAttachment(
    val path: String,
    val filename: String,
    val mimeType: String,
    val contentId: String? = null,
    val isInline: Boolean = false,
)

data class Draft(
    val accountId: String,
    val to: List<Address> = emptyList(),
    val cc: List<Address> = emptyList(),
    val bcc: List<Address> = emptyList(),
    val subject: String = "",
    val bodyText: String = "",
    val bodyHtml: String? = null,
    val inReplyToEmailId: String? = null,
    val draftEmailId: String? = null,
    val attachments: List<OutgoingAttachment> = emptyList(),
    val from: Address? = null,
    val replyTo: Address? = null,
    val calendar: String? = null,
    val followUpAt: Long? = null,
)

data class SavedMessage(
    val subject: String,
    val from: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val replyTo: List<Address> = emptyList(),
    val listId: String? = null,
    val date: Long? = null,
    val senderAuth: SenderAuth? = null,
    val body: RenderedBody,
)

enum class Keyword {
    SEEN,
    FLAGGED,
    ANSWERED,
    PINNED,
}

sealed class Destination {
    data class Mailbox(
        val mailboxId: String,
    ) : Destination()

    data object Inbox : Destination()

    data object Archive : Destination()

    data object Junk : Destination()

    data object Trash : Destination()

    data object PermanentDelete : Destination()
}

data class EmailMove(
    val emailIds: List<String>,
    val fromMailboxId: String,
    val destination: Destination,
)

data class Relocation(
    val emailIds: List<String>,
    val targetMailboxId: String? = null,
)

enum class StreamScopeKind {
    STREAM,
    SENDER,
    DOMAIN,
    CATEGORY,
}

enum class DeliveryMode {
    INSTANT,
    BURST_COALESCED,
    SCHEDULED_DIGEST,
    SILENT_IN_INBOX,
    BLOCK,
}

data class StreamRule(
    val id: String,
    val accountId: String? = null,
    val scopeKind: StreamScopeKind,
    val scopeValue: String,
    val deliveryMode: DeliveryMode,
    val updatedAt: Double,
)

data class ThreadKey(
    val mailboxId: String,
    val threadId: String,
)

data class ThreadRelocation(
    val mailboxId: String,
    val emailIds: List<String>,
    val targetMailboxId: String? = null,
)

sealed class ThreadScope {
    data object Unified : ThreadScope()

    data object UnifiedStarred : ThreadScope()

    data object UnifiedSent : ThreadScope()

    data object UnifiedDrafts : ThreadScope()

    data object UnifiedAllMail : ThreadScope()

    data class Mailbox(
        val mailboxId: String,
    ) : ThreadScope()

    data object Snoozed : ThreadScope()

    data object Muted : ThreadScope()

    val isCrossAccount: Boolean
        get() = this !is Mailbox
}

enum class ThreadSortOrder {
    NEWEST_FIRST,
    OLDEST_FIRST,
    UNREAD_FIRST,
    STARRED_FIRST,
    SENDER_ASC,
}

data class ThreadFilter(
    val unread: Boolean = false,
    val flagged: Boolean = false,
    val pinned: Boolean = false,
    val toMe: Boolean = false,
    val ccMe: Boolean = false,
    val withAttachment: Boolean = false,
    val since: Double? = null,
    val accountIds: List<String> = emptyList(),
    val keepThreadIds: List<String> = emptyList(),
    val sortOrder: ThreadSortOrder = ThreadSortOrder.NEWEST_FIRST,
)

enum class SyncErrorKind {
    NETWORK,
    AUTH,
    SERVER,
}

sealed class SyncStatus {
    data class Idle(
        val lastSyncedAt: Double? = null,
    ) : SyncStatus()

    data object Syncing : SyncStatus()

    data class Failed(
        val kind: SyncErrorKind,
        val message: String,
    ) : SyncStatus()

    data object Offline : SyncStatus()
}

data class BodyCacheStats(
    val bodyCount: Long = 0L,
    val bodyBytes: Long = 0L,
    val emailCount: Long = 0L,
    val databaseBytes: Long = 0L,
)

enum class OutboxStatus {
    SCHEDULED,
    QUEUED,
    SENDING,
    FAILED,
}

data class OutboxMessage(
    val id: String,
    val accountId: String,
    val recipients: List<String>,
    val subject: String,
    val createdAt: Long,
    val scheduledAt: Long? = null,
    val status: OutboxStatus,
    val attempts: Int = 0,
    val lastError: String? = null,
    val inFlight: Boolean = false,
)

data class EmailTemplate(
    val id: String,
    val title: String,
    val subject: String? = null,
    val body: String,
    val accountId: String? = null,
    val usageCount: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

enum class InboxRuleMatchMode {
    ALL,
    ANY,
}

sealed class InboxRuleCondition {
    data class FromContains(
        val value: String,
    ) : InboxRuleCondition()

    data class FromEquals(
        val value: String,
    ) : InboxRuleCondition()

    data class ToOrCcContains(
        val value: String,
    ) : InboxRuleCondition()

    data class SubjectContains(
        val value: String,
    ) : InboxRuleCondition()

    data object HasAttachment : InboxRuleCondition()
}

sealed class InboxRuleAction {
    data class MoveToFolder(
        val mailboxId: String,
    ) : InboxRuleAction()

    data object Archive : InboxRuleAction()

    data object MarkAsRead : InboxRuleAction()

    data object Star : InboxRuleAction()

    data object DeleteToTrash : InboxRuleAction()
}

data class InboxRule(
    val id: String,
    val name: String,
    val accountId: String? = null,
    val priority: Int = 0,
    val enabled: Boolean = true,
    val matchMode: InboxRuleMatchMode = InboxRuleMatchMode.ALL,
    val stopProcessing: Boolean = false,
    val conditions: List<InboxRuleCondition> = emptyList(),
    val actions: List<InboxRuleAction> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class InboxRuleInput(
    val name: String,
    val accountId: String? = null,
    val enabled: Boolean = true,
    val matchMode: InboxRuleMatchMode = InboxRuleMatchMode.ALL,
    val stopProcessing: Boolean = false,
    val conditions: List<InboxRuleCondition>,
    val actions: List<InboxRuleAction>,
)

data class InboxRuleUndoEntry(
    val accountId: String,
    val emailId: String,
    val originalMailboxId: String,
    val movedToMailboxId: String? = null,
    val markedRead: Boolean = false,
    val starred: Boolean = false,
)

data class InboxRuleRunResult(
    val matchedCount: Int = 0,
    val updatedCount: Int = 0,
    val movedCount: Int = 0,
    val skippedMissingFolder: Boolean = false,
    val undoEntries: List<InboxRuleUndoEntry> = emptyList(),
)

sealed class CoreEvent {
    data class MailboxesChanged(
        val mailboxIds: List<String>,
    ) : CoreEvent()

    data object AccountsChanged : CoreEvent()

    data class SyncState(
        val accountId: String,
        val status: SyncStatus,
    ) : CoreEvent()

    data class AuthRequired(
        val accountId: String,
    ) : CoreEvent()

    data class OpFailed(
        val accountId: String,
        val message: String,
    ) : CoreEvent()

    data class OutboxChanged(
        val accountId: String? = null,
        val failedCount: Int = 0,
        val failedOpId: String? = null,
        val failedSubject: String? = null,
        val failedRecipient: String? = null,
        val errorMessage: String? = null,
    ) : CoreEvent()

    data class SecretChanged(
        val accountId: String,
        val secret: String,
    ) : CoreEvent()

    data class NewMail(
        val accountId: String,
    ) : CoreEvent()

    data class DraftSaved(
        val accountId: String,
        val emailId: String,
    ) : CoreEvent()
}
