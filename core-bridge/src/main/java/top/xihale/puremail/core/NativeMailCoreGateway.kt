package top.xihale.puremail.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import uniffi.mail_ffi.CoreException
import uniffi.mail_ffi.EventListener
import uniffi.mail_ffi.MailCore
import uniffi.mail_ffi.MailCoreInterface
import uniffi.mail_ffi.Account as FfiAccount
import uniffi.mail_ffi.AccountConfig as FfiAccountConfig
import uniffi.mail_ffi.Address as FfiAddress
import uniffi.mail_ffi.Attachment as FfiAttachment
import uniffi.mail_ffi.AuthStatus as FfiAuthStatus
import uniffi.mail_ffi.AuthVerdict as FfiAuthVerdict
import uniffi.mail_ffi.Authentication as FfiAuthentication
import uniffi.mail_ffi.BodyCacheStats as FfiBodyCacheStats
import uniffi.mail_ffi.BurstBundleConfig as FfiBurstBundleConfig
import uniffi.mail_ffi.BypassSignals as FfiBypassSignals
import uniffi.mail_ffi.Category as FfiCategory
import uniffi.mail_ffi.ConnectionStageErrorKind as FfiConnectionStageErrorKind
import uniffi.mail_ffi.ConnectionStageOutcome as FfiConnectionStageOutcome
import uniffi.mail_ffi.ConnectionStageStatus as FfiConnectionStageStatus
import uniffi.mail_ffi.ConnectionTestResult as FfiConnectionTestResult
import uniffi.mail_ffi.CoreEvent as FfiCoreEvent
import uniffi.mail_ffi.DeliveryMode as FfiDeliveryMode
import uniffi.mail_ffi.Destination as FfiDestination
import uniffi.mail_ffi.DigestEnqueueItem as FfiDigestEnqueueItem
import uniffi.mail_ffi.DigestItem as FfiDigestItem
import uniffi.mail_ffi.Draft as FfiDraft
import uniffi.mail_ffi.DueReminder as FfiDueReminder
import uniffi.mail_ffi.EmailMove as FfiEmailMove
import uniffi.mail_ffi.EmailSummary as FfiEmailSummary
import uniffi.mail_ffi.EmailTemplate as FfiEmailTemplate
import uniffi.mail_ffi.InboxListItem as FfiInboxListItem
import uniffi.mail_ffi.InboxListPage as FfiInboxListPage
import uniffi.mail_ffi.InboxRule as FfiInboxRule
import uniffi.mail_ffi.InboxRuleAction as FfiInboxRuleAction
import uniffi.mail_ffi.InboxRuleCondition as FfiInboxRuleCondition
import uniffi.mail_ffi.InboxRuleInput as FfiInboxRuleInput
import uniffi.mail_ffi.InboxRuleMatchMode as FfiInboxRuleMatchMode
import uniffi.mail_ffi.InboxRuleRunResult as FfiInboxRuleRunResult
import uniffi.mail_ffi.InboxRuleUndoEntry as FfiInboxRuleUndoEntry
import uniffi.mail_ffi.InstantStreamRule as FfiInstantStreamRule
import uniffi.mail_ffi.Keyword as FfiKeyword
import uniffi.mail_ffi.Mailbox as FfiMailbox
import uniffi.mail_ffi.MailboxRole as FfiMailboxRole
import uniffi.mail_ffi.NewMessage as FfiNewMessage
import uniffi.mail_ffi.OutboxMessage as FfiOutboxMessage
import uniffi.mail_ffi.OutboxStatus as FfiOutboxStatus
import uniffi.mail_ffi.OutgoingAttachment as FfiOutgoingAttachment
import uniffi.mail_ffi.Relocation as FfiRelocation
import uniffi.mail_ffi.ReminderKind as FfiReminderKind
import uniffi.mail_ffi.RemoteSearchResult as FfiRemoteSearchResult
import uniffi.mail_ffi.RenderedBody as FfiRenderedBody
import uniffi.mail_ffi.SavedAttachmentResult as FfiSavedAttachmentResult
import uniffi.mail_ffi.SavedMessage as FfiSavedMessage
import uniffi.mail_ffi.SearchHit as FfiSearchHit
import uniffi.mail_ffi.Security as FfiSecurity
import uniffi.mail_ffi.SenderAuth as FfiSenderAuth
import uniffi.mail_ffi.SendingSignals as FfiSendingSignals
import uniffi.mail_ffi.ServerConfig as FfiServerConfig
import uniffi.mail_ffi.ServerEndpoint as FfiServerEndpoint
import uniffi.mail_ffi.SignInRequest as FfiSignInRequest
import uniffi.mail_ffi.StreamNotificationState as FfiStreamNotificationState
import uniffi.mail_ffi.StreamRule as FfiStreamRule
import uniffi.mail_ffi.StreamScopeKind as FfiStreamScopeKind
import uniffi.mail_ffi.StreamStateKey as FfiStreamStateKey
import uniffi.mail_ffi.SyncErrorKind as FfiSyncErrorKind
import uniffi.mail_ffi.SyncStatus as FfiSyncStatus
import uniffi.mail_ffi.ThreadFilter as FfiThreadFilter
import uniffi.mail_ffi.ThreadKey as FfiThreadKey
import uniffi.mail_ffi.ThreadPage as FfiThreadPage
import uniffi.mail_ffi.ThreadRelocation as FfiThreadRelocation
import uniffi.mail_ffi.ThreadReminder as FfiThreadReminder
import uniffi.mail_ffi.ThreadScope as FfiThreadScope
import uniffi.mail_ffi.ThreadSortOrder as FfiThreadSortOrder
import uniffi.mail_ffi.ThreadSummary as FfiThreadSummary
import uniffi.mail_ffi.Unsubscribe as FfiUnsubscribe
import uniffi.mail_ffi.UnsubscribeOutcome as FfiUnsubscribeOutcome

/**
 * Production [MailCoreGateway] backed by the Rust `mail-ffi` shared library via UniFFI 0.31 + JNA.
 */
class NativeMailCoreGateway private constructor(
    private val core: MailCoreInterface,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MailCoreGateway {
    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 128)
    override val events: SharedFlow<CoreEvent> = _events.asSharedFlow()

    init {
        core.subscribe(
            object : EventListener {
                override fun onEvent(event: FfiCoreEvent) {
                    _events.tryEmit(event.toDomain())
                }
            },
        )
    }

    companion object {
        fun open(
            dataDirectory: String,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): NativeMailCoreGateway {
            val core = mapErrors { MailCore.open(dataDirectory) }
            return NativeMailCoreGateway(core, ioDispatcher)
        }

        fun setHttpProxy(
            host: String?,
            port: Int,
            exclusionList: List<String>,
        ) {
            uniffi.mail_ffi.setHttpProxy(
                host = host,
                port = port.coerceAtLeast(0).toUInt(),
                exclusionList = exclusionList,
            )
        }
    }

    override suspend fun discover(email: String): ServerConfig = withIo { core.discover(email).toDomain() }

    override suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String?,
    ): Account = withIo { core.addAccount(config.toFfi(), secret, smtpSecret).toDomain() }

    override fun beginSignIn(
        provider: Authentication,
        loginHint: String?,
    ): SignInRequest = mapErrors { core.beginSignIn(provider.toFfi(), loginHint).toDomain() }

    override suspend fun probeOAuth(
        email: String,
        imap: ServerEndpoint,
    ): String? = withIo { core.probeOauth(email, imap.toFfi()) }

    override suspend fun testConnection(
        email: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ): ConnectionTestResult =
        withIo {
            core
                .testConnection(
                    email = email,
                    servers = servers.toFfi(),
                    secret = secret,
                    smtpSecret = smtpSecret,
                ).toDomain()
        }

    override suspend fun beginServerSignIn(
        email: String,
        servers: ServerConfig,
    ): SignInRequest = withIo { core.beginServerSignIn(email, servers.toFfi()).toDomain() }

    override fun beginAccountSignIn(accountId: String): SignInRequest = mapErrors { core.beginAccountSignIn(accountId).toDomain() }

    override suspend fun addOAuthAccount(
        callbackUrl: String,
        displayName: String,
    ): Account = withIo { core.addOauthAccount(callbackUrl, displayName).toDomain() }

    override suspend fun reauthorize(
        accountId: String,
        callbackUrl: String,
    ) = withIo { core.reauthorize(accountId, callbackUrl) }

    override fun unlockAccount(
        accountId: String,
        secret: String,
    ) {
        core.unlockAccount(accountId, secret)
    }

    override fun unlockSmtp(
        accountId: String,
        secret: String,
    ) {
        core.unlockSmtp(accountId, secret)
    }

    override suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ) = withIo { core.updateServers(accountId, servers.toFfi(), secret, smtpSecret) }

    override suspend fun listAccounts(): List<Account> = withIo { core.listAccounts().map { it.toDomain() } }

    override suspend fun renameAccount(
        accountId: String,
        displayName: String,
    ) = withIo { core.renameAccount(accountId, displayName) }

    override suspend fun setAccountColor(
        accountId: String,
        color: Long,
    ) = withIo { core.setAccountColor(accountId, color.toUInt()) }

    override suspend fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    ) = withIo { core.setAccountSyncWindow(accountId, syncWindowDays.coerceAtLeast(0).toUInt()) }

    override suspend fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ): Mailbox =
        withIo {
            core
                .setMailboxSyncPreferences(mailboxId, syncInBackground, notifyNewMail)
                .toDomain()
        }

    override suspend fun removeAccount(accountId: String) = withIo { core.removeAccount(accountId) }

    override suspend fun listMailboxes(accountId: String?): List<Mailbox> = withIo { core.listMailboxes(accountId).map { it.toDomain() } }

    override suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String?,
    ): Mailbox =
        withIo {
            core.createMailbox(accountId, name, parentMailboxId).toDomain()
        }

    override suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Mailbox =
        withIo {
            core.renameMailbox(mailboxId, newName).toDomain()
        }

    override suspend fun deleteMailbox(mailboxId: String) =
        withIo {
            core.deleteMailbox(mailboxId)
        }

    override suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        groupByThread: Boolean,
    ): ThreadPage =
        withIo {
            core
                .listThreads(
                    scope = scope.toFfi(),
                    filter = filter.toFfi(),
                    category = category?.toFfi(),
                    cursor = cursor,
                    limit = limit.toUInt(),
                    groupByThread = groupByThread,
                ).toDomain()
        }

    override suspend fun threadSummariesByIds(
        threadIds: List<String>,
        accountId: String?,
        preferredMailboxId: String?,
    ): List<ThreadSummary> =
        withIo {
            if (threadIds.isEmpty()) return@withIo emptyList()
            core
                .threadSummariesByIds(
                    threadIds = threadIds,
                    accountId = accountId,
                    preferredMailboxId = preferredMailboxId,
                ).map { it.toDomain() }
        }

    override suspend fun unreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter,
    ): List<Category> =
        withIo {
            core
                .unreadCategories(
                    scope = scope.toFfi(),
                    filter = filter.toFfi(),
                ).map { it.toDomain() }
        }

    override suspend fun listInboxItems(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        config: BurstBundleConfig,
        groupByThread: Boolean,
    ): InboxListPage =
        withIo {
            core
                .listInboxItems(
                    scope = scope.toFfi(),
                    filter = filter.toFfi(),
                    category = category?.toFfi(),
                    cursor = cursor,
                    limit = limit.toUInt(),
                    config = config.toFfi(),
                    groupByThread = groupByThread,
                ).toDomain()
        }

    override suspend fun listPinnedThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        groupByThread: Boolean,
    ): List<ThreadSummary> =
        withIo {
            core
                .listPinnedThreads(
                    scope = scope.toFfi(),
                    filter = filter.toFfi(),
                    category = category?.toFfi(),
                    groupByThread = groupByThread,
                ).map { it.toDomain() }
        }

    override suspend fun starredThreadCount(): Int = withIo { core.starredThreadCount().toInt() }

    override suspend fun mutedThreadCount(): Int = withIo { core.mutedThreadCount().toInt() }

    override suspend fun threadIsMuted(threadId: String): Boolean = withIo { core.threadIsMuted(threadId) }

    override suspend fun setAccountAliases(
        accountId: String,
        aliases: List<String>,
    ) = withIo { core.setAccountAliases(accountId, aliases) }

    override suspend fun muteThread(
        mailboxId: String,
        threadId: String,
        holdMs: Int,
    ): ThreadRelocation = withIo { core.muteThread(mailboxId, threadId, holdMs.toUInt()).toDomain() }

    override suspend fun muteThreads(
        threads: List<ThreadKey>,
        holdMs: Int,
    ): List<ThreadRelocation> =
        withIo {
            core
                .muteThreads(
                    threads.map { FfiThreadKey(it.mailboxId, it.threadId) },
                    holdMs.toUInt(),
                ).map { it.toDomain() }
        }

    override suspend fun unmuteThread(threadId: String) = withIo { core.unmuteThread(threadId) }

    override suspend fun unmuteThreads(threadIds: List<String>) = withIo { core.unmuteThreads(threadIds) }

    override suspend fun getBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category?,
        config: BurstBundleConfig,
    ): InboxListItem.BurstBundle? =
        withIo {
            core
                .getBurstBundle(
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                    bundleId = bundleId,
                    category = category?.toFfi(),
                    config = config.toFfi(),
                )?.toDomain() as? InboxListItem.BurstBundle
        }

    override suspend fun threadEmails(
        threadId: String,
        contextMailboxId: String?,
    ): List<EmailSummary> =
        withIo {
            core.threadEmails(threadId, contextMailboxId).map { it.toDomain() }
        }

    override suspend fun checkNewMail(budgetMs: Int): List<NewMessage> = withIo { core.checkNewMail(budgetMs.toUInt()).map { it.toDomain() } }

    override suspend fun checkNewMailForAccount(
        accountId: String,
        budgetMs: Int,
    ): List<NewMessage> =
        withIo {
            core.checkNewMailForAccount(accountId, budgetMs.toUInt()).map { it.toDomain() }
        }

    override suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> = withIo { core.unreadInboxEmailIds(emailIds) }

    override suspend fun takeNewMail(accountId: String): List<NewMessage> = withIo { core.takeNewMail(accountId).map { it.toDomain() } }

    override suspend fun pendingNotifications(accountId: String?): List<NewMessage> = withIo { core.pendingNotifications(accountId).map { it.toDomain() } }

    override suspend fun acknowledgeNotifications(emailIds: List<String>) = withIo { core.acknowledgeNotifications(emailIds) }

    override suspend fun streamNotificationStates(keys: List<StreamStateKey>): List<StreamNotificationState> {
        if (keys.isEmpty()) return emptyList()
        return withIo { core.streamNotificationStates(keys.map { it.toFfi() }).map { it.toDomain() } }
    }

    override suspend fun persistNotificationRoutingBatch(
        streamStates: List<StreamNotificationState>,
        digestItems: List<DigestEnqueueItem>,
    ) {
        if (streamStates.isEmpty() && digestItems.isEmpty()) return
        withIo {
            core.persistNotificationRoutingBatch(
                streamStates = streamStates.map { it.toFfi() },
                digestItems = digestItems.map { it.toFfi() },
            )
        }
    }

    override suspend fun resolveStaleStreamSummaryIds(handledEmailIds: List<String>): List<Int> = withIo { core.resolveStaleStreamSummaryIds(handledEmailIds) }

    override suspend fun drainDueDigestItems(nowMs: Long): List<DigestItem> = withIo { core.drainDueDigestItems(nowMs).map { it.toDomain() } }

    override suspend fun body(emailId: String): RenderedBody = withIo { core.body(emailId).toDomain() }

    override suspend fun unsubscribe(emailId: String): UnsubscribeOutcome = withIo { core.unsubscribe(emailId).toDomain() }

    override suspend fun readMessageFile(path: String): SavedMessage = withIo { core.readMessageFile(path).toDomain() }

    override suspend fun saveAttachmentFromFile(
        path: String,
        index: Int,
        directory: String,
    ): String = withIo { core.saveAttachmentFromFile(path, index.toUInt(), directory) }

    override suspend fun saveAttachmentsFromFile(
        path: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> =
        withIo {
            core
                .saveAttachmentsFromFile(path, indices.map { it.toUInt() }, directory)
                .map { it.toDomain() }
        }

    override suspend fun readableImage(path: String): String? = withIo { core.readableImage(path) }

    override suspend fun saveAttachment(
        emailId: String,
        index: Int,
        directory: String,
    ): String = withIo { core.saveAttachment(emailId, index.toUInt(), directory) }

    override suspend fun saveAttachments(
        emailId: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> =
        withIo {
            core
                .saveAttachments(emailId, indices.map { it.toUInt() }, directory)
                .map { it.toDomain() }
        }

    override suspend fun saveSource(
        emailId: String,
        directory: String,
    ): String = withIo { core.saveSource(emailId, directory) }

    override suspend fun bodyCacheStats(): BodyCacheStats = withIo { core.bodyCacheStats().toDomain() }

    override suspend fun evictBodies(
        maxBytes: Long?,
        maxAgeDays: Int?,
        preserveFlaggedAndUnread: Boolean,
    ): Long =
        withIo {
            core
                .evictBodies(
                    maxBytes = maxBytes?.coerceAtLeast(0L)?.toULong(),
                    maxAgeDays = maxAgeDays?.coerceAtLeast(0)?.toUInt(),
                    preserveFlaggedAndUnread = preserveFlaggedAndUnread,
                ).toLong()
        }

    override suspend fun clearAllBodies(): Long = withIo { core.clearAllBodies().toLong() }

    override suspend fun compactDatabase(): Long = withIo { core.compactDatabase().toLong() }

    override suspend fun suggestAddresses(
        query: String,
        limit: Int,
    ): List<Address> = withIo { core.suggestAddresses(query, limit.toUInt()).map { it.toDomain() } }

    override suspend fun search(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): List<SearchHit> =
        withIo {
            core.search(query, limit.toUInt(), mailboxIds).map { it.toDomain() }
        }

    override suspend fun searchRemote(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): RemoteSearchResult =
        withIo {
            val result: FfiRemoteSearchResult = core.searchRemote(query, limit.toUInt(), mailboxIds)
            RemoteSearchResult(
                hits = result.hits.map { it.toDomain() },
                fetchedCount = result.fetchedCount.toInt(),
                failedAccounts = result.failedAccounts,
            )
        }

    override suspend fun setSenderCategory(
        sender: String,
        category: Category,
    ) = withIo { core.setSenderCategory(sender, category.toFfi()) }

    override suspend fun listStreamRules(accountId: String?): List<StreamRule> = withIo { core.listStreamRules(accountId).map { it.toDomain() } }

    override suspend fun setStreamRule(
        accountId: String?,
        scopeKind: StreamScopeKind,
        scopeValue: String,
        deliveryMode: DeliveryMode,
    ): StreamRule =
        withIo {
            core.setStreamRule(accountId, scopeKind.toFfi(), scopeValue, deliveryMode.toFfi()).toDomain()
        }

    override suspend fun deleteStreamRule(ruleId: String): Boolean = withIo { core.deleteStreamRule(ruleId) }

    override suspend fun listBlockedSenders(accountId: String?): List<StreamRule> = withIo { core.listBlockedSenders(accountId).map { it.toDomain() } }

    override suspend fun blockSender(
        accountId: String?,
        senderEmail: String,
    ): StreamRule = withIo { core.blockSender(accountId, senderEmail).toDomain() }

    override suspend fun unblockSender(
        accountId: String?,
        senderEmail: String,
    ): Boolean = withIo { core.unblockSender(accountId, senderEmail) }

    override suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) = withIo {
        core.setKeywords(emailIds, add.map { it.toFfi() }, remove.map { it.toFfi() })
    }

    override suspend fun setReminder(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind,
    ) = withIo { core.setReminderWithKind(emailId, remindAt, kind.toFfi()) }

    override suspend fun clearThreadReminders(threadId: String): List<String> = withIo { core.clearThreadReminders(threadId) }

    override suspend fun surfaceDueReminders(): List<String> = withIo { core.surfaceDueReminders() }

    override suspend fun surfaceDueReminderDetails(): List<DueReminder> = withIo { core.surfaceDueReminderDetails().map { it.toDomain() } }

    override suspend fun acknowledgeReminderNotifications(emailIds: List<String>) = withIo { core.acknowledgeReminderNotifications(emailIds) }

    override suspend fun nextReminderAt(): Long? = withIo { core.nextReminderAt() }

    override suspend fun threadReminder(
        mailboxId: String,
        threadId: String,
    ): ThreadReminder = withIo { core.threadReminder(mailboxId, threadId).toDomain() }

    override suspend fun threadCategory(
        mailboxId: String,
        threadId: String,
    ): Category? = withIo { core.threadCategory(mailboxId, threadId)?.toDomain() }

    override suspend fun pendingReminders(): List<String> = withIo { core.pendingReminders() }

    override suspend fun pendingReminderCount(): Int = withIo { core.pendingReminderCount().toInt() }

    override suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) = withIo {
        core.setThreadKeywords(mailboxId, threadId, add.map { it.toFfi() }, remove.map { it.toFfi() })
    }

    override suspend fun setThreadsKeywords(
        threads: List<ThreadKey>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ): List<String> =
        withIo {
            core.setThreadsKeywords(
                threads.map { it.toFfi() },
                add.map { it.toFfi() },
                remove.map { it.toFfi() },
            )
        }

    override suspend fun moveThread(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation =
        withIo {
            core.moveThread(mailboxId, threadId, destination.toFfi(), holdMs.toUInt()).toDomain()
        }

    override suspend fun moveThreads(
        threads: List<ThreadKey>,
        destination: Destination,
        holdMs: Int,
    ): List<ThreadRelocation> =
        withIo {
            core
                .moveThreads(threads.map { it.toFfi() }, destination.toFfi(), holdMs.toUInt())
                .map { it.toDomain() }
        }

    override suspend fun moveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation =
        withIo {
            core.moveEmails(emailIds, fromMailboxId, destination.toFfi(), holdMs.toUInt()).toDomain()
        }

    override suspend fun moveEmailsBatch(
        moves: List<EmailMove>,
        holdMs: Int,
    ): List<Relocation> =
        withIo {
            core.moveEmailsBatch(moves.map { it.toFfi() }, holdMs.toUInt()).map { it.toDomain() }
        }

    override suspend fun emptyMailbox(mailboxId: String) =
        withIo {
            core.emptyMailbox(mailboxId)
        }

    override suspend fun send(draft: Draft) = withIo { core.send(draft.toFfi()) }

    override suspend fun scheduleSend(
        draft: Draft,
        scheduledAt: Long,
    ): String = withIo { core.scheduleSend(draft.toFfi(), scheduledAt) }

    override suspend fun listOutbox(accountId: String?): List<OutboxMessage> = withIo { core.listOutbox(accountId).map { it.toDomain() } }

    override suspend fun rescheduleOutboxMessage(
        opId: String,
        scheduledAt: Long,
    ) = withIo { core.rescheduleOutboxMessage(opId, scheduledAt) }

    override suspend fun cancelScheduledSend(
        opId: String,
        attachmentDirectory: String,
    ) = withIo { core.cancelScheduledSend(opId, attachmentDirectory) }

    override suspend fun nextScheduledSendAt(): Long? = withIo { core.nextScheduledSendAt() }

    override suspend fun drainDueSends(budgetMs: Int) = withIo { core.drainDueSends(budgetMs.toUInt()) }

    override suspend fun retryOutboxMessage(opId: String) = withIo { core.retryOutboxMessage(opId) }

    override suspend fun retryOutboxMessages(opIds: List<String>) = withIo { core.retryOutboxMessages(opIds) }

    override suspend fun cancelOutboxMessage(opId: String) = withIo { core.cancelOutboxMessage(opId) }

    override suspend fun editOutboxMessage(
        opId: String,
        attachmentDirectory: String,
    ): Draft = withIo { core.editOutboxMessage(opId, attachmentDirectory).toDomain() }

    override suspend fun releaseOutboxEdit(opId: String) = withIo { core.releaseOutboxEdit(opId) }

    override suspend fun commitOutboxEditSend(
        opId: String,
        draft: Draft,
    ) = withIo { core.commitOutboxEditSend(opId, draft.toFfi()) }

    override suspend fun commitOutboxEditScheduleSend(
        opId: String,
        draft: Draft,
        scheduledAt: Long,
    ): String = withIo { core.commitOutboxEditScheduleSend(opId, draft.toFfi(), scheduledAt) }

    override suspend fun commitOutboxEditSaveDraft(
        opId: String,
        draft: Draft,
    ) = withIo { core.commitOutboxEditSaveDraft(opId, draft.toFfi()) }

    override suspend fun saveDraft(draft: Draft) = withIo { core.saveDraft(draft.toFfi()) }

    override suspend fun deleteDraft(
        accountId: String,
        emailId: String,
    ) = withIo { core.deleteDraft(accountId, emailId) }

    override fun syncNow(accountId: String?) {
        core.syncNow(accountId)
    }

    override suspend fun openMailbox(mailboxId: String) = withIo { core.openMailbox(mailboxId) }

    override suspend fun loadOlder(mailboxId: String) = withIo { core.loadOlder(mailboxId) }

    override fun onForeground() {
        core.onForeground()
    }

    override fun onBackground() {
        core.onBackground()
    }

    override fun setBackgroundWatch(enabled: Boolean) {
        core.setBackgroundWatch(enabled)
    }

    override suspend fun listTemplates(accountId: String?): List<EmailTemplate> = withIo { core.listTemplates(accountId).map { it.toDomain() } }

    override suspend fun createTemplate(
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate = withIo { core.createTemplate(title, subject, body, accountId).toDomain() }

    override suspend fun updateTemplate(
        id: String,
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate = withIo { core.updateTemplate(id, title, subject, body, accountId).toDomain() }

    override suspend fun deleteTemplate(id: String): Boolean = withIo { core.deleteTemplate(id) }

    override suspend fun incrementTemplateUsage(id: String): EmailTemplate = withIo { core.incrementTemplateUsage(id).toDomain() }

    override suspend fun listInboxRules(accountId: String?): List<InboxRule> = withIo { core.listInboxRules(accountId).map { it.toDomain() } }

    override suspend fun createInboxRule(input: InboxRuleInput): InboxRule = withIo { core.createInboxRule(input.toFfi()).toDomain() }

    override suspend fun updateInboxRule(
        id: String,
        input: InboxRuleInput,
    ): InboxRule = withIo { core.updateInboxRule(id, input.toFfi()).toDomain() }

    override suspend fun setInboxRuleEnabled(
        id: String,
        enabled: Boolean,
    ): InboxRule = withIo { core.setInboxRuleEnabled(id, enabled).toDomain() }

    override suspend fun reorderInboxRules(orderedIds: List<String>): List<InboxRule> = withIo { core.reorderInboxRules(orderedIds).map { it.toDomain() } }

    override suspend fun deleteInboxRule(id: String): Boolean = withIo { core.deleteInboxRule(id) }

    override suspend fun runInboxRule(id: String): InboxRuleRunResult = withIo { core.runInboxRule(id).toDomain() }

    override suspend fun runAllInboxRules(): InboxRuleRunResult = withIo { core.runAllInboxRules().toDomain() }

    override suspend fun undoInboxRuleRun(entries: List<InboxRuleUndoEntry>): Int = withIo { core.undoInboxRuleRun(entries.map { it.toFfi() }).toInt() }

    private suspend fun <T> withIo(block: suspend () -> T): T =
        withContext(ioDispatcher) {
            try {
                block()
            } catch (e: CoreException) {
                throw e.toDomain()
            }
        }
}

private inline fun <T> mapErrors(block: () -> T): T =
    try {
        block()
    } catch (e: CoreException) {
        throw e.toDomain()
    }

private fun CoreException.toDomain(): MailCoreException =
    when (this) {
        is CoreException.Network -> MailCoreException.Network(detail, this)
        is CoreException.Auth -> MailCoreException.Auth(this)
        is CoreException.Server -> MailCoreException.Server(detail, this)
        is CoreException.Storage -> MailCoreException.Storage(detail, this)
        is CoreException.NotFound -> MailCoreException.NotFound(this)
        is CoreException.InvalidInput -> MailCoreException.InvalidInput(detail, this)
        is CoreException.Cancelled -> MailCoreException.Cancelled(this)
        is CoreException.AccountExists -> MailCoreException.AccountExists(this)
    }

private fun FfiSecurity.toDomain(): Security =
    when (this) {
        FfiSecurity.TLS -> Security.TLS
        FfiSecurity.START_TLS -> Security.START_TLS
    }

private fun Security.toFfi(): FfiSecurity =
    when (this) {
        Security.TLS -> FfiSecurity.TLS
        Security.START_TLS -> FfiSecurity.START_TLS
    }

private fun FfiServerEndpoint.toDomain(): ServerEndpoint =
    ServerEndpoint(
        host = host,
        port = port.toInt(),
        security = security.toDomain(),
    )

private fun ServerEndpoint.toFfi(): FfiServerEndpoint =
    FfiServerEndpoint(
        host = host,
        port = port.toUShort(),
        security = security.toFfi(),
    )

private fun FfiServerConfig.toDomain(): ServerConfig =
    ServerConfig(
        imap = imap.toDomain(),
        smtp = smtp.toDomain(),
        username = username,
        smtpUsername = smtpUsername,
    )

private fun ServerConfig.toFfi(): FfiServerConfig =
    FfiServerConfig(
        imap = imap.toFfi(),
        smtp = smtp.toFfi(),
        username = username,
        smtpUsername = smtpUsername,
    )

private fun AccountConfig.toFfi(): FfiAccountConfig =
    FfiAccountConfig(
        email = email,
        displayName = displayName,
        username = username,
        smtpUsername = smtpUsername,
        imap = imap.toFfi(),
        smtp = smtp.toFfi(),
    )

private fun FfiAuthentication.toDomain(): Authentication =
    when (this) {
        FfiAuthentication.PASSWORD -> Authentication.PASSWORD
        FfiAuthentication.MICROSOFT -> Authentication.MICROSOFT
        FfiAuthentication.GOOGLE -> Authentication.GOOGLE
        FfiAuthentication.SERVER -> Authentication.SERVER
    }

private fun Authentication.toFfi(): FfiAuthentication =
    when (this) {
        Authentication.PASSWORD -> FfiAuthentication.PASSWORD
        Authentication.MICROSOFT -> FfiAuthentication.MICROSOFT
        Authentication.GOOGLE -> FfiAuthentication.GOOGLE
        Authentication.SERVER -> FfiAuthentication.SERVER
    }

private fun FfiSignInRequest.toDomain(): SignInRequest =
    SignInRequest(
        url = url,
        redirectUri = redirectUri,
    )

private fun FfiAccount.toDomain(): Account =
    Account(
        id = id,
        email = email,
        displayName = displayName,
        username = username,
        smtpUsername = smtpUsername,
        imap = imap.toDomain(),
        smtp = smtp.toDomain(),
        color = color.toLong(),
        authentication = authentication.toDomain(),
        syncWindowDays = syncWindowDays.toInt(),
    )

private fun FfiMailboxRole.toDomain(): MailboxRole =
    when (this) {
        FfiMailboxRole.INBOX -> MailboxRole.INBOX
        FfiMailboxRole.SENT -> MailboxRole.SENT
        FfiMailboxRole.DRAFTS -> MailboxRole.DRAFTS
        FfiMailboxRole.TRASH -> MailboxRole.TRASH
        FfiMailboxRole.JUNK -> MailboxRole.JUNK
        FfiMailboxRole.ARCHIVE -> MailboxRole.ARCHIVE
        FfiMailboxRole.ALL -> MailboxRole.ALL
        FfiMailboxRole.FLAGGED -> MailboxRole.FLAGGED
    }

private fun FfiMailbox.toDomain(): Mailbox =
    Mailbox(
        id = id,
        accountId = accountId,
        name = name,
        depth = depth.toInt(),
        parentId = parentId,
        role = role?.toDomain(),
        selectable = selectable,
        totalCount = totalCount.toInt(),
        unreadCount = unreadCount.toInt(),
        remoteUnfetchedUnread = remoteUnfetchedUnread.toInt(),
        syncInBackground = syncInBackground,
        notifyNewMail = notifyNewMail,
    )

private fun FfiAddress.toDomain(): Address = Address(name = name, email = email)

private fun FfiEmailTemplate.toDomain(): EmailTemplate =
    EmailTemplate(
        id = id,
        title = title,
        subject = subject,
        body = body,
        accountId = accountId,
        usageCount = usageCount.toLong(),
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

private fun FfiInboxRuleMatchMode.toDomain(): InboxRuleMatchMode =
    when (this) {
        FfiInboxRuleMatchMode.ALL -> InboxRuleMatchMode.ALL
        FfiInboxRuleMatchMode.ANY -> InboxRuleMatchMode.ANY
    }

private fun InboxRuleMatchMode.toFfi(): FfiInboxRuleMatchMode =
    when (this) {
        InboxRuleMatchMode.ALL -> FfiInboxRuleMatchMode.ALL
        InboxRuleMatchMode.ANY -> FfiInboxRuleMatchMode.ANY
    }

private fun FfiInboxRuleCondition.toDomain(): InboxRuleCondition =
    when (this) {
        is FfiInboxRuleCondition.FromContains -> InboxRuleCondition.FromContains(value)
        is FfiInboxRuleCondition.FromEquals -> InboxRuleCondition.FromEquals(value)
        is FfiInboxRuleCondition.ToOrCcContains -> InboxRuleCondition.ToOrCcContains(value)
        is FfiInboxRuleCondition.SubjectContains -> InboxRuleCondition.SubjectContains(value)
        FfiInboxRuleCondition.HasAttachment -> InboxRuleCondition.HasAttachment
    }

private fun InboxRuleCondition.toFfi(): FfiInboxRuleCondition =
    when (this) {
        is InboxRuleCondition.FromContains -> FfiInboxRuleCondition.FromContains(value)
        is InboxRuleCondition.FromEquals -> FfiInboxRuleCondition.FromEquals(value)
        is InboxRuleCondition.ToOrCcContains -> FfiInboxRuleCondition.ToOrCcContains(value)
        is InboxRuleCondition.SubjectContains -> FfiInboxRuleCondition.SubjectContains(value)
        InboxRuleCondition.HasAttachment -> FfiInboxRuleCondition.HasAttachment
    }

private fun FfiInboxRuleAction.toDomain(): InboxRuleAction =
    when (this) {
        is FfiInboxRuleAction.MoveToFolder -> InboxRuleAction.MoveToFolder(mailboxId)
        FfiInboxRuleAction.Archive -> InboxRuleAction.Archive
        FfiInboxRuleAction.MarkAsRead -> InboxRuleAction.MarkAsRead
        FfiInboxRuleAction.Star -> InboxRuleAction.Star
        FfiInboxRuleAction.DeleteToTrash -> InboxRuleAction.DeleteToTrash
    }

private fun InboxRuleAction.toFfi(): FfiInboxRuleAction =
    when (this) {
        is InboxRuleAction.MoveToFolder -> FfiInboxRuleAction.MoveToFolder(mailboxId)
        InboxRuleAction.Archive -> FfiInboxRuleAction.Archive
        InboxRuleAction.MarkAsRead -> FfiInboxRuleAction.MarkAsRead
        InboxRuleAction.Star -> FfiInboxRuleAction.Star
        InboxRuleAction.DeleteToTrash -> FfiInboxRuleAction.DeleteToTrash
    }

private fun FfiInboxRule.toDomain(): InboxRule =
    InboxRule(
        id = id,
        name = name,
        accountId = accountId,
        priority = priority,
        enabled = enabled,
        matchMode = matchMode.toDomain(),
        stopProcessing = stopProcessing,
        conditions = conditions.map { it.toDomain() },
        actions = actions.map { it.toDomain() },
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

private fun InboxRuleInput.toFfi(): FfiInboxRuleInput =
    FfiInboxRuleInput(
        name = name,
        accountId = accountId,
        enabled = enabled,
        matchMode = matchMode.toFfi(),
        stopProcessing = stopProcessing,
        conditions = conditions.map { it.toFfi() },
        actions = actions.map { it.toFfi() },
    )

private fun FfiInboxRuleUndoEntry.toDomain(): InboxRuleUndoEntry =
    InboxRuleUndoEntry(
        accountId = accountId,
        emailId = emailId,
        originalMailboxId = originalMailboxId,
        movedToMailboxId = movedToMailboxId,
        markedRead = markedRead,
        starred = starred,
    )

private fun InboxRuleUndoEntry.toFfi(): FfiInboxRuleUndoEntry =
    FfiInboxRuleUndoEntry(
        accountId = accountId,
        emailId = emailId,
        originalMailboxId = originalMailboxId,
        movedToMailboxId = movedToMailboxId,
        markedRead = markedRead,
        starred = starred,
    )

private fun FfiInboxRuleRunResult.toDomain(): InboxRuleRunResult =
    InboxRuleRunResult(
        matchedCount = matchedCount.toInt(),
        updatedCount = updatedCount.toInt(),
        movedCount = movedCount.toInt(),
        skippedMissingFolder = skippedMissingFolder,
        undoEntries = undoEntries.map { it.toDomain() },
    )

private fun Address.toFfi(): FfiAddress = FfiAddress(name = name, email = email)

private fun FfiEmailSummary.toDomain(): EmailSummary =
    EmailSummary(
        id = id,
        accountId = accountId,
        threadId = threadId,
        subject = subject,
        from = from.map { it.toDomain() },
        to = to.map { it.toDomain() },
        cc = cc.map { it.toDomain() },
        replyTo = replyTo.map { it.toDomain() },
        preview = preview,
        receivedAt = receivedAt,
        isSeen = isSeen,
        isFlagged = isFlagged,
        isAnswered = isAnswered,
        isDraft = isDraft,
        hasAttachment = hasAttachment,
        originalSender = originalSender,
        listId = listId,
        streamKey = streamKey,
        bypassSignals = bypassSignals.toDomain(),
        category = category.toDomain(),
        senderAuth = senderAuth?.toDomain(),
    )

private fun FfiAuthStatus.toDomain(): AuthStatus =
    when (this) {
        FfiAuthStatus.PASS -> AuthStatus.PASS
        FfiAuthStatus.FAIL -> AuthStatus.FAIL
        FfiAuthStatus.SOFT_FAIL -> AuthStatus.SOFT_FAIL
        FfiAuthStatus.NEUTRAL -> AuthStatus.NEUTRAL
        FfiAuthStatus.TEMP_ERROR -> AuthStatus.TEMP_ERROR
        FfiAuthStatus.PERM_ERROR -> AuthStatus.PERM_ERROR
        FfiAuthStatus.NONE -> AuthStatus.NONE
    }

private fun FfiAuthVerdict.toDomain(): AuthVerdict =
    when (this) {
        FfiAuthVerdict.VERIFIED -> AuthVerdict.VERIFIED
        FfiAuthVerdict.UNVERIFIED -> AuthVerdict.UNVERIFIED
        FfiAuthVerdict.FAILED -> AuthVerdict.FAILED
    }

private fun FfiSenderAuth.toDomain(): SenderAuth =
    SenderAuth(
        spf = spf.toDomain(),
        dkim = dkim.toDomain(),
        dmarc = dmarc.toDomain(),
        mailedBy = mailedBy,
        signedBy = signedBy,
        tls = tls,
        verdict = verdict.toDomain(),
    )

private fun FfiBypassSignals.toDomain(): BypassSignals =
    BypassSignals(
        otpCode = otpCode,
        securityAlert = securityAlert,
        hasCalendar = hasCalendar,
        humanCorrespondent = humanCorrespondent,
        userRepliedOrStarred = userRepliedOrStarred,
    )

private fun FfiSearchHit.toDomain(): SearchHit =
    SearchHit(
        email = email.toDomain(),
        mailboxId = mailboxId,
    )

private fun FfiCategory.toDomain(): Category =
    when (this) {
        FfiCategory.PRIMARY -> Category.PRIMARY
        FfiCategory.TRANSACTIONS -> Category.TRANSACTIONS
        FfiCategory.UPDATES -> Category.UPDATES
        FfiCategory.PROMOTIONS -> Category.PROMOTIONS
    }

private fun FfiConnectionStageStatus.toDomain(): ConnectionStageStatus =
    when (this) {
        FfiConnectionStageStatus.AUTHENTICATED -> ConnectionStageStatus.AUTHENTICATED
        FfiConnectionStageStatus.REACHABLE -> ConnectionStageStatus.REACHABLE
        FfiConnectionStageStatus.FAILED -> ConnectionStageStatus.FAILED
    }

private fun FfiConnectionStageErrorKind.toDomain(): ConnectionStageErrorKind =
    when (this) {
        FfiConnectionStageErrorKind.AUTH -> ConnectionStageErrorKind.AUTH
        FfiConnectionStageErrorKind.TIMEOUT -> ConnectionStageErrorKind.TIMEOUT
        FfiConnectionStageErrorKind.UNREACHABLE -> ConnectionStageErrorKind.UNREACHABLE
        FfiConnectionStageErrorKind.TLS -> ConnectionStageErrorKind.TLS
        FfiConnectionStageErrorKind.SERVER -> ConnectionStageErrorKind.SERVER
        FfiConnectionStageErrorKind.INVALID_INPUT -> ConnectionStageErrorKind.INVALID_INPUT
        FfiConnectionStageErrorKind.NETWORK -> ConnectionStageErrorKind.NETWORK
    }

private fun FfiConnectionStageOutcome.toDomain(): ConnectionStageOutcome =
    ConnectionStageOutcome(
        status = status.toDomain(),
        errorKind = errorKind?.toDomain(),
        detail = detail,
    )

private fun FfiConnectionTestResult.toDomain(): ConnectionTestResult =
    ConnectionTestResult(
        imap = imap.toDomain(),
        smtp = smtp.toDomain(),
        oauthIssuer = oauthIssuer,
    )

private fun Category.toFfi(): FfiCategory =
    when (this) {
        Category.PRIMARY -> FfiCategory.PRIMARY
        Category.TRANSACTIONS -> FfiCategory.TRANSACTIONS
        Category.UPDATES -> FfiCategory.UPDATES
        Category.PROMOTIONS -> FfiCategory.PROMOTIONS
    }

private fun FfiReminderKind.toDomain(): ReminderKind =
    when (this) {
        FfiReminderKind.SNOOZE -> ReminderKind.SNOOZE
        FfiReminderKind.FOLLOW_UP -> ReminderKind.FOLLOW_UP
    }

private fun ReminderKind.toFfi(): FfiReminderKind =
    when (this) {
        ReminderKind.SNOOZE -> FfiReminderKind.SNOOZE
        ReminderKind.FOLLOW_UP -> FfiReminderKind.FOLLOW_UP
    }

private fun FfiThreadSummary.toDomain(): ThreadSummary =
    ThreadSummary(
        key = key,
        threadId = threadId,
        mailboxId = mailboxId,
        accountId = accountId,
        latest = latest.toDomain(),
        messageCount = messageCount.toInt(),
        unreadCount = unreadCount.toInt(),
        isFlagged = isFlagged,
        isPinned = isPinned,
        pinnedAt = pinnedAt,
        isMuted = isMuted,
        hasAttachment = hasAttachment,
        attachments =
            attachments.map { preview ->
                ThreadAttachmentPreview(
                    emailId = preview.emailId,
                    index = preview.index.toInt(),
                    filename = preview.filename,
                    mimeType = preview.mimeType,
                    size = preview.size,
                )
            },
        lastReceivedAt = lastReceivedAt,
        category = category.toDomain(),
        remindAt = remindAt,
        reminded = reminded,
        reminderKind = reminderKind?.toDomain(),
        bypassSignals = bypassSignals.toDomain(),
    )

private fun FfiThreadReminder.toDomain(): ThreadReminder =
    ThreadReminder(
        remindAt = remindAt,
        reminded = reminded,
        reminderKind = reminderKind?.toDomain(),
    )

private fun FfiDueReminder.toDomain(): DueReminder =
    DueReminder(
        emailId = emailId,
        threadId = threadId,
        accountId = accountId,
        mailboxId = mailboxId,
        kind = kind.toDomain(),
        sender = sender,
        subject = subject,
        snippet = snippet,
        remindAt = remindAt,
    )

private fun FfiSendingSignals.toDomain(): SendingSignals =
    SendingSignals(
        bulk = bulk,
        automated = automated,
        marketing = marketing,
        oneClick = oneClick,
    )

private fun FfiStreamNotificationState.toDomain(): StreamNotificationState =
    StreamNotificationState(
        accountId = accountId,
        streamKey = streamKey,
        windowStartedAt = windowStartedAt,
        lastAlertedAt = lastAlertedAt,
        burstCount = burstCount.toInt(),
        summaryNotificationId = summaryNotificationId,
        recentSubjects = recentSubjects,
        burstEmailIds = burstEmailIds,
    )

private fun StreamNotificationState.toFfi(): FfiStreamNotificationState =
    FfiStreamNotificationState(
        accountId = accountId,
        streamKey = streamKey,
        windowStartedAt = windowStartedAt,
        lastAlertedAt = lastAlertedAt,
        burstCount = burstCount.coerceAtLeast(0).toUInt(),
        summaryNotificationId = summaryNotificationId,
        recentSubjects = recentSubjects,
        burstEmailIds = burstEmailIds,
    )

private fun FfiNewMessage.toDomain(): NewMessage =
    NewMessage(
        mailboxId = mailboxId,
        email = email.toDomain(),
        category = category.toDomain(),
        listId = listId,
        streamKey = streamKey,
        bypassSignals = bypassSignals.toDomain(),
        signals = signals.toDomain(),
        isMuted = isMuted,
    )

private fun FfiDigestItem.toDomain(): DigestItem =
    DigestItem(
        streamKey = streamKey,
        enqueuedAt = enqueuedAt,
        scheduledFor = scheduledFor,
        message = message.toDomain(),
    )

private fun FfiThreadPage.toDomain(): ThreadPage =
    ThreadPage(
        threads = threads.map { it.toDomain() },
        nextCursor = nextCursor,
    )

private fun BurstBundleConfig.toFfi(): FfiBurstBundleConfig =
    FfiBurstBundleConfig(
        windowMs = windowMs,
        minThreads = minThreads.coerceAtLeast(2).toUInt(),
        unbundledBundleIds = unbundledBundleIds,
        instantStreamRules =
            instantStreamRules.map { rule ->
                FfiInstantStreamRule(
                    accountId = rule.accountId,
                    streamKey = rule.streamKey,
                )
            },
    )

private fun FfiInboxListItem.toDomain(): InboxListItem =
    when (this) {
        is FfiInboxListItem.SingleThread -> {
            InboxListItem.SingleThread(
                thread = thread.toDomain(),
            )
        }

        is FfiInboxListItem.BurstBundle -> {
            InboxListItem.BurstBundle(
                bundleId = bundleId,
                streamKey = streamKey,
                streamLabel = streamLabel,
                accountId = accountId,
                mailboxId = mailboxId,
                windowStart = windowStart,
                windowEnd = windowEnd,
                unreadCount = unreadCount.toInt(),
                totalCount = totalCount.toInt(),
                summaryRollup = summaryRollup,
                threads = threads.map { it.toDomain() },
            )
        }
    }

private fun FfiInboxListPage.toDomain(): InboxListPage =
    InboxListPage(
        items = items.map { it.toDomain() },
        nextCursor = nextCursor,
        rawThreadCount = rawThreadCount.toInt(),
    )

private fun FfiAttachment.toDomain(): Attachment =
    Attachment(
        index = index.toInt(),
        filename = filename,
        mimeType = mimeType,
        size = size,
    )

private fun FfiUnsubscribe.toDomain(): Unsubscribe =
    Unsubscribe(
        httpsUrl = httpsUrl,
        mailto = mailto,
        oneClick = oneClick,
    )

private fun FfiUnsubscribeOutcome.toDomain(): UnsubscribeOutcome =
    when (this) {
        is FfiUnsubscribeOutcome.Done -> UnsubscribeOutcome.Done
        is FfiUnsubscribeOutcome.OpenInBrowser -> UnsubscribeOutcome.OpenInBrowser(url)
    }

private fun FfiBodyCacheStats.toDomain(): BodyCacheStats =
    BodyCacheStats(
        bodyCount = bodyCount.toLong(),
        bodyBytes = bodyBytes.toLong(),
        emailCount = emailCount.toLong(),
        databaseBytes = databaseBytes.toLong(),
    )

private fun FfiRenderedBody.toDomain(): RenderedBody =
    RenderedBody(
        html = html,
        text = text,
        bcc = bcc.map { it.toDomain() },
        hasRemoteContent = hasRemoteContent,
        attachments = attachments.map { it.toDomain() },
        unsubscribe = unsubscribe?.toDomain(),
        calendar = calendar,
        senderAuth = senderAuth?.toDomain(),
    )

private fun OutgoingAttachment.toFfi(): FfiOutgoingAttachment =
    FfiOutgoingAttachment(
        path = path,
        filename = filename,
        mimeType = mimeType,
        contentId = contentId,
        isInline = isInline,
    )

private fun Draft.toFfi(): FfiDraft =
    FfiDraft(
        accountId = accountId,
        to = to.map { it.toFfi() },
        cc = cc.map { it.toFfi() },
        bcc = bcc.map { it.toFfi() },
        subject = subject,
        bodyText = bodyText,
        bodyHtml = bodyHtml,
        inReplyToEmailId = inReplyToEmailId,
        draftEmailId = draftEmailId,
        attachments = attachments.map { it.toFfi() },
        from = from?.toFfi(),
        replyTo = replyTo?.toFfi(),
        calendar = calendar,
        followUpAt = followUpAt,
    )

private fun FfiSavedAttachmentResult.toDomain(): SavedAttachmentResult =
    SavedAttachmentResult(
        index = index.toInt(),
        path = path,
        error = error,
    )

private fun FfiSavedMessage.toDomain(): SavedMessage =
    SavedMessage(
        subject = subject,
        from = from.map { it.toDomain() },
        to = to.map { it.toDomain() },
        cc = cc.map { it.toDomain() },
        replyTo = replyTo.map { it.toDomain() },
        listId = listId,
        date = date,
        senderAuth = senderAuth?.toDomain(),
        body = body.toDomain(),
    )

private fun Keyword.toFfi(): FfiKeyword =
    when (this) {
        Keyword.SEEN -> FfiKeyword.SEEN
        Keyword.FLAGGED -> FfiKeyword.FLAGGED
        Keyword.ANSWERED -> FfiKeyword.ANSWERED
        Keyword.PINNED -> FfiKeyword.PINNED
    }

private fun Destination.toFfi(): FfiDestination =
    when (this) {
        is Destination.Mailbox -> FfiDestination.Mailbox(mailboxId)
        Destination.Inbox -> FfiDestination.Inbox
        Destination.Archive -> FfiDestination.Archive
        Destination.Junk -> FfiDestination.Junk
        Destination.Trash -> FfiDestination.Trash
        Destination.PermanentDelete -> FfiDestination.PermanentDelete
    }

private fun EmailMove.toFfi(): FfiEmailMove =
    FfiEmailMove(
        emailIds = emailIds,
        fromMailboxId = fromMailboxId,
        destination = destination.toFfi(),
    )

private fun FfiRelocation.toDomain(): Relocation =
    Relocation(
        emailIds = emailIds,
        targetMailboxId = targetMailboxId,
    )

private fun StreamScopeKind.toFfi(): FfiStreamScopeKind =
    when (this) {
        StreamScopeKind.STREAM -> FfiStreamScopeKind.STREAM
        StreamScopeKind.SENDER -> FfiStreamScopeKind.SENDER
        StreamScopeKind.DOMAIN -> FfiStreamScopeKind.DOMAIN
        StreamScopeKind.CATEGORY -> FfiStreamScopeKind.CATEGORY
    }

private fun FfiStreamScopeKind.toDomain(): StreamScopeKind =
    when (this) {
        FfiStreamScopeKind.STREAM -> StreamScopeKind.STREAM
        FfiStreamScopeKind.SENDER -> StreamScopeKind.SENDER
        FfiStreamScopeKind.DOMAIN -> StreamScopeKind.DOMAIN
        FfiStreamScopeKind.CATEGORY -> StreamScopeKind.CATEGORY
    }

private fun DeliveryMode.toFfi(): FfiDeliveryMode =
    when (this) {
        DeliveryMode.INSTANT -> FfiDeliveryMode.INSTANT
        DeliveryMode.BURST_COALESCED -> FfiDeliveryMode.BURST_COALESCED
        DeliveryMode.SCHEDULED_DIGEST -> FfiDeliveryMode.SCHEDULED_DIGEST
        DeliveryMode.SILENT_IN_INBOX -> FfiDeliveryMode.SILENT_IN_INBOX
        DeliveryMode.BLOCK -> FfiDeliveryMode.BLOCK
    }

private fun FfiDeliveryMode.toDomain(): DeliveryMode =
    when (this) {
        FfiDeliveryMode.INSTANT -> DeliveryMode.INSTANT
        FfiDeliveryMode.BURST_COALESCED -> DeliveryMode.BURST_COALESCED
        FfiDeliveryMode.SCHEDULED_DIGEST -> DeliveryMode.SCHEDULED_DIGEST
        FfiDeliveryMode.SILENT_IN_INBOX -> DeliveryMode.SILENT_IN_INBOX
        FfiDeliveryMode.BLOCK -> DeliveryMode.BLOCK
    }

private fun FfiStreamRule.toDomain(): StreamRule =
    StreamRule(
        id = id,
        accountId = accountId,
        scopeKind = scopeKind.toDomain(),
        scopeValue = scopeValue,
        deliveryMode = deliveryMode.toDomain(),
        updatedAt = updatedAt,
    )

private fun StreamStateKey.toFfi(): FfiStreamStateKey =
    FfiStreamStateKey(
        accountId = accountId,
        streamKey = streamKey,
    )

private fun DigestEnqueueItem.toFfi(): FfiDigestEnqueueItem =
    FfiDigestEnqueueItem(
        accountId = accountId,
        emailId = emailId,
        streamKey = streamKey,
        threadId = threadId,
        mailboxId = mailboxId,
        category = category.toFfi(),
        scheduledFor = scheduledFor,
    )

private fun ThreadKey.toFfi(): FfiThreadKey =
    FfiThreadKey(
        mailboxId = mailboxId,
        threadId = threadId,
    )

private fun FfiThreadRelocation.toDomain(): ThreadRelocation =
    ThreadRelocation(
        mailboxId = mailboxId,
        emailIds = emailIds,
        targetMailboxId = targetMailboxId,
    )

private fun ThreadScope.toFfi(): FfiThreadScope =
    when (this) {
        ThreadScope.Unified -> FfiThreadScope.Unified
        ThreadScope.UnifiedStarred -> FfiThreadScope.UnifiedStarred
        ThreadScope.UnifiedSent -> FfiThreadScope.UnifiedSent
        ThreadScope.UnifiedDrafts -> FfiThreadScope.UnifiedDrafts
        ThreadScope.UnifiedAllMail -> FfiThreadScope.UnifiedAllMail
        is ThreadScope.Mailbox -> FfiThreadScope.Mailbox(mailboxId)
        ThreadScope.Snoozed -> FfiThreadScope.Snoozed
        ThreadScope.Muted -> FfiThreadScope.Muted
    }

private fun ThreadSortOrder.toFfi(): FfiThreadSortOrder =
    when (this) {
        ThreadSortOrder.NEWEST_FIRST -> FfiThreadSortOrder.NEWEST_FIRST
        ThreadSortOrder.OLDEST_FIRST -> FfiThreadSortOrder.OLDEST_FIRST
        ThreadSortOrder.UNREAD_FIRST -> FfiThreadSortOrder.UNREAD_FIRST
        ThreadSortOrder.STARRED_FIRST -> FfiThreadSortOrder.STARRED_FIRST
        ThreadSortOrder.SENDER_ASC -> FfiThreadSortOrder.SENDER_ASC
    }

private fun ThreadFilter.toFfi(): FfiThreadFilter =
    FfiThreadFilter(
        unread = unread,
        flagged = flagged,
        pinned = pinned,
        toMe = toMe,
        ccMe = ccMe,
        withAttachment = withAttachment,
        since = since,
        accountIds = accountIds,
        keepThreadIds = keepThreadIds,
        sortOrder = sortOrder.toFfi(),
    )

private fun FfiSyncErrorKind.toDomain(): SyncErrorKind =
    when (this) {
        FfiSyncErrorKind.NETWORK -> SyncErrorKind.NETWORK
        FfiSyncErrorKind.AUTH -> SyncErrorKind.AUTH
        FfiSyncErrorKind.SERVER -> SyncErrorKind.SERVER
    }

private fun FfiSyncStatus.toDomain(): SyncStatus =
    when (this) {
        is FfiSyncStatus.Idle -> SyncStatus.Idle(lastSyncedAt)
        is FfiSyncStatus.Syncing -> SyncStatus.Syncing
        is FfiSyncStatus.Failed -> SyncStatus.Failed(kind.toDomain(), message)
        is FfiSyncStatus.Offline -> SyncStatus.Offline
    }

private fun FfiOutboxStatus.toDomain(): OutboxStatus =
    when (this) {
        FfiOutboxStatus.SCHEDULED -> OutboxStatus.SCHEDULED
        FfiOutboxStatus.QUEUED -> OutboxStatus.QUEUED
        FfiOutboxStatus.SENDING -> OutboxStatus.SENDING
        FfiOutboxStatus.FAILED -> OutboxStatus.FAILED
    }

private fun FfiOutboxMessage.toDomain(): OutboxMessage =
    OutboxMessage(
        id = id,
        accountId = accountId,
        recipients = recipients,
        subject = subject,
        createdAt = createdAt,
        scheduledAt = scheduledAt,
        status = status.toDomain(),
        attempts = attempts.toInt(),
        lastError = lastError,
        inFlight = inFlight,
    )

private fun FfiOutgoingAttachment.toDomain(): OutgoingAttachment =
    OutgoingAttachment(
        path = path,
        filename = filename,
        mimeType = mimeType,
        contentId = contentId,
        isInline = isInline,
    )

private fun FfiDraft.toDomain(): Draft =
    Draft(
        accountId = accountId,
        to = to.map { it.toDomain() },
        cc = cc.map { it.toDomain() },
        bcc = bcc.map { it.toDomain() },
        subject = subject,
        bodyText = bodyText,
        bodyHtml = bodyHtml,
        inReplyToEmailId = inReplyToEmailId,
        draftEmailId = draftEmailId,
        attachments = attachments.map { it.toDomain() },
        from = from?.toDomain(),
        replyTo = replyTo?.toDomain(),
        calendar = calendar,
        followUpAt = followUpAt,
    )

private fun FfiCoreEvent.toDomain(): CoreEvent =
    when (this) {
        is FfiCoreEvent.MailboxesChanged -> {
            CoreEvent.MailboxesChanged(mailboxIds)
        }

        is FfiCoreEvent.AccountsChanged -> {
            CoreEvent.AccountsChanged
        }

        is FfiCoreEvent.SyncState -> {
            CoreEvent.SyncState(accountId, status.toDomain())
        }

        is FfiCoreEvent.AuthRequired -> {
            CoreEvent.AuthRequired(accountId)
        }

        is FfiCoreEvent.OpFailed -> {
            CoreEvent.OpFailed(accountId, message)
        }

        is FfiCoreEvent.OutboxChanged -> {
            CoreEvent.OutboxChanged(
                accountId = accountId,
                failedCount = failedCount.toInt(),
                failedOpId = failedOpId,
                failedSubject = failedSubject,
                failedRecipient = failedRecipient,
                errorMessage = errorMessage,
            )
        }

        is FfiCoreEvent.SecretChanged -> {
            CoreEvent.SecretChanged(accountId, secret)
        }

        is FfiCoreEvent.NewMail -> {
            CoreEvent.NewMail(accountId)
        }

        is FfiCoreEvent.DraftSaved -> {
            CoreEvent.DraftSaved(accountId, emailId)
        }
    }
