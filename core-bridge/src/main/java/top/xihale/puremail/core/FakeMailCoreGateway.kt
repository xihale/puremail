package top.xihale.puremail.core

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic in-memory [MailCoreGateway] for JVM unit tests and Compose previews.
 */
class FakeMailCoreGateway(
    seedSampleData: Boolean = true,
) : MailCoreGateway {
    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<CoreEvent> = _events.asSharedFlow()

    private val idCounter = AtomicInteger(1000)

    private val accounts = mutableListOf<Account>()
    private val mailboxes = mutableListOf<Mailbox>()
    private val emails = mutableMapOf<String, EmailSummary>()
    private val emailMailbox = mutableMapOf<String, String>()
    private val bodies = mutableMapOf<String, RenderedBody>()
    private val senderCategories = mutableMapOf<String, Category>()
    private val streamRules = mutableListOf<StreamRule>()
    private val templates = mutableListOf<EmailTemplate>()
    private val inboxRules = mutableListOf<InboxRule>()
    var nextInboxRuleRunResult: InboxRuleRunResult? = null
    val undoneInboxRuleEntries = mutableListOf<InboxRuleUndoEntry>()
    private val reminders = mutableMapOf<String, Double>()
    private val reminderKinds = mutableMapOf<String, ReminderKind>()
    private val reminderTimestamps = mutableMapOf<String, Long>()
    private val remindedEmailIds = mutableSetOf<String>()
    private val notifiedReminderEmailIds = mutableSetOf<String>()
    private val pinnedEmailIds = mutableSetOf<String>()
    private val threadPinnedAt = mutableMapOf<String, Double>()
    private var lastPinnedAtMs: Double = 0.0
    private val mutedThreadIds = mutableSetOf<String>()
    private val accountAliases = mutableMapOf<String, List<String>>()
    private val pendingNewMail = mutableMapOf<String, MutableList<NewMessage>>()
    private val remoteOnlyEmails = mutableMapOf<String, Pair<EmailSummary, String>>()
    var remoteSearchFailedAccounts: List<String> = emptyList()
    var remoteSearchError: Throwable? = null

    fun seedRemoteOnlyEmail(
        email: EmailSummary,
        mailboxId: String,
    ) {
        remoteOnlyEmails[email.id] = email to mailboxId
    }

    private val emailListIds = mutableMapOf<String, String>()

    fun seedEmail(
        email: EmailSummary,
        mailboxId: String,
        category: Category = Category.PRIMARY,
        listId: String? = null,
        body: RenderedBody? = null,
    ) {
        emails[email.id] = email.copy(category = category)
        emailMailbox[email.id] = mailboxId
        email.from
            .firstOrNull()
            ?.email
            ?.lowercase()
            ?.let { senderCategories[it] = category }
        if (listId != null) {
            emailListIds[email.id] = listId
        }
        if (body != null) {
            bodies[email.id] = body
        }
        recomputeMailboxCounts()
    }

    val unlockedAccounts = mutableMapOf<String, String>()
    val unlockedSmtp = mutableMapOf<String, String>()
    val sentDrafts = mutableListOf<Draft>()
    val savedDrafts = mutableListOf<Draft>()
    var syncNowCalls: Int = 0
        private set
    var isForeground: Boolean = true
        private set
    var backgroundWatchEnabled: Boolean = false
        private set

    init {
        if (seedSampleData) {
            seedDefaultData()
        }
    }

    fun emitEvent(event: CoreEvent) {
        _events.tryEmit(event)
    }

    fun seedPendingNewMail(
        accountId: String,
        messages: List<NewMessage>,
    ) {
        pendingNewMail.getOrPut(accountId) { mutableListOf() }.addAll(messages)
    }

    private fun seedDefaultData() {
        val personal =
            Account(
                id = "acc-1",
                email = "alex@openmailbox.dev",
                displayName = "Alex Mercer",
                username = "alex@openmailbox.dev",
                imap = ServerEndpoint("imap.openmailbox.dev", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.openmailbox.dev", 465, Security.TLS),
                color = 0xFF109BE6L,
                authentication = Authentication.PASSWORD,
            )
        val work =
            Account(
                id = "acc-2",
                email = "alex.mercer@soluce.io",
                displayName = "Alex (Work)",
                username = "alex.mercer@soluce.io",
                imap = ServerEndpoint("imap.soluce.io", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.soluce.io", 587, Security.START_TLS),
                color = 0xFF2E7D32L,
                authentication = Authentication.GOOGLE,
            )
        accounts += listOf(personal, work)

        mailboxes +=
            listOf(
                Mailbox("1", personal.id, "Inbox", 0, null, MailboxRole.INBOX, true, 4, 2, syncInBackground = true, notifyNewMail = true),
                Mailbox("2", personal.id, "Sent", 0, null, MailboxRole.SENT, true, 1, 0),
                Mailbox("3", personal.id, "Drafts", 0, null, MailboxRole.DRAFTS, true, 0, 0),
                Mailbox("4", personal.id, "Archive", 0, null, MailboxRole.ARCHIVE, true, 0, 0),
                Mailbox("5", personal.id, "Junk", 0, null, MailboxRole.JUNK, true, 0, 0),
                Mailbox("6", personal.id, "Trash", 0, null, MailboxRole.TRASH, true, 0, 0),
                Mailbox("11", work.id, "Inbox", 0, null, MailboxRole.INBOX, true, 2, 1, syncInBackground = true, notifyNewMail = true),
                Mailbox("12", work.id, "Sent", 0, null, MailboxRole.SENT, true, 0, 0),
                Mailbox("13", work.id, "Archive", 0, null, MailboxRole.ARCHIVE, true, 0, 0),
                Mailbox("14", work.id, "Trash", 0, null, MailboxRole.TRASH, true, 0, 0),
            )

        val now = 1_765_850_000_000.0
        val e1 =
            EmailSummary(
                id = "101",
                accountId = personal.id,
                threadId = "201",
                subject = "Material 3 Expressive design review",
                from = listOf(Address("Maya Lin", "maya@design.studio")),
                to = listOf(Address("Alex Mercer", personal.email)),
                preview = "Here are the updated Cerulean tonal palettes and spring motion specs...",
                receivedAt = now - 600_000,
                isSeen = false,
                isFlagged = true,
                hasAttachment = true,
            )
        val e1Reply =
            EmailSummary(
                id = "102",
                accountId = personal.id,
                threadId = "201",
                subject = "Re: Material 3 Expressive design review",
                from = listOf(Address("Alex Mercer", personal.email)),
                to = listOf(Address("Maya Lin", "maya@design.studio")),
                preview = "Looks awesome! Let's ship the floating toolbar and split reply button.",
                receivedAt = now - 300_000,
                isSeen = true,
                isAnswered = true,
            )
        val e2 =
            EmailSummary(
                id = "103",
                accountId = personal.id,
                threadId = "202",
                subject = "Your flight receipt — SFO to ZRH",
                from = listOf(Address("Swiss Air", "receipts@swiss.example")),
                to = listOf(Address("Alex Mercer", personal.email)),
                preview = "Confirmation #LX39A — Departure Friday 19:20 from Terminal I.",
                receivedAt = now - 3_600_000,
                isSeen = false,
                hasAttachment = true,
            )
        val e3 =
            EmailSummary(
                id = "104",
                accountId = personal.id,
                threadId = "203",
                subject = "Weekly Rust & Android Digest #84",
                from = listOf(Address("Rust Weekly", "newsletter@rustdigest.example")),
                to = listOf(Address("Alex Mercer", personal.email)),
                preview = "UniFFI 0.31, zero-copy IMAP parsing, and Jetpack Compose 1.10 highlights.",
                receivedAt = now - 7_200_000,
                isSeen = true,
            )
        val e4 =
            EmailSummary(
                id = "105",
                accountId = work.id,
                threadId = "204",
                subject = "Q4 Architecture Sync — Invite",
                from = listOf(Address("Samir Patel", "samir@soluce.io")),
                to = listOf(Address("Alex (Work)", work.email)),
                cc = listOf(Address("Team", "eng@soluce.io")),
                preview = "Let's finalize the native Android rollout checklist tomorrow at 10:00.",
                receivedAt = now - 1_800_000,
                isSeen = false,
            )

        listOf(
            e1 to "1",
            e1Reply to "1",
            e2 to "1",
            e3 to "1",
            e4 to "11",
        ).forEach { (email, mbId) ->
            emails[email.id] = email
            emailMailbox[email.id] = mbId
        }

        senderCategories["receipts@swiss.example"] = Category.TRANSACTIONS
        senderCategories["newsletter@rustdigest.example"] = Category.UPDATES

        bodies["101"] =
            RenderedBody(
                html = "<p>Hi Alex,</p><p>Here are the updated <b>Cerulean</b> tonal palettes and spring motion specs for OpenMailbox.</p>",
                text = "Hi Alex,\n\nHere are the updated Cerulean tonal palettes and spring motion specs for OpenMailbox.",
                hasRemoteContent = true,
                attachments =
                    listOf(
                        Attachment(0, "m3-expressive-tokens.pdf", "application/pdf", 248_512.0),
                    ),
            )
        bodies["102"] =
            RenderedBody(
                html = "<p>Looks awesome! Let's ship the floating toolbar and split reply button.</p>",
                text = "Looks awesome! Let's ship the floating toolbar and split reply button.",
            )
        bodies["103"] =
            RenderedBody(
                html = "<p>Confirmation <b>#LX39A</b> — Departure Friday 19:20 from Terminal I.</p>",
                text = "Confirmation #LX39A — Departure Friday 19:20 from Terminal I.",
                attachments =
                    listOf(
                        Attachment(0, "boarding-pass.pdf", "application/pdf", 124_000.0),
                    ),
            )
        bodies["104"] =
            RenderedBody(
                html = "<p>UniFFI 0.31, zero-copy IMAP parsing, and Jetpack Compose highlights.</p>",
                text = "UniFFI 0.31, zero-copy IMAP parsing, and Jetpack Compose highlights.",
                unsubscribe =
                    Unsubscribe(
                        httpsUrl = "https://rustdigest.example/unsubscribe",
                        oneClick = true,
                    ),
            )
        bodies["105"] =
            RenderedBody(
                html = "<p>Let's finalize the native Android rollout checklist tomorrow at 10:00.</p>",
                text = "Let's finalize the native Android rollout checklist tomorrow at 10:00.",
                calendar =
                    listOf(
                        "BEGIN:VCALENDAR",
                        "VERSION:2.0",
                        "METHOD:REQUEST",
                        "BEGIN:VEVENT",
                        "UID:q4-arch-sync-105@soluce.io",
                        "SEQUENCE:1",
                        "DTSTART:20261015T140000Z",
                        "DTEND:20261015T150000Z",
                        "SUMMARY:Q4 Architecture Sync",
                        "LOCATION:Studio B / Meet",
                        "DESCRIPTION:Finalize native Android rollout checklist",
                        "ORGANIZER;CN=\"Samir Patel\":mailto:samir@soluce.io",
                        "END:VEVENT",
                        "END:VCALENDAR",
                    ).joinToString("\r\n"),
            )
        recomputeMailboxCounts()
    }

    private fun recomputeMailboxCounts() {
        val snoozedThreadIds = reminders.keys.mapNotNull { emails[it]?.threadId }.toSet()
        mailboxes.replaceAll { mb ->
            val inMb = emails.values.filter { emailMailbox[it.id] == mb.id }
            val unread =
                if (mb.role == MailboxRole.INBOX) {
                    inMb.count { !it.isSeen && it.threadId !in snoozedThreadIds }
                } else {
                    inMb.count { !it.isSeen }
                }
            mb.copy(
                totalCount = inMb.size,
                unreadCount = unread,
            )
        }
    }

    private fun categoryFor(email: EmailSummary): Category {
        val sender =
            email.from
                .firstOrNull()
                ?.email
                ?.lowercase() ?: return Category.PRIMARY
        return senderCategories[sender] ?: Category.PRIMARY
    }

    override suspend fun discover(email: String): ServerConfig {
        val domain = email.substringAfter('@', "example.com")
        return ServerConfig(
            imap = ServerEndpoint("imap.$domain", 993, Security.TLS),
            smtp = ServerEndpoint("smtp.$domain", 465, Security.TLS),
            username = email,
        )
    }

    override suspend fun addAccount(
        config: AccountConfig,
        secret: String,
        smtpSecret: String?,
    ): Account {
        if (accounts.any { it.email.equals(config.email, ignoreCase = true) }) {
            throw MailCoreException.AccountExists()
        }
        val account =
            Account(
                id = "acc-${idCounter.incrementAndGet()}",
                email = config.email,
                displayName = config.displayName,
                username = config.username,
                smtpUsername = config.smtpUsername,
                imap = config.imap,
                smtp = config.smtp,
                color = 0xFF109BE6L,
                authentication = Authentication.PASSWORD,
            )
        accounts += account
        mailboxes +=
            listOf(
                Mailbox(idCounter.incrementAndGet().toString(), account.id, "Inbox", 0, null, MailboxRole.INBOX),
                Mailbox(idCounter.incrementAndGet().toString(), account.id, "Sent", 0, null, MailboxRole.SENT),
                Mailbox(idCounter.incrementAndGet().toString(), account.id, "Drafts", 0, null, MailboxRole.DRAFTS),
                Mailbox(idCounter.incrementAndGet().toString(), account.id, "Archive", 0, null, MailboxRole.ARCHIVE),
                Mailbox(idCounter.incrementAndGet().toString(), account.id, "Trash", 0, null, MailboxRole.TRASH),
            )
        unlockedAccounts[account.id] = secret
        if (smtpSecret != null) unlockedSmtp[account.id] = smtpSecret
        _events.tryEmit(CoreEvent.AccountsChanged)
        return account
    }

    override fun beginSignIn(
        provider: Authentication,
        loginHint: String?,
    ): SignInRequest {
        val hint = loginHint?.let { "&login_hint=$it" }.orEmpty()
        return SignInRequest(
            url = "https://auth.openmailbox.dev/${provider.name.lowercase()}?prompt=consent$hint",
            redirectUri = "puremail://oauth/callback",
        )
    }

    var testConnectionHandler: ((String, ServerConfig, String?, String?) -> ConnectionTestResult)? = null

    override suspend fun probeOAuth(
        email: String,
        imap: ServerEndpoint,
    ): String? = null

    override suspend fun testConnection(
        email: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ): ConnectionTestResult {
        testConnectionHandler?.let { return it(email, servers, secret, smtpSecret) }
        val hasImapCreds = !secret.isNullOrEmpty()
        val hasSmtpCreds = !smtpSecret.isNullOrEmpty() || hasImapCreds
        val oauthIssuer = if (!hasImapCreds) probeOAuth(email, servers.imap) else null
        return ConnectionTestResult(
            imap =
                ConnectionStageOutcome(
                    status =
                        if (hasImapCreds) {
                            ConnectionStageStatus.AUTHENTICATED
                        } else {
                            ConnectionStageStatus.REACHABLE
                        },
                ),
            smtp =
                ConnectionStageOutcome(
                    status =
                        if (hasSmtpCreds) {
                            ConnectionStageStatus.AUTHENTICATED
                        } else {
                            ConnectionStageStatus.REACHABLE
                        },
                ),
            oauthIssuer = oauthIssuer,
        )
    }

    override suspend fun beginServerSignIn(
        email: String,
        servers: ServerConfig,
    ): SignInRequest =
        SignInRequest(
            url = "https://${servers.imap.host}/oauth/authorize?login_hint=$email",
            redirectUri = "puremail://oauth/callback",
        )

    override fun beginAccountSignIn(accountId: String): SignInRequest =
        SignInRequest(
            url = "https://auth.openmailbox.dev/reauth/$accountId",
            redirectUri = "puremail://oauth/callback",
        )

    override suspend fun addOAuthAccount(
        callbackUrl: String,
        displayName: String,
    ): Account {
        val email = "oauth-${idCounter.incrementAndGet()}@example.com"
        return addAccount(
            config =
                AccountConfig(
                    email = email,
                    displayName = displayName,
                    username = email,
                    imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                ),
            secret = "oauth-token",
        )
    }

    override suspend fun reauthorize(
        accountId: String,
        callbackUrl: String,
    ) {
        if (accounts.none { it.id == accountId }) throw MailCoreException.NotFound()
        _events.tryEmit(CoreEvent.SyncState(accountId, SyncStatus.Idle(System.currentTimeMillis().toDouble())))
    }

    override fun unlockAccount(
        accountId: String,
        secret: String,
    ) {
        unlockedAccounts[accountId] = secret
    }

    override fun unlockSmtp(
        accountId: String,
        secret: String,
    ) {
        unlockedSmtp[accountId] = secret
    }

    override suspend fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String?,
        smtpSecret: String?,
    ) {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) throw MailCoreException.NotFound()
        accounts[idx] =
            accounts[idx].copy(
                imap = servers.imap,
                smtp = servers.smtp,
                username = servers.username,
                smtpUsername = servers.smtpUsername,
            )
        if (secret != null) unlockedAccounts[accountId] = secret
        if (smtpSecret != null) unlockedSmtp[accountId] = smtpSecret
        _events.tryEmit(CoreEvent.AccountsChanged)
    }

    override suspend fun listAccounts(): List<Account> = accounts.toList()

    override suspend fun renameAccount(
        accountId: String,
        displayName: String,
    ) {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) throw MailCoreException.NotFound()
        accounts[idx] = accounts[idx].copy(displayName = displayName)
        _events.tryEmit(CoreEvent.AccountsChanged)
    }

    override suspend fun setAccountColor(
        accountId: String,
        color: Long,
    ) {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) throw MailCoreException.NotFound()
        accounts[idx] = accounts[idx].copy(color = color)
        _events.tryEmit(CoreEvent.AccountsChanged)
    }

    override suspend fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    ) {
        val idx = accounts.indexOfFirst { it.id == accountId }
        if (idx < 0) throw MailCoreException.NotFound()
        accounts[idx] = accounts[idx].copy(syncWindowDays = syncWindowDays.coerceAtLeast(0))
        _events.tryEmit(CoreEvent.AccountsChanged)
    }

    override suspend fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ): Mailbox {
        val idx = mailboxes.indexOfFirst { it.id == mailboxId }
        if (idx < 0) throw MailCoreException.NotFound()
        val existing = mailboxes[idx]
        val (effectiveSync, effectiveNotify) =
            when {
                existing.role == MailboxRole.INBOX -> true to true
                !syncInBackground -> false to false
                else -> true to notifyNewMail
            }
        val updated =
            existing.copy(
                syncInBackground = effectiveSync,
                notifyNewMail = effectiveNotify,
            )
        mailboxes[idx] = updated
        _events.tryEmit(CoreEvent.MailboxesChanged(listOf(mailboxId)))
        return updated
    }

    override suspend fun removeAccount(accountId: String) {
        accounts.removeAll { it.id == accountId }
        val removedMbIds = mailboxes.filter { it.accountId == accountId }.map { it.id }.toSet()
        mailboxes.removeAll { it.accountId == accountId }
        emails.entries.removeAll { it.value.accountId == accountId }
        emailMailbox.entries.removeAll { it.value in removedMbIds }
        _events.tryEmit(CoreEvent.AccountsChanged)
    }

    override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
        recomputeMailboxCounts()
        return if (accountId == null) mailboxes.toList() else mailboxes.filter { it.accountId == accountId }
    }

    override suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String?,
    ): Mailbox {
        if (accounts.none { it.id == accountId }) {
            throw MailCoreException.NotFound()
        }
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isISOControl() } || trimmed.contains('/')) {
            throw MailCoreException.InvalidInput("invalid folder name")
        }
        val parent =
            parentMailboxId?.let { pid ->
                mailboxes.firstOrNull { it.id == pid && it.accountId == accountId }
                    ?: throw MailCoreException.NotFound()
            }
        val duplicate =
            mailboxes.any {
                it.accountId == accountId &&
                    it.parentId == parent?.id &&
                    it.name.equals(trimmed, ignoreCase = true)
            }
        if (duplicate) {
            throw MailCoreException.Server("ALREADYEXISTS: Mailbox already exists")
        }
        val nextId = ((mailboxes.mapNotNull { it.id.toLongOrNull() }.maxOrNull() ?: 100L) + 1L).toString()
        val created =
            Mailbox(
                id = nextId,
                accountId = accountId,
                name = trimmed,
                depth = (parent?.depth ?: -1) + 1,
                parentId = parent?.id,
                role = null,
                selectable = true,
                totalCount = 0,
                unreadCount = 0,
            )
        mailboxes += created
        _events.tryEmit(CoreEvent.AccountsChanged)
        _events.tryEmit(CoreEvent.MailboxesChanged(listOf(created.id)))
        return created
    }

    override suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Mailbox {
        val index = mailboxes.indexOfFirst { it.id == mailboxId }
        if (index < 0) throw MailCoreException.NotFound()
        val existing = mailboxes[index]
        if (existing.role != null) {
            throw MailCoreException.InvalidInput("system folders cannot be renamed")
        }
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isISOControl() } || trimmed.contains('/')) {
            throw MailCoreException.InvalidInput("invalid folder name")
        }
        val duplicate =
            mailboxes.any {
                it.id != existing.id &&
                    it.accountId == existing.accountId &&
                    it.parentId == existing.parentId &&
                    it.name.equals(trimmed, ignoreCase = true)
            }
        if (duplicate) {
            throw MailCoreException.Server("ALREADYEXISTS: Mailbox already exists")
        }
        val updated = existing.copy(name = trimmed)
        mailboxes[index] = updated
        _events.tryEmit(CoreEvent.AccountsChanged)
        _events.tryEmit(CoreEvent.MailboxesChanged(listOf(updated.id)))
        return updated
    }

    override suspend fun deleteMailbox(mailboxId: String) {
        val index = mailboxes.indexOfFirst { it.id == mailboxId }
        if (index < 0) throw MailCoreException.NotFound()
        val existing = mailboxes[index]
        if (existing.role != null) {
            throw MailCoreException.InvalidInput("system folders cannot be deleted")
        }
        mailboxes.removeAt(index)
        val removedEmailIds = emailMailbox.filterValues { it == mailboxId }.keys.toList()
        removedEmailIds.forEach { emailId ->
            emailMailbox.remove(emailId)
            emails.remove(emailId)
        }
        _events.tryEmit(CoreEvent.AccountsChanged)
        _events.tryEmit(CoreEvent.MailboxesChanged(listOf(mailboxId)))
    }

    private fun filteredThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        excludePinnedInbox: Boolean = !filter.pinned,
        groupByThread: Boolean = true,
    ): List<ThreadSummary> {
        val inboxMailboxIds = mailboxes.filter { it.role == MailboxRole.INBOX }.map { it.id }.toSet()
        val nonTrashJunkMailboxIds =
            mailboxes
                .filter { it.role != MailboxRole.TRASH && it.role != MailboxRole.JUNK }
                .map { it.id }
                .toSet()
        val targetMailboxIds =
            when (scope) {
                is ThreadScope.Unified -> inboxMailboxIds
                is ThreadScope.UnifiedStarred -> nonTrashJunkMailboxIds
                is ThreadScope.UnifiedSent -> mailboxes.filter { it.role == MailboxRole.SENT }.map { it.id }.toSet()
                is ThreadScope.UnifiedDrafts -> mailboxes.filter { it.role == MailboxRole.DRAFTS }.map { it.id }.toSet()
                is ThreadScope.UnifiedAllMail -> nonTrashJunkMailboxIds
                is ThreadScope.Mailbox -> setOf(scope.mailboxId)
                is ThreadScope.Snoozed -> mailboxes.map { it.id }.toSet()
                is ThreadScope.Muted -> nonTrashJunkMailboxIds
            }
        val grouped =
            emails.values
                .filter { emailMailbox[it.id] in targetMailboxIds }
                .groupBy { email ->
                    if (groupByThread) {
                        "${emailMailbox[email.id]}:${email.threadId}"
                    } else {
                        "${emailMailbox[email.id]}:email:${email.id}"
                    }
                }

        val rawThreads = grouped.map { (key, msgs) -> buildThreadSummary(key, msgs) }
        val dedupSelector: (ThreadSummary) -> String = { thread ->
            if (groupByThread) thread.threadId else thread.latest.id
        }
        val scopedThreads =
            when (scope) {
                is ThreadScope.Unified -> {
                    rawThreads.filter { it.remindAt == null && !it.isMuted }
                }

                is ThreadScope.UnifiedStarred -> {
                    rawThreads
                        .filter { it.isFlagged }
                        .groupBy(dedupSelector)
                        .values
                        .map { candidates ->
                            candidates
                                .sortedWith(
                                    compareByDescending<ThreadSummary> { it.mailboxId in inboxMailboxIds }
                                        .thenByDescending { it.lastReceivedAt },
                                ).first()
                        }
                }

                is ThreadScope.UnifiedSent, is ThreadScope.UnifiedDrafts -> {
                    rawThreads
                        .groupBy(dedupSelector)
                        .values
                        .map { candidates ->
                            candidates.maxBy { it.lastReceivedAt }
                        }
                }

                is ThreadScope.UnifiedAllMail -> {
                    rawThreads
                        .groupBy(dedupSelector)
                        .values
                        .map { candidates ->
                            candidates
                                .sortedWith(
                                    compareByDescending<ThreadSummary> { it.mailboxId in inboxMailboxIds }
                                        .thenByDescending { it.lastReceivedAt },
                                ).first()
                        }
                }

                is ThreadScope.Mailbox -> {
                    if (scope.mailboxId in inboxMailboxIds) {
                        rawThreads.filter { it.remindAt == null && !it.isMuted }
                    } else {
                        rawThreads
                    }
                }

                is ThreadScope.Snoozed -> {
                    rawThreads
                        .filter { it.remindAt != null }
                        .groupBy(dedupSelector)
                        .values
                        .map { candidates ->
                            candidates.firstOrNull { it.mailboxId in inboxMailboxIds } ?: candidates.first()
                        }
                }

                is ThreadScope.Muted -> {
                    rawThreads
                        .filter { it.isMuted }
                        .groupBy { it.threadId }
                        .values
                        .map { candidates ->
                            candidates
                                .sortedWith(
                                    compareByDescending<ThreadSummary> { it.mailboxId in inboxMailboxIds }
                                        .thenByDescending { it.lastReceivedAt },
                                ).first()
                        }
                }
            }
        val applyPinnedExclusion =
            excludePinnedInbox && (scope is ThreadScope.Unified || scope is ThreadScope.Mailbox)
        return scopedThreads.filter { thread ->
            if (category != null && thread.category != category) return@filter false
            if (applyPinnedExclusion && thread.mailboxId in inboxMailboxIds && thread.isPinned) return@filter false
            if (filter.unread && thread.unreadCount == 0 && thread.threadId !in filter.keepThreadIds) return@filter false
            if (filter.flagged && !thread.isFlagged && thread.threadId !in filter.keepThreadIds) return@filter false
            if (filter.pinned && !thread.isPinned && thread.threadId !in filter.keepThreadIds) return@filter false
            if (filter.withAttachment && !thread.hasAttachment) return@filter false
            if (filter.accountIds.isNotEmpty() && thread.accountId !in filter.accountIds) return@filter false
            if (filter.since != null && thread.lastReceivedAt < filter.since) return@filter false
            true
        }
    }

    override suspend fun listPinnedThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        groupByThread: Boolean,
    ): List<ThreadSummary> {
        if (scope !is ThreadScope.Unified && scope !is ThreadScope.Mailbox) return emptyList()
        val inboxMailboxIds = mailboxes.filter { it.role == MailboxRole.INBOX }.map { it.id }.toSet()
        if (scope is ThreadScope.Mailbox && scope.mailboxId !in inboxMailboxIds) return emptyList()
        return filteredThreads(
            scope = scope,
            filter = filter,
            category = category,
            excludePinnedInbox = false,
            groupByThread = groupByThread,
        ).filter { it.isPinned }
            .sortedWith(
                compareByDescending<ThreadSummary> { it.pinnedAt ?: 0.0 }
                    .thenByDescending { if (groupByThread) it.threadId else it.latest.id },
            )
    }

    override suspend fun starredThreadCount(): Int = filteredThreads(ThreadScope.UnifiedStarred, ThreadFilter(), category = null, excludePinnedInbox = false).size

    override suspend fun mutedThreadCount(): Int = filteredThreads(ThreadScope.Muted, ThreadFilter(), category = null, excludePinnedInbox = false).size

    override suspend fun threadIsMuted(threadId: String): Boolean = threadId in mutedThreadIds

    override suspend fun setAccountAliases(
        accountId: String,
        aliases: List<String>,
    ) {
        accountAliases[accountId] = aliases.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
    }

    override suspend fun muteThread(
        mailboxId: String,
        threadId: String,
        holdMs: Int,
    ): ThreadRelocation = muteThreads(listOf(ThreadKey(mailboxId = mailboxId, threadId = threadId)), holdMs).first()

    override suspend fun muteThreads(
        threads: List<ThreadKey>,
        holdMs: Int,
    ): List<ThreadRelocation> {
        if (threads.isEmpty()) return emptyList()
        val affected = LinkedHashSet<String>()
        val relocations =
            threads.map { key ->
                mutedThreadIds += key.threadId
                val accountId =
                    mailboxes.firstOrNull { it.id == key.mailboxId }?.accountId
                        ?: emails.values.firstOrNull { it.threadId == key.threadId }?.accountId
                val inboxMb = mailboxes.firstOrNull { it.accountId == accountId && it.role == MailboxRole.INBOX }
                val archiveMb =
                    mailboxes.firstOrNull { it.accountId == accountId && it.role == MailboxRole.ARCHIVE }
                        ?: mailboxes.firstOrNull { it.accountId == accountId && it.role == MailboxRole.ALL }
                affected += key.mailboxId
                if (inboxMb != null && archiveMb != null && archiveMb.id != inboxMb.id) {
                    val inboxEmailIds =
                        emails.values
                            .filter { it.threadId == key.threadId && emailMailbox[it.id] == inboxMb.id }
                            .map { it.id }
                    if (inboxEmailIds.isNotEmpty()) {
                        inboxEmailIds.forEach { emailMailbox[it] = archiveMb.id }
                        affected += inboxMb.id
                        affected += archiveMb.id
                        ThreadRelocation(
                            mailboxId = inboxMb.id,
                            emailIds = inboxEmailIds,
                            targetMailboxId = archiveMb.id,
                        )
                    } else {
                        ThreadRelocation(mailboxId = inboxMb.id, emailIds = emptyList(), targetMailboxId = null)
                    }
                } else {
                    ThreadRelocation(mailboxId = key.mailboxId, emailIds = emptyList(), targetMailboxId = null)
                }
            }
        recomputeMailboxCounts()
        _events.tryEmit(CoreEvent.MailboxesChanged(affected.toList()))
        return relocations
    }

    override suspend fun unmuteThread(threadId: String) = unmuteThreads(listOf(threadId))

    override suspend fun unmuteThreads(threadIds: List<String>) {
        if (threadIds.isEmpty()) return
        mutedThreadIds.removeAll(threadIds.toSet())
        val affected =
            emails.values
                .filter { it.threadId in threadIds }
                .mapNotNull { emailMailbox[it.id] }
                .distinct()
        recomputeMailboxCounts()
        _events.tryEmit(CoreEvent.MailboxesChanged(affected.ifEmpty { mailboxes.map { it.id } }))
    }

    override suspend fun listThreads(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        groupByThread: Boolean,
    ): ThreadPage {
        val filteredThreads = filteredThreads(scope, filter, category, groupByThread = groupByThread)
        val allThreads =
            when (scope) {
                is ThreadScope.Snoozed -> {
                    filteredThreads.sortedBy { it.remindAt ?: Double.MAX_VALUE }
                }

                is ThreadScope.Unified,
                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedSent,
                is ThreadScope.UnifiedDrafts,
                is ThreadScope.UnifiedAllMail,
                is ThreadScope.Muted,
                is ThreadScope.Mailbox,
                -> {
                    when (filter.sortOrder) {
                        ThreadSortOrder.NEWEST_FIRST -> {
                            filteredThreads.sortedByDescending { it.lastReceivedAt }
                        }

                        ThreadSortOrder.OLDEST_FIRST -> {
                            filteredThreads.sortedBy { it.lastReceivedAt }
                        }

                        ThreadSortOrder.UNREAD_FIRST -> {
                            filteredThreads.sortedWith(
                                compareByDescending<ThreadSummary> { it.unreadCount > 0 }
                                    .thenByDescending { it.lastReceivedAt },
                            )
                        }

                        ThreadSortOrder.STARRED_FIRST -> {
                            filteredThreads.sortedWith(
                                compareByDescending<ThreadSummary> { it.isFlagged }
                                    .thenByDescending { it.lastReceivedAt },
                            )
                        }

                        ThreadSortOrder.SENDER_ASC -> {
                            filteredThreads.sortedWith(
                                compareBy<ThreadSummary> { thread ->
                                    val first = thread.latest.from.firstOrNull()
                                    val name = first?.name?.trim()?.takeIf { it.isNotEmpty() }
                                    (name ?: first?.email?.trim().orEmpty()).lowercase()
                                }.thenByDescending { it.lastReceivedAt },
                            )
                        }
                    }
                }
            }

        val offset = cursor?.toIntOrNull() ?: 0
        val pageSlice = allThreads.drop(offset).take(limit)
        val nextCursor = if (offset + pageSlice.size < allThreads.size) (offset + pageSlice.size).toString() else null
        return ThreadPage(threads = pageSlice, nextCursor = nextCursor)
    }

    private fun buildThreadSummary(
        key: String,
        msgs: List<EmailSummary>,
    ): ThreadSummary {
        val sorted = msgs.sortedBy { it.receivedAt }
        val latest = sorted.last()
        val mbId = emailMailbox[latest.id]!!
        val remindAt = sorted.mapNotNull { reminders[it.id] }.minOrNull()
        val reminded = sorted.any { it.id in remindedEmailIds }
        val reminderKind = sorted.firstNotNullOfOrNull { reminderKinds[it.id] }
        val isPinned = sorted.any { it.id in pinnedEmailIds }
        val pinnedAt = if (isPinned) threadPinnedAt[key] else null
        return ThreadSummary(
            key = key,
            threadId = latest.threadId,
            mailboxId = mbId,
            accountId = latest.accountId,
            latest = latest,
            messageCount = sorted.size,
            unreadCount = sorted.count { !it.isSeen },
            isFlagged = sorted.any { it.isFlagged },
            isPinned = isPinned,
            pinnedAt = pinnedAt,
            isMuted = latest.threadId in mutedThreadIds,
            hasAttachment = sorted.any { it.hasAttachment },
            attachments =
                sorted
                    .asReversed()
                    .flatMap { email ->
                        bodies[email.id]?.attachments.orEmpty().map { att ->
                            ThreadAttachmentPreview(
                                emailId = email.id,
                                index = att.index,
                                filename = att.filename,
                                mimeType = att.mimeType,
                                size = att.size,
                            )
                        }
                    }.distinctBy { it.filename.lowercase() to it.mimeType.lowercase() }
                    .take(10),
            lastReceivedAt = latest.receivedAt,
            category = categoryFor(sorted.first()),
            remindAt = remindAt,
            reminded = reminded,
            reminderKind = reminderKind,
        )
    }

    override suspend fun threadSummariesByIds(
        threadIds: List<String>,
        accountId: String?,
        preferredMailboxId: String?,
    ): List<ThreadSummary> {
        if (threadIds.isEmpty()) return emptyList()
        val targetThreadIds = threadIds.toSet()
        val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedPreferredMailboxId = preferredMailboxId?.trim()?.takeIf { it.isNotEmpty() }
        val activeMailboxes = mailboxes.filter { it.role == null || it.role == MailboxRole.INBOX }
        val allowedMailboxIds = activeMailboxes.mapTo(HashSet()) { it.id }
        val inboxMailboxIds = activeMailboxes.filter { it.role == MailboxRole.INBOX }.mapTo(HashSet()) { it.id }

        val grouped =
            emails.values
                .filter { email ->
                    email.threadId in targetThreadIds &&
                        emailMailbox[email.id] in allowedMailboxIds &&
                        (normalizedAccountId == null || email.accountId == normalizedAccountId)
                }.groupBy { "${emailMailbox[it.id]}:${it.threadId}" }

        val bestByThreadId = HashMap<String, Pair<Int, ThreadSummary>>()
        for ((key, msgs) in grouped) {
            val summary = buildThreadSummary(key, msgs)
            val isInbox = summary.mailboxId in inboxMailboxIds
            if (isInbox && summary.remindAt != null) continue
            val priority =
                when {
                    normalizedPreferredMailboxId != null && summary.mailboxId == normalizedPreferredMailboxId -> 0
                    isInbox -> 1
                    else -> 2
                }
            val existing = bestByThreadId[summary.threadId]
            if (existing == null ||
                priority < existing.first ||
                (priority == existing.first && summary.mailboxId < existing.second.mailboxId)
            ) {
                bestByThreadId[summary.threadId] = priority to summary
            }
        }
        return bestByThreadId.values
            .map { it.second }
            .sortedWith(compareByDescending<ThreadSummary> { it.lastReceivedAt }.thenByDescending { it.threadId })
    }

    override suspend fun unreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter,
    ): List<Category> {
        val unreadFilter = filter.copy(unread = true)
        val matching =
            filteredThreads(scope, unreadFilter, category = null)
                .mapTo(HashSet()) { it.category }
        return Category.entries.filter { it in matching }
    }

    override suspend fun getBurstBundle(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        bundleId: String,
        category: Category?,
        config: BurstBundleConfig,
    ): InboxListItem.BurstBundle? {
        val unbundleKey = BurstBundleConfig.streamUnbundleKey(accountId, mailboxId, streamKey)
        if (bundleId in config.unbundledBundleIds ||
            unbundleKey in config.unbundledBundleIds ||
            config.isStreamInstant(accountId, streamKey)
        ) {
            return null
        }
        val allItems =
            listInboxItems(
                scope = ThreadScope.Mailbox(mailboxId),
                filter = ThreadFilter(accountIds = listOf(accountId)),
                category = category,
                cursor = null,
                limit = Int.MAX_VALUE,
                config = config,
            ).items
        return allItems
            .filterIsInstance<InboxListItem.BurstBundle>()
            .firstOrNull {
                it.accountId == accountId &&
                    it.mailboxId == mailboxId &&
                    it.streamKey == streamKey &&
                    it.bundleId == bundleId
            }
    }

    override suspend fun listInboxItems(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        cursor: String?,
        limit: Int,
        config: BurstBundleConfig,
        groupByThread: Boolean,
    ): InboxListPage {
        val page = listThreads(scope, filter, category, cursor, limit, groupByThread)
        val rawThreads = page.threads
        val sortDisablesBurstBundling =
            scope !is ThreadScope.Snoozed && filter.sortOrder != ThreadSortOrder.NEWEST_FIRST
        if (!groupByThread ||
            sortDisablesBurstBundling ||
            scope is ThreadScope.UnifiedStarred ||
            scope is ThreadScope.UnifiedSent ||
            scope is ThreadScope.UnifiedDrafts ||
            scope is ThreadScope.UnifiedAllMail
        ) {
            return InboxListPage(
                items = rawThreads.map { InboxListItem.SingleThread(it) },
                nextCursor = page.nextCursor,
                rawThreadCount = rawThreads.size,
            )
        }
        val windowMs = config.windowMs.coerceAtLeast(60_000.0)
        val minThreads = config.minThreads.coerceAtLeast(2)
        val unbundled = config.unbundledBundleIds.toSet()

        data class Cluster(
            val streamKey: String,
            val streamLabel: String,
            val accountId: String,
            val mailboxId: String,
            val windowEnd: Double,
            var windowStart: Double,
            val indices: MutableList<Int>,
        )

        val activeClusters = HashMap<Triple<String, String, String>, Int>()
        val clusters = mutableListOf<Cluster>()

        rawThreads.forEachIndexed { index, thread ->
            val threadEmails = emails.values.filter { it.threadId == thread.threadId }
            val hasAnswered = thread.latest.isAnswered || threadEmails.any { it.isAnswered }
            val hasCalendar =
                threadEmails.any { bodies[it.id]?.calendar != null } ||
                    thread.attachments.any { att ->
                        att.mimeType.equals("text/calendar", ignoreCase = true) ||
                            att.mimeType.equals("application/ics", ignoreCase = true) ||
                            att.filename.endsWith(".ics", ignoreCase = true)
                    }
            val subjLower = (thread.latest.subject.orEmpty() + " " + thread.latest.preview.orEmpty()).lowercase()
            val isOtpOrAlert =
                subjLower.contains("verification code") ||
                    subjLower.contains("security alert") ||
                    subjLower.contains("one-time") ||
                    subjLower.contains("otp") ||
                    subjLower.contains("2fa")

            if (thread.category == Category.PRIMARY ||
                thread.isFlagged ||
                thread.isPinned ||
                thread.remindAt != null ||
                thread.reminded ||
                hasAnswered ||
                hasCalendar ||
                isOtpOrAlert
            ) {
                return@forEachIndexed
            }

            val listHeader = emailListIds[thread.latest.id]
            val primaryFrom = thread.latest.from.firstOrNull()
            val senderEmail = (thread.latest.originalSender ?: primaryFrom?.email)?.lowercase().orEmpty()
            val (streamKey, streamLabel) =
                when {
                    !thread.latest.streamKey.isNullOrBlank() -> {
                        val key = thread.latest.streamKey
                        val label =
                            primaryFrom?.name?.takeIf { it.isNotBlank() }
                                ?: key.substringAfter(':').substringBefore('#')
                        key to label
                    }

                    !listHeader.isNullOrBlank() -> {
                        val start = listHeader.indexOf('<')
                        val id =
                            if (start >= 0) {
                                listHeader
                                    .substring(start + 1)
                                    .substringBefore('>')
                                    .trim()
                                    .lowercase()
                            } else {
                                listHeader.trim().lowercase()
                            }
                        val display = if (start > 0) listHeader.substring(0, start).trim().trim('"') else ""
                        val label = display.ifBlank { primaryFrom?.name?.takeIf { it.isNotBlank() } ?: id }
                        "list:$id" to label
                    }

                    senderEmail.contains('@') -> {
                        val local = senderEmail.substringBefore('@').substringBefore('+')
                        val domain = senderEmail.substringAfter('@')
                        val label = primaryFrom?.name?.takeIf { it.isNotBlank() } ?: domain.substringBefore('.')
                        "sender:$local@$domain" to label
                    }

                    else -> {
                        return@forEachIndexed
                    }
                }

            if (config.isStreamInstant(thread.accountId, streamKey)) return@forEachIndexed

            val groupKey = Triple(thread.accountId, thread.mailboxId, streamKey)
            val ts = thread.lastReceivedAt
            val existingIdx = activeClusters[groupKey]
            if (existingIdx != null) {
                val cluster = clusters[existingIdx]
                if (cluster.windowEnd - ts <= windowMs) {
                    if (ts < cluster.windowStart) cluster.windowStart = ts
                    cluster.indices.add(index)
                    return@forEachIndexed
                }
            }
            val newIdx = clusters.size
            clusters.add(
                Cluster(
                    streamKey = streamKey,
                    streamLabel = streamLabel,
                    accountId = thread.accountId,
                    mailboxId = thread.mailboxId,
                    windowEnd = ts,
                    windowStart = ts,
                    indices = mutableListOf(index),
                ),
            )
            activeClusters[groupKey] = newIdx
        }

        val bundleByAnchor = HashMap<Int, InboxListItem.BurstBundle>()
        val absorbed = HashSet<Int>()
        for (cluster in clusters) {
            if (cluster.indices.size < minThreads) continue
            val unbundleKey =
                BurstBundleConfig.streamUnbundleKey(
                    accountId = cluster.accountId,
                    mailboxId = cluster.mailboxId,
                    streamKey = cluster.streamKey,
                )
            val bundleId = "$unbundleKey:${cluster.windowStart.toLong()}"
            if (unbundleKey in unbundled || bundleId in unbundled) continue
            val anchor = cluster.indices.first()
            cluster.indices.drop(1).forEach { absorbed.add(it) }
            val memberThreads = cluster.indices.map { rawThreads[it] }
            val rollup =
                memberThreads
                    .mapNotNull {
                        it.latest.subject
                            ?.trim()
                            ?.takeIf(String::isNotEmpty)
                    }.distinctBy { it.lowercase() }
                    .take(3)
                    .joinToString(" · ")
            bundleByAnchor[anchor] =
                InboxListItem.BurstBundle(
                    bundleId = bundleId,
                    streamKey = cluster.streamKey,
                    streamLabel = cluster.streamLabel,
                    accountId = cluster.accountId,
                    mailboxId = cluster.mailboxId,
                    windowStart = cluster.windowStart,
                    windowEnd = cluster.windowEnd,
                    unreadCount = memberThreads.count { it.unreadCount > 0 },
                    totalCount = memberThreads.size,
                    summaryRollup = rollup,
                    threads = memberThreads,
                )
        }

        val items =
            buildList {
                rawThreads.forEachIndexed { index, thread ->
                    if (index in absorbed) return@forEachIndexed
                    val bundle = bundleByAnchor[index]
                    if (bundle != null) {
                        add(bundle)
                    } else {
                        add(InboxListItem.SingleThread(thread))
                    }
                }
            }
        return InboxListPage(
            items = items,
            nextCursor = page.nextCursor,
            rawThreadCount = rawThreads.size,
        )
    }

    override suspend fun threadEmails(
        threadId: String,
        contextMailboxId: String?,
    ): List<EmailSummary> =
        emails.values
            .filter { it.threadId == threadId && (contextMailboxId == null || emailMailbox[it.id] == contextMailboxId) }
            .map { email ->
                val resolvedCategory =
                    email.from
                        .firstOrNull()
                        ?.email
                        ?.lowercase()
                        ?.let { senderCategories[it] }
                        ?: email.category
                if (resolvedCategory == email.category) email else email.copy(category = resolvedCategory)
            }.sortedBy { it.receivedAt }

    private val fakeNotificationQueue = LinkedHashMap<String, NewMessage>()
    private val fakeStreamStates = HashMap<Pair<String, String>, StreamNotificationState>()
    private val fakeDigestQueue = LinkedHashMap<Pair<String, String>, DigestItem>()

    override suspend fun checkNewMail(budgetMs: Int): List<NewMessage> {
        val found = pendingNewMail.values.flatten()
        pendingNewMail.clear()
        for (msg in found) {
            fakeNotificationQueue[msg.email.id] = msg
        }
        return found
    }

    override suspend fun checkNewMailForAccount(
        accountId: String,
        budgetMs: Int,
    ): List<NewMessage> {
        val found = pendingNewMail.remove(accountId)?.toList() ?: emptyList()
        for (msg in found) {
            fakeNotificationQueue[msg.email.id] = msg
        }
        return found
    }

    override suspend fun unreadInboxEmailIds(emailIds: List<String>): List<String> {
        val inboxIds = mailboxes.filter { it.role == MailboxRole.INBOX }.map { it.id }.toSet()
        return emailIds.filter { id ->
            val email = emails[id]
            email != null && !email.isSeen && emailMailbox[id] in inboxIds
        }
    }

    override suspend fun takeNewMail(accountId: String): List<NewMessage> {
        val found = pendingNewMail.remove(accountId)?.toList() ?: emptyList()
        for (msg in found) {
            fakeNotificationQueue[msg.email.id] = msg
        }
        return found
    }

    override suspend fun pendingNotifications(accountId: String?): List<NewMessage> =
        fakeNotificationQueue.values
            .filter { accountId == null || it.email.accountId == accountId }
            .sortedBy { it.email.receivedAt }

    override suspend fun acknowledgeNotifications(emailIds: List<String>) {
        for (id in emailIds) {
            fakeNotificationQueue.remove(id)
        }
    }

    override suspend fun streamNotificationStates(keys: List<StreamStateKey>): List<StreamNotificationState> = keys.distinct().mapNotNull { key -> fakeStreamStates[key.accountId to key.streamKey] }

    override suspend fun persistNotificationRoutingBatch(
        streamStates: List<StreamNotificationState>,
        digestItems: List<DigestEnqueueItem>,
    ) {
        for (state in streamStates) {
            fakeStreamStates[state.accountId to state.streamKey] =
                state.copy(
                    recentSubjects = state.recentSubjects.take(6),
                )
        }
        val enqueuedAt = System.currentTimeMillis()
        for (item in digestItems) {
            val msg =
                fakeNotificationQueue[item.emailId] ?: emails[item.emailId]?.let {
                    NewMessage(mailboxId = item.mailboxId, email = it, category = item.category)
                } ?: continue
            val key = item.accountId to item.emailId
            val existing = fakeDigestQueue[key]
            val effectiveScheduledFor =
                if (existing != null) {
                    minOf(existing.scheduledFor, item.scheduledFor)
                } else {
                    item.scheduledFor
                }
            fakeDigestQueue[key] =
                DigestItem(
                    streamKey = item.streamKey,
                    enqueuedAt = existing?.enqueuedAt ?: enqueuedAt,
                    scheduledFor = effectiveScheduledFor,
                    message = msg,
                )
        }
    }

    override suspend fun resolveStaleStreamSummaryIds(handledEmailIds: List<String>): List<Int> {
        if (handledEmailIds.isEmpty()) return emptyList()
        val handledSet = handledEmailIds.toSet()
        val staleIds = LinkedHashSet<Int>()
        for ((key, state) in fakeStreamStates.toList()) {
            if (state.summaryNotificationId <= 0 || state.burstEmailIds.isEmpty()) continue
            if (state.burstEmailIds.none { it in handledSet }) continue
            val remaining = state.burstEmailIds.filterNot { it in handledSet }
            val stillUnread = unreadInboxEmailIds(remaining)
            if (stillUnread.isEmpty()) {
                fakeStreamStates[key] =
                    state.copy(
                        windowStartedAt = 0L,
                        lastAlertedAt = 0L,
                        burstCount = 0,
                        recentSubjects = emptyList(),
                        burstEmailIds = emptyList(),
                    )
                staleIds.add(state.summaryNotificationId)
            } else {
                fakeStreamStates[key] = state.copy(burstEmailIds = stillUnread)
            }
        }
        return staleIds.toList()
    }

    override suspend fun drainDueDigestItems(nowMs: Long): List<DigestItem> {
        val due =
            fakeDigestQueue.entries
                .filter { it.value.scheduledFor <= nowMs }
                .map { it.key to it.value }
        for ((key, _) in due) {
            fakeDigestQueue.remove(key)
        }
        return due.map { it.second }.sortedBy { it.message.email.receivedAt }
    }

    override suspend fun body(emailId: String): RenderedBody = bodies[emailId] ?: RenderedBody(text = emails[emailId]?.preview.orEmpty())

    override suspend fun unsubscribe(emailId: String): UnsubscribeOutcome {
        val unsub = bodies[emailId]?.unsubscribe ?: throw MailCoreException.NotFound()
        return if (unsub.oneClick) {
            UnsubscribeOutcome.Done
        } else {
            UnsubscribeOutcome.OpenInBrowser(unsub.httpsUrl ?: "https://example.com/unsubscribe")
        }
    }

    override suspend fun readMessageFile(path: String): SavedMessage =
        SavedMessage(
            subject = "Saved Message ($path)",
            from = listOf(Address("Sender", "sender@example.com")),
            to = listOf(Address("Alex Mercer", "alex@openmailbox.dev")),
            cc = emptyList(),
            date = System.currentTimeMillis(),
            body = RenderedBody(text = "Preview of $path"),
        )

    override suspend fun saveAttachmentFromFile(
        path: String,
        index: Int,
        directory: String,
    ): String = "$directory/attachment-$index.bin"

    override suspend fun saveAttachmentsFromFile(
        path: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> =
        indices.map { index ->
            SavedAttachmentResult(
                index = index,
                path = "$directory/attachment-$index.bin",
            )
        }

    override suspend fun readableImage(path: String): String? = path

    override suspend fun saveAttachment(
        emailId: String,
        index: Int,
        directory: String,
    ): String {
        val att =
            bodies[emailId]?.attachments?.firstOrNull { it.index == index }
                ?: throw MailCoreException.NotFound()
        return "$directory/${att.filename}"
    }

    override suspend fun saveAttachments(
        emailId: String,
        indices: List<Int>,
        directory: String,
    ): List<SavedAttachmentResult> {
        val attachmentsByIndex = bodies[emailId]?.attachments?.associateBy { it.index }.orEmpty()
        return indices.map { index ->
            val att = attachmentsByIndex[index]
            if (att != null) {
                SavedAttachmentResult(
                    index = index,
                    path = "$directory/${att.filename}",
                )
            } else {
                SavedAttachmentResult(
                    index = index,
                    error = "not found",
                )
            }
        }
    }

    override suspend fun saveSource(
        emailId: String,
        directory: String,
    ): String = "$directory/message-$emailId.eml"

    override suspend fun bodyCacheStats(): BodyCacheStats {
        val totalBytes =
            bodies.values.sumOf { body ->
                (body.html?.length ?: 0).toLong() + body.text.length.toLong()
            }
        return BodyCacheStats(
            bodyCount = bodies.size.toLong(),
            bodyBytes = totalBytes,
            emailCount = emails.size.toLong(),
            databaseBytes = totalBytes + emails.size * 512L,
        )
    }

    override suspend fun evictBodies(
        maxBytes: Long?,
        maxAgeDays: Int?,
        preserveFlaggedAndUnread: Boolean,
    ): Long {
        if (maxBytes == null || maxBytes < 0L) return 0L
        var current = bodies.values.sumOf { (it.html?.length ?: 0).toLong() + it.text.length.toLong() }
        var removed = 0L
        val keys = bodies.keys.toList()
        for (id in keys) {
            if (current <= maxBytes) break
            val email = emails[id]
            if (preserveFlaggedAndUnread && email != null && (email.isFlagged || !email.isSeen)) continue
            val body = bodies.remove(id) ?: continue
            current -= ((body.html?.length ?: 0).toLong() + body.text.length.toLong())
            removed += 1L
        }
        return removed
    }

    override suspend fun clearAllBodies(): Long {
        val count = bodies.size.toLong()
        bodies.clear()
        return count
    }

    override suspend fun compactDatabase(): Long = bodyCacheStats().databaseBytes

    override suspend fun suggestAddresses(
        query: String,
        limit: Int,
    ): List<Address> {
        val q = query.lowercase()
        return emails.values
            .flatMap { it.from + it.to + it.cc }
            .distinctBy { it.email.lowercase() }
            .filter { it.email.lowercase().contains(q) || (it.name?.lowercase()?.contains(q) == true) }
            .take(limit)
    }

    override suspend fun search(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): List<SearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val mbSet = mailboxIds.toSet()
        val fromFilters = mutableListOf<String>()
        val toFilters = mutableListOf<String>()
        var hasAttachment = false
        var isUnread: Boolean? = null
        var isStarred = false
        var afterMs: Double? = null
        var beforeMs: Double? = null
        val terms = mutableListOf<String>()

        for (token in tokenizeFakeQuery(trimmed)) {
            val colon = token.indexOf(':')
            if (colon > 0 && token.substring(0, colon).all { it.isLetter() }) {
                val key = token.substring(0, colon).lowercase()
                val value = token.substring(colon + 1).trim().removeSurrounding("\"")
                if (value.isNotEmpty()) {
                    when (key) {
                        "from" -> {
                            fromFilters += value.lowercase()
                            continue
                        }

                        "to" -> {
                            toFilters += value.lowercase()
                            continue
                        }

                        "has" -> {
                            if (value.equals("attachment", true) || value.equals("attachments", true)) {
                                hasAttachment = true
                                continue
                            }
                        }

                        "is" -> {
                            if (value.equals("unread", true)) {
                                isUnread = true
                                continue
                            }
                            if (value.equals("read", true)) {
                                isUnread = false
                                continue
                            }
                            if (value.equals("starred", true) || value.equals("flagged", true)) {
                                isStarred = true
                                continue
                            }
                        }

                        "after" -> {
                            parseIsoDateMillis(value)?.let {
                                afterMs = it
                                continue
                            }
                        }

                        "before" -> {
                            parseIsoDateMillis(value)?.let {
                                beforeMs = it
                                continue
                            }
                        }
                    }
                }
            }
            val cleaned = token.removeSurrounding("\"").trim().lowercase()
            if (cleaned.isNotEmpty()) terms += cleaned
        }

        if (terms.isEmpty() && fromFilters.isEmpty() && toFilters.isEmpty() &&
            !hasAttachment && isUnread == null && !isStarred && afterMs == null && beforeMs == null
        ) {
            return emptyList()
        }

        return emails.values
            .filter { email ->
                val mbId = emailMailbox[email.id] ?: return@filter false
                if (mbSet.isNotEmpty() && mbId !in mbSet) return@filter false
                if (hasAttachment && !email.hasAttachment) return@filter false
                if (isUnread != null && email.isSeen == isUnread) return@filter false
                if (isStarred && !email.isFlagged) return@filter false
                if (afterMs != null && email.receivedAt < afterMs) return@filter false
                if (beforeMs != null && email.receivedAt >= beforeMs) return@filter false
                if (fromFilters.any { needle ->
                        email.from.none {
                            it.email.lowercase().contains(needle) ||
                                (it.name?.lowercase()?.contains(needle) == true)
                        }
                    }
                ) {
                    return@filter false
                }
                if (toFilters.any { needle ->
                        email.to.none {
                            it.email.lowercase().contains(needle) ||
                                (it.name?.lowercase()?.contains(needle) == true)
                        }
                    }
                ) {
                    return@filter false
                }
                terms.all { q ->
                    (email.subject?.lowercase()?.contains(q) == true) ||
                        (email.preview?.lowercase()?.contains(q) == true) ||
                        email.from.any { it.email.lowercase().contains(q) || (it.name?.lowercase()?.contains(q) == true) } ||
                        email.to.any { it.email.lowercase().contains(q) || (it.name?.lowercase()?.contains(q) == true) }
                }
            }.sortedByDescending { it.receivedAt }
            .take(limit)
            .map { SearchHit(email = it, mailboxId = emailMailbox[it.id]!!) }
    }

    override suspend fun searchRemote(
        query: String,
        limit: Int,
        mailboxIds: List<String>,
    ): RemoteSearchResult {
        remoteSearchError?.let { throw it }
        val mbSet = mailboxIds.toSet()
        var fetched = 0
        val toPromote =
            remoteOnlyEmails.values.filter { (_, mbId) ->
                mbSet.isEmpty() || mbId in mbSet
            }
        for ((email, mbId) in toPromote) {
            if (email.id !in emails) {
                emails[email.id] = email
                emailMailbox[email.id] = mbId
                fetched += 1
            }
        }
        val hits = search(query, limit, mailboxIds)
        return RemoteSearchResult(
            hits = hits,
            fetchedCount = fetched,
            failedAccounts = remoteSearchFailedAccounts,
        )
    }

    private fun tokenizeFakeQuery(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in raw) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }

                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens += current.toString()
                        current.clear()
                    }
                }

                else -> {
                    current.append(ch)
                }
            }
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    private fun parseIsoDateMillis(value: String): Double? {
        val parts = value.split('-', '/')
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        return runCatching {
            java.time.LocalDate
                .of(y, m, d)
                .atStartOfDay(java.time.ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
                .toDouble()
        }.getOrNull()
    }

    override suspend fun setSenderCategory(
        sender: String,
        category: Category,
    ) {
        senderCategories[sender.lowercase()] = category
        _events.tryEmit(CoreEvent.MailboxesChanged(mailboxes.map { it.id }))
    }

    private fun nextPinnedAt(): Double {
        val now = System.currentTimeMillis().toDouble()
        lastPinnedAtMs = if (now > lastPinnedAtMs) now else lastPinnedAtMs + 1.0
        return lastPinnedAtMs
    }

    private fun refreshFakePinnedAt(
        mailboxId: String,
        threadId: String,
    ) {
        val key = "$mailboxId:$threadId"
        val anyPinned =
            emails.values.any { it.threadId == threadId && emailMailbox[it.id] == mailboxId && it.id in pinnedEmailIds }
        if (anyPinned) {
            threadPinnedAt.putIfAbsent(key, nextPinnedAt())
        } else {
            threadPinnedAt.remove(key)
        }
    }

    override suspend fun setKeywords(
        emailIds: List<String>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) {
        val touchedMailboxes = mutableSetOf<String>()
        val touchedThreads = mutableSetOf<Pair<String, String>>()
        emailIds.forEach { id ->
            val existing = emails[id] ?: return@forEach
            var updated = existing
            if (Keyword.SEEN in add) updated = updated.copy(isSeen = true)
            if (Keyword.SEEN in remove) updated = updated.copy(isSeen = false)
            if (Keyword.FLAGGED in add) updated = updated.copy(isFlagged = true)
            if (Keyword.FLAGGED in remove) updated = updated.copy(isFlagged = false)
            if (Keyword.ANSWERED in add) updated = updated.copy(isAnswered = true)
            if (Keyword.ANSWERED in remove) updated = updated.copy(isAnswered = false)
            if (Keyword.PINNED in add) pinnedEmailIds += id
            if (Keyword.PINNED in remove) pinnedEmailIds -= id
            emails[id] = updated
            emailMailbox[id]?.let { mbId ->
                touchedMailboxes += mbId
                touchedThreads += mbId to existing.threadId
            }
        }
        touchedThreads.forEach { (mbId, tid) -> refreshFakePinnedAt(mbId, tid) }
        recomputeMailboxCounts()
        if (touchedMailboxes.isNotEmpty()) {
            _events.tryEmit(CoreEvent.MailboxesChanged(touchedMailboxes.toList()))
        }
    }

    override suspend fun setReminder(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind,
    ) {
        setReminderWithKind(emailId, remindAt, kind)
    }

    fun setFollowUpReminderForTest(
        emailId: String,
        remindAt: Double,
    ) {
        setReminderWithKind(emailId, remindAt, ReminderKind.FOLLOW_UP)
    }

    private fun setReminderWithKind(
        emailId: String,
        remindAt: Double,
        kind: ReminderKind,
    ) {
        val target = emails[emailId] ?: throw MailCoreException.NotFound()
        emails.values.filter { it.threadId == target.threadId }.forEach {
            reminders.remove(it.id)
            reminderKinds.remove(it.id)
            reminderTimestamps.remove(it.id)
            remindedEmailIds.remove(it.id)
            notifiedReminderEmailIds.remove(it.id)
        }
        reminders[emailId] = remindAt
        reminderKinds[emailId] = kind
        reminderTimestamps[emailId] = remindAt.toLong()
        recomputeMailboxCounts()
        emailMailbox[emailId]?.let { _events.tryEmit(CoreEvent.MailboxesChanged(listOf(it))) }
    }

    override suspend fun clearThreadReminders(threadId: String): List<String> {
        val cleared =
            emails.values.filter { it.threadId == threadId }.map { it.id }.filter {
                val removedPending = reminders.remove(it) != null
                val removedReminded = remindedEmailIds.remove(it)
                reminderKinds.remove(it)
                reminderTimestamps.remove(it)
                notifiedReminderEmailIds.remove(it)
                removedPending || removedReminded
            }
        if (cleared.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(mailboxes.map { it.id }))
        }
        return cleared
    }

    override suspend fun surfaceDueReminders(): List<String> {
        val now = System.currentTimeMillis().toDouble()
        val due = reminders.filterValues { it <= now }.keys.toList()
        due.forEach {
            reminders.remove(it)
            remindedEmailIds += it
        }
        if (due.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(mailboxes.map { it.id }))
        }
        return due
    }

    override suspend fun surfaceDueReminderDetails(): List<DueReminder> {
        surfaceDueReminders()
        return remindedEmailIds
            .filter { it !in notifiedReminderEmailIds }
            .mapNotNull { emailId ->
                val email = emails[emailId] ?: return@mapNotNull null
                val mailboxId = emailMailbox[emailId] ?: return@mapNotNull null
                val sender =
                    email.from.firstOrNull()?.let { addr ->
                        addr.name?.takeIf { it.isNotBlank() } ?: addr.email.takeIf { it.isNotBlank() }
                    }
                DueReminder(
                    emailId = email.id,
                    threadId = email.threadId,
                    accountId = email.accountId,
                    mailboxId = mailboxId,
                    kind = reminderKinds[emailId] ?: ReminderKind.SNOOZE,
                    sender = sender,
                    subject = email.subject,
                    snippet = email.preview,
                    remindAt = reminderTimestamps[emailId] ?: System.currentTimeMillis(),
                )
            }.sortedWith(compareBy<DueReminder> { it.remindAt }.thenBy { it.emailId })
    }

    override suspend fun acknowledgeReminderNotifications(emailIds: List<String>) {
        notifiedReminderEmailIds.addAll(emailIds)
    }

    override suspend fun nextReminderAt(): Long? = reminders.values.minOrNull()?.toLong()

    override suspend fun threadReminder(
        mailboxId: String,
        threadId: String,
    ): ThreadReminder {
        val ids = emails.values.filter { it.threadId == threadId && emailMailbox[it.id] == mailboxId }.map { it.id }
        return ThreadReminder(
            remindAt = ids.mapNotNull { reminders[it] }.minOrNull(),
            reminded = ids.any { it in remindedEmailIds },
            reminderKind = ids.firstNotNullOfOrNull { reminderKinds[it] },
        )
    }

    override suspend fun threadCategory(
        mailboxId: String,
        threadId: String,
    ): Category? {
        val first =
            emails.values
                .filter { it.threadId == threadId && emailMailbox[it.id] == mailboxId }
                .minByOrNull { it.receivedAt }
                ?: return null
        return categoryFor(first)
    }

    override suspend fun pendingReminders(): List<String> = reminders.keys.toList()

    override suspend fun pendingReminderCount(): Int = reminders.size

    override suspend fun setThreadKeywords(
        mailboxId: String,
        threadId: String,
        add: List<Keyword>,
        remove: List<Keyword>,
    ) {
        val ids = emails.values.filter { it.threadId == threadId && emailMailbox[it.id] == mailboxId }.map { it.id }
        setKeywords(ids, add, remove)
    }

    override suspend fun listStreamRules(accountId: String?): List<StreamRule> =
        streamRules
            .filter { rule -> accountId == null || rule.accountId == null || rule.accountId == accountId }
            .sortedWith(compareByDescending<StreamRule> { it.updatedAt }.thenByDescending { it.id })

    override suspend fun setStreamRule(
        accountId: String?,
        scopeKind: StreamScopeKind,
        scopeValue: String,
        deliveryMode: DeliveryMode,
    ): StreamRule {
        val normalized = scopeValue.trim().lowercase()
        if (normalized.isEmpty()) {
            throw MailCoreException.InvalidInput("scopeValue must not be empty")
        }
        val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis().toDouble()
        val existingIdx =
            streamRules.indexOfFirst {
                it.accountId == normalizedAccountId &&
                    it.scopeKind == scopeKind &&
                    it.scopeValue == normalized
            }
        return if (existingIdx >= 0) {
            val updated =
                streamRules[existingIdx].copy(
                    deliveryMode = deliveryMode,
                    updatedAt = now,
                )
            streamRules[existingIdx] = updated
            updated
        } else {
            val created =
                StreamRule(
                    id = idCounter.incrementAndGet().toString(),
                    accountId = normalizedAccountId,
                    scopeKind = scopeKind,
                    scopeValue = normalized,
                    deliveryMode = deliveryMode,
                    updatedAt = now,
                )
            streamRules += created
            created
        }
    }

    override suspend fun deleteStreamRule(ruleId: String): Boolean = streamRules.removeAll { it.id == ruleId }

    override suspend fun listBlockedSenders(accountId: String?): List<StreamRule> =
        streamRules
            .filter { rule ->
                rule.scopeKind == StreamScopeKind.SENDER &&
                    rule.deliveryMode == DeliveryMode.BLOCK &&
                    (accountId == null || rule.accountId == null || rule.accountId == accountId)
            }.sortedWith(compareByDescending<StreamRule> { it.updatedAt }.thenByDescending { it.id })

    override suspend fun blockSender(
        accountId: String?,
        senderEmail: String,
    ): StreamRule {
        val normalized = senderEmail.trim().lowercase()
        if (normalized.isEmpty()) {
            throw MailCoreException.InvalidInput("senderEmail must not be empty")
        }
        if (accounts.any { it.email.trim().lowercase() == normalized }) {
            throw MailCoreException.InvalidInput("cannot block your own account email address")
        }
        return setStreamRule(
            accountId = accountId,
            scopeKind = StreamScopeKind.SENDER,
            scopeValue = normalized,
            deliveryMode = DeliveryMode.BLOCK,
        )
    }

    override suspend fun unblockSender(
        accountId: String?,
        senderEmail: String,
    ): Boolean {
        val normalized = senderEmail.trim().lowercase()
        if (normalized.isEmpty()) return false
        val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return streamRules.removeAll { rule ->
            rule.scopeKind == StreamScopeKind.SENDER &&
                rule.deliveryMode == DeliveryMode.BLOCK &&
                rule.scopeValue == normalized &&
                (normalizedAccountId == null || rule.accountId == null || rule.accountId == normalizedAccountId)
        }
    }

    override suspend fun setThreadsKeywords(
        threads: List<ThreadKey>,
        add: List<Keyword>,
        remove: List<Keyword>,
    ): List<String> {
        if (threads.isEmpty()) return emptyList()
        val seenIds = linkedSetOf<String>()
        threads.forEach { key ->
            emails.values
                .filter { it.threadId == key.threadId && emailMailbox[it.id] == key.mailboxId }
                .forEach { seenIds += it.id }
        }
        if (seenIds.isEmpty()) return emptyList()
        val changedIds = mutableListOf<String>()
        val affectedMailboxes = mutableSetOf<String>()
        val touchedThreads = mutableSetOf<Pair<String, String>>()
        seenIds.forEach { id ->
            val current = emails[id] ?: return@forEach
            val wasPinned = id in pinnedEmailIds
            val nextPinned =
                when {
                    Keyword.PINNED in add -> true
                    Keyword.PINNED in remove -> false
                    else -> wasPinned
                }
            val updated =
                current.copy(
                    isSeen =
                        when {
                            Keyword.SEEN in add -> true
                            Keyword.SEEN in remove -> false
                            else -> current.isSeen
                        },
                    isFlagged =
                        when {
                            Keyword.FLAGGED in add -> true
                            Keyword.FLAGGED in remove -> false
                            else -> current.isFlagged
                        },
                    isAnswered =
                        when {
                            Keyword.ANSWERED in add -> true
                            Keyword.ANSWERED in remove -> false
                            else -> current.isAnswered
                        },
                )
            if (updated != current || nextPinned != wasPinned) {
                emails[id] = updated
                if (nextPinned) pinnedEmailIds += id else pinnedEmailIds -= id
                changedIds += id
                emailMailbox[id]?.let { mbId ->
                    affectedMailboxes += mbId
                    touchedThreads += mbId to current.threadId
                }
            }
        }
        touchedThreads.forEach { (mbId, tid) -> refreshFakePinnedAt(mbId, tid) }
        if (changedIds.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(affectedMailboxes.toList()))
        }
        return changedIds
    }

    override suspend fun moveThread(
        mailboxId: String,
        threadId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation {
        val ids = emails.values.filter { it.threadId == threadId && emailMailbox[it.id] == mailboxId }.map { it.id }
        return moveEmails(ids, mailboxId, destination, holdMs)
    }

    override suspend fun moveThreads(
        threads: List<ThreadKey>,
        destination: Destination,
        holdMs: Int,
    ): List<ThreadRelocation> {
        if (threads.isEmpty()) return emptyList()
        val moves =
            threads.map { key ->
                val ids =
                    emails.values
                        .filter { it.threadId == key.threadId && emailMailbox[it.id] == key.mailboxId }
                        .map { it.id }
                EmailMove(emailIds = ids, fromMailboxId = key.mailboxId, destination = destination)
            }
        val relocations = moveEmailsBatch(moves, holdMs)
        return threads.zip(relocations).map { (key, rel) ->
            ThreadRelocation(
                mailboxId = key.mailboxId,
                emailIds = rel.emailIds,
                targetMailboxId = rel.targetMailboxId,
            )
        }
    }

    override suspend fun moveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        destination: Destination,
        holdMs: Int,
    ): Relocation {
        val fromMb = mailboxes.firstOrNull { it.id == fromMailboxId }
        val targetId = resolveTargetMailboxId(fromMb, destination)
        val moved = mutableListOf<String>()
        val targetIsInbox = targetId != null && mailboxes.firstOrNull { it.id == targetId }?.role == MailboxRole.INBOX
        emailIds.forEach { id ->
            if (id in emails) {
                if (targetId != null) {
                    emailMailbox[id] = targetId
                    if (targetIsInbox) {
                        emails[id]?.threadId?.let { mutedThreadIds.remove(it) }
                    }
                } else {
                    emails.remove(id)
                    emailMailbox.remove(id)
                }
                moved += id
            }
        }
        recomputeMailboxCounts()
        val affected = listOfNotNull(fromMailboxId, targetId).distinct()
        _events.tryEmit(CoreEvent.MailboxesChanged(affected))
        return Relocation(emailIds = moved, targetMailboxId = targetId)
    }

    override suspend fun moveEmailsBatch(
        moves: List<EmailMove>,
        holdMs: Int,
    ): List<Relocation> {
        if (moves.isEmpty()) return emptyList()
        val affected = LinkedHashSet<String>()
        val relocations =
            moves.map { move ->
                val fromMb = mailboxes.firstOrNull { it.id == move.fromMailboxId }
                val targetId = resolveTargetMailboxId(fromMb, move.destination)
                if (move.emailIds.isEmpty() || targetId == move.fromMailboxId) {
                    return@map Relocation(emailIds = move.emailIds, targetMailboxId = targetId)
                }
                val moved = mutableListOf<String>()
                val targetIsInbox = targetId != null && mailboxes.firstOrNull { it.id == targetId }?.role == MailboxRole.INBOX
                move.emailIds.forEach { id ->
                    if (id in emails && emailMailbox[id] == move.fromMailboxId) {
                        if (targetId != null) {
                            emailMailbox[id] = targetId
                            if (targetIsInbox) {
                                emails[id]?.threadId?.let { mutedThreadIds.remove(it) }
                            }
                        } else {
                            emails.remove(id)
                            emailMailbox.remove(id)
                        }
                        moved += id
                    }
                }
                if (moved.isNotEmpty()) {
                    affected += move.fromMailboxId
                    if (targetId != null) affected += targetId
                }
                Relocation(emailIds = moved, targetMailboxId = targetId)
            }
        if (affected.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(affected.toList()))
        }
        return relocations
    }

    override suspend fun emptyMailbox(mailboxId: String) {
        val mailbox =
            mailboxes.firstOrNull { it.id == mailboxId }
                ?: throw MailCoreException.NotFound()
        if (mailbox.role != MailboxRole.TRASH && mailbox.role != MailboxRole.JUNK) {
            throw MailCoreException.InvalidInput("only trash or junk mailboxes can be emptied")
        }
        val toRemove = emailMailbox.filterValues { it == mailboxId }.keys.toList()
        toRemove.forEach { id ->
            emails.remove(id)
            emailMailbox.remove(id)
        }
        recomputeMailboxCounts()
        _events.tryEmit(CoreEvent.MailboxesChanged(listOf(mailboxId)))
    }

    private fun resolveTargetMailboxId(
        fromMb: Mailbox?,
        destination: Destination,
    ): String? =
        when (destination) {
            is Destination.Mailbox -> {
                val targetMb = mailboxes.firstOrNull { it.id == destination.mailboxId }
                if (fromMb != null && targetMb != null && targetMb.accountId != fromMb.accountId) {
                    throw MailCoreException.InvalidInput("destination mailbox belongs to a different account")
                }
                destination.mailboxId
            }

            Destination.Inbox -> {
                mailboxes.firstOrNull { it.accountId == fromMb?.accountId && it.role == MailboxRole.INBOX }?.id
            }

            Destination.Archive -> {
                mailboxes.firstOrNull { it.accountId == fromMb?.accountId && it.role == MailboxRole.ARCHIVE }?.id
            }

            Destination.Junk -> {
                mailboxes.firstOrNull { it.accountId == fromMb?.accountId && it.role == MailboxRole.JUNK }?.id
            }

            Destination.Trash -> {
                if (fromMb?.role == MailboxRole.TRASH || fromMb?.role == MailboxRole.JUNK) {
                    throw MailCoreException.InvalidInput(
                        "cannot move to trash from trash or junk; use permanent delete",
                    )
                }
                mailboxes.firstOrNull { it.accountId == fromMb?.accountId && it.role == MailboxRole.TRASH }?.id
                    ?: throw MailCoreException.InvalidInput("no trash mailbox; use permanent delete")
            }

            Destination.PermanentDelete -> {
                null
            }
        }

    val deletedDraftIds = mutableListOf<String>()

    override suspend fun send(draft: Draft) {
        sentDrafts += draft
        val affected = mutableListOf<String>()
        draft.inReplyToEmailId?.let { replyEmailId ->
            emails[replyEmailId]?.threadId?.let { threadId ->
                if (mutedThreadIds.remove(threadId)) {
                    emailMailbox[replyEmailId]?.let { affected += it }
                }
            }
        }
        draft.draftEmailId?.let { oldId ->
            emailMailbox.remove(oldId)?.let { affected += it }
            emails.remove(oldId)
            bodies.remove(oldId)
        }
        val sentMb = mailboxes.firstOrNull { it.accountId == draft.accountId && it.role == MailboxRole.SENT }
        if (sentMb != null) {
            val id = idCounter.incrementAndGet().toString()
            val account = accounts.firstOrNull { it.id == draft.accountId }
            val sender = draft.from ?: Address(account?.displayName, account?.email ?: "me@example.com")
            val email =
                EmailSummary(
                    id = id,
                    accountId = draft.accountId,
                    threadId = draft.inReplyToEmailId?.let { emails[it]?.threadId } ?: id,
                    subject = draft.subject,
                    from = listOf(sender),
                    to = draft.to,
                    cc = draft.cc,
                    replyTo = listOfNotNull(draft.replyTo),
                    preview = draft.bodyText.take(120),
                    receivedAt = System.currentTimeMillis().toDouble(),
                    isSeen = true,
                )
            emails[id] = email
            emailMailbox[id] = sentMb.id
            bodies[id] = RenderedBody(html = draft.bodyHtml, text = draft.bodyText)
            affected += sentMb.id
        }
        if (affected.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(affected.distinct()))
        }
    }

    private data class FakeOutboxEntry(
        val message: OutboxMessage,
        val draft: Draft,
        val editPaused: Boolean = false,
    )

    fun isOutboxEditPaused(opId: String): Boolean = outboxEntries.firstOrNull { it.message.id == opId }?.editPaused == true

    private val outboxEntries = mutableListOf<FakeOutboxEntry>()

    fun enqueueFakeOutbox(
        draft: Draft,
        status: OutboxStatus = OutboxStatus.QUEUED,
        lastError: String? = null,
        inFlight: Boolean = false,
        scheduledAt: Long? = null,
    ): OutboxMessage {
        val id = idCounter.incrementAndGet().toString()
        val recipients = (draft.to + draft.cc + draft.bcc).map { it.email }
        val message =
            OutboxMessage(
                id = id,
                accountId = draft.accountId,
                recipients = recipients,
                subject = draft.subject,
                createdAt = System.currentTimeMillis(),
                scheduledAt = scheduledAt,
                status = status,
                attempts = if (status == OutboxStatus.FAILED) 1 else 0,
                lastError = lastError,
                inFlight = inFlight,
            )
        outboxEntries.add(FakeOutboxEntry(message = message, draft = draft))
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = draft.accountId,
                failedCount = failedCount,
                failedOpId = if (status == OutboxStatus.FAILED) id else null,
                failedSubject = if (status == OutboxStatus.FAILED) draft.subject else null,
                failedRecipient = if (status == OutboxStatus.FAILED) recipients.firstOrNull() else null,
                errorMessage = if (status == OutboxStatus.FAILED) lastError else null,
            ),
        )
        return message
    }

    override suspend fun scheduleSend(
        draft: Draft,
        scheduledAt: Long,
    ): String {
        if (scheduledAt <= System.currentTimeMillis()) {
            throw MailCoreException.InvalidInput("scheduled time must be in the future")
        }
        val followUpAt = draft.followUpAt
        if (followUpAt != null && followUpAt <= scheduledAt) {
            throw MailCoreException.InvalidInput("follow-up reminder must be after scheduled send time")
        }
        draft.draftEmailId?.let { oldId ->
            emailMailbox.remove(oldId)
            emails.remove(oldId)
            bodies.remove(oldId)
            recomputeMailboxCounts()
        }
        val msg =
            enqueueFakeOutbox(
                draft = draft,
                status = OutboxStatus.SCHEDULED,
                scheduledAt = scheduledAt,
            )
        return msg.id
    }

    override suspend fun rescheduleOutboxMessage(
        opId: String,
        scheduledAt: Long,
    ) {
        if (scheduledAt <= System.currentTimeMillis()) {
            throw MailCoreException.InvalidInput("scheduled time must be in the future")
        }
        val idx = outboxEntries.indexOfFirst { it.message.id == opId }
        if (idx < 0) throw MailCoreException.NotFound()
        val entry = outboxEntries[idx]
        if (entry.message.inFlight) {
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        if (entry.message.status == OutboxStatus.FAILED) {
            throw MailCoreException.InvalidInput("failed sends cannot be rescheduled")
        }
        val followUpAt = entry.draft.followUpAt
        if (followUpAt != null && followUpAt <= scheduledAt) {
            throw MailCoreException.InvalidInput("follow-up reminder must be after scheduled send time")
        }
        outboxEntries[idx] =
            entry.copy(
                message =
                    entry.message.copy(
                        scheduledAt = scheduledAt,
                        status = OutboxStatus.SCHEDULED,
                    ),
            )
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun cancelScheduledSend(
        opId: String,
        attachmentDirectory: String,
    ) {
        val idx = outboxEntries.indexOfFirst { it.message.id == opId }
        if (idx < 0) throw MailCoreException.NotFound()
        val entry = outboxEntries[idx]
        if (entry.message.inFlight) {
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        outboxEntries.removeAt(idx)
        saveDraft(entry.draft.copy(draftEmailId = null))
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun nextScheduledSendAt(): Long? =
        outboxEntries
            .asSequence()
            .filter { !it.editPaused }
            .map { it.message }
            .filter { it.status == OutboxStatus.SCHEDULED && !it.inFlight }
            .mapNotNull { it.scheduledAt }
            .minOrNull()

    override suspend fun drainDueSends(budgetMs: Int) {
        val now = System.currentTimeMillis()
        val due =
            outboxEntries.filter { entry ->
                val scheduledAt = entry.message.scheduledAt
                !entry.editPaused &&
                    entry.message.status == OutboxStatus.SCHEDULED &&
                    !entry.message.inFlight &&
                    scheduledAt != null &&
                    scheduledAt <= now
            }
        for (entry in due) {
            outboxEntries.remove(entry)
            send(entry.draft)
        }
        if (due.isNotEmpty()) {
            val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
            _events.tryEmit(CoreEvent.OutboxChanged(accountId = null, failedCount = failedCount))
        }
    }

    override suspend fun listOutbox(accountId: String?): List<OutboxMessage> =
        outboxEntries
            .asSequence()
            .map { it.message }
            .filter { accountId == null || it.accountId == accountId }
            .sortedWith(
                compareByDescending<OutboxMessage> { it.status == OutboxStatus.FAILED }
                    .thenByDescending { it.createdAt },
            ).toList()

    override suspend fun retryOutboxMessage(opId: String) {
        val idx = outboxEntries.indexOfFirst { it.message.id == opId }
        if (idx < 0) throw MailCoreException.NotFound()
        val entry = outboxEntries[idx]
        if (entry.message.inFlight) {
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        outboxEntries[idx] =
            entry.copy(
                message =
                    entry.message.copy(
                        status = OutboxStatus.QUEUED,
                        attempts = 0,
                        lastError = null,
                    ),
            )
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun retryOutboxMessages(opIds: List<String>) {
        if (opIds.isEmpty()) return
        val targetIds = opIds.toSet()
        val affectedAccounts = linkedSetOf<String>()
        for (idx in outboxEntries.indices) {
            val entry = outboxEntries[idx]
            if (entry.message.id !in targetIds || entry.message.inFlight || entry.editPaused) {
                continue
            }
            outboxEntries[idx] =
                entry.copy(
                    message =
                        entry.message.copy(
                            status = OutboxStatus.QUEUED,
                            attempts = 0,
                            lastError = null,
                        ),
                )
            affectedAccounts += entry.message.accountId
        }
        if (affectedAccounts.isEmpty()) {
            for (opId in opIds) {
                val entry = outboxEntries.firstOrNull { it.message.id == opId } ?: throw MailCoreException.NotFound()
                if (entry.message.inFlight) {
                    throw MailCoreException.InvalidInput("send is currently in progress")
                }
                if (entry.editPaused) {
                    throw MailCoreException.InvalidInput("message is currently being edited")
                }
            }
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = affectedAccounts.singleOrNull(),
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun cancelOutboxMessage(opId: String) {
        val idx = outboxEntries.indexOfFirst { it.message.id == opId }
        if (idx < 0) throw MailCoreException.NotFound()
        val entry = outboxEntries[idx]
        if (entry.message.inFlight) {
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        outboxEntries.removeAt(idx)
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun editOutboxMessage(
        opId: String,
        attachmentDirectory: String,
    ): Draft {
        val idx = outboxEntries.indexOfFirst { it.message.id == opId }
        if (idx < 0) throw MailCoreException.NotFound()
        val entry = outboxEntries[idx]
        if (entry.message.inFlight) {
            throw MailCoreException.InvalidInput("send is currently in progress")
        }
        if (entry.editPaused) {
            throw MailCoreException.InvalidInput("message is currently being edited")
        }
        outboxEntries[idx] = entry.copy(editPaused = true)
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
        return entry.draft
    }

    override suspend fun releaseOutboxEdit(opId: String) {
        val idx = outboxEntries.indexOfFirst { it.message.id == opId && it.editPaused }
        if (idx < 0) return
        val entry = outboxEntries[idx]
        val now = System.currentTimeMillis()
        val scheduledAt = entry.message.scheduledAt
        val overdueScheduled =
            entry.message.status != OutboxStatus.FAILED &&
                scheduledAt != null &&
                scheduledAt <= now
        val updatedMessage =
            if (overdueScheduled) {
                entry.message.copy(
                    status = OutboxStatus.FAILED,
                    lastError = "scheduled send time passed while editing",
                )
            } else {
                entry.message
            }
        outboxEntries[idx] = entry.copy(message = updatedMessage, editPaused = false)
        val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
        _events.tryEmit(
            CoreEvent.OutboxChanged(
                accountId = entry.message.accountId,
                failedCount = failedCount,
            ),
        )
    }

    override suspend fun commitOutboxEditSend(
        opId: String,
        draft: Draft,
    ) {
        val removed = outboxEntries.firstOrNull { it.message.id == opId }
        outboxEntries.removeAll { it.message.id == opId }
        send(draft)
        if (removed != null) {
            val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
            _events.tryEmit(
                CoreEvent.OutboxChanged(
                    accountId = removed.message.accountId,
                    failedCount = failedCount,
                ),
            )
        }
    }

    override suspend fun commitOutboxEditScheduleSend(
        opId: String,
        draft: Draft,
        scheduledAt: Long,
    ): String {
        if (scheduledAt <= System.currentTimeMillis()) {
            throw MailCoreException.InvalidInput("scheduled time must be in the future")
        }
        outboxEntries.removeAll { it.message.id == opId }
        return scheduleSend(draft, scheduledAt)
    }

    override suspend fun commitOutboxEditSaveDraft(
        opId: String,
        draft: Draft,
    ) {
        val removed = outboxEntries.firstOrNull { it.message.id == opId }
        outboxEntries.removeAll { it.message.id == opId }
        saveDraft(draft)
        if (removed != null) {
            val failedCount = outboxEntries.count { it.message.status == OutboxStatus.FAILED }
            _events.tryEmit(
                CoreEvent.OutboxChanged(
                    accountId = removed.message.accountId,
                    failedCount = failedCount,
                ),
            )
        }
    }

    override suspend fun saveDraft(draft: Draft) {
        savedDrafts += draft
        val affected = mutableListOf<String>()
        draft.draftEmailId?.let { oldId ->
            emailMailbox.remove(oldId)?.let { affected += it }
            emails.remove(oldId)
            bodies.remove(oldId)
        }
        val draftsMb = mailboxes.firstOrNull { it.accountId == draft.accountId && it.role == MailboxRole.DRAFTS }
        val id = idCounter.incrementAndGet().toString()
        if (draftsMb != null) {
            val account = accounts.firstOrNull { it.id == draft.accountId }
            val sender = draft.from ?: Address(account?.displayName, account?.email ?: "me@example.com")
            val threadId = draft.inReplyToEmailId?.let { emails[it]?.threadId } ?: id
            val email =
                EmailSummary(
                    id = id,
                    accountId = draft.accountId,
                    threadId = threadId,
                    subject = draft.subject,
                    from = listOf(sender),
                    to = draft.to,
                    cc = draft.cc,
                    replyTo = listOfNotNull(draft.replyTo),
                    preview = draft.bodyText.take(120),
                    receivedAt = System.currentTimeMillis().toDouble(),
                    isSeen = true,
                    isDraft = true,
                    hasAttachment = draft.attachments.isNotEmpty(),
                )
            emails[id] = email
            emailMailbox[id] = draftsMb.id
            bodies[id] =
                RenderedBody(
                    html = draft.bodyHtml,
                    text = draft.bodyText,
                    bcc = draft.bcc,
                    attachments =
                        draft.attachments.mapIndexed { idx, att ->
                            Attachment(
                                index = idx,
                                filename = att.filename,
                                mimeType = att.mimeType,
                                size = 0.0,
                            )
                        },
                )
            affected += draftsMb.id
        }
        if (affected.isNotEmpty()) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(affected.distinct()))
        }
        _events.tryEmit(CoreEvent.DraftSaved(draft.accountId, id))
    }

    override suspend fun deleteDraft(
        accountId: String,
        emailId: String,
    ) {
        deletedDraftIds += emailId
        val mbId = emailMailbox.remove(emailId)
        emails.remove(emailId)
        bodies.remove(emailId)
        if (mbId != null) {
            recomputeMailboxCounts()
            _events.tryEmit(CoreEvent.MailboxesChanged(listOf(mbId)))
        }
    }

    override fun syncNow(accountId: String?) {
        syncNowCalls++
        val targetAccounts = if (accountId != null) listOf(accountId) else accounts.map { it.id }
        targetAccounts.forEach { id ->
            _events.tryEmit(CoreEvent.SyncState(id, SyncStatus.Idle(System.currentTimeMillis().toDouble())))
        }
    }

    override suspend fun openMailbox(mailboxId: String) = Unit

    override suspend fun loadOlder(mailboxId: String) = Unit

    override fun onForeground() {
        isForeground = true
    }

    override fun onBackground() {
        isForeground = false
    }

    override fun setBackgroundWatch(enabled: Boolean) {
        backgroundWatchEnabled = enabled
    }

    override suspend fun listTemplates(accountId: String?): List<EmailTemplate> {
        val scoped = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return templates
            .filter { scoped == null || it.accountId == null || it.accountId == scoped }
            .sortedWith(
                compareByDescending<EmailTemplate> { it.usageCount }
                    .thenByDescending { it.updatedAt }
                    .thenByDescending { it.id.toLongOrNull() ?: 0L },
            )
    }

    override suspend fun createTemplate(
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) {
            throw MailCoreException.InvalidInput("template title cannot be empty")
        }
        val now = System.currentTimeMillis()
        val template =
            EmailTemplate(
                id = idCounter.incrementAndGet().toString(),
                title = trimmedTitle,
                subject = subject?.trim()?.takeIf { it.isNotEmpty() },
                body = body,
                accountId = accountId?.trim()?.takeIf { it.isNotEmpty() },
                usageCount = 0L,
                createdAt = now,
                updatedAt = now,
            )
        templates += template
        return template
    }

    override suspend fun updateTemplate(
        id: String,
        title: String,
        subject: String?,
        body: String,
        accountId: String?,
    ): EmailTemplate {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) {
            throw MailCoreException.InvalidInput("template title cannot be empty")
        }
        val index = templates.indexOfFirst { it.id == id }
        if (index < 0) throw MailCoreException.NotFound()
        val existing = templates[index]
        val updated =
            existing.copy(
                title = trimmedTitle,
                subject = subject?.trim()?.takeIf { it.isNotEmpty() },
                body = body,
                accountId = accountId?.trim()?.takeIf { it.isNotEmpty() },
                updatedAt = System.currentTimeMillis(),
            )
        templates[index] = updated
        return updated
    }

    override suspend fun deleteTemplate(id: String): Boolean = templates.removeAll { it.id == id }

    override suspend fun incrementTemplateUsage(id: String): EmailTemplate {
        val index = templates.indexOfFirst { it.id == id }
        if (index < 0) throw MailCoreException.NotFound()
        val existing = templates[index]
        val updated =
            existing.copy(
                usageCount = existing.usageCount + 1L,
                updatedAt = System.currentTimeMillis(),
            )
        templates[index] = updated
        return updated
    }

    override suspend fun listInboxRules(accountId: String?): List<InboxRule> {
        val scoped = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return inboxRules
            .filter { scoped == null || it.accountId == null || it.accountId == scoped }
            .sortedWith(compareBy<InboxRule> { it.priority }.thenBy { it.id.toLongOrNull() ?: 0L })
    }

    override suspend fun createInboxRule(input: InboxRuleInput): InboxRule {
        val normalized = validateInboxRuleInput(input)
        val now = System.currentTimeMillis()
        val nextPriority = (inboxRules.maxOfOrNull { it.priority } ?: -1) + 1
        val rule =
            InboxRule(
                id = idCounter.incrementAndGet().toString(),
                name = normalized.name,
                accountId = normalized.accountId,
                priority = nextPriority,
                enabled = normalized.enabled,
                matchMode = normalized.matchMode,
                stopProcessing = normalized.stopProcessing,
                conditions = normalized.conditions,
                actions = normalized.actions,
                createdAt = now,
                updatedAt = now,
            )
        inboxRules += rule
        return rule
    }

    override suspend fun updateInboxRule(
        id: String,
        input: InboxRuleInput,
    ): InboxRule {
        val normalized = validateInboxRuleInput(input)
        val index = inboxRules.indexOfFirst { it.id == id }
        if (index < 0) throw MailCoreException.NotFound()
        val existing = inboxRules[index]
        val updated =
            existing.copy(
                name = normalized.name,
                accountId = normalized.accountId,
                enabled = normalized.enabled,
                matchMode = normalized.matchMode,
                stopProcessing = normalized.stopProcessing,
                conditions = normalized.conditions,
                actions = normalized.actions,
                updatedAt = System.currentTimeMillis(),
            )
        inboxRules[index] = updated
        return updated
    }

    override suspend fun setInboxRuleEnabled(
        id: String,
        enabled: Boolean,
    ): InboxRule {
        val index = inboxRules.indexOfFirst { it.id == id }
        if (index < 0) throw MailCoreException.NotFound()
        val updated =
            inboxRules[index].copy(
                enabled = enabled,
                updatedAt = System.currentTimeMillis(),
            )
        inboxRules[index] = updated
        return updated
    }

    override suspend fun reorderInboxRules(orderedIds: List<String>): List<InboxRule> {
        val byId = inboxRules.associateBy { it.id }
        val ordered = mutableListOf<InboxRule>()
        val seen = mutableSetOf<String>()
        for (id in orderedIds) {
            val rule = byId[id] ?: continue
            if (seen.add(id)) ordered += rule
        }
        for (rule in inboxRules.sortedWith(compareBy<InboxRule> { it.priority }.thenBy { it.id.toLongOrNull() ?: 0L })) {
            if (seen.add(rule.id)) ordered += rule
        }
        val now = System.currentTimeMillis()
        inboxRules.clear()
        ordered.forEachIndexed { idx, rule ->
            inboxRules += rule.copy(priority = idx, updatedAt = now)
        }
        return inboxRules.toList()
    }

    override suspend fun deleteInboxRule(id: String): Boolean = inboxRules.removeAll { it.id == id }

    override suspend fun runInboxRule(id: String): InboxRuleRunResult {
        if (inboxRules.none { it.id == id }) throw MailCoreException.NotFound()
        return nextInboxRuleRunResult ?: InboxRuleRunResult()
    }

    override suspend fun runAllInboxRules(): InboxRuleRunResult = nextInboxRuleRunResult ?: InboxRuleRunResult()

    override suspend fun undoInboxRuleRun(entries: List<InboxRuleUndoEntry>): Int {
        undoneInboxRuleEntries += entries
        return entries.size
    }

    private fun validateInboxRuleInput(input: InboxRuleInput): InboxRuleInput {
        val trimmedName = input.name.trim()
        if (trimmedName.isEmpty()) {
            throw MailCoreException.InvalidInput("rule name cannot be empty")
        }
        val normalizedConditions =
            input.conditions.map { condition ->
                when (condition) {
                    is InboxRuleCondition.FromContains -> {
                        val trimmed = condition.value.trim()
                        if (trimmed.isEmpty()) throw MailCoreException.InvalidInput("rule condition value cannot be empty")
                        InboxRuleCondition.FromContains(trimmed)
                    }

                    is InboxRuleCondition.FromEquals -> {
                        val trimmed = condition.value.trim()
                        if (trimmed.isEmpty()) throw MailCoreException.InvalidInput("rule condition value cannot be empty")
                        InboxRuleCondition.FromEquals(trimmed)
                    }

                    is InboxRuleCondition.ToOrCcContains -> {
                        val trimmed = condition.value.trim()
                        if (trimmed.isEmpty()) throw MailCoreException.InvalidInput("rule condition value cannot be empty")
                        InboxRuleCondition.ToOrCcContains(trimmed)
                    }

                    is InboxRuleCondition.SubjectContains -> {
                        val trimmed = condition.value.trim()
                        if (trimmed.isEmpty()) throw MailCoreException.InvalidInput("rule condition value cannot be empty")
                        InboxRuleCondition.SubjectContains(trimmed)
                    }

                    InboxRuleCondition.HasAttachment -> {
                        InboxRuleCondition.HasAttachment
                    }
                }
            }
        if (normalizedConditions.isEmpty()) {
            throw MailCoreException.InvalidInput("rule must have at least one valid condition")
        }
        if (input.actions.isEmpty()) {
            throw MailCoreException.InvalidInput("rule must have at least one action")
        }
        return input.copy(
            name = trimmedName,
            accountId = input.accountId?.trim()?.takeIf { it.isNotEmpty() },
            conditions = normalizedConditions,
        )
    }
}
