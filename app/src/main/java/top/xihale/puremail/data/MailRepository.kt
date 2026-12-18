package top.xihale.puremail.data

import android.util.Log
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.Relocation
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.SavedMessage
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SignInRequest
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadReminder
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.UnsubscribeOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.ContinuationInterceptor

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
) {
    internal val applicationScope: CoroutineScope
        get() = scope

    internal val ioDispatcher: CoroutineDispatcher = ioDispatcher ?: resolveDefaultIoDispatcher(scope)

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    private val _mailboxes = MutableStateFlow<List<Mailbox>>(emptyList())
    val mailboxes: StateFlow<List<Mailbox>> = _mailboxes.asStateFlow()

    private val _syncStates = MutableStateFlow<Map<String, SyncStatus>>(emptyMap())
    val syncStates: StateFlow<Map<String, SyncStatus>> = _syncStates.asStateFlow()

    private val _authRequiredAccountIds = MutableStateFlow<Set<String>>(emptySet())
    val authRequiredAccountIds: StateFlow<Set<String>> = _authRequiredAccountIds.asStateFlow()

    private val _isBooted = MutableStateFlow(false)
    val isBooted: StateFlow<Boolean> = _isBooted.asStateFlow()

    private val _mailboxChangeTick = MutableStateFlow(0L)
    val mailboxChangeTick: StateFlow<Long> = _mailboxChangeTick.asStateFlow()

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

    private val bootMutex = Mutex()
    private var eventJob: Job? = null

    /**
     * Loads accounts & mailboxes, unlocks stored credentials from [SecretStore],
     * and begins subscribing to [MailCoreGateway.events].
     * Idempotent and thread-safe: concurrent or repeated callers wait for the
     * single-flight boot on [ioDispatcher] without double-executing.
     */
    suspend fun boot() {
        if (_isBooted.value) return
        bootMutex.withLock {
            if (_isBooted.value) return
            withContext(ioDispatcher) {
                if (eventJob == null) {
                    eventJob = scope.launch(ioDispatcher) {
                        gateway.events.collect { event -> handleCoreEvent(event) }
                    }
                }
                refreshAccountsAndMailboxes(unlockSecrets = true)
                _isBooted.value = true
            }
        }
    }

    suspend fun refreshAccountsAndMailboxes(unlockSecrets: Boolean = false) = withContext(ioDispatcher) {
        val loadedAccounts = gateway.listAccounts()
        val ordered = applyAccountOrder(loadedAccounts, settingsRepository.settings.value.accountOrder)
        _accounts.value = ordered

        if (unlockSecrets) {
            unlockAllAccounts(ordered)
        }

        val loadedMailboxes = gateway.listMailboxes(null)
        if (loadedMailboxes != _mailboxes.value) {
            _mailboxes.value = loadedMailboxes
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
        _authRequiredAccountIds.value = missingAuth
    }

    private suspend fun handleCoreEvent(event: CoreEvent) {
        when (event) {
            is CoreEvent.AccountsChanged -> {
                refreshAccountsAndMailboxes(unlockSecrets = false)
                _mailboxChangeTick.update { it + 1L }
                _mailboxChanges.tryEmit(emptySet())
            }
            is CoreEvent.MailboxesChanged -> {
                val updatedMailboxes = withContext(ioDispatcher) { gateway.listMailboxes(null) }
                if (updatedMailboxes != _mailboxes.value) {
                    _mailboxes.value = updatedMailboxes
                }
                _mailboxChangeTick.update { it + 1L }
                _mailboxChanges.tryEmit(event.mailboxIds.toSet())
            }
            is CoreEvent.SyncState -> {
                val status = event.status
                if (status is SyncStatus.Failed) {
                    Log.w(
                        TAG,
                        "Sync failed for account=${event.accountId} kind=${status.kind}: ${status.message}",
                    )
                }
                _syncStates.update { current ->
                    if (current[event.accountId] == status) current
                    else current + (event.accountId to status)
                }
            }
            is CoreEvent.AuthRequired -> {
                Log.w(TAG, "Auth required for account=${event.accountId}")
                _authRequiredAccountIds.update { current ->
                    if (event.accountId in current) current else current + event.accountId
                }
            }
            is CoreEvent.SecretChanged -> {
                withContext(ioDispatcher) {
                    secretStore.putAccountSecret(event.accountId, event.secret)
                }
                _authRequiredAccountIds.update { current ->
                    if (event.accountId !in current) current else current - event.accountId
                }
            }
            is CoreEvent.OpFailed -> {
                Log.w(TAG, "OpFailed: ${event.message}")
                _lastError.tryEmit(event.message)
            }
            is CoreEvent.NewMail -> {
                val messages = withContext(ioDispatcher) {
                    runCatching { gateway.takeNewMail(event.accountId) }.getOrDefault(emptyList())
                }
                if (messages.isNotEmpty()) {
                    _newMailEvents.tryEmit(messages)
                }
            }
        }
    }

    private fun applyAccountOrder(accounts: List<Account>, order: List<String>): List<Account> {
        if (order.isEmpty()) return accounts
        val indexById = order.withIndex().associate { it.value to it.index }
        return accounts.sortedWith(compareBy { indexById[it.id] ?: Int.MAX_VALUE })
    }

    // --- Account & Auth Operations ---

    suspend fun discover(email: String): ServerConfig =
        withContext(ioDispatcher) { gateway.discover(email) }

    suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String? = null,
    ): Account = withContext(ioDispatcher) {
        val account = gateway.addAccount(config, secret, smtpSecret)
        secretStore.putAccountSecret(account.id, secret)
        if (!smtpSecret.isNullOrEmpty()) {
            secretStore.putSmtpSecret(account.id, smtpSecret)
        }
        _authRequiredAccountIds.update { it - account.id }
        refreshAccountsAndMailboxes()
        account
    }

    fun beginSignIn(provider: Authentication, loginHint: String? = null): SignInRequest =
        gateway.beginSignIn(provider, loginHint)

    suspend fun probeOAuth(email: String, imap: ServerEndpoint): String? =
        withContext(ioDispatcher) { gateway.probeOAuth(email, imap) }

    suspend fun beginServerSignIn(email: String, servers: ServerConfig): SignInRequest =
        withContext(ioDispatcher) { gateway.beginServerSignIn(email, servers) }

    fun beginAccountSignIn(accountId: String): SignInRequest =
        gateway.beginAccountSignIn(accountId)

    suspend fun addOAuthAccount(callbackUrl: String, displayName: String): Account =
        withContext(ioDispatcher) {
            val account = gateway.addOAuthAccount(callbackUrl, displayName)
            _authRequiredAccountIds.update { it - account.id }
            refreshAccountsAndMailboxes()
            account
        }

    suspend fun reauthorize(accountId: String, callbackUrl: String) =
        withContext(ioDispatcher) {
            gateway.reauthorize(accountId, callbackUrl)
            _authRequiredAccountIds.update { it - accountId }
        }

    suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ) = withContext(ioDispatcher) {
        gateway.updateServers(accountId, servers, secret, smtpSecret)
        if (secret != null) {
            secretStore.putAccountSecret(accountId, secret)
            _authRequiredAccountIds.update { it - accountId }
        }
        if (smtpSecret != null) {
            secretStore.putSmtpSecret(accountId, smtpSecret)
        }
        refreshAccountsAndMailboxes()
    }

    suspend fun renameAccount(accountId: String, displayName: String) =
        withContext(ioDispatcher) {
            gateway.renameAccount(accountId, displayName)
            refreshAccountsAndMailboxes()
        }

    suspend fun setAccountColor(accountId: String, color: Long) =
        withContext(ioDispatcher) {
            gateway.setAccountColor(accountId, color)
            refreshAccountsAndMailboxes()
        }

    suspend fun removeAccount(accountId: String) = withContext(ioDispatcher) {
        gateway.removeAccount(accountId)
        secretStore.deleteAccountSecrets(accountId)
        _authRequiredAccountIds.update { it - accountId }
        _syncStates.update { it - accountId }
        refreshAccountsAndMailboxes()
    }

    // --- Mailbox & Thread Queries ---

    suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter = ThreadFilter(),
        category: Category? = null,
        cursor: String? = null,
        limit: Int = 50,
    ): ThreadPage = withContext(ioDispatcher) {
        gateway.listThreads(scope, filter, category, cursor, limit)
    }

    suspend fun threadEmails(threadId: String, contextMailboxId: String? = null): List<EmailSummary> =
        withContext(ioDispatcher) { gateway.threadEmails(threadId, contextMailboxId) }

    suspend fun body(emailId: String): RenderedBody =
        withContext(ioDispatcher) { gateway.body(emailId) }

    suspend fun search(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): List<SearchHit> = withContext(ioDispatcher) { gateway.search(query, limit, mailboxIds) }

    suspend fun suggestAddresses(query: String, limit: Int = 10): List<Address> =
        withContext(ioDispatcher) { gateway.suggestAddresses(query, limit) }

    // --- Reversible Mutations & Undo ---

    suspend fun moveThreadWithUndo(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation = withContext(ioDispatcher) {
        val relocation = gateway.moveThread(mailboxId, threadId, destination, holdMs)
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
                        destination = Destination.Mailbox(mailboxId),
                        holdMs = 0,
                    )
                }
            }
        }
        relocation
    }

    suspend fun moveEmailsWithUndo(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation = withContext(ioDispatcher) {
        val relocation = gateway.moveEmails(emailIds, fromMailboxId, destination, holdMs)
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

    suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = withContext(ioDispatcher) { gateway.setKeywords(emailIds, add, remove) }

    suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = withContext(ioDispatcher) { gateway.setThreadKeywords(mailboxId, threadId, add, remove) }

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

    suspend fun setSenderCategory(sender: String, category: Category) =
        withContext(ioDispatcher) { gateway.setSenderCategory(sender, category) }

    // --- Reminders ---

    suspend fun setReminder(emailId: String, remindAt: Double) =
        withContext(ioDispatcher) { gateway.setReminder(emailId, remindAt) }

    suspend fun clearThreadReminders(threadId: String): List<String> =
        withContext(ioDispatcher) { gateway.clearThreadReminders(threadId) }

    suspend fun surfaceDueReminders(): List<String> =
        withContext(ioDispatcher) { gateway.surfaceDueReminders() }

    suspend fun threadReminder(mailboxId: String, threadId: String): ThreadReminder =
        withContext(ioDispatcher) { gateway.threadReminder(mailboxId, threadId) }

    suspend fun pendingReminders(): List<String> =
        withContext(ioDispatcher) { gateway.pendingReminders() }

    // --- Compose, Attachments & Misc ---

    suspend fun send(draft: Draft) =
        withContext(ioDispatcher) { gateway.send(draft) }

    suspend fun saveDraft(draft: Draft) =
        withContext(ioDispatcher) { gateway.saveDraft(draft) }

    suspend fun unsubscribe(emailId: String): UnsubscribeOutcome =
        withContext(ioDispatcher) { gateway.unsubscribe(emailId) }

    suspend fun readMessageFile(path: String): SavedMessage =
        withContext(ioDispatcher) { gateway.readMessageFile(path) }

    suspend fun saveAttachmentFromFile(path: String, index: Int, directory: String): String =
        withContext(ioDispatcher) { gateway.saveAttachmentFromFile(path, index, directory) }

    suspend fun readableImage(path: String): String? =
        withContext(ioDispatcher) { gateway.readableImage(path) }

    suspend fun saveAttachment(emailId: String, index: Int, directory: String): String =
        withContext(ioDispatcher) { gateway.saveAttachment(emailId, index, directory) }

    suspend fun saveSource(emailId: String, directory: String): String =
        withContext(ioDispatcher) { gateway.saveSource(emailId, directory) }

    // --- Sync Lifecycle ---

    fun syncNow(accountId: String? = null) {
        scope.launch(ioDispatcher) {
            runCatching { gateway.syncNow(accountId) }
        }
    }

    suspend fun openMailbox(mailboxId: String) =
        withContext(ioDispatcher) { gateway.openMailbox(mailboxId) }

    suspend fun loadOlder(mailboxId: String) =
        withContext(ioDispatcher) { gateway.loadOlder(mailboxId) }

    suspend fun checkNewMail(budgetMs: Int = 15_000): List<NewMessage> =
        withContext(ioDispatcher) { gateway.checkNewMail(budgetMs) }

    suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> =
        withContext(ioDispatcher) { gateway.unreadInboxEmailIds(emailIds) }

    fun onForeground() {
        scope.launch(ioDispatcher) {
            runCatching { gateway.onForeground() }
        }
    }

    fun onBackground() {
        scope.launch(ioDispatcher) {
            runCatching { gateway.onBackground() }
        }
    }

    fun setBackgroundWatch(enabled: Boolean) {
        scope.launch(ioDispatcher) {
            runCatching { gateway.setBackgroundWatch(enabled) }
        }
    }

    private fun defaultMoveUndoMessage(destination: Destination): String = when (destination) {
        Destination.Archive -> "Archived"
        Destination.Trash -> "Moved to Trash"
        Destination.Junk -> "Moved to Junk"
        Destination.Inbox -> "Moved to Inbox"
        is Destination.Mailbox -> "Conversation moved"
    }

    private companion object {
        const val TAG = "MailRepository"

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
    }
}
