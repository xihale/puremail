package top.xihale.puremail.data

import app.cash.turbine.test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.cache.ThreadPageCacheKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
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
    fun `SyncState updates syncStates while slow listMailboxes is suspended`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
        val refreshStarted = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        var interceptNextListMailboxes = false

        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                if (interceptNextListMailboxes) {
                    interceptNextListMailboxes = false
                    refreshStarted.complete(Unit)
                    releaseRefresh.await()
                }
                return delegate.listMailboxes(accountId)
            }
        }
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        interceptNextListMailboxes = true
        repo.mailboxChanges.test {
            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
            runCurrent()
            assertTrue(refreshStarted.isCompleted)

            // SyncState must be delivered immediately even though listMailboxes(null) is still suspended.
            assertTrue(eventsFlow.tryEmit(CoreEvent.SyncState("acc-1", SyncStatus.Syncing)))
            runCurrent()
            assertEquals(SyncStatus.Syncing, repo.syncStates.value["acc-1"])

            releaseRefresh.complete(Unit)
            runCurrent()
            assertEquals(setOf("1"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `20 rapid MailboxesChanged events coalesce into at most 2 listMailboxes calls and emit union of IDs`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
        val listMailboxesCalls = AtomicInteger(0)
        val firstRefreshStarted = CompletableDeferred<Unit>()
        val releaseFirstRefresh = CompletableDeferred<Unit>()
        var blockFirstCall = false

        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                val callNum = listMailboxesCalls.incrementAndGet()
                if (blockFirstCall && callNum == 1) {
                    firstRefreshStarted.complete(Unit)
                    releaseFirstRefresh.await()
                }
                return delegate.listMailboxes(accountId)
            }
        }
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()
        listMailboxesCalls.set(0)
        blockFirstCall = true

        val emitted = mutableListOf<Set<String>>()
        val collector = backgroundScope.launch {
            repo.mailboxChanges.collect { emitted += it }
        }
        runCurrent()

        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("mb-0"))))
        runCurrent()
        assertTrue(firstRefreshStarted.isCompleted)

        for (i in 1 until 20) {
            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("mb-$i"))))
        }
        runCurrent()

        releaseFirstRefresh.complete(Unit)
        runCurrent()
        collector.cancel()

        assertTrue("Expected at most 2 listMailboxes calls, got ${listMailboxesCalls.get()}", listMailboxesCalls.get() <= 2)
        assertEquals(2, listMailboxesCalls.get())
        val expectedIds = (0 until 20).map { "mb-$it" }.toSet()
        assertEquals(expectedIds, emitted.flatten().toSet())
    }

    @Test
    fun `empty mailboxIds coalesced with non-empty sets invalidates all cached pages and emits emptySet`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
        val firstRefreshStarted = CompletableDeferred<Unit>()
        val releaseFirstRefresh = CompletableDeferred<Unit>()
        var blockNextCall = false

        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                if (blockNextCall) {
                    blockNextCall = false
                    firstRefreshStarted.complete(Unit)
                    releaseFirstRefresh.await()
                }
                return delegate.listMailboxes(accountId)
            }
        }
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        val emptyPage = ThreadPage(threads = emptyList(), nextCursor = null)
        val unifiedKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), null)
        val mailbox1Key = ThreadPageCacheKey(ThreadScope.Mailbox("1"), ThreadFilter(), null)
        val mailbox2Key = ThreadPageCacheKey(ThreadScope.Mailbox("2"), ThreadFilter(), null)
        val mailbox4Key = ThreadPageCacheKey(ThreadScope.Mailbox("4"), ThreadFilter(), null)

        val emitted = mutableListOf<Set<String>>()
        val collector = backgroundScope.launch {
            repo.mailboxChanges.collect { emitted += it }
        }
        runCurrent()

        // Start a first in-flight refresh for mailbox "2", then queue non-empty + empty + non-empty.
        blockNextCall = true
        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("2"))))
        runCurrent()
        assertTrue(firstRefreshStarted.isCompleted)

        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("4"))))
        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(emptyList())))
        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("2"))))
        runCurrent()

        // Populate cache right before releasing so we verify the coalesced wildcard pass clears all pages.
        repo.memoryCache.putThreadPage(unifiedKey, emptyPage)
        repo.memoryCache.putThreadPage(mailbox1Key, emptyPage)
        repo.memoryCache.putThreadPage(mailbox2Key, emptyPage)
        repo.memoryCache.putThreadPage(mailbox4Key, emptyPage)

        releaseFirstRefresh.complete(Unit)
        runCurrent()
        collector.cancel()

        assertEquals(listOf(setOf("2"), emptySet()), emitted)
        assertNull(repo.memoryCache.getThreadPage(unifiedKey))
        assertNull(repo.memoryCache.getThreadPage(mailbox1Key))
        assertNull(repo.memoryCache.getThreadPage(mailbox2Key))
        assertNull(repo.memoryCache.getThreadPage(mailbox4Key))
    }

    @Test
    fun `stale listMailboxes started before AccountsChanged does not overwrite newer mailboxes`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
        val staleRefreshStarted = CompletableDeferred<Unit>()
        val staleRefreshResponse = CompletableDeferred<List<Mailbox>>()
        val newerMailboxes = listOf(
            Mailbox("99", "acc-1", "Inbox", 0, null, MailboxRole.INBOX, true, 10, 3),
        )
        val staleMailboxes = listOf(
            Mailbox("1", "acc-1", "Stale Inbox", 0, null, MailboxRole.INBOX, true, 1, 1),
        )
        var mode = "boot"

        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> = when (mode) {
                "boot" -> delegate.listMailboxes(accountId)
                "stale" -> {
                    mode = "accountsChanged"
                    staleRefreshStarted.complete(Unit)
                    staleRefreshResponse.await()
                }
                else -> newerMailboxes
            }
        }
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        mode = "stale"
        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
        runCurrent()
        assertTrue(staleRefreshStarted.isCompleted)

        // AccountsChanged runs while the older MailboxesChanged refresh is still in flight.
        assertTrue(eventsFlow.tryEmit(CoreEvent.AccountsChanged))
        runCurrent()
        assertEquals(newerMailboxes, repo.mailboxes.value)

        // Complete the stale read and verify it does not clobber the newer mailbox list.
        staleRefreshResponse.complete(staleMailboxes)
        runCurrent()
        assertEquals(newerMailboxes, repo.mailboxes.value)
    }

    @Test
    fun `transient listMailboxes error does not cancel future mailbox refreshes`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
        val updatedMailboxes = listOf(
            Mailbox("2", "acc-1", "Sent", 0, null, MailboxRole.SENT, true, 5, 0),
        )
        var failNext = false
        var returnUpdated = false

        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("Transient SQLite busy error")
                }
                return if (returnUpdated) updatedMailboxes else delegate.listMailboxes(accountId)
            }
        }
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        failNext = true
        returnUpdated = true
        repo.mailboxChanges.test {
            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
            runCurrent()

            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("2"))))
            runCurrent()
            assertEquals(setOf("2"), awaitItem())
            assertEquals(updatedMailboxes, repo.mailboxes.value)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `benchmark 50 interleaved MailboxesChanged and SyncState events with 20ms listMailboxes delay`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 256)
        val listMailboxesCalls = AtomicInteger(0)
        val gateway = object : MailCoreGateway by delegate {
            override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

            override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                listMailboxesCalls.incrementAndGet()
                delay(20)
                return delegate.listMailboxes(accountId)
            }
        }
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
            ioDispatcher = testDispatcher,
        )
        repo.boot()
        testScheduler.advanceTimeBy(100)
        runCurrent()
        listMailboxesCalls.set(0)

        val startTime = currentTime
        var lastSyncLatencyMs = -1L
        val collector = backgroundScope.launch {
            repo.syncStates.collect { states ->
                val status = states["acc-1"] as? SyncStatus.Idle ?: return@collect
                if (status.lastSyncedAt?.toInt() == 49 && lastSyncLatencyMs < 0L) {
                    lastSyncLatencyMs = currentTime - startTime
                }
            }
        }
        runCurrent()

        // Emit first MailboxesChanged and let its refresh start so the burst arrives while a query is in flight.
        assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("mb-0"))))
        runCurrent()
        assertTrue(eventsFlow.tryEmit(CoreEvent.SyncState("acc-1", SyncStatus.Idle(0.0))))
        for (i in 1 until 50) {
            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("mb-$i"))))
            assertTrue(eventsFlow.tryEmit(CoreEvent.SyncState("acc-1", SyncStatus.Idle(i.toDouble()))))
        }
        testScheduler.advanceTimeBy(2_000)
        runCurrent()
        collector.cancel()

        assertEquals(0L, lastSyncLatencyMs)
        assertTrue("Expected at most 2 listMailboxes calls, got ${listMailboxesCalls.get()}", listMailboxesCalls.get() <= 2)
        assertEquals(SyncStatus.Idle(49.0), repo.syncStates.value["acc-1"])
    }
}
