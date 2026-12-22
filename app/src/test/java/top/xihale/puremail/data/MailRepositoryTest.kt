package top.xihale.puremail.data

import app.cash.turbine.test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MailRepositoryTest {

    @Test
    fun `boot loads accounts, unlocks stored secrets, and flags missing secrets`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "secret-1", "acc-1-smtp" to "smtp-1"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        assertTrue(repo.isBooted.value)
        assertEquals(2, repo.accounts.value.size)
        assertTrue(repo.mailboxes.value.isNotEmpty())
        assertEquals("secret-1", gateway.unlockedAccounts["acc-1"])
        assertEquals("smtp-1", gateway.unlockedSmtp["acc-1"])
        assertEquals(setOf("acc-2"), repo.authRequiredAccountIds.value)
    }

    @Test
    fun `core events update sync state, rotate OAuth secret, and emit errors`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        gateway.emitEvent(CoreEvent.SyncState("acc-1", SyncStatus.Syncing))
        gateway.emitEvent(CoreEvent.SecretChanged("acc-2", "rotated-oauth-token"))
        runCurrent()

        assertEquals(SyncStatus.Syncing, repo.syncStates.value["acc-1"])
        assertEquals("rotated-oauth-token", secrets.getAccountSecret("acc-2"))
        assertFalse("acc-2" in repo.authRequiredAccountIds.value)

        repo.lastError.test {
            gateway.emitEvent(CoreEvent.OpFailed("acc-1", "IMAP timeout"))
            runCurrent()
            assertEquals("IMAP timeout", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `addAccount persists secrets and removeAccount cleans them up`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val added = repo.addAccount(
            config = AccountConfig(
                email = "test@example.com",
                displayName = "Test User",
                username = "test@example.com",
                imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            ),
            secret = "imap-pass",
            smtpSecret = "smtp-pass",
        )

        assertEquals("imap-pass", secrets.getAccountSecret(added.id))
        assertEquals("smtp-pass", secrets.getSmtpSecret(added.id))
        assertEquals(1, repo.accounts.value.size)

        repo.removeAccount(added.id)
        assertNull(secrets.getAccountSecret(added.id))
        assertNull(secrets.getSmtpSecret(added.id))
        assertTrue(repo.accounts.value.isEmpty())
    }

    @Test
    fun `moveThreadWithUndo moves thread and restores it when undone`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val initialInbox = repo.listThreads(ThreadScope.Mailbox("1")).threads
        val targetThread = initialInbox.first()

        repo.moveThreadWithUndo(
            mailboxId = "1",
            threadId = targetThread.threadId,
            destination = Destination.Archive,
        )

        assertNotNull(undo.activeEntry.value)
        val afterMove = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertFalse(afterMove.any { it.threadId == targetThread.threadId })

        assertTrue(undo.undo())
        val afterUndo = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertTrue(afterUndo.any { it.threadId == targetThread.threadId })
    }

    @Test
    fun `boot is idempotent across concurrent and repeated calls`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val listAccountsCalls = AtomicInteger(0)
        val unlockCalls = AtomicInteger(0)
        val countingGateway = object : MailCoreGateway by delegate {
            override suspend fun listAccounts(): List<Account> {
                listAccountsCalls.incrementAndGet()
                return delegate.listAccounts()
            }

            override fun unlockAccount(accountId: String, secret: String) {
                unlockCalls.incrementAndGet()
                delegate.unlockAccount(accountId, secret)
            }
        }
        val secrets = InMemorySecretStore(mapOf("acc-1" to "secret-1", "acc-2" to "secret-2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(countingGateway, secrets, settings, undo, backgroundScope)

        listOf(
            async { repo.boot() },
            async { repo.boot() },
            async { repo.boot() },
        ).awaitAll()
        repo.boot()
        runCurrent()

        assertTrue(repo.isBooted.value)
        assertEquals(1, listAccountsCalls.get())
        assertEquals(2, unlockCalls.get())
    }

    @Test
    fun `MailboxesChanged emits affected mailbox IDs on mailboxChanges`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        repo.mailboxChanges.test {
            gateway.emitEvent(CoreEvent.MailboxesChanged(listOf("2", "4")))
            runCurrent()
            assertEquals(setOf("2", "4"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `autoSyncNewAccountToPushRelay defaults on and syncs newly added password account`() = runTest {
        assertTrue(UserSettings().pushRelayAutoSyncNewAccounts)

        val requestCount = AtomicInteger(0)
        val requestPath = AtomicReference("")
        val requestBody = AtomicReference("")
        val requestAuth = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestCount.incrementAndGet()
            requestPath.set(exchange.requestURI.path)
            requestAuth.set(exchange.requestHeaders.getFirst("Authorization").orEmpty())
            requestBody.set(exchange.requestBody.bufferedReader().readText())
            val resp = """{"ok":true}""".toByteArray()
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val secrets = InMemorySecretStore(mapOf(SecretStore.PUSH_RELAY_TOKEN_KEY to "tok-123"))
            val settings = InMemorySettingsRepository(
                UserSettings(
                    pushRelayEnabled = true,
                    pushRelayUrl = baseUrl,
                    pushRelayAccountIds = emptySet(),
                    pushRelayAutoSyncNewAccounts = true,
                ),
            )
            val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
            val added = repo.addAccount(
                config = AccountConfig(
                    email = "new@example.com",
                    displayName = "New",
                    username = "new@example.com",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                ),
                secret = "app-pass-xyz",
            )
            repo.autoSyncNewAccountToPushRelay(added)

            assertTrue(added.id in settings.settings.value.pushRelayAccountIds)
            assertEquals("/v1/accounts/sync", requestPath.get())
            assertEquals("Bearer tok-123", requestAuth.get())
            assertTrue(requestBody.get().contains("new@example.com"))
            assertTrue(requestBody.get().contains("app-pass-xyz"))
            assertTrue(requestCount.get() >= 1)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `autoSyncNewAccountToPushRelay skips when disabled`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository(
            UserSettings(
                pushRelayEnabled = true,
                pushRelayUrl = "http://127.0.0.1:9",
                pushRelayAccountIds = emptySet(),
                pushRelayAutoSyncNewAccounts = false,
            ),
        )
        val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
        val added = repo.addAccount(
            config = AccountConfig(
                email = "skip@example.com",
                displayName = "Skip",
                username = "skip@example.com",
                smtpUsername = null,
                imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            ),
            secret = "pw",
        )
        repo.autoSyncNewAccountToPushRelay(added)

        assertFalse(added.id in settings.settings.value.pushRelayAccountIds)
    }

    @Test
    fun `onEmailsHandled fires on mark read, archive, delete, and move mutations`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val handledBatches = mutableListOf<List<String>>()
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
            onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
        )
        repo.boot()
        runCurrent()

        val inboxThreads = repo.listThreads(ThreadScope.Unified).threads
        assertTrue("Expected at least 4 seeded threads, got ${inboxThreads.size}", inboxThreads.size >= 4)

        // 1. setKeywords adding SEEN
        val t0 = inboxThreads[0]
        val thread0Emails = repo.threadEmails(t0.threadId, t0.mailboxId).map { it.id }
        assertTrue(thread0Emails.isNotEmpty())
        repo.setKeywords(thread0Emails, add = listOf(Keyword.SEEN))
        assertEquals(listOf(thread0Emails), handledBatches)

        // 2. setThreadKeywords adding SEEN
        handledBatches.clear()
        val t1 = inboxThreads[1]
        val thread1Emails = repo.threadEmails(t1.threadId, t1.mailboxId).map { it.id }
        assertTrue(thread1Emails.isNotEmpty())
        repo.setThreadKeywords(
            mailboxId = t1.mailboxId,
            threadId = t1.threadId,
            add = listOf(Keyword.SEEN),
        )
        assertEquals(listOf(thread1Emails), handledBatches)

        // 3. setThreadKeywords on empty/evicted thread is a graceful no-op
        handledBatches.clear()
        repo.setThreadKeywords(
            mailboxId = t0.mailboxId,
            threadId = "non-existent-thread",
            add = listOf(Keyword.SEEN),
        )
        assertTrue(handledBatches.isEmpty())

        // 4. moveThreadWithUndo (Archive)
        handledBatches.clear()
        val archiveRelocation = repo.moveThreadWithUndo(
            mailboxId = t0.mailboxId,
            threadId = t0.threadId,
            destination = Destination.Archive,
        )
        assertTrue(archiveRelocation.emailIds.isNotEmpty())
        assertEquals(listOf(archiveRelocation.emailIds), handledBatches)

        // 5. moveThreadWithUndo (Trash / delete)
        handledBatches.clear()
        val trashRelocation = repo.moveThreadWithUndo(
            mailboxId = t1.mailboxId,
            threadId = t1.threadId,
            destination = Destination.Trash,
        )
        assertTrue(trashRelocation.emailIds.isNotEmpty())
        assertEquals(listOf(trashRelocation.emailIds), handledBatches)

        // 6. moveThreadsWithUndo (batch move)
        handledBatches.clear()
        val t2 = inboxThreads[2]
        val batchRelocations = repo.moveThreadsWithUndo(
            threads = listOf(t2),
            destination = Destination.Archive,
        )
        val expectedBatchIds = batchRelocations.flatMap { it.emailIds }.distinct()
        assertTrue(expectedBatchIds.isNotEmpty())
        assertEquals(listOf(expectedBatchIds), handledBatches)

        // 7. moveEmailsWithUndo
        handledBatches.clear()
        val t3 = inboxThreads[3]
        val thread3Emails = repo.threadEmails(t3.threadId, t3.mailboxId).map { it.id }
        assertTrue(thread3Emails.isNotEmpty())
        val moveEmailsRelocation = repo.moveEmailsWithUndo(
            emailIds = thread3Emails,
            fromMailboxId = t3.mailboxId,
            destination = Destination.Junk,
        )
        assertEquals(listOf(moveEmailsRelocation.emailIds), handledBatches)
    }

    @Test
    fun `onEmailsHandled does not fire on mark unread or flag toggles`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val handledBatches = mutableListOf<List<String>>()
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
            onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
        )
        repo.boot()
        runCurrent()

        val targetThread = repo.listThreads(ThreadScope.Mailbox("1")).threads.first()
        val emailIds = repo.threadEmails(targetThread.threadId, "1").map { it.id }
        assertTrue(emailIds.isNotEmpty())

        repo.setKeywords(emailIds, remove = listOf(Keyword.SEEN))
        repo.setKeywords(emailIds, add = listOf(Keyword.FLAGGED))
        repo.setKeywords(emailIds, remove = listOf(Keyword.FLAGGED))

        repo.setThreadKeywords("1", targetThread.threadId, remove = listOf(Keyword.SEEN))
        repo.setThreadKeywords("1", targetThread.threadId, add = listOf(Keyword.FLAGGED))
        repo.setThreadKeywords("1", targetThread.threadId, remove = listOf(Keyword.FLAGGED))

        repo.markThreadUnreadWithUndo("1", targetThread.threadId)

        assertTrue("Expected no handled callbacks, got $handledBatches", handledBatches.isEmpty())
    }

    @Test
    fun `setThreadsKeywordsWithUndo only rolls back exact changed emails`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val inboxThreads = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertTrue(inboxThreads.size >= 2)
        val firstThread = inboxThreads[0]
        val secondThread = inboxThreads[1]

        // Ensure first thread is unread and second thread is already read
        repo.setThreadKeywords("1", firstThread.threadId, remove = listOf(Keyword.SEEN))
        repo.setThreadKeywords("1", secondThread.threadId, add = listOf(Keyword.SEEN))

        val changedIds = repo.setThreadsKeywordsWithUndo(
            threads = listOf(firstThread, secondThread),
            add = listOf(Keyword.SEEN),
            undoMessage = "Marked 2 as read",
        )

        // Only emails from the originally unread thread should have changed
        val firstEmailIds = repo.threadEmails(firstThread.threadId, "1").map { it.id }.toSet()
        assertEquals(firstEmailIds, changedIds.toSet())
        assertTrue(repo.threadEmails(firstThread.threadId, "1").all { it.isSeen })
        assertTrue(repo.threadEmails(secondThread.threadId, "1").all { it.isSeen })

        // Undo restores ONLY the originally unread thread; the already-read thread stays read
        assertTrue(undo.undo())
        assertTrue(repo.threadEmails(firstThread.threadId, "1").all { !it.isSeen })
        assertTrue(repo.threadEmails(secondThread.threadId, "1").all { it.isSeen })
    }

    @Test
    fun `moveThreadsWithUndo moves multiple threads atomically and restores them on undo`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val inboxThreads = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertTrue(inboxThreads.size >= 2)
        val targets = inboxThreads.take(2)
        val targetIds = targets.map { it.threadId }.toSet()

        repo.moveThreadsWithUndo(
            threads = targets,
            destination = Destination.Archive,
            undoMessage = "Archived 2 conversations",
        )

        val afterMove = repo.listThreads(ThreadScope.Mailbox("1")).threads.map { it.threadId }.toSet()
        assertTrue(targetIds.none { it in afterMove })

        assertTrue(undo.undo())
        val afterUndo = repo.listThreads(ThreadScope.Mailbox("1")).threads.map { it.threadId }.toSet()
        assertTrue(targetIds.all { it in afterUndo })
    }

    @Test
    fun `stream rule CRUD updates repository stateFlow`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val saved = repo.setStreamRule(
            accountId = "acc-1",
            scopeKind = StreamScopeKind.STREAM,
            scopeValue = "stream:alerts@ci.example.com",
            deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
        )
        assertEquals(1, repo.streamRules.value.size)
        assertEquals(DeliveryMode.SCHEDULED_DIGEST, repo.streamRules.value.first().deliveryMode)

        repo.deleteStreamRule(saved.id)
        assertTrue(repo.streamRules.value.isEmpty())
    }
}
