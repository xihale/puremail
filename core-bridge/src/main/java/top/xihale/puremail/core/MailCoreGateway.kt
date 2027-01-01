package top.xihale.puremail.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharedFlow

/**
 * Kotlin-native gateway over the Rust `mail-ffi` `MailCore` engine.
 * Implemented by [NativeMailCoreGateway] in production and [FakeMailCoreGateway] in tests/previews.
 */
interface MailCoreGateway {
    val events: SharedFlow<CoreEvent>

    suspend fun discover(email: String): ServerConfig

    suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String? = null,
    ): Account

    fun beginSignIn(
        provider: Authentication,
        loginHint: String? = null,
    ): SignInRequest

    suspend fun probeOAuth(
        email: String,
        imap: ServerEndpoint,
    ): String?

    suspend fun testConnection(
        email: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ): ConnectionTestResult

    suspend fun beginServerSignIn(
        email: String,
        servers: ServerConfig,
    ): SignInRequest

    fun beginAccountSignIn(accountId: String): SignInRequest

    suspend fun addOAuthAccount(
        callbackUrl: String,
        displayName: String,
    ): Account

    suspend fun reauthorize(
        accountId: String,
        callbackUrl: String,
    )

    fun unlockAccount(
        accountId: String,
        secret: String,
    )

    fun unlockSmtp(
        accountId: String,
        secret: String,
    )

    suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    )

    suspend fun listAccounts(): List<Account>

    suspend fun renameAccount(
        accountId: String,
        displayName: String,
    )

    suspend fun setAccountColor(
        accountId: String,
        color: Long,
    )

    suspend fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    )

    suspend fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ): Mailbox

    suspend fun removeAccount(accountId: String)

    suspend fun listMailboxes(accountId: String? = null): List<Mailbox>

    suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String? = null,
    ): Mailbox

    suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Mailbox

    suspend fun deleteMailbox(mailboxId: String)

    suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        cursor: String? = null,
        limit: Int = 50,
        groupByThread: Boolean = true,
    ): ThreadPage

    suspend fun threadSummariesByIds(
        threadIds: List<String>,
        accountId: String? = null,
        preferredMailboxId: String? = null,
    ): List<ThreadSummary>

    suspend fun unreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
    ): List<Category>

    suspend fun listInboxItems(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        cursor: String? = null,
        limit: Int = 50,
        config: BurstBundleConfig = BurstBundleConfig(),
        groupByThread: Boolean = true,
    ): InboxListPage {
        val page = listThreads(scope, filter, category, cursor, limit, groupByThread)
        return InboxListPage(
            items = page.threads.map { InboxListItem.SingleThread(it) },
            nextCursor = page.nextCursor,
            rawThreadCount = page.threads.size,
        )
    }

    suspend fun listPinnedThreads(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        groupByThread: Boolean = true,
    ): List<ThreadSummary> = emptyList()

    suspend fun starredThreadCount(): Int = 0

    suspend fun mutedThreadCount(): Int = 0

    suspend fun threadIsMuted(threadId: String): Boolean = false

    suspend fun setAccountAliases(
        accountId: String,
        aliases: List<String>,
    ) = Unit

    suspend fun muteThread(
        mailboxId: String,
        threadId: String,
        holdMs: Int = 0,
    ): ThreadRelocation = ThreadRelocation(mailboxId = mailboxId, emailIds = emptyList(), targetMailboxId = null)

    suspend fun muteThreads(
        threads: List<ThreadKey>,
        holdMs: Int = 0,
    ): List<ThreadRelocation> = emptyList()

    suspend fun unmuteThread(threadId: String) = Unit

    suspend fun unmuteThreads(threadIds: List<String>) = Unit

    suspend fun getBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category? = null,
        config: BurstBundleConfig = BurstBundleConfig(),
    ): InboxListItem.BurstBundle? = null

    suspend fun threadEmails(
        threadId: String,
        contextMailboxId: String? = null,
    ): List<EmailSummary>

    suspend fun checkNewMail(budgetMs: Int = 15_000): List<NewMessage>

    suspend fun checkNewMailForAccount(
        accountId: String,
        budgetMs: Int = 15_000,
    ): List<NewMessage> = checkNewMail(budgetMs)

    suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String>

    suspend fun takeNewMail(accountId: String): List<NewMessage>

    suspend fun pendingNotifications(accountId: String? = null): List<NewMessage> = emptyList()

    suspend fun acknowledgeNotifications(emailIds: List<String>) = Unit

    suspend fun streamNotificationStates(keys: List<StreamStateKey>): List<StreamNotificationState> = emptyList()

    suspend fun persistNotificationRoutingBatch(
        streamStates: List<StreamNotificationState>,
        digestItems: List<DigestEnqueueItem>,
    ) = Unit

    suspend fun resolveStaleStreamSummaryIds(handledEmailIds: List<String>): List<Int> = emptyList()

    suspend fun drainDueDigestItems(nowMs: Long): List<DigestItem> = emptyList()

    suspend fun body(emailId: String): RenderedBody

    suspend fun unsubscribe(emailId: String): UnsubscribeOutcome

    suspend fun readMessageFile(path: String): SavedMessage

    suspend fun saveAttachmentFromFile(
        path: String,
        index: Int,
        directory: String,
    ): String

    suspend fun saveAttachmentsFromFile(
        path: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> =
        indices.map { index ->
            try {
                SavedAttachmentResult(
                    index = index,
                    path = saveAttachmentFromFile(path = path, index = index, directory = directory),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                SavedAttachmentResult(
                    index = index,
                    error = error.message ?: error::class.simpleName ?: "Unknown error",
                )
            }
        }

    suspend fun readableImage(path: String): String?

    suspend fun saveAttachment(
        emailId: String,
        index: Int,
        directory: String,
    ): String

    suspend fun saveAttachments(
        emailId: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> =
        indices.map { index ->
            try {
                SavedAttachmentResult(
                    index = index,
                    path = saveAttachment(emailId = emailId, index = index, directory = directory),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                SavedAttachmentResult(
                    index = index,
                    error = error.message ?: error::class.simpleName ?: "Unknown error",
                )
            }
        }

    suspend fun saveSource(
        emailId: String,
        directory: String,
    ): String

    suspend fun bodyCacheStats(): BodyCacheStats

    suspend fun evictBodies(
        maxBytes: Long? = null,
        maxAgeDays: Int? = null,
        preserveFlaggedAndUnread: Boolean = true,
    ): Long

    suspend fun clearAllBodies(): Long

    suspend fun compactDatabase(): Long

    suspend fun suggestAddresses(
        query: String,
        limit: Int = 10,
    ): List<Address>

    suspend fun search(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): List<SearchHit>

    suspend fun searchRemote(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): RemoteSearchResult

    suspend fun setSenderCategory(
        sender: String,
        category: Category,
    )

    suspend fun listStreamRules(accountId: String? = null): List<StreamRule>

    suspend fun setStreamRule(
        accountId: String? = null,
        scopeKind: StreamScopeKind,
        scopeValue: String,
        deliveryMode: DeliveryMode,
    ): StreamRule

    suspend fun deleteStreamRule(ruleId: String): Boolean

    suspend fun listBlockedSenders(accountId: String? = null): List<StreamRule>

    suspend fun blockSender(
        accountId: String? = null,
        senderEmail: String,
    ): StreamRule

    suspend fun unblockSender(
        accountId: String? = null,
        senderEmail: String,
    ): Boolean

    suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    )

    suspend fun setReminder(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind = ReminderKind.SNOOZE,
    )

    suspend fun clearThreadReminders(threadId: String): List<String>

    suspend fun surfaceDueReminders(): List<String>

    suspend fun surfaceDueReminderDetails(): List<DueReminder>

    suspend fun acknowledgeReminderNotifications(emailIds: List<String>)

    suspend fun nextReminderAt(): Long?

    suspend fun threadReminder(
        mailboxId: String,
        threadId: String,
    ): ThreadReminder

    suspend fun threadCategory(
        mailboxId: String,
        threadId: String,
    ): Category?

    suspend fun pendingReminders(): List<String>

    suspend fun pendingReminderCount(): Int = pendingReminders().size

    suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    )

    suspend fun setThreadsKeywords(
        threads: List<ThreadKey>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ): List<String>

    suspend fun moveThread(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        holdMs: Int = 0,
    ): Relocation

    suspend fun moveThreads(
        threads: List<ThreadKey>,
        destination: Destination,
        holdMs: Int = 0,
    ): List<ThreadRelocation>

    suspend fun moveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        holdMs: Int = 0,
    ): Relocation

    suspend fun moveEmailsBatch(
        moves: List<EmailMove>,
        holdMs: Int = 0,
    ): List<Relocation>

    suspend fun emptyMailbox(mailboxId: String)

    suspend fun send(draft: Draft)

    suspend fun scheduleSend(
        draft: Draft,
        scheduledAt: Long,
    ): String = throw MailCoreException.InvalidInput("scheduled send not supported")

    suspend fun listOutbox(accountId: String? = null): List<OutboxMessage> = emptyList()

    suspend fun rescheduleOutboxMessage(
        opId: String,
        scheduledAt: Long,
    ) = Unit

    suspend fun cancelScheduledSend(
        opId: String,
        attachmentDirectory: String,
    ) = Unit

    suspend fun nextScheduledSendAt(): Long? = null

    suspend fun drainDueSends(budgetMs: Int = 30_000) = Unit

    suspend fun retryOutboxMessage(opId: String) = Unit

    suspend fun retryOutboxMessages(opIds: List<String>) = Unit

    suspend fun cancelOutboxMessage(opId: String) = Unit

    suspend fun editOutboxMessage(
        opId: String,
        attachmentDirectory: String,
    ): Draft = throw MailCoreException.NotFound()

    suspend fun releaseOutboxEdit(opId: String) = Unit

    suspend fun commitOutboxEditSend(
        opId: String,
        draft: Draft,
    ) = send(draft)

    suspend fun commitOutboxEditScheduleSend(
        opId: String,
        draft: Draft,
        scheduledAt: Long,
    ): String = scheduleSend(draft, scheduledAt)

    suspend fun commitOutboxEditSaveDraft(
        opId: String,
        draft: Draft,
    ) = saveDraft(draft)

    suspend fun saveDraft(draft: Draft)

    suspend fun deleteDraft(
        accountId: String,
        emailId: String,
    ) = Unit

    fun syncNow(accountId: String? = null)

    suspend fun openMailbox(mailboxId: String)

    suspend fun loadOlder(mailboxId: String)

    fun onForeground()

    fun onBackground()

    fun setBackgroundWatch(enabled: Boolean)

    suspend fun listTemplates(accountId: String? = null): List<EmailTemplate>

    suspend fun createTemplate(
        title: String,
        subject: String? = null,
        body: String,
        accountId: String? = null,
    ): EmailTemplate

    suspend fun updateTemplate(
        id: String,
        title: String,
        subject: String? = null,
        body: String,
        accountId: String? = null,
    ): EmailTemplate

    suspend fun deleteTemplate(id: String): Boolean

    suspend fun incrementTemplateUsage(id: String): EmailTemplate

    suspend fun listInboxRules(accountId: String? = null): List<InboxRule> = emptyList()

    suspend fun createInboxRule(input: InboxRuleInput): InboxRule = throw MailCoreException.InvalidInput("inbox rules unavailable")

    suspend fun updateInboxRule(
        id: String,
        input: InboxRuleInput,
    ): InboxRule = throw MailCoreException.NotFound()

    suspend fun setInboxRuleEnabled(
        id: String,
        enabled: Boolean,
    ): InboxRule = throw MailCoreException.NotFound()

    suspend fun reorderInboxRules(orderedIds: List<String>): List<InboxRule> = emptyList()

    suspend fun deleteInboxRule(id: String): Boolean = false

    suspend fun runInboxRule(id: String): InboxRuleRunResult = InboxRuleRunResult()

    suspend fun runAllInboxRules(): InboxRuleRunResult = InboxRuleRunResult()

    suspend fun undoInboxRuleRun(entries: List<InboxRuleUndoEntry>): Int = 0
}
