package com.soluce.openmailbox.data

import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.AccountConfig
import com.soluce.openmailbox.core.Address
import com.soluce.openmailbox.core.Authentication
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.CoreEvent
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.Draft
import com.soluce.openmailbox.core.EmailSummary
import com.soluce.openmailbox.core.Keyword
import com.soluce.openmailbox.core.MailCoreGateway
import com.soluce.openmailbox.core.Mailbox
import com.soluce.openmailbox.core.NewMessage
import com.soluce.openmailbox.core.Relocation
import com.soluce.openmailbox.core.RenderedBody
import com.soluce.openmailbox.core.SavedMessage
import com.soluce.openmailbox.core.SearchHit
import com.soluce.openmailbox.core.ServerConfig
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.core.SignInRequest
import com.soluce.openmailbox.core.SyncStatus
import com.soluce.openmailbox.core.ThreadFilter
import com.soluce.openmailbox.core.ThreadPage
import com.soluce.openmailbox.core.ThreadReminder
import com.soluce.openmailbox.core.ThreadScope
import com.soluce.openmailbox.core.UnsubscribeOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
) {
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

    private val _lastError = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val lastError: SharedFlow<String> = _lastError.asSharedFlow()

    private val _newMailEvents = MutableSharedFlow<List<NewMessage>>(extraBufferCapacity = 32)
    val newMailEvents: SharedFlow<List<NewMessage>> = _newMailEvents.asSharedFlow()

    private var eventJob: Job? = null

    /**
     * Loads accounts & mailboxes, unlocks stored credentials from [SecretStore],
     * and begins subscribing to [MailCoreGateway.events]. Safe to call multiple times.
     */
    suspend fun boot() {
        if (eventJob == null) {
            eventJob = scope.launch {
                gateway.events.collect { event -> handleCoreEvent(event) }
            }
        }
        refreshAccountsAndMailboxes(unlockSecrets = true)
        _isBooted.value = true
    }

    suspend fun refreshAccountsAndMailboxes(unlockSecrets: Boolean = false) {
        val loadedAccounts = gateway.listAccounts()
        val ordered = applyAccountOrder(loadedAccounts, settingsRepository.settings.value.accountOrder)
        _accounts.value = ordered

        if (unlockSecrets) {
            unlockAllAccounts(ordered)
        }

        _mailboxes.value = gateway.listMailboxes(null)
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
            }
            is CoreEvent.MailboxesChanged -> {
                _mailboxes.value = gateway.listMailboxes(null)
                _mailboxChangeTick.update { it + 1L }
            }
            is CoreEvent.SyncState -> {
                _syncStates.update { it + (event.accountId to event.status) }
            }
            is CoreEvent.AuthRequired -> {
                _authRequiredAccountIds.update { it + event.accountId }
            }
            is CoreEvent.SecretChanged -> {
                secretStore.putAccountSecret(event.accountId, event.secret)
                _authRequiredAccountIds.update { it - event.accountId }
            }
            is CoreEvent.OpFailed -> {
                _lastError.tryEmit(event.message)
            }
            is CoreEvent.NewMail -> {
                val messages = runCatching { gateway.takeNewMail(event.accountId) }.getOrDefault(emptyList())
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

    suspend fun discover(email: String): ServerConfig = gateway.discover(email)

    suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String? = null,
    ): Account {
        val account = gateway.addAccount(config, secret, smtpSecret)
        secretStore.putAccountSecret(account.id, secret)
        if (!smtpSecret.isNullOrEmpty()) {
            secretStore.putSmtpSecret(account.id, smtpSecret)
        }
        _authRequiredAccountIds.update { it - account.id }
        refreshAccountsAndMailboxes()
        return account
    }

    fun beginSignIn(provider: Authentication, loginHint: String? = null): SignInRequest =
        gateway.beginSignIn(provider, loginHint)

    suspend fun probeOAuth(email: String, imap: ServerEndpoint): String? =
        gateway.probeOAuth(email, imap)

    suspend fun beginServerSignIn(email: String, servers: ServerConfig): SignInRequest =
        gateway.beginServerSignIn(email, servers)

    fun beginAccountSignIn(accountId: String): SignInRequest =
        gateway.beginAccountSignIn(accountId)

    suspend fun addOAuthAccount(callbackUrl: String, displayName: String): Account {
        val account = gateway.addOAuthAccount(callbackUrl, displayName)
        _authRequiredAccountIds.update { it - account.id }
        refreshAccountsAndMailboxes()
        return account
    }

    suspend fun reauthorize(accountId: String, callbackUrl: String) {
        gateway.reauthorize(accountId, callbackUrl)
        _authRequiredAccountIds.update { it - accountId }
    }

    suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ) {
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

    suspend fun renameAccount(accountId: String, displayName: String) {
        gateway.renameAccount(accountId, displayName)
        refreshAccountsAndMailboxes()
    }

    suspend fun setAccountColor(accountId: String, color: Long) {
        gateway.setAccountColor(accountId, color)
        refreshAccountsAndMailboxes()
    }

    suspend fun removeAccount(accountId: String) {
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
    ): ThreadPage = gateway.listThreads(scope, filter, category, cursor, limit)

    suspend fun threadEmails(threadId: String, contextMailboxId: String? = null): List<EmailSummary> =
        gateway.threadEmails(threadId, contextMailboxId)

    suspend fun body(emailId: String): RenderedBody = gateway.body(emailId)

    suspend fun search(
        query: String,
        limit: Int = 50,
        mailboxIds: List<String> = emptyList(),
    ): List<SearchHit> = gateway.search(query, limit, mailboxIds)

    suspend fun suggestAddresses(query: String, limit: Int = 10): List<Address> =
        gateway.suggestAddresses(query, limit)

    // --- Reversible Mutations & Undo ---

    suspend fun moveThreadWithUndo(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation {
        val relocation = gateway.moveThread(mailboxId, threadId, destination, holdMs)
        val targetId = relocation.targetMailboxId
        if (targetId != null && relocation.emailIds.isNotEmpty()) {
            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                gateway.moveEmails(
                    emailIds = relocation.emailIds,
                    fromMailboxId = targetId,
                    destination = Destination.Mailbox(mailboxId),
                    holdMs = 0,
                )
            }
        }
        return relocation
    }

    suspend fun moveEmailsWithUndo(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        undoMessage: String = defaultMoveUndoMessage(destination),
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ): Relocation {
        val relocation = gateway.moveEmails(emailIds, fromMailboxId, destination, holdMs)
        val targetId = relocation.targetMailboxId
        if (targetId != null && relocation.emailIds.isNotEmpty()) {
            undoManager.enqueue(
                message = undoMessage,
                holdMs = holdMs.toLong(),
            ) {
                gateway.moveEmails(
                    emailIds = relocation.emailIds,
                    fromMailboxId = targetId,
                    destination = Destination.Mailbox(fromMailboxId),
                    holdMs = 0,
                )
            }
        }
        return relocation
    }

    suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = gateway.setKeywords(emailIds, add, remove)

    suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
    ) = gateway.setThreadKeywords(mailboxId, threadId, add, remove)

    suspend fun markThreadUnreadWithUndo(
        mailboxId: String,
        threadId: String,
        undoMessage: String = "Marked as unread",
    ) {
        gateway.setThreadKeywords(mailboxId, threadId, remove = listOf(Keyword.SEEN))
        undoManager.enqueue(message = undoMessage) {
            gateway.setThreadKeywords(mailboxId, threadId, add = listOf(Keyword.SEEN))
        }
    }

    suspend fun setSenderCategory(sender: String, category: Category) =
        gateway.setSenderCategory(sender, category)

    // --- Reminders ---

    suspend fun setReminder(emailId: String, remindAt: Double) = gateway.setReminder(emailId, remindAt)

    suspend fun clearThreadReminders(threadId: String): List<String> = gateway.clearThreadReminders(threadId)

    suspend fun surfaceDueReminders(): List<String> = gateway.surfaceDueReminders()

    suspend fun threadReminder(mailboxId: String, threadId: String): ThreadReminder =
        gateway.threadReminder(mailboxId, threadId)

    suspend fun pendingReminders(): List<String> = gateway.pendingReminders()

    // --- Compose, Attachments & Misc ---

    suspend fun send(draft: Draft) = gateway.send(draft)

    suspend fun saveDraft(draft: Draft) = gateway.saveDraft(draft)

    suspend fun unsubscribe(emailId: String): UnsubscribeOutcome = gateway.unsubscribe(emailId)

    suspend fun readMessageFile(path: String): SavedMessage = gateway.readMessageFile(path)

    suspend fun saveAttachmentFromFile(path: String, index: Int, directory: String): String =
        gateway.saveAttachmentFromFile(path, index, directory)

    suspend fun readableImage(path: String): String? = gateway.readableImage(path)

    suspend fun saveAttachment(emailId: String, index: Int, directory: String): String =
        gateway.saveAttachment(emailId, index, directory)

    suspend fun saveSource(emailId: String, directory: String): String =
        gateway.saveSource(emailId, directory)

    // --- Sync Lifecycle ---

    fun syncNow(accountId: String? = null) = gateway.syncNow(accountId)

    suspend fun openMailbox(mailboxId: String) = gateway.openMailbox(mailboxId)

    suspend fun loadOlder(mailboxId: String) = gateway.loadOlder(mailboxId)

    suspend fun checkNewMail(budgetMs: Int = 15_000): List<NewMessage> = gateway.checkNewMail(budgetMs)

    suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> =
        gateway.unreadInboxEmailIds(emailIds)

    fun onForeground() = gateway.onForeground()

    fun onBackground() = gateway.onBackground()

    fun setBackgroundWatch(enabled: Boolean) = gateway.setBackgroundWatch(enabled)

    private fun defaultMoveUndoMessage(destination: Destination): String = when (destination) {
        Destination.Archive -> "Archived"
        Destination.Trash -> "Moved to Trash"
        Destination.Junk -> "Moved to Junk"
        Destination.Inbox -> "Moved to Inbox"
        is Destination.Mailbox -> "Conversation moved"
    }
}
