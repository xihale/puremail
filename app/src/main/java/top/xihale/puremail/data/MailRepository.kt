package top.xihale.puremail.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.EmailMove
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.EmailTemplate
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.InboxRuleInput
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.core.InstantStreamRule
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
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
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadRelocation
import top.xihale.puremail.core.ThreadReminder
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.core.UnsubscribeOutcome
import top.xihale.puremail.core.resolveInstantStreamRules
import top.xihale.puremail.data.cache.MemoryMailCache
import top.xihale.puremail.data.cache.ThreadPageCacheKey
import top.xihale.puremail.data.diagnostics.DiagnosticCategory
import top.xihale.puremail.data.diagnostics.DiagnosticLevel
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import top.xihale.puremail.push.PushRelayClient
import top.xihale.puremail.push.PushRelayResult
import top.xihale.puremail.ui.components.StreamScopeFormatter
import top.xihale.puremail.util.runSuspendCatching
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.ContinuationInterceptor

/**
 * Explicit startup lifecycle state for [MailRepository.boot].
 */
sealed interface BootState {
    data object Loading : BootState

    data object Ready : BootState

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : BootState
}

/**
 * Payload emitted when an outgoing email is scheduled for future delivery from Compose.
 */
data class ScheduledSendEvent(
    val opId: String,
    val scheduledAtMillis: Long,
)

/**
 * Payload emitted when an outgoing send permanently fails or is interrupted on restart.
 */
data class SendFailureAlert(
    val subject: String? = null,
    val recipient: String? = null,
    val errorMessage: String? = null,
    val failedCount: Int = 1,
)

/**
 * Draft save notification correlated with its initiating foreground request when available.
 */
data class DraftSavedEvent(
    val accountId: String,
    val emailId: String,
    val requestToken: String? = null,
    val isBackground: Boolean = false,
)

/**
 * Reason why deleting a thread from a given mailbox will permanently expunge it
 * rather than moving it to a Trash folder.
 */
enum class PermanentDeleteReason {
    TRASH_OR_JUNK,
    NO_TRASH_MAILBOX,
}

/**
 * Reactive single source of truth over [MailCoreGateway], [SecretStore],
 * [SettingsRepository], and [UndoManager].
 */
class MailRepository(
    val gateway: MailCoreGateway,
    private val secretStore: SecretStore,
    private val settingsRepository: SettingsRepository,
    val undoManager: UndoManager,
    private val scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher? = null,
    private val accountAvatarRepository: AccountAvatarRepository? = null,
    private val onSyncReconcileRequested: (() -> Unit)? = null,
    private val onBeforeUnlock: (() -> Unit)? = null,
    private val pushRelayClient: PushRelayClient = PushRelayClient(),
    private val onEmailsHandled: ((Collection<String>) -> Unit)? = null,
    private val onStreamNotificationsHandled: ((Collection<Int>) -> Unit)? = null,
    private val onSendFailureAlert: ((SendFailureAlert) -> Unit)? = null,
    private val onSendFailuresCleared: (() -> Unit)? = null,
    private val onScheduledSendChanged: ((Long?) -> Unit)? = null,
    private val onReminderChanged: ((Long?) -> Unit)? = null,
    private val onAccountsSynced: ((List<Account>) -> Unit)? = null,
    private val onAccountUpserted: ((Account) -> Unit)? = null,
    private val onAccountRemoved: ((String) -> Unit)? = null,
    private val diagnosticLogStore: DiagnosticLogStore? = null,
    private val localDraftFallbackStore: LocalDraftFallbackStore = InMemoryLocalDraftFallbackStore(),
) {
    internal val applicationScope: CoroutineScope
        get() = scope

    internal val ioDispatcher: CoroutineDispatcher = ioDispatcher ?: resolveDefaultIoDispatcher(scope)

    val memoryCache: MemoryMailCache = MemoryMailCache()

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    val accountAvatars: StateFlow<Map<String, String>> =
        accountAvatarRepository?.avatars ?: MutableStateFlow(emptyMap())

    private val _mailboxes = MutableStateFlow<List<Mailbox>>(emptyList())
    val mailboxes: StateFlow<List<Mailbox>> = _mailboxes.asStateFlow()

    private val _starredCount = MutableStateFlow(0)
    val starredCount: StateFlow<Int> = _starredCount.asStateFlow()

    private val _snoozedCount = MutableStateFlow(0)
    val snoozedCount: StateFlow<Int> = _snoozedCount.asStateFlow()

    private val _mutedCount = MutableStateFlow(0)
    val mutedCount: StateFlow<Int> = _mutedCount.asStateFlow()

    private val _syncStates = MutableStateFlow<Map<String, SyncStatus>>(emptyMap())
    val syncStates: StateFlow<Map<String, SyncStatus>> = _syncStates.asStateFlow()

    private val _authRequiredAccountIds = MutableStateFlow<Set<String>>(emptySet())
    val authRequiredAccountIds: StateFlow<Set<String>> = _authRequiredAccountIds.asStateFlow()

    private val _bootState = MutableStateFlow<BootState>(BootState.Loading)
    val bootState: StateFlow<BootState> = _bootState.asStateFlow()

    private val _isBooted = MutableStateFlow(false)
    val isBooted: StateFlow<Boolean> = _isBooted.asStateFlow()

    /**
     * Emits the set of mailbox IDs affected by each [CoreEvent.MailboxesChanged]
     * (an empty set signals that all mailboxes may have changed).
     */
    private val _mailboxChanges = MutableSharedFlow<Set<String>>(extraBufferCapacity = 64)
    val mailboxChanges: SharedFlow<Set<String>> = _mailboxChanges.asSharedFlow()

    private val _lastError = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val lastError: SharedFlow<String> = _lastError.asSharedFlow()

    private val _newMailEvents = MutableSharedFlow<List<NewMessage>>(extraBufferCapacity = 32)
    val newMailEvents: SharedFlow<List<NewMessage>> = _newMailEvents.asSharedFlow()

    private sealed interface PendingMailboxRefresh {
        data object All : PendingMailboxRefresh

        data class Specific(
            val mailboxIds: Set<String>,
        ) : PendingMailboxRefresh
    }

    private val _outboxMessages = MutableStateFlow<List<OutboxMessage>>(emptyList())
    val outboxMessages: StateFlow<List<OutboxMessage>> = _outboxMessages.asStateFlow()

    private val _templates = MutableStateFlow<List<EmailTemplate>>(emptyList())
    val templates: StateFlow<List<EmailTemplate>> = _templates.asStateFlow()

    private val _inboxRules = MutableStateFlow<List<InboxRule>>(emptyList())
    val inboxRules: StateFlow<List<InboxRule>> = _inboxRules.asStateFlow()

    private val _failedSendCount = MutableStateFlow(0)
    val failedSendCount: StateFlow<Int> = _failedSendCount.asStateFlow()

    private val _sendQueuedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val sendQueuedEvents: SharedFlow<Unit> = _sendQueuedEvents.asSharedFlow()
    private val _scheduledSendEvents = MutableSharedFlow<ScheduledSendEvent>(extraBufferCapacity = 8)
    val scheduledSendEvents: SharedFlow<ScheduledSendEvent> = _scheduledSendEvents.asSharedFlow()
    private val _draftSavedEvents = MutableSharedFlow<DraftSavedEvent>(extraBufferCapacity = 32)
    val draftSavedEvents: SharedFlow<DraftSavedEvent> = _draftSavedEvents.asSharedFlow()

    val localFallbackDrafts: StateFlow<List<LocalFallbackDraft>> = localDraftFallbackStore.drafts

    private enum class DraftSaveOrigin {
        FOREGROUND,
        BACKGROUND_DRAIN,
    }

    private data class PendingDraftSave(
        val accountId: String,
        val origin: DraftSaveOrigin,
        val requestToken: String?,
    )

    private val bootMutex = Mutex()
    private val drainLocalDraftsMutex = Mutex()
    private val draftSaveMutex = Mutex()
    private val pendingDraftSavesLock = Any()
    private val pendingDraftSaves = ArrayDeque<PendingDraftSave>()
    private var eventJob: Job? = null
    private var burstSettingsJob: Job? = null
    private var mailboxRefreshJob: Job? = null
    private val mailboxRefreshLock = Any()
    private var pendingMailboxRefresh: PendingMailboxRefresh? = null
    private val mailboxRefreshSignals = Channel<Unit>(Channel.CONFLATED)
    private val mailboxStateLock = Any()
    private var mailboxGeneration: Long = 0L

    @Volatile
    private var unlockJob: Job? = null

    private suspend fun awaitSecretsUnlocked() {
        unlockJob?.join()
    }

    /**
     * Loads accounts and mailboxes, and optionally pre-fetches the initial inbox page & avatars
     * when [prefetchUi] is true so the first UI frame renders immediately without waiting for
     * Android Keystore Binder IPC. Background workers/services should pass `prefetchUi = false`
     * to avoid unnecessary thread/avatar work.
     */
    suspend fun boot(prefetchUi: Boolean = true) {
        if (_bootState.value is BootState.Ready) return
        bootMutex.withLock {
            if (_isBooted.value) return
            _bootState.value = BootState.Loading
            try {
                withContext(ioDispatcher) {
                    if (mailboxRefreshJob == null) {
                        mailboxRefreshJob =
                            scope.launch(ioDispatcher) {
                                runMailboxRefreshLoop()
                            }
                    }
                    if (eventJob?.isActive != true) {
                        eventJob =
                            scope.launch(ioDispatcher) {
                                gateway.events.collect { event -> handleCoreEvent(event) }
                            }
                    }
                    if (burstSettingsJob?.isActive != true) {
                        burstSettingsJob =
                            scope.launch(ioDispatcher) {
                                settingsRepository.settings
                                    .map { it.unbundledStreams to it.streamCadences }
                                    .distinctUntilChanged()
                                    .drop(1)
                                    .collect {
                                        memoryCache.invalidateInboxPages()
                                    }
                            }
                    }
                    val ordered =
                        coroutineScope {
                            // Overlap DataStore settings read with native core initialization and SQLite reads.
                            val settingsDeferred =
                                async {
                                    settingsRepository.isLoaded.first { it }
                                    settingsRepository.settings.value
                                }
                            val accountsDeferred = async { gateway.listAccounts() }
                            val bootGeneration = synchronized(mailboxStateLock) { ++mailboxGeneration }
                            val mailboxesDeferred = async { gateway.listMailboxes(null) }
                            val outboxDeferred =
                                async {
                                    runSuspendCatching { gateway.listOutbox(null) }.getOrDefault(emptyList())
                                }
                            val starredDeferred =
                                async {
                                    runSuspendCatching { gateway.starredThreadCount() }.getOrDefault(0)
                                }
                            val snoozedDeferred =
                                async {
                                    runSuspendCatching { gateway.pendingReminderCount() }.getOrDefault(0)
                                }
                            val mutedDeferred =
                                async {
                                    runSuspendCatching { gateway.mutedThreadCount() }.getOrDefault(0)
                                }
                            val localDraftsDeferred =
                                async {
                                    runSuspendCatching { localDraftFallbackStore.load() }
                                }
                            val streamRulesDeferred =
                                async {
                                    runSuspendCatching { gateway.listStreamRules(accountId = null) }
                                }

                            val currentSettings = settingsDeferred.await()
                            val loadedStreamRules = streamRulesDeferred.await().getOrNull()
                            if (loadedStreamRules != null) {
                                _streamRules.value = loadedStreamRules
                                migrateLegacyStreamCadencesIfNeeded(
                                    existingRules = loadedStreamRules,
                                    legacyCadences = currentSettings.streamCadences,
                                )
                            }
                            val loadedAccounts = accountsDeferred.await()
                            val orderedAccounts = applyAccountOrder(loadedAccounts, currentSettings.accountOrder)
                            _accounts.value = orderedAccounts

                            if (prefetchUi && orderedAccounts.isNotEmpty()) {
                                // Cached avatars stream in reactively and must not delay the first inbox frame.
                                scope.launch(ioDispatcher) {
                                    accountAvatarRepository?.loadCached(orderedAccounts)
                                }
                            }

                            val initialPageDeferred =
                                if (prefetchUi && orderedAccounts.isNotEmpty()) {
                                    async {
                                        val sortOrder = currentSettings.inboxSortOrder.toThreadSortOrder()
                                        val filter =
                                            if (currentSettings.filterEnabled) {
                                                currentSettings.filterCriteria.toThreadFilter(sortOrder = sortOrder)
                                            } else {
                                                ThreadFilter(sortOrder = sortOrder)
                                            }
                                        val category = if (currentSettings.categoriesEnabled) Category.PRIMARY else null
                                        val burstConfig = burstBundleConfigFrom(currentSettings)
                                        val groupByThread = currentSettings.conversationView
                                        runSuspendCatching {
                                            val page =
                                                gateway.listInboxItems(
                                                    scope = ThreadScope.Unified,
                                                    filter = filter,
                                                    category = category,
                                                    cursor = null,
                                                    limit = INITIAL_PREFETCH_LIMIT,
                                                    config = burstConfig,
                                                    groupByThread = groupByThread,
                                                )
                                            Pair(
                                                ThreadPageCacheKey(
                                                    scope = ThreadScope.Unified,
                                                    filter = filter,
                                                    category = category,
                                                    burstConfigFingerprint = burstConfig.cacheFingerprint(),
                                                    groupByThread = groupByThread,
                                                ),
                                                page,
                                            )
                                        }.getOrNull()
                                    }
                                } else {
                                    null
                                }

                            val loadedMailboxes = mailboxesDeferred.await()
                            updateMailboxesIfCurrent(bootGeneration, loadedMailboxes)
                            updateOutboxSnapshot(outboxDeferred.await())
                            _starredCount.value = starredDeferred.await()
                            _snoozedCount.value = snoozedDeferred.await()
                            _mutedCount.value = mutedDeferred.await()
                            syncAliasesToCore(orderedAccounts, currentSettings.identities)
                            scope.launch(ioDispatcher) {
                                settingsRepository.settings
                                    .map { it.identities }
                                    .distinctUntilChanged()
                                    .collect { identities ->
                                        syncAliasesToCore(_accounts.value, identities)
                                    }
                            }
                            localDraftsDeferred.await()
                            val prefetched = initialPageDeferred?.await()
                            if (prefetched != null) {
                                val (cacheKey, page) = prefetched
                                memoryCache.putInboxListPage(cacheKey, page)
                            }
                            orderedAccounts
                        }

                    if (ordered.isNotEmpty()) {
                        unlockJob =
                            scope.launch(ioDispatcher) {
                                onBeforeUnlock?.invoke()
                                unlockAllAccounts(ordered)
                                if (prefetchUi) {
                                    accountAvatarRepository?.refreshInBackground(ordered)
                                }
                            }
                    } else {
                        scope.launch(ioDispatcher) {
                            onBeforeUnlock?.invoke()
                        }
                    }

                    _isBooted.value = true
                    _bootState.value = BootState.Ready
                    notifyReminderAlarm()
                    diagnosticLogStore?.record(
                        category = DiagnosticCategory.APP,
                        level = DiagnosticLevel.DEBUG,
                        message = "Mail core booted (${ordered.size} accounts)",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _isBooted.value = false
                _bootState.value =
                    BootState.Failed(
                        message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
                        cause = e,
                    )
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.APP,
                    level = DiagnosticLevel.ERROR,
                    message = "Mail core boot failed: ${e.message ?: e.javaClass.simpleName}",
                )
                throw e
            }
        }
    }

    suspend fun refreshAccountsAndMailboxes(unlockSecrets: Boolean = false) =
        withContext(ioDispatcher) {
            val loadedAccounts = gateway.listAccounts()
            val ordered = applyAccountOrder(loadedAccounts, settingsRepository.settings.value.accountOrder)
            _accounts.value = ordered
            runCatching { onAccountsSynced?.invoke(ordered) }

            if (unlockSecrets) {
                unlockAllAccounts(ordered)
            }

            val refreshGeneration = synchronized(mailboxStateLock) { ++mailboxGeneration }
            val loadedMailboxes = gateway.listMailboxes(null)
            updateMailboxesIfCurrent(refreshGeneration, loadedMailboxes)
            accountAvatarRepository?.refreshInBackground(ordered)
            if (localDraftFallbackStore.drafts.value.isNotEmpty()) {
                runSuspendCatching { drainLocalFallbackDrafts() }
            }
        }

    private fun unlockAllAccounts(accounts: List<Account>) {
        val missingAuth = mutableSetOf<String>()
        for (account in accounts) {
            val secret = secretStore.getAccountSecret(account.id)
            if (secret != null) {
                gateway.unlockAccount(account.id, secret)
            } else {
                missingAuth.add(account.id)
            }
            val smtpSecret = secretStore.getSmtpSecret(account.id)
            if (smtpSecret != null) {
                gateway.unlockSmtp(account.id, smtpSecret)
            }
        }
        _authRequiredAccountIds.update { it + missingAuth }
    }

    private suspend fun handleCoreEvent(event: CoreEvent) {
        when (event) {
            is CoreEvent.AccountsChanged -> {
                memoryCache.clearAll()
                refreshAccountsAndMailboxes(unlockSecrets = false)
                refreshOutbox()
                refreshSnoozedCount()
                _mailboxChanges.tryEmit(emptySet())
            }

            is CoreEvent.MailboxesChanged -> {
                enqueueMailboxRefresh(event.mailboxIds)
            }

            is CoreEvent.SyncState -> {
                val status = event.status
                val accountIndex = accountIndexFor(event.accountId)
                when (status) {
                    is SyncStatus.Failed -> {
                        Log.w(
                            TAG,
                            "Sync failed for account=${event.accountId} kind=${status.kind}: ${status.message}",
                        )
                        val category =
                            when (status.kind) {
                                SyncErrorKind.NETWORK -> DiagnosticCategory.NETWORK
                                SyncErrorKind.AUTH -> DiagnosticCategory.AUTH
                                SyncErrorKind.SERVER -> DiagnosticCategory.SYNC
                            }
                        diagnosticLogStore?.record(
                            category = category,
                            level = DiagnosticLevel.ERROR,
                            message = "Sync failed (${status.kind.name}): ${status.message}",
                            accountIndex = accountIndex,
                        )
                    }

                    is SyncStatus.Offline -> {
                        diagnosticLogStore?.record(
                            category = DiagnosticCategory.NETWORK,
                            level = DiagnosticLevel.WARN,
                            message = "Sync offline",
                            accountIndex = accountIndex,
                        )
                    }

                    is SyncStatus.Syncing -> {
                        diagnosticLogStore?.record(
                            category = DiagnosticCategory.SYNC,
                            level = DiagnosticLevel.DEBUG,
                            message = "Sync started",
                            accountIndex = accountIndex,
                        )
                    }

                    is SyncStatus.Idle -> {
                        diagnosticLogStore?.record(
                            category = DiagnosticCategory.SYNC,
                            level = DiagnosticLevel.DEBUG,
                            message = "Sync completed",
                            accountIndex = accountIndex,
                        )
                    }
                }
                _syncStates.update { current ->
                    if (current[event.accountId] == status) {
                        current
                    } else {
                        current + (event.accountId to status)
                    }
                }
            }

            is CoreEvent.AuthRequired -> {
                Log.w(TAG, "Auth required for account=${event.accountId}")
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.AUTH,
                    level = DiagnosticLevel.WARN,
                    message = "Authentication required",
                    accountIndex = accountIndexFor(event.accountId),
                )
                _authRequiredAccountIds.update { current ->
                    if (event.accountId in current) current else current + event.accountId
                }
            }

            is CoreEvent.SecretChanged -> {
                withContext(ioDispatcher) {
                    secretStore.putAccountSecret(event.accountId, event.secret)
                }
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.AUTH,
                    level = DiagnosticLevel.DEBUG,
                    message = "Account credentials updated",
                    accountIndex = accountIndexFor(event.accountId),
                )
                _authRequiredAccountIds.update { current ->
                    if (event.accountId !in current) current else current - event.accountId
                }
            }

            is CoreEvent.OpFailed -> {
                Log.w(TAG, "OpFailed: ${event.message}")
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.SYNC,
                    level = DiagnosticLevel.ERROR,
                    message = "Operation failed: ${event.message}",
                    accountIndex = accountIndexFor(event.accountId),
                )
                _lastError.tryEmit(event.message)
            }

            is CoreEvent.OutboxChanged -> {
                val updatedOutbox =
                    withContext(ioDispatcher) {
                        runSuspendCatching { gateway.listOutbox(null) }.getOrDefault(_outboxMessages.value)
                    }
                updateOutboxSnapshot(updatedOutbox)
                if (event.failedOpId != null) {
                    diagnosticLogStore?.record(
                        category = DiagnosticCategory.SYNC,
                        level = DiagnosticLevel.ERROR,
                        message = "Outgoing send failed: ${event.errorMessage ?: "unknown error"}",
                        accountIndex = event.accountId?.let(::accountIndexFor),
                    )
                    val count = maxOf(event.failedCount, _failedSendCount.value, 1)
                    onSendFailureAlert?.invoke(
                        SendFailureAlert(
                            subject = event.failedSubject,
                            recipient = event.failedRecipient,
                            errorMessage = event.errorMessage,
                            failedCount = count,
                        ),
                    )
                } else if (_failedSendCount.value == 0) {
                    onSendFailuresCleared?.invoke()
                }
            }

            is CoreEvent.NewMail -> {
                val messages =
                    withContext(ioDispatcher) {
                        runSuspendCatching { gateway.takeNewMail(event.accountId) }.getOrDefault(emptyList())
                    }
                if (messages.isNotEmpty()) {
                    _newMailEvents.tryEmit(messages)
                }
            }

            is CoreEvent.DraftSaved -> {
                val pending = consumePendingDraftSave(event.accountId)
                _draftSavedEvents.tryEmit(
                    DraftSavedEvent(
                        accountId = event.accountId,
                        emailId = event.emailId,
                        requestToken = if (pending?.origin == DraftSaveOrigin.FOREGROUND) pending.requestToken else null,
                        isBackground = pending?.origin == DraftSaveOrigin.BACKGROUND_DRAIN,
                    ),
                )
            }
        }
    }

    private fun enqueueMailboxRefresh(mailboxIds: List<String>) {
        synchronized(mailboxRefreshLock) {
            pendingMailboxRefresh =
                if (mailboxIds.isEmpty()) {
                    PendingMailboxRefresh.All
                } else {
                    when (val current = pendingMailboxRefresh) {
                        null -> {
                            PendingMailboxRefresh.Specific(mailboxIds.toSet())
                        }

                        PendingMailboxRefresh.All -> {
                            PendingMailboxRefresh.All
                        }

                        is PendingMailboxRefresh.Specific -> {
                            PendingMailboxRefresh.Specific(current.mailboxIds + mailboxIds)
                        }
                    }
                }
        }
        mailboxRefreshSignals.trySend(Unit)
    }

    private fun takePendingMailboxRefresh(): PendingMailboxRefresh? =
        synchronized(mailboxRefreshLock) {
            val pending = pendingMailboxRefresh
            pendingMailboxRefresh = null
            pending
        }

    private suspend fun runMailboxRefreshLoop() {
        while (true) {
            mailboxRefreshSignals.receive()
            while (true) {
                val pending = takePendingMailboxRefresh() ?: break
                processMailboxRefresh(pending)
            }
        }
    }

    private suspend fun processMailboxRefresh(pending: PendingMailboxRefresh) {
        val startGeneration = synchronized(mailboxStateLock) { mailboxGeneration }
        val effectiveMailboxes =
            coroutineScope {
                val mailboxesDeferred = async { runSuspendCatching { gateway.listMailboxes(null) } }
                val starredDeferred = async { runSuspendCatching { gateway.starredThreadCount() } }
                val snoozedDeferred = async { runSuspendCatching { gateway.pendingReminderCount() } }
                val mutedDeferred = async { runSuspendCatching { gateway.mutedThreadCount() } }

                val updatedMailboxes =
                    mailboxesDeferred
                        .await()
                        .onFailure { err ->
                            Log.w(TAG, "Failed to refresh mailboxes: ${err.message}")
                        }.getOrNull()
                if (updatedMailboxes == null) {
                    starredDeferred.cancel()
                    snoozedDeferred.cancel()
                    mutedDeferred.cancel()
                    return@coroutineScope null
                }

                val resolvedMailboxes = updateMailboxesIfCurrent(startGeneration, updatedMailboxes)
                _starredCount.value = starredDeferred.await().getOrDefault(_starredCount.value)
                _snoozedCount.value = snoozedDeferred.await().getOrDefault(_snoozedCount.value)
                _mutedCount.value = mutedDeferred.await().getOrDefault(_mutedCount.value)
                resolvedMailboxes
            } ?: return

        val inboxIds =
            effectiveMailboxes
                .asSequence()
                .filter { it.role == MailboxRole.INBOX }
                .mapTo(HashSet()) { it.id }
        val changedIds =
            when (pending) {
                PendingMailboxRefresh.All -> emptySet()
                is PendingMailboxRefresh.Specific -> pending.mailboxIds
            }
        memoryCache.invalidateThreadPages(changedIds, inboxIds)
        _mailboxChanges.tryEmit(changedIds)
        scope.launch(ioDispatcher) { notifyReminderAlarm() }
        if (localDraftFallbackStore.drafts.value.isNotEmpty() &&
            effectiveMailboxes.any { it.role == MailboxRole.DRAFTS }
        ) {
            runSuspendCatching { drainLocalFallbackDrafts() }
        }
    }

    private fun updateMailboxesIfCurrent(
        expectedGeneration: Long,
        loadedMailboxes: List<Mailbox>,
    ): List<Mailbox> =
        synchronized(mailboxStateLock) {
            if (mailboxGeneration == expectedGeneration && loadedMailboxes != _mailboxes.value) {
                _mailboxes.value = loadedMailboxes
            }
            _mailboxes.value
        }

    private fun applyAccountOrder(
        accounts: List<Account>,
        order: List<String>,
    ): List<Account> {
        if (order.isEmpty()) return accounts
        val indexById = order.withIndex().associate { it.value to it.index }
        return accounts.sortedWith(compareBy { indexById[it.id] ?: Int.MAX_VALUE })
    }

    // --- Account & Auth Operations ---

    suspend fun discover(email: String): ServerConfig = withContext(ioDispatcher) { gateway.discover(email) }

    suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String? = null,
        refreshAfter: Boolean = true,
        syncPushRelay: Boolean = true,
    ): Account =
        withContext(ioDispatcher) {
            val account = gateway.addAccount(config, secret, smtpSecret)
            secretStore.putAccountSecret(account.id, secret)
            if (!smtpSecret.isNullOrEmpty()) {
                secretStore.putSmtpSecret(account.id, smtpSecret)
            }
            _authRequiredAccountIds.update { it - account.id }
            if (refreshAfter) {
                refreshAccountsAndMailboxes()
            } else {
                runCatching { onAccountUpserted?.invoke(account) }
            }
            if (syncPushRelay) {
                scheduleAutoSyncNewAccountsToPushRelay(listOf(account))
            }
            account
        }

    internal fun scheduleAutoSyncNewAccountsToPushRelay(accounts: List<Account>) {
        if (accounts.isEmpty()) return
        scope.launch(ioDispatcher) {
            autoSyncNewAccountsToPushRelay(accounts)
        }
    }

    internal suspend fun autoSyncNewAccountToPushRelay(account: Account) {
        autoSyncNewAccountsToPushRelay(listOf(account))
    }

    internal suspend fun autoSyncNewAccountsToPushRelay(accounts: List<Account>) {
        val passwordAccounts = accounts.filter { it.authentication == Authentication.PASSWORD }
        if (passwordAccounts.isEmpty()) return
        val currentSettings = settingsRepository.settings.value
        if (!currentSettings.pushRelayEnabled || !currentSettings.pushRelayAutoSyncNewAccounts) return
        val relayUrl = PushRelayClient.validateServerUrl(currentSettings.pushRelayUrl) ?: return

        val newIds = passwordAccounts.map { it.id }.toSet()
        settingsRepository.update { current ->
            current.copy(pushRelayAccountIds = current.pushRelayAccountIds + newIds)
        }
        val updatedOptInIds = settingsRepository.settings.value.pushRelayAccountIds + newIds
        val currentAccounts =
            _accounts.value.ifEmpty {
                withContext(ioDispatcher) { gateway.listAccounts() }
            }
        val payloads =
            PushRelayClient.buildAccountPayloads(
                accounts = currentAccounts,
                secretStore = secretStore,
                optedInAccountIds = updatedOptInIds,
            )
        if (payloads.isEmpty()) return

        val token = secretStore.getAsync(SecretStore.PUSH_RELAY_TOKEN_KEY).orEmpty().trim()
        val result = pushRelayClient.syncAccounts(relayUrl, token, payloads)
        if (result is PushRelayResult.Failure) {
            Log.w(
                TAG,
                "Failed to auto-sync new accounts ${newIds.joinToString()} to push relay " +
                    "(reason=${result.reason}, status=${result.statusCode}, detail=${result.detail})",
            )
        }
    }

    suspend fun beginSignIn(
        provider: Authentication,
        loginHint: String? = null,
    ): SignInRequest = withContext(ioDispatcher) { gateway.beginSignIn(provider, loginHint) }

    suspend fun probeOAuth(
        email: String,
        imap: ServerEndpoint,
    ): String? = withContext(ioDispatcher) { gateway.probeOAuth(email, imap) }

    suspend fun testConnection(
        email: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ): ConnectionTestResult = withContext(ioDispatcher) { gateway.testConnection(email, servers, secret, smtpSecret) }

    suspend fun testExistingAccountConnection(
        accountId: String,
        email: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
        useSeparateSmtpCredentials: Boolean = servers.smtpUsername != null || !smtpSecret.isNullOrEmpty(),
    ): ConnectionTestResult =
        withContext(ioDispatcher) {
            val resolvedSecret = secret?.takeIf { it.isNotEmpty() } ?: secretStore.getAccountSecret(accountId)
            val resolvedSmtpSecret =
                if (useSeparateSmtpCredentials) {
                    smtpSecret?.takeIf { it.isNotEmpty() } ?: secretStore.getSmtpSecret(accountId)
                } else {
                    null
                }
            gateway.testConnection(email, servers, resolvedSecret, resolvedSmtpSecret)
        }

    suspend fun beginServerSignIn(
        email: String,
        servers: ServerConfig,
    ): SignInRequest = withContext(ioDispatcher) { gateway.beginServerSignIn(email, servers) }

    suspend fun beginAccountSignIn(accountId: String): SignInRequest = withContext(ioDispatcher) { gateway.beginAccountSignIn(accountId) }

    suspend fun addOAuthAccount(
        callbackUrl: String,
        displayName: String,
    ): Account =
        withContext(ioDispatcher) {
            val account = gateway.addOAuthAccount(callbackUrl, displayName)
            _authRequiredAccountIds.update { it - account.id }
            refreshAccountsAndMailboxes()
            account
        }

    suspend fun reauthorize(
        accountId: String,
        callbackUrl: String,
    ) = withContext(ioDispatcher) {
        gateway.reauthorize(accountId, callbackUrl)
        _authRequiredAccountIds.update { it - accountId }
        _accounts.value.firstOrNull { it.id == accountId }?.let { account ->
            accountAvatarRepository?.refreshInBackground(listOf(account), force = true)
        }
    }

    suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
        refreshAfter: Boolean = true,
    ) = withContext(ioDispatcher) {
        gateway.updateServers(accountId, servers, secret, smtpSecret)
        if (secret != null) {
            secretStore.putAccountSecret(accountId, secret)
            _authRequiredAccountIds.update { it - accountId }
        }
        if (smtpSecret != null) {
            secretStore.putSmtpSecret(accountId, smtpSecret)
        }
        if (refreshAfter) {
            refreshAccountsAndMailboxes()
        }
    }

    suspend fun renameAccount(
        accountId: String,
        displayName: String,
        refreshAfter: Boolean = true,
    ) = withContext(ioDispatcher) {
        gateway.renameAccount(accountId, displayName)
        if (refreshAfter) {
            refreshAccountsAndMailboxes()
        } else {
            _accounts.value
                .firstOrNull { it.id == accountId }
                ?.copy(displayName = displayName)
                ?.let { updated ->
                    runCatching { onAccountUpserted?.invoke(updated) }
                }
        }
    }

    suspend fun setAccountColor(
        accountId: String,
        color: Long,
        refreshAfter: Boolean = true,
    ) = withContext(ioDispatcher) {
        gateway.setAccountColor(accountId, color)
        if (refreshAfter) {
            refreshAccountsAndMailboxes()
        }
    }

    suspend fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    ) = withContext(ioDispatcher) {
        gateway.setAccountSyncWindow(accountId, syncWindowDays)
        refreshAccountsAndMailboxes()
    }

    suspend fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ): Mailbox =
        withContext(ioDispatcher) {
            val updated = gateway.setMailboxSyncPreferences(mailboxId, syncInBackground, notifyNewMail)
            refreshAccountsAndMailboxes()
            updated
        }

    suspend fun removeAccount(accountId: String) =
        withContext(ioDispatcher) {
            gateway.removeAccount(accountId)
            secretStore.deleteAccountSecrets(accountId)
            accountAvatarRepository?.removeAccount(accountId)
            runCatching { onAccountRemoved?.invoke(accountId) }
            memoryCache.clearAll()
            _authRequiredAccountIds.update { it - accountId }
            _syncStates.update { it - accountId }
            refreshAccountsAndMailboxes()
        }

    // --- Mailbox & Thread Queries ---

    fun getCachedInboxListPage(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        burstConfig: BurstBundleConfig = defaultBurstBundleConfig(),
        groupByThread: Boolean = true,
    ): InboxListPage? =
        memoryCache.getInboxListPage(
            ThreadPageCacheKey(
                scope = scope,
                filter = filter,
                category = category,
                burstConfigFingerprint = burstConfig.cacheFingerprint(),
                groupByThread = groupByThread,
            ),
        )

    suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        cursor: String? = null,
        limit: Int = 50,
        groupByThread: Boolean = true,
    ): ThreadPage =
        withContext(ioDispatcher) {
            gateway.listThreads(scope, filter, category, cursor, limit, groupByThread)
        }

    suspend fun listPinnedThreads(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        groupByThread: Boolean = true,
    ): List<ThreadSummary> =
        withContext(ioDispatcher) {
            gateway.listPinnedThreads(scope, filter, category, groupByThread)
        }

    suspend fun unreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
    ): Set<Category> =
        withContext(ioDispatcher) {
            gateway.unreadCategories(scope, filter).toSet()
        }

    suspend fun listInboxItems(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        cursor: String? = null,
        limit: Int = 50,
        burstConfig: BurstBundleConfig = defaultBurstBundleConfig(),
        groupByThread: Boolean = true,
    ): InboxListPage =
        withContext(ioDispatcher) {
            val page =
                gateway.listInboxItems(
                    scope = scope,
                    filter = filter,
                    category = category,
                    cursor = cursor,
                    limit = limit,
                    config = burstConfig,
                    groupByThread = groupByThread,
                )
            if (cursor == null && limit >= 20) {
                memoryCache.putInboxListPage(
                    ThreadPageCacheKey(
                        scope = scope,
                        filter = filter,
                        category = category,
                        burstConfigFingerprint = burstConfig.cacheFingerprint(),
                        groupByThread = groupByThread,
                    ),
                    page,
                )
            }
            page
        }

    fun defaultBurstBundleConfig(accountId: String? = null): BurstBundleConfig = burstBundleConfigFrom(settingsRepository.settings.value, accountId)

    private fun burstBundleConfigFrom(
        settings: UserSettings,
        accountId: String? = null,
    ): BurstBundleConfig {
        val instantRules = instantStreamRulesFrom(_streamRules.value, accountId)
        return BurstBundleConfig(
            unbundledBundleIds = settings.activeUnbundledStreamKeys(settingsRepository.nowMs()),
            instantStreamRules = instantRules,
        )
    }

    suspend fun getBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category? = null,
        burstConfig: BurstBundleConfig = defaultBurstBundleConfig(accountId),
    ): InboxListItem.BurstBundle? =
        withContext(ioDispatcher) {
            gateway.getBurstBundle(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                bundleId = bundleId,
                category = category,
                config = burstConfig,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category? = null,
        memberThreadIds: List<String> = emptyList(),
        fallbackStreamLabel: String = "",
        fallbackWindowStart: Double = 0.0,
        fallbackWindowEnd: Double = 0.0,
    ): Flow<InboxListItem.BurstBundle?> {
        val targetThreadIds =
            memberThreadIds
                .asSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toSet()
        if (bundleId.startsWith(NOTIFICATION_DIGEST_BUNDLE_PREFIX) || targetThreadIds.isNotEmpty()) {
            if (targetThreadIds.isEmpty()) return flowOf(null)
            val trackedMailboxIds = ConcurrentHashMap.newKeySet<String>()
            if (mailboxId.isNotBlank()) {
                trackedMailboxIds.add(mailboxId)
            }
            return mailboxChanges
                .filter { changed ->
                    changed.isEmpty() ||
                        mailboxId.isBlank() ||
                        mailboxId in changed ||
                        changed.any { it in trackedMailboxIds }
                }.map { Unit }
                .onStart { emit(Unit) }
                .mapLatest {
                    val threads =
                        hydrateDigestMemberThreads(
                            accountId = accountId,
                            mailboxId = mailboxId,
                            memberThreadIds = targetThreadIds,
                        )
                    if (threads.isEmpty()) {
                        null
                    } else {
                        trackedMailboxIds.addAll(threads.map { it.mailboxId })
                        val liveWindowStart = threads.minOfOrNull { it.lastReceivedAt }?.takeIf { it > 0.0 }
                        val liveWindowEnd = threads.maxOfOrNull { it.lastReceivedAt }?.takeIf { it > 0.0 }
                        val rollup =
                            threads
                                .mapNotNull {
                                    it.latest.subject
                                        ?.trim()
                                        ?.takeIf(String::isNotEmpty)
                                }.take(2)
                                .joinToString(" · ")
                        InboxListItem.BurstBundle(
                            bundleId = bundleId,
                            streamKey = streamKey,
                            streamLabel = fallbackStreamLabel.ifBlank { streamKey },
                            accountId = accountId.ifBlank { threads.first().accountId },
                            mailboxId = mailboxId.ifBlank { threads.first().mailboxId },
                            windowStart = liveWindowStart ?: fallbackWindowStart,
                            windowEnd = liveWindowEnd ?: fallbackWindowEnd,
                            unreadCount = threads.count { it.unreadCount > 0 },
                            totalCount = threads.size,
                            summaryRollup = rollup,
                            threads = threads,
                        )
                    }
                }.flowOn(ioDispatcher)
        }

        val mailboxTriggers =
            mailboxChanges
                .filter { changed -> changed.isEmpty() || mailboxId in changed }
                .map { Unit }
                .onStart { emit(Unit) }
        val configFlow =
            combine(settingsRepository.settings, _streamRules) { settings, _ ->
                burstBundleConfigFrom(settings, accountId)
            }.distinctUntilChanged()
        return combine(mailboxTriggers, configFlow) { _, config -> config }
            .mapLatest { config ->
                gateway.getBurstBundle(
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                    bundleId = bundleId,
                    category = category,
                    config = config,
                )
            }.flowOn(ioDispatcher)
    }

    internal suspend fun hydrateDigestMemberThreads(
        accountId: String,
        mailboxId: String,
        memberThreadIds: Set<String>,
    ): List<ThreadSummary> =
        withContext(ioDispatcher) {
            if (memberThreadIds.isEmpty()) return@withContext emptyList()
            gateway
                .threadSummariesByIds(
                    threadIds = memberThreadIds.toList(),
                    accountId = accountId.takeIf { it.isNotBlank() },
                    preferredMailboxId = mailboxId.takeIf { it.isNotBlank() },
                ).sortedByDescending { it.lastReceivedAt }
        }

    suspend fun threadEmails(
        threadId: String,
        contextMailboxId: String? = null,
    ): List<EmailSummary> = withContext(ioDispatcher) { gateway.threadEmails(threadId, contextMailboxId) }

    fun cachedThreadCategory(
        mailboxId: String,
        threadId: String,
    ): Category? = memoryCache.findThreadCategory(mailboxId, threadId)

    suspend fun threadCategoryOrNull(
        mailboxId: String,
        threadId: String,
    ): Category? {
        memoryCache.findThreadCategory(mailboxId, threadId)?.let { return it }
        return withContext(ioDispatcher) {
            runSuspendCatching {
                gateway.threadCategory(mailboxId, threadId)
            }.getOrNull()
        }
    }

    suspend fun threadCategory(
        mailboxId: String,
        threadId: String,
        fallbackStreamKey: String? = null,
    ): Category =
        threadCategoryOrNull(mailboxId, threadId)
            ?: StreamScopeFormatter.parseCategoryFromStreamKey(fallbackStreamKey)
            ?: Category.PRIMARY

    fun cachedBody(emailId: String): RenderedBody? = memoryCache.getBody(emailId)

    suspend fun body(emailId: String): RenderedBody {
        memoryCache.getBody(emailId)?.let { return it }
        return withContext(ioDispatcher) {
            val loaded =
                runSuspendCatching { gateway.body(emailId) }
                    .onFailure { err ->
                        Log.w(TAG, "Failed to fetch body for emailId=$emailId: ${err.message}")
                    }.getOrThrow()
            memoryCache.putBody(emailId, loaded)
            loaded
        }
    }

    /**
     * Silently prefetches bodies for a bounded batch of email IDs into SQLite and L1 memory cache.
     * Uses low concurrency so it never starves foreground UI queries.
     */
    suspend fun prefetchBodies(
        emailIds: List<String>,
        maxConcurrent: Int = 1,
    ) = withContext(ioDispatcher) {
        val targets =
            emailIds
                .asSequence()
                .distinct()
                .filter { memoryCache.getBody(it) == null }
                .take(MAX_PREFETCH_BATCH)
                .toList()
        if (targets.isEmpty()) return@withContext
        val gate = Semaphore(maxConcurrent.coerceAtLeast(1))
        coroutineScope {
            targets.forEach { emailId ->
                launch {
                    gate.withPermit {
                        runSuspendCatching {
                            val loaded = gateway.body(emailId)
                            memoryCache.putBody(emailId, loaded)
                        }
                    }
                }
            }
        }
    }

    // --- Cache Management ---

    suspend fun bodyCacheStats(): BodyCacheStats =
        withContext(ioDispatcher) {
            gateway.bodyCacheStats()
        }

    suspend fun evictBodies(
        maxBytes: Long? = null,
        maxAgeDays: Int? = null,
        preserveFlaggedAndUnread: Boolean = true,
    ): Long =
        withContext(ioDispatcher) {
            gateway.evictBodies(maxBytes, maxAgeDays, preserveFlaggedAndUnread)
        }

    suspend fun clearAllBodies(): Long =
        withContext(ioDispatcher) {
            memoryCache.clearBodies()
            gateway.clearAllBodies()
        }

    suspend fun compactDatabase(): Long =
        withContext(ioDispatcher) {
            gateway.compactDatabase()
        }

    suspend fun search(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): List<SearchHit> = withContext(ioDispatcher) { gateway.search(query, limit, mailboxIds) }

    suspend fun searchRemote(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): RemoteSearchResult = withContext(ioDispatcher) { gateway.searchRemote(query, limit, mailboxIds) }

    suspend fun suggestAddresses(
        query: String,
        limit: Int = 10,
    ): List<Address> = withContext(ioDispatcher) { gateway.suggestAddresses(query, limit) }

    // --- Reversible Mutations & Undo ---

    private suspend fun notifyEmailsHandled(emailIds: Collection<String>) {
        if (emailIds.isEmpty()) return
        val uniqueIds = emailIds.distinct()
        onEmailsHandled?.let { callback ->
            runCatching { callback(uniqueIds) }
        }
        val staleStreamIds =
            runSuspendCatching {
                gateway.resolveStaleStreamSummaryIds(uniqueIds)
            }.getOrDefault(emptyList())
        if (staleStreamIds.isNotEmpty()) {
            onStreamNotificationsHandled?.let { callback ->
                runCatching { callback(staleStreamIds) }
            }
        }
    }

    fun permanentDeleteReason(
        mailboxId: String,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): PermanentDeleteReason? {
        val source = mailboxesSnapshot.firstOrNull { it.id == mailboxId } ?: return null
        if (source.role == MailboxRole.TRASH || source.role == MailboxRole.JUNK) {
            return PermanentDeleteReason.TRASH_OR_JUNK
        }
        val hasTrash = mailboxesSnapshot.any { it.accountId == source.accountId && it.role == MailboxRole.TRASH }
        return if (hasTrash) null else PermanentDeleteReason.NO_TRASH_MAILBOX
    }

    fun permanentDeleteReasonForMailboxes(
        mailboxIds: Collection<String>,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): PermanentDeleteReason? {
        var foundTrashOrJunk = false
        for (mailboxId in mailboxIds) {
            when (permanentDeleteReason(mailboxId, mailboxesSnapshot)) {
                PermanentDeleteReason.NO_TRASH_MAILBOX -> return PermanentDeleteReason.NO_TRASH_MAILBOX
                PermanentDeleteReason.TRASH_OR_JUNK -> foundTrashOrJunk = true
                null -> Unit
            }
        }
        return if (foundTrashOrJunk) PermanentDeleteReason.TRASH_OR_JUNK else null
    }

    fun willDeletePermanently(
        mailboxId: String,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): Boolean = permanentDeleteReason(mailboxId, mailboxesSnapshot) != null

    suspend fun moveThreadWithUndo(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation =
        withContext(ioDispatcher) {
            val effectiveHoldMs = if (destination == Destination.PermanentDelete) 0 else holdMs
            val relocation = gateway.moveThread(mailboxId, threadId, destination, effectiveHoldMs)
            notifyEmailsHandled(relocation.emailIds)
            val targetId = relocation.targetMailboxId
            if (targetId != null && relocation.emailIds.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = effectiveHoldMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        gateway.moveEmails(
                            emailIds = relocation.emailIds,
                            fromMailboxId = targetId,
                            destination = Destination.Mailbox(mailboxId),
                            holdMs = 0,
                        )
                    }
                }
            } else if (targetId == null && relocation.emailIds.isNotEmpty()) {
                undoManager.enqueueMessage(message = undoMessage)
            }
            relocation
        }

    suspend fun moveThreadsWithUndo(
        threads: List<ThreadSummary>,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): List<Relocation> =
        withContext(ioDispatcher) {
            if (threads.isEmpty()) return@withContext emptyList()
            val effectiveHoldMs = if (destination == Destination.PermanentDelete) 0 else holdMs
            val keys = threads.map { ThreadKey(mailboxId = it.mailboxId, threadId = it.threadId) }
            val relocations = gateway.moveThreads(keys, destination, effectiveHoldMs)
            notifyEmailsHandled(relocations.flatMap { it.emailIds }.distinct())
            val undoMoves =
                threads
                    .zip(relocations)
                    .asReversed()
                    .mapNotNull { (thread, rel) ->
                        val targetId = rel.targetMailboxId
                        if (targetId != null && rel.emailIds.isNotEmpty() && targetId != thread.mailboxId) {
                            EmailMove(
                                emailIds = rel.emailIds,
                                fromMailboxId = targetId,
                                destination = Destination.Mailbox(thread.mailboxId),
                            )
                        } else {
                            null
                        }
                    }
            if (undoMoves.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = effectiveHoldMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        gateway.moveEmailsBatch(moves = undoMoves, holdMs = 0)
                    }
                }
            } else if (relocations.any { it.targetMailboxId == null && it.emailIds.isNotEmpty() }) {
                undoManager.enqueueMessage(message = undoMessage)
            }
            relocations.map { Relocation(emailIds = it.emailIds, targetMailboxId = it.targetMailboxId) }
        }

    suspend fun emptyMailbox(mailboxId: String) =
        withContext(ioDispatcher) {
            gateway.emptyMailbox(mailboxId)
        }

    suspend fun moveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        holdMs: Int = 0,
    ): Relocation =
        withContext(ioDispatcher) {
            val relocation = gateway.moveEmails(emailIds, fromMailboxId, destination, holdMs)
            notifyEmailsHandled(relocation.emailIds)
            relocation
        }

    suspend fun moveEmailsWithUndo(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation =
        withContext(ioDispatcher) {
            val relocation = gateway.moveEmails(emailIds, fromMailboxId, destination, holdMs)
            notifyEmailsHandled(relocation.emailIds)
            val targetId = relocation.targetMailboxId
            if (targetId != null && relocation.emailIds.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        gateway.moveEmails(
                            emailIds = relocation.emailIds,
                            fromMailboxId = targetId,
                            destination = Destination.Mailbox(fromMailboxId),
                            holdMs = 0,
                        )
                    }
                }
            }
            relocation
        }

    suspend fun moveEmailGroupsWithUndo(
        emailIdsByMailbox: Map<String, List<String>>,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): List<Relocation> =
        withContext(ioDispatcher) {
            val relocations = mutableListOf<Pair<String, Relocation>>()
            val handledIds = mutableListOf<String>()
            for ((fromMailboxId, ids) in emailIdsByMailbox) {
                if (ids.isEmpty()) continue
                val relocation = gateway.moveEmails(ids, fromMailboxId, destination, holdMs)
                handledIds.addAll(relocation.emailIds)
                if (relocation.targetMailboxId != null && relocation.emailIds.isNotEmpty()) {
                    relocations.add(fromMailboxId to relocation)
                }
            }
            notifyEmailsHandled(handledIds)
            if (relocations.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        for ((originMailboxId, relocation) in relocations) {
                            val targetId = relocation.targetMailboxId ?: continue
                            gateway.moveEmails(
                                emailIds = relocation.emailIds,
                                fromMailboxId = targetId,
                                destination = Destination.Mailbox(originMailboxId),
                                holdMs = 0,
                            )
                        }
                    }
                }
            }
            relocations.map { it.second }
        }

    suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = withContext(ioDispatcher) {
        gateway.setKeywords(emailIds, add, remove)
        if (Keyword.SEEN in add) {
            notifyEmailsHandled(emailIds)
        }
    }

    suspend fun setEmailsKeywordsWithUndo(
        emailIds: List<String>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
        undoMessage: String = if (Keyword.SEEN in add) "Marked as read" else "Marked as unread",
        holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
    ) = withContext(ioDispatcher) {
        if (emailIds.isEmpty()) return@withContext
        gateway.setKeywords(emailIds, add, remove)
        if (Keyword.SEEN in add) {
            notifyEmailsHandled(emailIds)
        }
        undoManager.enqueue(
            message = undoMessage,
            holdMs = holdMs,
        ) {
            withContext(ioDispatcher) {
                gateway.setKeywords(
                    emailIds = emailIds,
                    add = remove,
                    remove = add,
                )
            }
        }
    }

    suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = withContext(ioDispatcher) {
        gateway.setThreadKeywords(mailboxId, threadId, add, remove)
        if (Keyword.SEEN in add && (onEmailsHandled != null || onStreamNotificationsHandled != null)) {
            val threadEmailIds =
                runSuspendCatching {
                    gateway.threadEmails(threadId, mailboxId).map { it.id }
                }.getOrDefault(emptyList())
            notifyEmailsHandled(threadEmailIds)
        }
    }

    suspend fun setThreadsKeywords(
        threads: List<ThreadSummary>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ): List<String> =
        withContext(ioDispatcher) {
            if (threads.isEmpty()) return@withContext emptyList()
            val keys = threads.map { ThreadKey(mailboxId = it.mailboxId, threadId = it.threadId) }
            val changedEmailIds = gateway.setThreadsKeywords(keys, add, remove)
            if (Keyword.SEEN in add) {
                notifyEmailsHandled(changedEmailIds)
            }
            changedEmailIds
        }

    suspend fun setThreadsKeywordsWithUndo(
        threads: List<ThreadSummary>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
        undoMessage: String = if (Keyword.SEEN in add) "Marked as read" else "Marked as unread",
        holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
    ): List<String> =
        withContext(ioDispatcher) {
            if (threads.isEmpty()) return@withContext emptyList()
            val keys = threads.map { ThreadKey(mailboxId = it.mailboxId, threadId = it.threadId) }
            val changedEmailIds = gateway.setThreadsKeywords(keys, add, remove)
            if (Keyword.SEEN in add) {
                notifyEmailsHandled(changedEmailIds)
            }
            if (changedEmailIds.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs,
                ) {
                    withContext(ioDispatcher) {
                        gateway.setKeywords(
                            emailIds = changedEmailIds,
                            add = remove,
                            remove = add,
                        )
                    }
                }
            }
            changedEmailIds
        }

    suspend fun setThreadKeywordsWithUndo(
        mailboxId: String,
        threadId: String,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
        undoMessage: String,
        holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
    ): List<String> =
        withContext(ioDispatcher) {
            val changedEmailIds =
                gateway.setThreadsKeywords(
                    listOf(ThreadKey(mailboxId = mailboxId, threadId = threadId)),
                    add,
                    remove,
                )
            if (Keyword.SEEN in add) {
                notifyEmailsHandled(changedEmailIds)
            }
            if (changedEmailIds.isNotEmpty()) {
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs,
                ) {
                    withContext(ioDispatcher) {
                        gateway.setKeywords(
                            emailIds = changedEmailIds,
                            add = remove,
                            remove = add,
                        )
                    }
                }
            }
            changedEmailIds
        }

    suspend fun markThreadUnreadWithUndo(
        mailboxId: String,
        threadId: String,
        undoMessage: String = "Marked as unread",
    ) = withContext(ioDispatcher) {
        gateway.setThreadKeywords(mailboxId, threadId, remove = listOf(Keyword.SEEN))
        undoManager.enqueue(message = undoMessage) {
            withContext(ioDispatcher) {
                gateway.setThreadKeywords(mailboxId, threadId, add = listOf(Keyword.SEEN))
            }
        }
    }

    suspend fun setSenderCategory(
        sender: String,
        category: Category,
    ) = withContext(ioDispatcher) {
        gateway.setSenderCategory(sender, category)
        memoryCache.invalidateThreadPages(emptySet())
    }

    // --- Stream Delivery Cadence Rules ---

    private val _streamRules = MutableStateFlow<List<StreamRule>>(emptyList())
    val streamRules: StateFlow<List<StreamRule>> = _streamRules.asStateFlow()

    suspend fun listStreamRules(accountId: String? = null): List<StreamRule> =
        withContext(ioDispatcher) {
            val rules = gateway.listStreamRules(accountId)
            if (accountId == null) {
                _streamRules.value = rules
            }
            rules
        }

    suspend fun refreshStreamRules(): List<StreamRule> = listStreamRules(accountId = null)

    suspend fun setStreamRule(
        accountId: String? = null,
        scopeKind: StreamScopeKind,
        scopeValue: String,
        deliveryMode: DeliveryMode,
    ): StreamRule =
        withContext(ioDispatcher) {
            val rule = gateway.setStreamRule(accountId, scopeKind, scopeValue, deliveryMode)
            memoryCache.invalidateThreadPages(emptySet())
            _streamRules.value = gateway.listStreamRules(accountId = null)
            rule
        }

    suspend fun deleteStreamRule(ruleId: String): Boolean =
        withContext(ioDispatcher) {
            val deleted = gateway.deleteStreamRule(ruleId)
            if (deleted) {
                memoryCache.invalidateThreadPages(emptySet())
                _streamRules.value = gateway.listStreamRules(accountId = null)
            }
            deleted
        }

    // --- Blocked Senders & Spam ---

    fun isOwnAccountEmail(email: String): Boolean {
        val normalized = email.trim().lowercase()
        if (normalized.isEmpty()) return false
        return _accounts.value.any { it.email.trim().lowercase() == normalized }
    }

    suspend fun listBlockedSenders(accountId: String? = null): List<StreamRule> =
        withContext(ioDispatcher) {
            gateway.listBlockedSenders(accountId)
        }

    /**
     * Blocks [senderEmail] (optionally also moving a thread to [Destination.Junk])
     * and registers a single reversible [UndoManager] entry.
     */
    suspend fun blockSenderWithUndo(
        accountId: String?,
        senderEmail: String,
        undoMessage: String,
        moveThreadMailboxId: String? = null,
        moveThreadId: String? = null,
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): StreamRule =
        withContext(ioDispatcher) {
            val normalized = senderEmail.trim().lowercase()
            val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
            val previousRule =
                _streamRules.value.firstOrNull { rule ->
                    rule.accountId == normalizedAccountId &&
                        rule.scopeKind == StreamScopeKind.SENDER &&
                        rule.scopeValue.trim().lowercase() == normalized
                }
            val createdRule = gateway.blockSender(normalizedAccountId, normalized)
            val relocation =
                if (moveThreadMailboxId != null && moveThreadId != null) {
                    gateway.moveThread(moveThreadMailboxId, moveThreadId, Destination.Junk, holdMs)
                } else {
                    null
                }
            if (relocation != null) {
                notifyEmailsHandled(relocation.emailIds)
            }
            memoryCache.invalidateThreadPages(emptySet())
            _streamRules.value = gateway.listStreamRules(accountId = null)

            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                withContext(ioDispatcher) {
                    if (previousRule != null) {
                        gateway.setStreamRule(
                            accountId = previousRule.accountId,
                            scopeKind = previousRule.scopeKind,
                            scopeValue = previousRule.scopeValue,
                            deliveryMode = previousRule.deliveryMode,
                        )
                    } else {
                        gateway.deleteStreamRule(createdRule.id)
                    }
                    if (relocation != null && relocation.emailIds.isNotEmpty() && relocation.targetMailboxId != null && moveThreadMailboxId != null) {
                        gateway.moveEmails(
                            emailIds = relocation.emailIds,
                            fromMailboxId = relocation.targetMailboxId!!,
                            destination = Destination.Mailbox(moveThreadMailboxId),
                            holdMs = 0,
                        )
                    }
                    memoryCache.invalidateThreadPages(emptySet())
                    _streamRules.value = gateway.listStreamRules(accountId = null)
                    refreshMailboxesAndSnoozedCount()
                }
            }
            createdRule
        }

    suspend fun unblockSenderWithUndo(
        accountId: String?,
        senderEmail: String,
        undoMessage: String,
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Boolean =
        withContext(ioDispatcher) {
            val normalized = senderEmail.trim().lowercase()
            val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
            val removedRules =
                _streamRules.value.filter { rule ->
                    rule.scopeKind == StreamScopeKind.SENDER &&
                        rule.deliveryMode == DeliveryMode.BLOCK &&
                        rule.scopeValue.trim().lowercase() == normalized &&
                        (normalizedAccountId == null || rule.accountId == null || rule.accountId == normalizedAccountId)
                }
            val removed = gateway.unblockSender(normalizedAccountId, normalized)
            if (removed) {
                memoryCache.invalidateThreadPages(emptySet())
                _streamRules.value = gateway.listStreamRules(accountId = null)
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        if (removedRules.isNotEmpty()) {
                            removedRules.forEach { rule ->
                                gateway.blockSender(rule.accountId, rule.scopeValue)
                            }
                        } else {
                            gateway.blockSender(normalizedAccountId, normalized)
                        }
                        memoryCache.invalidateThreadPages(emptySet())
                        _streamRules.value = gateway.listStreamRules(accountId = null)
                    }
                }
            }
            removed
        }

    suspend fun unblockRuleWithUndo(
        rule: StreamRule,
        undoMessage: String,
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Boolean =
        withContext(ioDispatcher) {
            val deleted = gateway.deleteStreamRule(rule.id)
            if (deleted) {
                memoryCache.invalidateThreadPages(emptySet())
                _streamRules.value = gateway.listStreamRules(accountId = null)
                undoManager.enqueue(
                    message = undoMessage,
                    holdMs = holdMs.toLong(),
                ) {
                    withContext(ioDispatcher) {
                        gateway.blockSender(rule.accountId, rule.scopeValue)
                        memoryCache.invalidateThreadPages(emptySet())
                        _streamRules.value = gateway.listStreamRules(accountId = null)
                    }
                }
            }
            deleted
        }

    /**
     * Moves a thread (or specific [emailIds] when provided) from Junk back to [Destination.Inbox]
     * and optionally unblocks [unblockSenderEmail], registering a single reversible [UndoManager] entry.
     */
    suspend fun markNotSpamWithUndo(
        mailboxId: String,
        threadId: String,
        undoMessage: String,
        unblockAccountId: String? = null,
        unblockSenderEmail: String? = null,
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
        emailIds: List<String>? = null,
    ) = withContext(ioDispatcher) {
        val targetEmailIds = emailIds?.filter { it.isNotBlank() }?.distinct()
        val relocation =
            if (targetEmailIds != null) {
                if (targetEmailIds.isEmpty()) {
                    Relocation(emailIds = emptyList(), targetMailboxId = null)
                } else {
                    gateway.moveEmails(targetEmailIds, mailboxId, Destination.Inbox, holdMs)
                }
            } else {
                gateway.moveThread(mailboxId, threadId, Destination.Inbox, holdMs)
            }
        val normalizedSender = unblockSenderEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedAccountId = unblockAccountId?.trim()?.takeIf { it.isNotEmpty() }
        val removedRules =
            if (normalizedSender != null) {
                _streamRules.value.filter { rule ->
                    rule.scopeKind == StreamScopeKind.SENDER &&
                        rule.deliveryMode == DeliveryMode.BLOCK &&
                        rule.scopeValue.trim().lowercase() == normalizedSender &&
                        (normalizedAccountId == null || rule.accountId == null || rule.accountId == normalizedAccountId)
                }
            } else {
                emptyList()
            }
        val unblocked =
            if (normalizedSender != null) {
                gateway.unblockSender(normalizedAccountId, normalizedSender)
            } else {
                false
            }
        memoryCache.invalidateThreadPages(emptySet())
        if (unblocked) {
            _streamRules.value = gateway.listStreamRules(accountId = null)
        }
        val canUndoMove = relocation.emailIds.isNotEmpty() && relocation.targetMailboxId != null
        if (canUndoMove || unblocked) {
            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                withContext(ioDispatcher) {
                    if (canUndoMove) {
                        gateway.moveEmails(
                            emailIds = relocation.emailIds,
                            fromMailboxId = relocation.targetMailboxId!!,
                            destination = Destination.Mailbox(mailboxId),
                            holdMs = 0,
                        )
                    }
                    if (unblocked) {
                        if (removedRules.isNotEmpty()) {
                            removedRules.forEach { rule ->
                                gateway.blockSender(rule.accountId, rule.scopeValue)
                            }
                        } else if (normalizedSender != null) {
                            gateway.blockSender(normalizedAccountId, normalizedSender)
                        }
                        _streamRules.value = gateway.listStreamRules(accountId = null)
                    }
                    memoryCache.invalidateThreadPages(emptySet())
                    refreshMailboxesAndSnoozedCount()
                }
            }
        }
    }

    /**
     * One-time idempotent migration from legacy DataStore [UserSettings.streamCadences]
     * into SQLite `stream_rule`. Existing SQLite rules are never overwritten.
     */
    internal suspend fun migrateLegacyStreamCadences() =
        withContext(ioDispatcher) {
            val existingRules =
                runSuspendCatching { gateway.listStreamRules(accountId = null) }
                    .getOrDefault(_streamRules.value)
            migrateLegacyStreamCadencesIfNeeded(
                existingRules = existingRules,
                legacyCadences = settingsRepository.settings.value.streamCadences,
            )
        }

    private suspend fun migrateLegacyStreamCadencesIfNeeded(
        existingRules: List<StreamRule>,
        legacyCadences: Map<String, StreamDeliveryCadence>,
    ) {
        if (legacyCadences.isEmpty()) return
        val existingStreamKeys =
            existingRules
                .asSequence()
                .filter { it.scopeKind == StreamScopeKind.STREAM }
                .mapNotNull { canonicalizeLegacyStreamKey(it.scopeValue) }
                .toMutableSet()

        var migratedAny = false
        val migrationResult =
            runSuspendCatching {
                for ((rawKey, legacyCadence) in legacyCadences) {
                    val canonicalKey = canonicalizeLegacyStreamKey(rawKey) ?: continue
                    if (!existingStreamKeys.add(canonicalKey)) continue
                    gateway.setStreamRule(
                        accountId = null,
                        scopeKind = StreamScopeKind.STREAM,
                        scopeValue = canonicalKey,
                        deliveryMode = legacyCadence.toDeliveryMode(),
                    )
                    migratedAny = true
                }
            }
        if (migrationResult.isSuccess) {
            if (migratedAny) {
                runSuspendCatching { gateway.listStreamRules(accountId = null) }
                    .onSuccess { _streamRules.value = it }
            }
            runSuspendCatching { settingsRepository.clearLegacyStreamCadences() }
                .onFailure { err ->
                    Log.w(TAG, "Failed to clear legacy streamCadences after migration: ${err.message}")
                }
        } else {
            val err = migrationResult.exceptionOrNull()
            Log.w(TAG, "Failed to migrate legacy streamCadences to SQLite: ${err?.message}")
            if (migratedAny) {
                runSuspendCatching { gateway.listStreamRules(accountId = null) }
                    .onSuccess { _streamRules.value = it }
            }
        }
    }

    private fun StreamDeliveryCadence.toDeliveryMode(): DeliveryMode =
        when (this) {
            StreamDeliveryCadence.INSTANT -> DeliveryMode.INSTANT
            StreamDeliveryCadence.BURST_COALESCED -> DeliveryMode.BURST_COALESCED
            StreamDeliveryCadence.SCHEDULED_DIGEST -> DeliveryMode.SCHEDULED_DIGEST
            StreamDeliveryCadence.SILENT_IN_INBOX -> DeliveryMode.SILENT_IN_INBOX
        }

    // --- Reminders ---

    private suspend fun refreshSnoozedCount() =
        coroutineScope {
            val starredDeferred = async { runSuspendCatching { gateway.starredThreadCount() } }
            val snoozedDeferred = async { runSuspendCatching { gateway.pendingReminderCount() } }
            val mutedDeferred = async { runSuspendCatching { gateway.mutedThreadCount() } }
            _starredCount.value = starredDeferred.await().getOrDefault(_starredCount.value)
            _snoozedCount.value = snoozedDeferred.await().getOrDefault(_snoozedCount.value)
            _mutedCount.value = mutedDeferred.await().getOrDefault(_mutedCount.value)
        }

    private suspend fun syncAliasesToCore(
        accounts: List<Account>,
        identitiesByAccount: Map<String, List<AccountIdentity>>,
    ) {
        accounts.forEach { account ->
            val aliases =
                identitiesByAccount[account.id]
                    .orEmpty()
                    .filterNot {
                        it.isPrimary ||
                            it.id == AccountIdentity.primaryId(account.id) ||
                            it.email.equals(account.email, ignoreCase = true)
                    }.map { it.email }
            runSuspendCatching { gateway.setAccountAliases(account.id, aliases) }
        }
    }

    suspend fun threadIsMuted(threadId: String): Boolean =
        withContext(ioDispatcher) {
            runSuspendCatching { gateway.threadIsMuted(threadId) }.getOrDefault(false)
        }

    suspend fun muteThread(
        mailboxId: String,
        threadId: String,
        undoMessage: String = "Conversation muted",
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): ThreadRelocation =
        withContext(ioDispatcher) {
            val relocation = gateway.muteThread(mailboxId, threadId, holdMs)
            notifyEmailsHandled(relocation.emailIds)
            refreshMailboxesAndSnoozedCount()
            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                withContext(ioDispatcher) {
                    gateway.unmuteThread(threadId)
                    val targetId = relocation.targetMailboxId
                    if (targetId != null && relocation.emailIds.isNotEmpty() && targetId != mailboxId) {
                        gateway.moveEmails(
                            emailIds = relocation.emailIds,
                            fromMailboxId = targetId,
                            destination = Destination.Mailbox(mailboxId),
                            holdMs = 0,
                        )
                    }
                    refreshMailboxesAndSnoozedCount()
                }
            }
            relocation
        }

    suspend fun muteThreads(
        threads: List<ThreadSummary>,
        undoMessage: String = "${threads.size} muted",
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): List<ThreadRelocation> =
        withContext(ioDispatcher) {
            if (threads.isEmpty()) return@withContext emptyList()
            val keys = threads.map { ThreadKey(mailboxId = it.mailboxId, threadId = it.threadId) }
            val threadIds = threads.map { it.threadId }.distinct()
            val relocations = gateway.muteThreads(keys, holdMs)
            notifyEmailsHandled(relocations.flatMap { it.emailIds }.distinct())
            refreshMailboxesAndSnoozedCount()
            val undoMoves =
                threads
                    .zip(relocations)
                    .asReversed()
                    .mapNotNull { (thread, rel) ->
                        val targetId = rel.targetMailboxId
                        if (targetId != null && rel.emailIds.isNotEmpty() && targetId != thread.mailboxId) {
                            EmailMove(
                                emailIds = rel.emailIds,
                                fromMailboxId = targetId,
                                destination = Destination.Mailbox(thread.mailboxId),
                            )
                        } else {
                            null
                        }
                    }
            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                withContext(ioDispatcher) {
                    gateway.unmuteThreads(threadIds)
                    if (undoMoves.isNotEmpty()) {
                        gateway.moveEmailsBatch(moves = undoMoves, holdMs = 0)
                    }
                    refreshMailboxesAndSnoozedCount()
                }
            }
            relocations
        }

    suspend fun unmuteThread(threadId: String) =
        withContext(ioDispatcher) {
            gateway.unmuteThread(threadId)
            refreshMailboxesAndSnoozedCount()
        }

    suspend fun unmuteThreads(threadIds: List<String>) =
        withContext(ioDispatcher) {
            gateway.unmuteThreads(threadIds)
            refreshMailboxesAndSnoozedCount()
        }

    private suspend fun refreshMailboxesAndSnoozedCount() {
        val generation = synchronized(mailboxStateLock) { ++mailboxGeneration }
        coroutineScope {
            val mailboxesDeferred = async { runSuspendCatching { gateway.listMailboxes(null) } }
            val starredDeferred = async { runSuspendCatching { gateway.starredThreadCount() } }
            val snoozedDeferred = async { runSuspendCatching { gateway.pendingReminderCount() } }
            val mutedDeferred = async { runSuspendCatching { gateway.mutedThreadCount() } }
            mailboxesDeferred.await().onSuccess { updateMailboxesIfCurrent(generation, it) }
            _starredCount.value = starredDeferred.await().getOrDefault(_starredCount.value)
            _snoozedCount.value = snoozedDeferred.await().getOrDefault(_snoozedCount.value)
            _mutedCount.value = mutedDeferred.await().getOrDefault(_mutedCount.value)
        }
        val inboxIds =
            _mailboxes.value
                .asSequence()
                .filter { it.role == MailboxRole.INBOX }
                .mapTo(HashSet()) { it.id }
        memoryCache.invalidateThreadPages(emptySet(), inboxIds)
    }

    suspend fun setReminder(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind = ReminderKind.SNOOZE,
    ) = withContext(ioDispatcher) {
        gateway.setReminder(emailId, remindAt, kind)
        refreshMailboxesAndSnoozedCount()
        notifyReminderAlarm()
    }

    suspend fun clearThreadReminders(threadId: String): List<String> =
        withContext(ioDispatcher) {
            val cleared = gateway.clearThreadReminders(threadId)
            refreshMailboxesAndSnoozedCount()
            notifyReminderAlarm()
            cleared
        }

    suspend fun surfaceDueReminders(): List<String> =
        withContext(ioDispatcher) {
            val surfaced = gateway.surfaceDueReminders()
            if (surfaced.isNotEmpty()) {
                refreshMailboxesAndSnoozedCount()
            }
            notifyReminderAlarm()
            surfaced
        }

    suspend fun surfaceDueReminderDetails(): List<DueReminder> =
        withContext(ioDispatcher) {
            val due = gateway.surfaceDueReminderDetails()
            if (due.isNotEmpty()) {
                refreshMailboxesAndSnoozedCount()
            }
            notifyReminderAlarm()
            due
        }

    suspend fun acknowledgeReminderNotifications(emailIds: List<String>) =
        withContext(ioDispatcher) {
            if (emailIds.isEmpty()) return@withContext
            gateway.acknowledgeReminderNotifications(emailIds)
        }

    suspend fun nextReminderAt(): Long? = withContext(ioDispatcher) { gateway.nextReminderAt() }

    private suspend fun notifyReminderAlarm() {
        val callback = onReminderChanged ?: return
        val nextAt = runSuspendCatching { gateway.nextReminderAt() }.getOrNull()
        callback(nextAt)
    }

    suspend fun threadReminder(
        mailboxId: String,
        threadId: String,
    ): ThreadReminder = withContext(ioDispatcher) { gateway.threadReminder(mailboxId, threadId) }

    suspend fun pendingReminders(): List<String> = withContext(ioDispatcher) { gateway.pendingReminders() }

    // --- Email Templates ---

    suspend fun refreshTemplates(): List<EmailTemplate> =
        withContext(ioDispatcher) {
            val loaded = gateway.listTemplates(accountId = null)
            _templates.value = loaded
            loaded
        }

    suspend fun listTemplates(accountId: String? = null): List<EmailTemplate> =
        withContext(ioDispatcher) {
            val loaded = gateway.listTemplates(accountId)
            if (accountId == null) {
                _templates.value = loaded
            }
            loaded
        }

    suspend fun createTemplate(
        title: String,
        subject: String? = null,
        body: String,
        accountId: String? = null,
    ): EmailTemplate =
        withContext(ioDispatcher) {
            val created = gateway.createTemplate(title, subject, body, accountId)
            _templates.value = gateway.listTemplates(accountId = null)
            created
        }

    suspend fun updateTemplate(
        id: String,
        title: String,
        subject: String? = null,
        body: String,
        accountId: String? = null,
    ): EmailTemplate =
        withContext(ioDispatcher) {
            val updated = gateway.updateTemplate(id, title, subject, body, accountId)
            _templates.value = gateway.listTemplates(accountId = null)
            updated
        }

    suspend fun deleteTemplate(id: String): Boolean =
        withContext(ioDispatcher) {
            val deleted = gateway.deleteTemplate(id)
            _templates.value = gateway.listTemplates(accountId = null)
            deleted
        }

    suspend fun incrementTemplateUsage(id: String): EmailTemplate =
        withContext(ioDispatcher) {
            val updated = gateway.incrementTemplateUsage(id)
            _templates.value = gateway.listTemplates(accountId = null)
            updated
        }

    // --- Inbox Rules ---

    suspend fun refreshInboxRules(): List<InboxRule> =
        withContext(ioDispatcher) {
            val loaded = gateway.listInboxRules(accountId = null)
            _inboxRules.value = loaded
            loaded
        }

    suspend fun listInboxRules(accountId: String? = null): List<InboxRule> =
        withContext(ioDispatcher) {
            val loaded = gateway.listInboxRules(accountId)
            if (accountId == null) {
                _inboxRules.value = loaded
            }
            loaded
        }

    suspend fun createInboxRule(input: InboxRuleInput): InboxRule =
        withContext(ioDispatcher) {
            val created = gateway.createInboxRule(input)
            _inboxRules.value = gateway.listInboxRules(accountId = null)
            created
        }

    suspend fun updateInboxRule(
        id: String,
        input: InboxRuleInput,
    ): InboxRule =
        withContext(ioDispatcher) {
            val updated = gateway.updateInboxRule(id, input)
            _inboxRules.value = gateway.listInboxRules(accountId = null)
            updated
        }

    suspend fun setInboxRuleEnabled(
        id: String,
        enabled: Boolean,
    ): InboxRule =
        withContext(ioDispatcher) {
            val updated = gateway.setInboxRuleEnabled(id, enabled)
            _inboxRules.value = gateway.listInboxRules(accountId = null)
            updated
        }

    suspend fun reorderInboxRules(orderedIds: List<String>): List<InboxRule> =
        withContext(ioDispatcher) {
            val reordered = gateway.reorderInboxRules(orderedIds)
            _inboxRules.value = reordered
            reordered
        }

    suspend fun deleteInboxRule(id: String): Boolean =
        withContext(ioDispatcher) {
            val deleted = gateway.deleteInboxRule(id)
            _inboxRules.value = gateway.listInboxRules(accountId = null)
            deleted
        }

    suspend fun runInboxRule(id: String): InboxRuleRunResult =
        withContext(ioDispatcher) {
            gateway.runInboxRule(id)
        }

    suspend fun runAllInboxRules(): InboxRuleRunResult =
        withContext(ioDispatcher) {
            gateway.runAllInboxRules()
        }

    suspend fun undoInboxRuleRun(entries: List<InboxRuleUndoEntry>): Int =
        withContext(ioDispatcher) {
            gateway.undoInboxRuleRun(entries)
        }

    // --- Compose, Attachments & Misc ---

    suspend fun send(
        draft: Draft,
        localDraftId: String? = null,
        replaceOutboxOpId: String? = null,
    ) = withContext(ioDispatcher) {
        awaitSecretsUnlocked()
        if (replaceOutboxOpId != null) {
            gateway.commitOutboxEditSend(replaceOutboxOpId, draft)
        } else {
            gateway.send(draft)
        }
        runSuspendCatching {
            localDraftFallbackStore.removeMatching(
                localDraftId = localDraftId,
                accountId = draft.accountId,
                draftEmailId = draft.draftEmailId,
            )
        }
        refreshOutboxInternal()
        if (replaceOutboxOpId != null) {
            notifyScheduledSendAlarm()
        }
        if (draft.followUpAt != null) {
            notifyReminderAlarm()
        }
        _sendQueuedEvents.tryEmit(Unit)
    }

    suspend fun sendWithUndo(
        draft: Draft,
        holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
        undoMessage: String = DEFAULT_SENDING_UNDO_MESSAGE,
        localDraftId: String? = null,
        replaceOutboxOpId: String? = null,
        onCommitted: suspend () -> Unit = {},
        onUndo: suspend () -> Unit = {},
    ): UndoEntry {
        if (localDraftId != null || draft.draftEmailId != null) {
            runSuspendCatching {
                localDraftFallbackStore.removeMatching(
                    localDraftId = localDraftId,
                    accountId = draft.accountId,
                    draftEmailId = draft.draftEmailId,
                )
            }
        }
        return undoManager.enqueue(
            message = undoMessage,
            holdMs = holdMs,
            showProgress = true,
            onCommit = {
                send(
                    draft = draft,
                    localDraftId = localDraftId,
                    replaceOutboxOpId = replaceOutboxOpId,
                )
                onCommitted()
            },
            onUndo = onUndo,
        )
    }

    suspend fun scheduleSend(
        draft: Draft,
        scheduledAtMillis: Long,
        localDraftId: String? = null,
        replaceOutboxOpId: String? = null,
    ): String =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            val opId =
                if (replaceOutboxOpId != null) {
                    gateway.commitOutboxEditScheduleSend(replaceOutboxOpId, draft, scheduledAtMillis)
                } else {
                    gateway.scheduleSend(draft, scheduledAtMillis)
                }
            runSuspendCatching {
                localDraftFallbackStore.removeMatching(
                    localDraftId = localDraftId,
                    accountId = draft.accountId,
                    draftEmailId = draft.draftEmailId,
                )
            }
            refreshOutboxInternal()
            notifyScheduledSendAlarm()
            if (draft.followUpAt != null) {
                notifyReminderAlarm()
            }
            _scheduledSendEvents.tryEmit(
                ScheduledSendEvent(
                    opId = opId,
                    scheduledAtMillis = scheduledAtMillis,
                ),
            )
            opId
        }

    suspend fun refreshOutbox(): List<OutboxMessage> = withContext(ioDispatcher) { refreshOutboxInternal() }

    suspend fun rescheduleOutboxMessage(
        opId: String,
        scheduledAtMillis: Long,
    ) = withContext(ioDispatcher) {
        awaitSecretsUnlocked()
        gateway.rescheduleOutboxMessage(opId, scheduledAtMillis)
        refreshOutboxInternal()
        notifyScheduledSendAlarm()
    }

    suspend fun cancelScheduledSend(
        opId: String,
        attachmentDirectory: String,
    ) = withContext(ioDispatcher) {
        gateway.cancelScheduledSend(opId, attachmentDirectory)
        refreshOutboxInternal()
        notifyScheduledSendAlarm()
    }

    suspend fun nextScheduledSendAt(): Long? = withContext(ioDispatcher) { gateway.nextScheduledSendAt() }

    suspend fun drainDueSends(budgetMs: Int = 30_000) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.drainDueSends(budgetMs)
            refreshOutboxInternal()
            notifyReminderAlarm()
        }

    suspend fun retryOutboxMessage(opId: String) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.retryOutboxMessage(opId)
            refreshOutboxInternal()
        }

    suspend fun retryOutboxMessages(opIds: List<String>) {
        if (opIds.isEmpty()) return
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.retryOutboxMessages(opIds)
            refreshOutboxInternal()
        }
    }

    suspend fun cancelOutboxMessage(opId: String) =
        withContext(ioDispatcher) {
            gateway.cancelOutboxMessage(opId)
            refreshOutboxInternal()
            notifyScheduledSendAlarm()
        }

    suspend fun editOutboxMessage(
        opId: String,
        attachmentDirectory: String,
    ): Draft =
        withContext(ioDispatcher) {
            val draft = gateway.editOutboxMessage(opId, attachmentDirectory)
            refreshOutboxInternal()
            notifyScheduledSendAlarm()
            draft
        }

    suspend fun releaseOutboxEdit(opId: String) =
        withContext(ioDispatcher) {
            gateway.releaseOutboxEdit(opId)
            refreshOutboxInternal()
            notifyScheduledSendAlarm()
        }

    private suspend fun notifyScheduledSendAlarm() {
        val callback = onScheduledSendChanged ?: return
        val nextAt = runSuspendCatching { gateway.nextScheduledSendAt() }.getOrNull()
        callback(nextAt)
    }

    private suspend fun refreshOutboxInternal(): List<OutboxMessage> {
        val loaded = runSuspendCatching { gateway.listOutbox(null) }.getOrDefault(_outboxMessages.value)
        updateOutboxSnapshot(loaded)
        if (_failedSendCount.value == 0) {
            onSendFailuresCleared?.invoke()
        }
        return loaded
    }

    private fun updateOutboxSnapshot(items: List<OutboxMessage>) {
        if (items != _outboxMessages.value) {
            _outboxMessages.value = items
        }
        val failed = items.count { it.status == OutboxStatus.FAILED }
        if (failed != _failedSendCount.value) {
            _failedSendCount.value = failed
        }
    }

    suspend fun saveDraft(
        draft: Draft,
        localDraftId: String? = null,
        requestToken: String? = null,
        replaceOutboxOpId: String? = null,
    ) = withContext(ioDispatcher) {
        saveDraftThroughGateway(
            draft = draft,
            origin = DraftSaveOrigin.FOREGROUND,
            requestToken = requestToken,
            replaceOutboxOpId = replaceOutboxOpId,
        )
        if (replaceOutboxOpId != null) {
            refreshOutboxInternal()
            notifyScheduledSendAlarm()
        }
        if (localDraftId != null || draft.draftEmailId != null) {
            runSuspendCatching {
                localDraftFallbackStore.removeMatching(
                    localDraftId = localDraftId,
                    accountId = draft.accountId,
                    draftEmailId = draft.draftEmailId,
                )
            }
        }
    }

    private suspend fun saveDraftThroughGateway(
        draft: Draft,
        origin: DraftSaveOrigin,
        requestToken: String?,
        replaceOutboxOpId: String? = null,
    ) {
        draftSaveMutex.withLock {
            val pending =
                PendingDraftSave(
                    accountId = draft.accountId,
                    origin = origin,
                    requestToken = requestToken,
                )
            synchronized(pendingDraftSavesLock) {
                pendingDraftSaves.addLast(pending)
            }
            try {
                if (replaceOutboxOpId != null) {
                    gateway.commitOutboxEditSaveDraft(replaceOutboxOpId, draft)
                } else {
                    gateway.saveDraft(draft)
                }
            } catch (err: Throwable) {
                synchronized(pendingDraftSavesLock) {
                    val idx = pendingDraftSaves.indexOfLast { it === pending }
                    if (idx >= 0) {
                        pendingDraftSaves.removeAt(idx)
                    }
                }
                throw err
            }
        }
    }

    private fun consumePendingDraftSave(accountId: String): PendingDraftSave? =
        synchronized(pendingDraftSavesLock) {
            val idx = pendingDraftSaves.indexOfFirst { it.accountId == accountId }
            if (idx >= 0) pendingDraftSaves.removeAt(idx) else null
        }

    suspend fun localFallbackAttachmentPaths(): Set<String> =
        withContext(ioDispatcher) {
            val drafts =
                runSuspendCatching { localDraftFallbackStore.load() }
                    .getOrElse { localDraftFallbackStore.drafts.value }
            drafts
                .asSequence()
                .flatMap { draft -> draft.attachments.asSequence().map { it.path } }
                .filter { it.isNotBlank() }
                .toSet()
        }

    suspend fun deleteDraft(
        accountId: String,
        emailId: String,
        localDraftId: String? = null,
    ) = withContext(ioDispatcher) {
        gateway.deleteDraft(accountId, emailId)
        runSuspendCatching {
            localDraftFallbackStore.removeMatching(
                localDraftId = localDraftId,
                accountId = accountId,
                draftEmailId = emailId,
            )
        }
    }

    suspend fun saveLocalFallbackDraft(draft: LocalFallbackDraft) =
        withContext(ioDispatcher) {
            localDraftFallbackStore.upsert(draft)
        }

    suspend fun deleteLocalFallbackDraft(
        localDraftId: String,
        accountId: String? = null,
        draftEmailId: String? = null,
    ) = withContext(ioDispatcher) {
        localDraftFallbackStore.removeMatching(
            localDraftId = localDraftId,
            accountId = accountId,
            draftEmailId = draftEmailId,
        )
    }

    /**
     * Replays queued local fallback drafts through [saveDraft] and removes entries that succeed.
     * Serialized with [drainLocalDraftsMutex] to prevent duplicate concurrent uploads, and relies
     * on `draftEmailId` + Rust `Operation::AppendDraft` coalescing to avoid duplicate server drafts.
     */
    suspend fun drainLocalFallbackDrafts(accountId: String? = null): Int =
        withContext(ioDispatcher) {
            val loaded = localDraftFallbackStore.load()
            if (loaded.isEmpty()) return@withContext 0
            drainLocalDraftsMutex.withLock {
                val candidates =
                    localDraftFallbackStore.load().filter { draft ->
                        accountId == null || draft.accountId == accountId
                    }
                if (candidates.isEmpty()) return@withLock 0
                var drainedCount = 0
                for (entry in candidates) {
                    // Re-verify the entry wasn't discarded or replaced while draining earlier entries.
                    val latest =
                        localDraftFallbackStore.drafts.value.firstOrNull { it.id == entry.id }
                            ?: continue
                    if (latest.updatedAtMs != entry.updatedAtMs) continue
                    val coreDraft = latest.toCoreDraft()
                    val result =
                        runSuspendCatching {
                            saveDraftThroughGateway(
                                draft = coreDraft,
                                origin = DraftSaveOrigin.BACKGROUND_DRAIN,
                                requestToken = null,
                            )
                        }
                    result
                        .onSuccess {
                            runSuspendCatching {
                                localDraftFallbackStore.removeMatching(
                                    localDraftId = latest.id,
                                    accountId = latest.accountId,
                                    draftEmailId = latest.draftEmailId,
                                )
                            }
                            drainedCount++
                        }.onFailure { err ->
                            Log.w(TAG, "Deferred local draft replay failed (${err::class.simpleName})")
                        }
                }
                drainedCount
            }
        }

    suspend fun unsubscribe(emailId: String): UnsubscribeOutcome = withContext(ioDispatcher) { gateway.unsubscribe(emailId) }

    suspend fun readMessageFile(path: String): SavedMessage = withContext(ioDispatcher) { gateway.readMessageFile(path) }

    suspend fun saveAttachmentFromFile(
        path: String,
        index: Int,
        directory: String,
    ): String = withContext(ioDispatcher) { gateway.saveAttachmentFromFile(path, index, directory) }

    suspend fun saveAttachmentsFromFile(
        path: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> = withContext(ioDispatcher) { gateway.saveAttachmentsFromFile(path, indices, directory) }

    suspend fun readableImage(path: String): String? = withContext(ioDispatcher) { gateway.readableImage(path) }

    suspend fun saveAttachment(
        emailId: String,
        index: Int,
        directory: String,
    ): String = withContext(ioDispatcher) { gateway.saveAttachment(emailId, index, directory) }

    suspend fun saveAttachments(
        emailId: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> = withContext(ioDispatcher) { gateway.saveAttachments(emailId, indices, directory) }

    suspend fun saveSource(
        emailId: String,
        directory: String,
    ): String = withContext(ioDispatcher) { gateway.saveSource(emailId, directory) }

    // --- Sync Lifecycle ---

    fun syncNow(accountId: String? = null) {
        scope.launch(ioDispatcher) {
            awaitSecretsUnlocked()
            runSuspendCatching { gateway.syncNow(accountId) }
        }
    }

    suspend fun syncNowOrThrow(accountId: String? = null) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.syncNow(accountId)
        }

    suspend fun openMailbox(mailboxId: String) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.openMailbox(mailboxId)
        }

    suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String? = null,
    ): Mailbox =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            val created =
                gateway.createMailbox(
                    accountId = accountId,
                    name = name,
                    parentMailboxId = parentMailboxId,
                )
            refreshMailboxesSnapshot()
            created
        }

    suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Mailbox =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            val renamed =
                gateway.renameMailbox(
                    mailboxId = mailboxId,
                    newName = newName,
                )
            refreshMailboxesSnapshot()
            renamed
        }

    suspend fun deleteMailbox(mailboxId: String) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.deleteMailbox(mailboxId)
            val loaded = refreshMailboxesSnapshot()
            val inboxIds =
                loaded
                    .asSequence()
                    .filter { it.role == MailboxRole.INBOX }
                    .mapTo(HashSet()) { it.id }
            memoryCache.invalidateThreadPages(setOf(mailboxId), inboxIds)
        }

    private suspend fun refreshMailboxesSnapshot(): List<Mailbox> {
        val generation = synchronized(mailboxStateLock) { ++mailboxGeneration }
        val loaded = gateway.listMailboxes(null)
        return updateMailboxesIfCurrent(generation, loaded)
    }

    suspend fun loadOlder(mailboxId: String) =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.loadOlder(mailboxId)
        }

    suspend fun checkNewMail(budgetMs: Int = 15_000): List<NewMessage> =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.checkNewMail(budgetMs)
        }

    suspend fun checkNewMailForAccount(
        accountId: String,
        budgetMs: Int = 15_000,
    ): List<NewMessage> =
        withContext(ioDispatcher) {
            awaitSecretsUnlocked()
            gateway.checkNewMailForAccount(accountId, budgetMs)
        }

    suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> = withContext(ioDispatcher) { gateway.unreadInboxEmailIds(emailIds) }

    suspend fun pendingNotifications(accountId: String? = null): List<NewMessage> = withContext(ioDispatcher) { gateway.pendingNotifications(accountId) }

    suspend fun acknowledgeNotifications(emailIds: List<String>) = withContext(ioDispatcher) { gateway.acknowledgeNotifications(emailIds) }

    suspend fun streamNotificationStates(
        keys: List<top.xihale.puremail.core.StreamStateKey>,
    ): List<top.xihale.puremail.core.StreamNotificationState> = withContext(ioDispatcher) { gateway.streamNotificationStates(keys) }

    suspend fun persistNotificationRoutingBatch(
        streamStates: List<top.xihale.puremail.core.StreamNotificationState>,
        digestItems: List<top.xihale.puremail.core.DigestEnqueueItem>,
    ) = withContext(ioDispatcher) {
        gateway.persistNotificationRoutingBatch(
            streamStates = streamStates,
            digestItems = digestItems,
        )
    }

    suspend fun drainDueDigestItems(nowMs: Long = System.currentTimeMillis()): List<top.xihale.puremail.core.DigestItem> = withContext(ioDispatcher) { gateway.drainDueDigestItems(nowMs) }

    fun onForeground() {
        scope.launch(ioDispatcher) {
            awaitSecretsUnlocked()
            runSuspendCatching { gateway.onForeground() }
            if (localDraftFallbackStore.drafts.value.isNotEmpty()) {
                runSuspendCatching { drainLocalFallbackDrafts() }
            }
        }
    }

    fun onBackground() {
        scope.launch(ioDispatcher) {
            runSuspendCatching { undoManager.commitNow() }
            runSuspendCatching { gateway.onBackground() }
        }
    }

    fun setBackgroundWatch(enabled: Boolean) {
        scope.launch(ioDispatcher) {
            runSuspendCatching { gateway.setBackgroundWatch(enabled) }
        }
    }

    /**
     * Atomically updates the mutually exclusive mail delivery mode (`Instant`, `Periodic`, `Manual`)
     * in [settingsRepository] and reconciles background sync / push services.
     */
    suspend fun setMailDeliveryMode(mode: MailDeliveryMode) {
        settingsRepository.setMailDeliveryMode(mode)
        if (onSyncReconcileRequested != null) {
            onSyncReconcileRequested.invoke()
        } else {
            withContext(ioDispatcher) {
                runSuspendCatching { gateway.setBackgroundWatch(mode == MailDeliveryMode.INSTANT) }
            }
        }
    }

    /**
     * Unified Instant Push (IMAP IDLE foreground service) toggle that updates persisted settings
     * and reconciles [top.xihale.puremail.push.PushPreferences], [top.xihale.puremail.push.PushService],
     * [top.xihale.puremail.push.SyncScheduler], and Rust background watch in one place.
     */
    suspend fun setInstantPushEnabled(enabled: Boolean) {
        if (enabled) {
            settingsRepository.setMailDeliveryMode(MailDeliveryMode.INSTANT)
        } else {
            settingsRepository.setPushEnabled(false)
        }
        if (onSyncReconcileRequested != null) {
            onSyncReconcileRequested.invoke()
        } else {
            withContext(ioDispatcher) {
                runSuspendCatching { gateway.setBackgroundWatch(enabled) }
            }
        }
    }

    private fun accountIndexFor(accountId: String): Int? {
        val idx = _accounts.value.indexOfFirst { it.id == accountId }
        return if (idx >= 0) idx + 1 else null
    }

    private fun defaultMoveUndoMessage(destination: Destination): String =
        when (destination) {
            Destination.Archive -> "Archived"
            Destination.Trash -> "Moved to Trash"
            Destination.PermanentDelete -> "Deleted forever"
            Destination.Junk -> "Moved to Junk"
            Destination.Inbox -> "Moved to Inbox"
            is Destination.Mailbox -> "Conversation moved"
        }

    companion object {
        const val DEFAULT_SENDING_UNDO_MESSAGE = "Sending..."
        const val NOTIFICATION_DIGEST_BUNDLE_PREFIX = "notif_digest:"
        private const val TAG = "MailRepository"
        private const val INITIAL_PREFETCH_LIMIT = 50
        private const val MAX_PREFETCH_BATCH = 8

        fun resolveDefaultIoDispatcher(scope: CoroutineScope): CoroutineDispatcher {
            val interceptor = scope.coroutineContext[ContinuationInterceptor]
            return if (interceptor is CoroutineDispatcher &&
                interceptor.javaClass.name.startsWith("kotlinx.coroutines.test.")
            ) {
                interceptor
            } else {
                Dispatchers.IO
            }
        }

        internal fun canonicalizeLegacyStreamKey(rawKey: String): String? {
            val trimmed = rawKey.trim().lowercase()
            if (trimmed.isEmpty()) return null
            return when {
                trimmed.startsWith("list:") -> {
                    val rest = trimmed.removePrefix("list:").trim()
                    if (rest.isNotEmpty()) "list:$rest" else null
                }

                trimmed.startsWith("sender:") -> {
                    val rest = trimmed.removePrefix("sender:").substringBefore('|').trim()
                    if (rest.isNotEmpty()) "sender:$rest" else null
                }

                trimmed.startsWith("stream:") -> {
                    val rest = trimmed.removePrefix("stream:").substringBefore(':').trim()
                    if (rest.isNotEmpty()) "sender:$rest" else null
                }

                else -> {
                    trimmed
                }
            }
        }

        internal fun instantStreamRulesFrom(
            rules: List<StreamRule>,
            accountId: String? = null,
        ): List<InstantStreamRule> = rules.resolveInstantStreamRules(accountId)
    }
}
