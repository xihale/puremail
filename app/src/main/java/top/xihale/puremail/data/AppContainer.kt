package top.xihale.puremail.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.BodyCacheStats
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.ConnectionTestResult
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.DigestEnqueueItem
import top.xihale.puremail.core.DigestItem
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.EmailMove
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.EmailTemplate
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.NativeMailCoreGateway
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.Relocation
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.RemoteSearchResult
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.SavedAttachmentResult
import top.xihale.puremail.core.SavedMessage
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SignInRequest
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.StreamStateKey
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadRelocation
import top.xihale.puremail.core.ThreadReminder
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.core.UnsubscribeOutcome
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import top.xihale.puremail.feature.thread.BulkAttachmentExporter
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.push.NotificationRouter
import top.xihale.puremail.push.SyncScheduler
import top.xihale.puremail.security.AppLockManager
import top.xihale.puremail.util.runSuspendCatching
import java.io.File

/**
 * Manual dependency injection container for the application.
 * Keeps incremental builds fast and makes ViewModel / Repository testing trivial.
 */
interface AppContainer {
    val applicationScope: CoroutineScope
    val gateway: MailCoreGateway
    val secretStore: SecretStore
    val settingsRepository: SettingsRepository
    val undoManager: UndoManager
    val accountAvatarRepository: AccountAvatarRepository
    val mailRepository: MailRepository
    val cacheManager: CacheManager
    val bulkAttachmentExporter: BulkAttachmentExporter
    val notificationHelper: NotificationHelper
    val notificationRouter: NotificationRouter
    val syncScheduler: SyncScheduler
    val appLockManager: AppLockManager
    val diagnosticLogStore: DiagnosticLogStore
    val deviceContactsRepository: DeviceContactsRepository

    suspend fun setInstantPushEnabled(enabled: Boolean)

    suspend fun reconcileBackgroundSync(settings: UserSettings = settingsRepository.settings.value)

    suspend fun reconcileScheduledSendAlarm()

    suspend fun reconcileReminderAlarm(minDelayIfPastMs: Long = 0L)

    fun trimMemoryIfInitialized(clearAll: Boolean = false)
}

class DefaultAppContainer(
    context: Context,
) : AppContainer {
    private val appContext = context.applicationContext

    override val applicationScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val diagnosticLogStore: DiagnosticLogStore by lazy {
        DiagnosticLogStore(
            cacheDirectory = appContext.cacheDir,
            scope = applicationScope,
        ).also { store ->
            store.setVerboseEnabled(settingsRepository.settings.value.debugLoggingEnabled)
            applicationScope.launch(Dispatchers.IO) {
                settingsRepository.settings
                    .map { it.debugLoggingEnabled }
                    .distinctUntilChanged()
                    .collect { enabled -> store.setVerboseEnabled(enabled) }
            }
        }
    }

    private val systemProxyObserver by lazy {
        SystemProxyObserver(appContext, diagnosticLogStore)
    }

    override val gateway: MailCoreGateway by lazy {
        LazyMailCoreGateway(scope = applicationScope) {
            val dataDir = File(appContext.filesDir, "mail-core").apply { mkdirs() }
            runCatching {
                NativeMailCoreGateway.open(dataDir.absolutePath)
            }.getOrElse { error ->
                if (BuildConfig.DEBUG) {
                    // Fallback for debug builds on emulators/environments missing the compiled native ABI .so
                    FakeMailCoreGateway(seedSampleData = false)
                } else {
                    throw IllegalStateException(
                        "Failed to initialize NativeMailCoreGateway in release build",
                        error,
                    )
                }
            }
        }
    }

    override val secretStore: SecretStore by lazy {
        AndroidKeystoreSecretStore(appContext)
    }

    override val settingsRepository: SettingsRepository by lazy {
        DataStoreSettingsRepository(appContext, applicationScope)
    }

    override val undoManager: UndoManager by lazy {
        UndoManager(applicationScope)
    }

    override val accountAvatarRepository: AccountAvatarRepository by lazy {
        AccountAvatarRepository(
            cacheDir = appContext.cacheDir,
            secretStore = secretStore,
            scope = applicationScope,
        )
    }

    @Volatile
    private var mailRepositoryInitialized = false

    private val localDraftFallbackStore: LocalDraftFallbackStore by lazy {
        FileLocalDraftFallbackStore(File(appContext.filesDir, "draft-fallback"))
    }

    override val mailRepository: MailRepository by lazy {
        mailRepositoryInitialized = true
        MailRepository(
            gateway = gateway,
            secretStore = secretStore,
            settingsRepository = settingsRepository,
            undoManager = undoManager,
            scope = applicationScope,
            accountAvatarRepository = accountAvatarRepository,
            onSyncReconcileRequested = {
                applicationScope.launch(Dispatchers.IO) {
                    runSuspendCatching { reconcileBackgroundSync() }
                }
            },
            onBeforeUnlock = { systemProxyObserver.start() },
            onEmailsHandled = { ids -> notificationHelper.cancelEmailNotifications(ids) },
            onStreamNotificationsHandled = { summaryIds -> notificationHelper.cancelStreamNotifications(summaryIds) },
            onSendFailureAlert = { alert ->
                val redactContent =
                    !settingsRepository.isLoaded.value || settingsRepository.settings.value.appLockEnabled
                notificationHelper.notifySendFailure(
                    subject = alert.subject,
                    recipient = alert.recipient,
                    errorMessage = alert.errorMessage,
                    failedCount = alert.failedCount,
                    redactContent = redactContent,
                )
            },
            onSendFailuresCleared = { notificationHelper.cancelSendFailureNotification() },
            onScheduledSendChanged = { nextAtMs ->
                top.xihale.puremail.push.ScheduledSendAlarmReceiver
                    .reconcile(appContext, nextAtMs)
            },
            onReminderChanged = { nextAtMs ->
                top.xihale.puremail.push.ReminderAlarmReceiver
                    .reconcile(appContext, nextAtMs)
            },
            onAccountsSynced = { accounts -> notificationHelper.syncAccountChannels(accounts) },
            onAccountUpserted = { account -> notificationHelper.ensureAccountChannels(account) },
            onAccountRemoved = { accountId -> notificationHelper.deleteAccountChannels(accountId) },
            diagnosticLogStore = diagnosticLogStore,
            localDraftFallbackStore = localDraftFallbackStore,
        )
    }

    override val cacheManager: CacheManager by lazy {
        CacheManager(
            context = appContext,
            mailRepository = mailRepository,
            settingsRepository = settingsRepository,
            accountAvatarRepository = accountAvatarRepository,
        )
    }

    override val bulkAttachmentExporter: BulkAttachmentExporter by lazy {
        BulkAttachmentExporter(
            context = appContext,
            scope = applicationScope,
            mailRepository = mailRepository,
            cacheManager = cacheManager,
        )
    }

    override val notificationHelper: NotificationHelper by lazy {
        NotificationHelper(appContext)
    }

    override val notificationRouter: NotificationRouter by lazy {
        NotificationRouter(
            context = appContext,
            mailRepository = mailRepository,
            settingsRepository = settingsRepository,
            notificationHelper = notificationHelper,
        )
    }

    override val syncScheduler: SyncScheduler by lazy {
        SyncScheduler(appContext)
    }

    override val appLockManager: AppLockManager by lazy {
        AppLockManager(onLocked = { secretStore.clearCache() })
    }

    override val deviceContactsRepository: DeviceContactsRepository by lazy {
        AndroidDeviceContactsRepository(appContext)
    }

    override suspend fun setInstantPushEnabled(enabled: Boolean) {
        mailRepository.setInstantPushEnabled(enabled)
    }

    override suspend fun reconcileBackgroundSync(settings: UserSettings) {
        syncScheduler.reconcile(
            settings = settings,
            mailRepository = mailRepository,
        )
    }

    override suspend fun reconcileScheduledSendAlarm() {
        val nextAtMs = runSuspendCatching { mailRepository.nextScheduledSendAt() }.getOrNull()
        top.xihale.puremail.push.ScheduledSendAlarmReceiver
            .reconcile(appContext, nextAtMs)
    }

    override suspend fun reconcileReminderAlarm(minDelayIfPastMs: Long) {
        val nowMs = System.currentTimeMillis()
        val rawNextAtMs = runSuspendCatching { mailRepository.nextReminderAt() }.getOrNull()
        val effectiveNextAtMs =
            if (rawNextAtMs != null && minDelayIfPastMs > 0L && rawNextAtMs <= nowMs) {
                nowMs + minDelayIfPastMs
            } else {
                rawNextAtMs
            }
        top.xihale.puremail.push.ReminderAlarmReceiver
            .reconcile(appContext, effectiveNextAtMs, nowMs = nowMs)
    }

    override fun trimMemoryIfInitialized(clearAll: Boolean) {
        if (!mailRepositoryInitialized) return
        if (clearAll) {
            mailRepository.memoryCache.clearAll()
        } else {
            mailRepository.memoryCache.clearBodies()
        }
    }
}

/**
 * Non-blocking [MailCoreGateway] proxy that defers loading the native `.so`,
 * opening SQLite, and starting the Tokio runtime onto [Dispatchers.IO].
 *
 * Constructing [MailRepository] on the Main thread (e.g. inside `MainActivity.setContent`)
 * never blocks waiting for native initialization; all `suspend` gateway calls simply
 * suspend until [deferred] resolves.
 */
internal class LazyMailCoreGateway(
    private val scope: CoroutineScope,
    private val loader: () -> MailCoreGateway,
) : MailCoreGateway {
    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<CoreEvent> = _events.asSharedFlow()

    private val deferred: Deferred<MailCoreGateway> =
        scope.async(
            context = Dispatchers.IO,
            start = CoroutineStart.LAZY,
        ) {
            val real = loader()
            scope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                real.events.collect { event -> _events.emit(event) }
            }
            real
        }

    val isInitialized: Boolean
        get() = deferred.isCompleted && !deferred.isCancelled

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun getCompletedOrNull(): MailCoreGateway? = if (deferred.isCompleted && !deferred.isCancelled) deferred.getCompleted() else null

    private suspend fun awaitGateway(): MailCoreGateway = deferred.await()

    private fun awaitBlocking(): MailCoreGateway = getCompletedOrNull() ?: runBlocking(Dispatchers.IO) { deferred.await() }

    override suspend fun discover(email: String): ServerConfig = awaitGateway().discover(email)

    override suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String?,
    ): Account = awaitGateway().addAccount(config, secret, smtpSecret)

    override fun beginSignIn(
        provider: Authentication,
        loginHint: String?,
    ): SignInRequest = awaitBlocking().beginSignIn(provider, loginHint)

    override suspend fun probeOAuth(
        email: String,
        imap: ServerEndpoint,
    ): String? = awaitGateway().probeOAuth(email, imap)

    override suspend fun testConnection(
        email: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ): ConnectionTestResult = awaitGateway().testConnection(email, servers, secret, smtpSecret)

    override suspend fun beginServerSignIn(
        email: String,
        servers: ServerConfig,
    ): SignInRequest = awaitGateway().beginServerSignIn(email, servers)

    override fun beginAccountSignIn(accountId: String): SignInRequest = awaitBlocking().beginAccountSignIn(accountId)

    override suspend fun addOAuthAccount(
        callbackUrl: String,
        displayName: String,
    ): Account = awaitGateway().addOAuthAccount(callbackUrl, displayName)

    override suspend fun reauthorize(
        accountId: String,
        callbackUrl: String,
    ) = awaitGateway().reauthorize(accountId, callbackUrl)

    override fun unlockAccount(
        accountId: String,
        secret: String,
    ) {
        awaitBlocking().unlockAccount(accountId, secret)
    }

    override fun unlockSmtp(
        accountId: String,
        secret: String,
    ) {
        awaitBlocking().unlockSmtp(accountId, secret)
    }

    override suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ) = awaitGateway().updateServers(accountId, servers, secret, smtpSecret)

    override suspend fun listAccounts(): List<Account> = awaitGateway().listAccounts()

    override suspend fun renameAccount(
        accountId: String,
        displayName: String,
    ) = awaitGateway().renameAccount(accountId, displayName)

    override suspend fun setAccountColor(
        accountId: String,
        color: Long,
    ) = awaitGateway().setAccountColor(accountId, color)

    override suspend fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    ) = awaitGateway().setAccountSyncWindow(accountId, syncWindowDays)

    override suspend fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ): Mailbox = awaitGateway().setMailboxSyncPreferences(mailboxId, syncInBackground, notifyNewMail)

    override suspend fun removeAccount(accountId: String) = awaitGateway().removeAccount(accountId)

    override suspend fun listMailboxes(accountId: String?): List<Mailbox> = awaitGateway().listMailboxes(accountId)

    override suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String?,
    ): Mailbox = awaitGateway().createMailbox(accountId, name, parentMailboxId)

    override suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Mailbox = awaitGateway().renameMailbox(mailboxId, newName)

    override suspend fun deleteMailbox(mailboxId: String) = awaitGateway().deleteMailbox(mailboxId)

    override suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        groupByThread: Boolean,
    ): ThreadPage = awaitGateway().listThreads(scope, filter, category, cursor, limit, groupByThread)

    override suspend fun listPinnedThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        groupByThread: Boolean,
    ): List<ThreadSummary> = awaitGateway().listPinnedThreads(scope, filter, category, groupByThread)

    override suspend fun threadSummariesByIds(
        threadIds: List<String>,
        accountId: String?,
        preferredMailboxId: String?,
    ): List<ThreadSummary> = awaitGateway().threadSummariesByIds(threadIds, accountId, preferredMailboxId)

    override suspend fun unreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter,
    ): List<Category> = awaitGateway().unreadCategories(scope, filter)

    override suspend fun listInboxItems(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        config: BurstBundleConfig,
        groupByThread: Boolean,
    ): InboxListPage =
        awaitGateway().listInboxItems(
            scope = scope,
            filter = filter,
            category = category,
            cursor = cursor,
            limit = limit,
            config = config,
            groupByThread = groupByThread,
        )

    override suspend fun starredThreadCount(): Int = awaitGateway().starredThreadCount()

    override suspend fun getBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category?,
        config: BurstBundleConfig,
    ): InboxListItem.BurstBundle? =
        awaitGateway().getBurstBundle(
            accountId = accountId,
            mailboxId = mailboxId,
            streamKey = streamKey,
            bundleId = bundleId,
            category = category,
            config = config,
        )

    override suspend fun threadEmails(
        threadId: String,
        contextMailboxId: String?,
    ): List<EmailSummary> = awaitGateway().threadEmails(threadId, contextMailboxId)

    override suspend fun checkNewMail(budgetMs: Int): List<NewMessage> = awaitGateway().checkNewMail(budgetMs)

    override suspend fun checkNewMailForAccount(
        accountId: String,
        budgetMs: Int,
    ): List<NewMessage> = awaitGateway().checkNewMailForAccount(accountId, budgetMs)

    override suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> = awaitGateway().unreadInboxEmailIds(emailIds)

    override suspend fun takeNewMail(accountId: String): List<NewMessage> = awaitGateway().takeNewMail(accountId)

    override suspend fun pendingNotifications(accountId: String?): List<NewMessage> = awaitGateway().pendingNotifications(accountId)

    override suspend fun acknowledgeNotifications(emailIds: List<String>) = awaitGateway().acknowledgeNotifications(emailIds)

    override suspend fun streamNotificationStates(keys: List<StreamStateKey>): List<StreamNotificationState> = awaitGateway().streamNotificationStates(keys)

    override suspend fun persistNotificationRoutingBatch(
        streamStates: List<StreamNotificationState>,
        digestItems: List<DigestEnqueueItem>,
    ) = awaitGateway().persistNotificationRoutingBatch(streamStates, digestItems)

    override suspend fun resolveStaleStreamSummaryIds(handledEmailIds: List<String>): List<Int> = awaitGateway().resolveStaleStreamSummaryIds(handledEmailIds)

    override suspend fun drainDueDigestItems(nowMs: Long): List<DigestItem> = awaitGateway().drainDueDigestItems(nowMs)

    override suspend fun body(emailId: String): RenderedBody = awaitGateway().body(emailId)

    override suspend fun unsubscribe(emailId: String): UnsubscribeOutcome = awaitGateway().unsubscribe(emailId)

    override suspend fun readMessageFile(path: String): SavedMessage = awaitGateway().readMessageFile(path)

    override suspend fun saveAttachmentFromFile(
        path: String,
        index: Int,
        directory: String,
    ): String = awaitGateway().saveAttachmentFromFile(path, index, directory)

    override suspend fun saveAttachmentsFromFile(
        path: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> = awaitGateway().saveAttachmentsFromFile(path, indices, directory)

    override suspend fun readableImage(path: String): String? = awaitGateway().readableImage(path)

    override suspend fun saveAttachment(
        emailId: String,
        index: Int,
        directory: String,
    ): String = awaitGateway().saveAttachment(emailId, index, directory)

    override suspend fun saveAttachments(
        emailId: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> = awaitGateway().saveAttachments(emailId, indices, directory)

    override suspend fun saveSource(
        emailId: String,
        directory: String,
    ): String = awaitGateway().saveSource(emailId, directory)

    override suspend fun bodyCacheStats(): BodyCacheStats = awaitGateway().bodyCacheStats()

    override suspend fun evictBodies(
        maxBytes: Long?,
        maxAgeDays: Int?,
        preserveFlaggedAndUnread: Boolean,
    ): Long = awaitGateway().evictBodies(maxBytes, maxAgeDays, preserveFlaggedAndUnread)

    override suspend fun clearAllBodies(): Long = awaitGateway().clearAllBodies()

    override suspend fun compactDatabase(): Long = awaitGateway().compactDatabase()

    override suspend fun suggestAddresses(
        query: String,
        limit: Int,
    ): List<Address> = awaitGateway().suggestAddresses(query, limit)

    override suspend fun search(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): List<SearchHit> = awaitGateway().search(query, limit, mailboxIds)

    override suspend fun searchRemote(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): RemoteSearchResult = awaitGateway().searchRemote(query, limit, mailboxIds)

    override suspend fun setSenderCategory(
        sender: String,
        category: Category,
    ) = awaitGateway().setSenderCategory(sender, category)

    override suspend fun listStreamRules(accountId: String?): List<StreamRule> = awaitGateway().listStreamRules(accountId)

    override suspend fun setStreamRule(
        accountId: String?,
        scopeKind: StreamScopeKind,
        scopeValue: String,
        deliveryMode: DeliveryMode,
    ): StreamRule = awaitGateway().setStreamRule(accountId, scopeKind, scopeValue, deliveryMode)

    override suspend fun deleteStreamRule(ruleId: String): Boolean = awaitGateway().deleteStreamRule(ruleId)

    override suspend fun listBlockedSenders(accountId: String?): List<StreamRule> = awaitGateway().listBlockedSenders(accountId)

    override suspend fun blockSender(
        accountId: String?,
        senderEmail: String,
    ): StreamRule = awaitGateway().blockSender(accountId, senderEmail)

    override suspend fun unblockSender(
        accountId: String?,
        senderEmail: String,
    ): Boolean = awaitGateway().unblockSender(accountId, senderEmail)

    override suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) = awaitGateway().setKeywords(emailIds, add, remove)

    override suspend fun setReminder(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind,
    ) = awaitGateway().setReminder(emailId, remindAt, kind)

    override suspend fun clearThreadReminders(threadId: String): List<String> = awaitGateway().clearThreadReminders(threadId)

    override suspend fun surfaceDueReminders(): List<String> = awaitGateway().surfaceDueReminders()

    override suspend fun surfaceDueReminderDetails(): List<DueReminder> = awaitGateway().surfaceDueReminderDetails()

    override suspend fun acknowledgeReminderNotifications(emailIds: List<String>) = awaitGateway().acknowledgeReminderNotifications(emailIds)

    override suspend fun nextReminderAt(): Long? = awaitGateway().nextReminderAt()

    override suspend fun threadReminder(
        mailboxId: String,
        threadId: String,
    ): ThreadReminder = awaitGateway().threadReminder(mailboxId, threadId)

    override suspend fun threadCategory(
        mailboxId: String,
        threadId: String,
    ): Category? = awaitGateway().threadCategory(mailboxId, threadId)

    override suspend fun pendingReminders(): List<String> = awaitGateway().pendingReminders()

    override suspend fun pendingReminderCount(): Int = awaitGateway().pendingReminderCount()

    override suspend fun listTemplates(accountId: String?): List<EmailTemplate> = awaitGateway().listTemplates(accountId)

    override suspend fun createTemplate(
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate = awaitGateway().createTemplate(title, subject, body, accountId)

    override suspend fun updateTemplate(
        id: String,
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate = awaitGateway().updateTemplate(id, title, subject, body, accountId)

    override suspend fun deleteTemplate(id: String): Boolean = awaitGateway().deleteTemplate(id)

    override suspend fun incrementTemplateUsage(id: String): EmailTemplate = awaitGateway().incrementTemplateUsage(id)

    override suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) = awaitGateway().setThreadKeywords(mailboxId, threadId, add, remove)

    override suspend fun setThreadsKeywords(
        threads: List<ThreadKey>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ): List<String> = awaitGateway().setThreadsKeywords(threads, add, remove)

    override suspend fun moveThread(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation = awaitGateway().moveThread(mailboxId, threadId, destination, holdMs)

    override suspend fun moveThreads(
        threads: List<ThreadKey>,
        destination: Destination,
        holdMs: Int,
    ): List<ThreadRelocation> = awaitGateway().moveThreads(threads, destination, holdMs)

    override suspend fun moveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation = awaitGateway().moveEmails(emailIds, fromMailboxId, destination, holdMs)

    override suspend fun moveEmailsBatch(
        moves: List<EmailMove>,
        holdMs: Int,
    ): List<Relocation> = awaitGateway().moveEmailsBatch(moves, holdMs)

    override suspend fun emptyMailbox(mailboxId: String) = awaitGateway().emptyMailbox(mailboxId)

    override suspend fun send(draft: Draft) = awaitGateway().send(draft)

    override suspend fun scheduleSend(
        draft: Draft,
        scheduledAt: Long,
    ): String = awaitGateway().scheduleSend(draft, scheduledAt)

    override suspend fun listOutbox(accountId: String?): List<OutboxMessage> = awaitGateway().listOutbox(accountId)

    override suspend fun rescheduleOutboxMessage(
        opId: String,
        scheduledAt: Long,
    ) = awaitGateway().rescheduleOutboxMessage(opId, scheduledAt)

    override suspend fun cancelScheduledSend(
        opId: String,
        attachmentDirectory: String,
    ) = awaitGateway().cancelScheduledSend(opId, attachmentDirectory)

    override suspend fun nextScheduledSendAt(): Long? = awaitGateway().nextScheduledSendAt()

    override suspend fun drainDueSends(budgetMs: Int) = awaitGateway().drainDueSends(budgetMs)

    override suspend fun retryOutboxMessage(opId: String) = awaitGateway().retryOutboxMessage(opId)

    override suspend fun retryOutboxMessages(opIds: List<String>) = awaitGateway().retryOutboxMessages(opIds)

    override suspend fun cancelOutboxMessage(opId: String) = awaitGateway().cancelOutboxMessage(opId)

    override suspend fun editOutboxMessage(
        opId: String,
        attachmentDirectory: String,
    ): Draft = awaitGateway().editOutboxMessage(opId, attachmentDirectory)

    override suspend fun releaseOutboxEdit(opId: String) = awaitGateway().releaseOutboxEdit(opId)

    override suspend fun commitOutboxEditSend(
        opId: String,
        draft: Draft,
    ) = awaitGateway().commitOutboxEditSend(opId, draft)

    override suspend fun commitOutboxEditScheduleSend(
        opId: String,
        draft: Draft,
        scheduledAt: Long,
    ): String = awaitGateway().commitOutboxEditScheduleSend(opId, draft, scheduledAt)

    override suspend fun commitOutboxEditSaveDraft(
        opId: String,
        draft: Draft,
    ) = awaitGateway().commitOutboxEditSaveDraft(opId, draft)

    override suspend fun saveDraft(draft: Draft) = awaitGateway().saveDraft(draft)

    override suspend fun deleteDraft(
        accountId: String,
        emailId: String,
    ) = awaitGateway().deleteDraft(accountId, emailId)

    override fun syncNow(accountId: String?) {
        val gw = getCompletedOrNull()
        if (gw != null) {
            gw.syncNow(accountId)
        } else {
            scope.launch(Dispatchers.IO) { deferred.await().syncNow(accountId) }
        }
    }

    override suspend fun openMailbox(mailboxId: String) = awaitGateway().openMailbox(mailboxId)

    override suspend fun loadOlder(mailboxId: String) = awaitGateway().loadOlder(mailboxId)

    override fun onForeground() {
        val gw = getCompletedOrNull()
        if (gw != null) {
            gw.onForeground()
        } else {
            scope.launch(Dispatchers.IO) { deferred.await().onForeground() }
        }
    }

    override fun onBackground() {
        getCompletedOrNull()?.onBackground()
    }

    override fun setBackgroundWatch(enabled: Boolean) {
        val gw = getCompletedOrNull()
        if (gw != null) {
            gw.setBackgroundWatch(enabled)
        } else {
            scope.launch(Dispatchers.IO) { deferred.await().setBackgroundWatch(enabled) }
        }
    }
}
