package top.xihale.puremail.data

import app.cash.turbine.test
import com.sun.net.httpserver.HttpServer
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailMove
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.InstantStreamRule
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Relocation
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadRelocation
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.cache.ThreadPageCacheKey
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class MailRepositoryTest {
    @Test
    fun `boot loads accounts, unlocks stored secrets, and flags missing secrets`() =
        runTest {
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
    fun `core events update sync state, rotate OAuth secret, and emit errors`() =
        runTest {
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
    fun `addAccount persists secrets and removeAccount cleans them up`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            val added =
                repo.addAccount(
                    config =
                        AccountConfig(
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
    fun `moveThreadWithUndo moves thread and restores it when undone`() =
        runTest {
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
    fun `boot is idempotent across concurrent and repeated calls`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val listAccountsCalls = AtomicInteger(0)
            val unlockCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listAccounts(): List<Account> {
                        listAccountsCalls.incrementAndGet()
                        return delegate.listAccounts()
                    }

                    override fun unlockAccount(
                        accountId: String,
                        secret: String,
                    ) {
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
    fun `MailboxesChanged emits affected mailbox IDs on mailboxChanges`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val repo =
                MailRepository(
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
    fun `autoSyncNewAccountToPushRelay defaults on and syncs newly added password account`() =
        runTest {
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
                val settings =
                    InMemorySettingsRepository(
                        UserSettings(
                            pushRelayEnabled = true,
                            pushRelayUrl = baseUrl,
                            pushRelayAccountIds = emptySet(),
                            pushRelayAutoSyncNewAccounts = true,
                        ),
                    )
                val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
                val added =
                    repo.addAccount(
                        config =
                            AccountConfig(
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
    fun `autoSyncNewAccountToPushRelay skips when disabled`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val secrets = InMemorySecretStore()
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        pushRelayEnabled = true,
                        pushRelayUrl = "http://127.0.0.1:9",
                        pushRelayAccountIds = emptySet(),
                        pushRelayAutoSyncNewAccounts = false,
                    ),
                )
            val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
            val added =
                repo.addAccount(
                    config =
                        AccountConfig(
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
    fun `onEmailsHandled fires on mark read, archive, delete, and move mutations`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val handledBatches = mutableListOf<List<String>>()
            val repo =
                MailRepository(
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
            val archiveRelocation =
                repo.moveThreadWithUndo(
                    mailboxId = t0.mailboxId,
                    threadId = t0.threadId,
                    destination = Destination.Archive,
                )
            assertTrue(archiveRelocation.emailIds.isNotEmpty())
            assertEquals(listOf(archiveRelocation.emailIds), handledBatches)

            // 5. moveThreadWithUndo (Trash / delete)
            handledBatches.clear()
            val trashRelocation =
                repo.moveThreadWithUndo(
                    mailboxId = t1.mailboxId,
                    threadId = t1.threadId,
                    destination = Destination.Trash,
                )
            assertTrue(trashRelocation.emailIds.isNotEmpty())
            assertEquals(listOf(trashRelocation.emailIds), handledBatches)

            // 6. moveThreadsWithUndo (batch move)
            handledBatches.clear()
            val t2 = inboxThreads[2]
            val batchRelocations =
                repo.moveThreadsWithUndo(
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
            val moveEmailsRelocation =
                repo.moveEmailsWithUndo(
                    emailIds = thread3Emails,
                    fromMailboxId = t3.mailboxId,
                    destination = Destination.Junk,
                )
            assertEquals(listOf(moveEmailsRelocation.emailIds), handledBatches)
        }

    @Test
    fun `onEmailsHandled does not fire on mark unread or flag toggles`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val handledBatches = mutableListOf<List<String>>()
            val repo =
                MailRepository(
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
    fun `setThreadsKeywordsWithUndo only rolls back exact changed emails`() =
        runTest {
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

            val changedIds =
                repo.setThreadsKeywordsWithUndo(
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
    fun `moveThreadsWithUndo moves multiple threads atomically and restores them on undo`() =
        runTest {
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

            val afterMove =
                repo
                    .listThreads(ThreadScope.Mailbox("1"))
                    .threads
                    .map { it.threadId }
                    .toSet()
            assertTrue(targetIds.none { it in afterMove })

            assertTrue(undo.undo())
            val afterUndo =
                repo
                    .listThreads(ThreadScope.Mailbox("1"))
                    .threads
                    .map { it.threadId }
                    .toSet()
            assertTrue(targetIds.all { it in afterUndo })
        }

    @Test
    fun `stream rule CRUD updates repository stateFlow`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            val saved =
                repo.setStreamRule(
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "stream:alerts@ci.example.com",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                )
            assertEquals(1, repo.streamRules.value.size)
            assertEquals(
                DeliveryMode.SCHEDULED_DIGEST,
                repo.streamRules.value
                    .first()
                    .deliveryMode,
            )

            repo.deleteStreamRule(saved.id)
            assertTrue(repo.streamRules.value.isEmpty())
        }

    @Test
    fun `boot loads SQLite streamRules and migrates legacy DataStore streamCadences idempotently`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            // Pre-seed an existing global rule and an existing account-scoped rule in SQLite.
            delegate.setStreamRule(
                accountId = null,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:existing-global",
                deliveryMode = DeliveryMode.SILENT_IN_INBOX,
            )
            delegate.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:existing-account",
                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
            )

            var setStreamRuleCalls = 0
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setStreamRule(
                        accountId: String?,
                        scopeKind: StreamScopeKind,
                        scopeValue: String,
                        deliveryMode: DeliveryMode,
                    ): StreamRule {
                        setStreamRuleCalls++
                        return delegate.setStreamRule(accountId, scopeKind, scopeValue, deliveryMode)
                    }
                }

            val settings =
                InMemorySettingsRepository(
                    initial =
                        UserSettings(
                            streamCadences =
                                mapOf(
                                    "stream:existing-global" to StreamDeliveryCadence.INSTANT,
                                    "stream:existing-account" to StreamDeliveryCadence.INSTANT,
                                    "Stream:Migrated-Instant" to StreamDeliveryCadence.INSTANT,
                                    "stream:migrated-digest" to StreamDeliveryCadence.SCHEDULED_DIGEST,
                                    "stream:migrated-silent" to StreamDeliveryCadence.SILENT_IN_INBOX,
                                    "stream:migrated-burst" to StreamDeliveryCadence.BURST_COALESCED,
                                    "   " to StreamDeliveryCadence.INSTANT,
                                ),
                        ),
                )
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(countingGateway, InMemorySecretStore(), settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            // Only the 4 non-existing, non-blank legacy entries should be written as global rules.
            assertEquals(4, setStreamRuleCalls)
            assertTrue(
                settings.settings.value.streamCadences
                    .isEmpty(),
            )

            val rulesByKey = repo.streamRules.value.associateBy { it.accountId to it.scopeValue }
            // Existing SQLite rules must NOT be overwritten.
            assertEquals(DeliveryMode.SILENT_IN_INBOX, rulesByKey[null to "stream:existing-global"]?.deliveryMode)
            assertEquals(DeliveryMode.SCHEDULED_DIGEST, rulesByKey["acc-1" to "stream:existing-account"]?.deliveryMode)
            assertEquals(null, rulesByKey[null to "sender:existing-account"])
            // Migrated legacy stream: entries are canonicalized to sender: and imported as global (accountId = null) STREAM rules.
            assertEquals(DeliveryMode.INSTANT, rulesByKey[null to "sender:migrated-instant"]?.deliveryMode)
            assertEquals(DeliveryMode.SCHEDULED_DIGEST, rulesByKey[null to "sender:migrated-digest"]?.deliveryMode)
            assertEquals(DeliveryMode.SILENT_IN_INBOX, rulesByKey[null to "sender:migrated-silent"]?.deliveryMode)
            assertEquals(DeliveryMode.BURST_COALESCED, rulesByKey[null to "sender:migrated-burst"]?.deliveryMode)

            // Subsequent boot with a fresh repository instance skips migration cleanly and still loads SQLite rules.
            val repoSecondBoot = MailRepository(countingGateway, InMemorySecretStore(), settings, undo, backgroundScope)
            repoSecondBoot.boot()
            runCurrent()

            assertEquals(4, setStreamRuleCalls)
            assertEquals(6, repoSecondBoot.streamRules.value.size)
        }

    @Test
    fun `defaultBurstBundleConfig derives instantStreamKeys strictly from STREAM INSTANT rules`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val unbundleRecord =
                UnbundledStreamRecord(
                    accountId = "acc-1",
                    mailboxId = "1",
                    streamKey = "stream:unbundled",
                    expiresAt = System.currentTimeMillis() + SettingsRepository.DEFAULT_UNBUNDLE_TTL_MS,
                )
            val settings =
                InMemorySettingsRepository(
                    initial = UserSettings(unbundledStreams = mapOf(unbundleRecord.key to unbundleRecord)),
                )
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            repo.setStreamRule("acc-1", StreamScopeKind.STREAM, "stream:ci-alerts", DeliveryMode.INSTANT)
            repo.setStreamRule(null, StreamScopeKind.STREAM, "stream:ci-alerts", DeliveryMode.INSTANT)
            repo.setStreamRule("acc-1", StreamScopeKind.STREAM, "stream:digest-only", DeliveryMode.SCHEDULED_DIGEST)
            repo.setStreamRule("acc-1", StreamScopeKind.STREAM, "stream:silent-only", DeliveryMode.SILENT_IN_INBOX)
            repo.setStreamRule("acc-1", StreamScopeKind.STREAM, "stream:burst-only", DeliveryMode.BURST_COALESCED)
            repo.setStreamRule("acc-1", StreamScopeKind.SENDER, "alerts@example.com", DeliveryMode.INSTANT)
            repo.setStreamRule("acc-1", StreamScopeKind.DOMAIN, "example.com", DeliveryMode.INSTANT)

            val config = repo.defaultBurstBundleConfig()
            assertEquals(listOf(unbundleRecord.key), config.unbundledBundleIds)
            assertEquals(
                listOf(
                    InstantStreamRule(accountId = null, streamKey = "stream:ci-alerts"),
                    InstantStreamRule(accountId = "acc-1", streamKey = "stream:ci-alerts"),
                ),
                config.instantStreamRules,
            )

            val scopedConfig = repo.defaultBurstBundleConfig(accountId = "acc-1")
            assertEquals(
                listOf(InstantStreamRule(accountId = "acc-1", streamKey = "stream:ci-alerts")),
                scopedConfig.instantStreamRules,
            )
        }

    @Test
    fun `SyncState updates syncStates while slow listMailboxes is suspended`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val refreshStarted = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()
            var interceptNextListMailboxes = false

            val gateway =
                object : MailCoreGateway by delegate {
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
            val repo =
                MailRepository(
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
    fun `20 rapid MailboxesChanged events coalesce into at most 2 listMailboxes calls and emit union of IDs`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val listMailboxesCalls = AtomicInteger(0)
            val firstRefreshStarted = CompletableDeferred<Unit>()
            val releaseFirstRefresh = CompletableDeferred<Unit>()
            var blockFirstCall = false

            val gateway =
                object : MailCoreGateway by delegate {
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
            val repo =
                MailRepository(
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
            val collector =
                backgroundScope.launch {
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
    fun `empty mailboxIds coalesced with non-empty sets invalidates all cached pages and emits emptySet`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val firstRefreshStarted = CompletableDeferred<Unit>()
            val releaseFirstRefresh = CompletableDeferred<Unit>()
            var blockNextCall = false

            val gateway =
                object : MailCoreGateway by delegate {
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
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            runCurrent()

            val emptyPage = InboxListPage(items = emptyList(), nextCursor = null)
            val unifiedKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), null)
            val mailbox1Key = ThreadPageCacheKey(ThreadScope.Mailbox("1"), ThreadFilter(), null)
            val mailbox2Key = ThreadPageCacheKey(ThreadScope.Mailbox("2"), ThreadFilter(), null)
            val mailbox4Key = ThreadPageCacheKey(ThreadScope.Mailbox("4"), ThreadFilter(), null)

            val emitted = mutableListOf<Set<String>>()
            val collector =
                backgroundScope.launch {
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
            repo.memoryCache.putInboxListPage(unifiedKey, emptyPage)
            repo.memoryCache.putInboxListPage(mailbox1Key, emptyPage)
            repo.memoryCache.putInboxListPage(mailbox2Key, emptyPage)
            repo.memoryCache.putInboxListPage(mailbox4Key, emptyPage)

            releaseFirstRefresh.complete(Unit)
            runCurrent()
            collector.cancel()

            assertEquals(listOf(setOf("2"), emptySet()), emitted)
            assertNull(repo.memoryCache.getInboxListPage(unifiedKey))
            assertNull(repo.memoryCache.getInboxListPage(mailbox1Key))
            assertNull(repo.memoryCache.getInboxListPage(mailbox2Key))
            assertNull(repo.memoryCache.getInboxListPage(mailbox4Key))
        }

    @Test
    fun `stale listMailboxes started before AccountsChanged does not overwrite newer mailboxes`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val staleRefreshStarted = CompletableDeferred<Unit>()
            val staleRefreshResponse = CompletableDeferred<List<Mailbox>>()
            val newerMailboxes =
                listOf(
                    Mailbox("99", "acc-1", "Inbox", 0, null, MailboxRole.INBOX, true, 10, 3),
                )
            val staleMailboxes =
                listOf(
                    Mailbox("1", "acc-1", "Stale Inbox", 0, null, MailboxRole.INBOX, true, 1, 1),
                )
            var mode = "boot"

            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> =
                        when (mode) {
                            "boot" -> {
                                delegate.listMailboxes(accountId)
                            }

                            "stale" -> {
                                mode = "accountsChanged"
                                staleRefreshStarted.complete(Unit)
                                staleRefreshResponse.await()
                            }

                            else -> {
                                newerMailboxes
                            }
                        }
                }
            val repo =
                MailRepository(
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
    fun `transient listMailboxes error does not cancel future mailbox refreshes`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val updatedMailboxes =
                listOf(
                    Mailbox("2", "acc-1", "Sent", 0, null, MailboxRole.SENT, true, 5, 0),
                )
            var failNext = false
            var returnUpdated = false

            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                        if (failNext) {
                            failNext = false
                            throw IllegalStateException("Transient SQLite busy error")
                        }
                        return if (returnUpdated) updatedMailboxes else delegate.listMailboxes(accountId)
                    }
                }
            val repo =
                MailRepository(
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
    fun `benchmark 50 interleaved MailboxesChanged and SyncState events with 20ms listMailboxes delay`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 256)
            val listMailboxesCalls = AtomicInteger(0)
            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                        listMailboxesCalls.incrementAndGet()
                        delay(20)
                        return delegate.listMailboxes(accountId)
                    }
                }
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val repo =
                MailRepository(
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
            val collector =
                backgroundScope.launch {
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

    @Test
    fun `boot transitions Loading to Failed on error and recovers to Ready on retry`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldFail = true
            val attempts = AtomicInteger(0)
            val flakyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listAccounts(): List<Account> {
                        attempts.incrementAndGet()
                        if (shouldFail) {
                            throw IllegalStateException("SQLite storage unavailable")
                        }
                        return delegate.listAccounts()
                    }
                }
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            assertEquals(BootState.Loading, repo.bootState.value)
            assertFalse(repo.isBooted.value)

            // First boot fails
            val firstResult = runCatching { repo.boot() }
            assertTrue(firstResult.isFailure)
            val failed = repo.bootState.value as? BootState.Failed
            assertNotNull(failed)
            assertEquals("SQLite storage unavailable", failed?.message)
            assertFalse(repo.isBooted.value)

            // Fault clears; concurrent retries are serialized by bootMutex and only one succeeds
            shouldFail = false
            listOf(
                async { runCatching { repo.boot() } },
                async { runCatching { repo.boot() } },
                async { runCatching { repo.boot() } },
            ).awaitAll()
            runCurrent()

            assertEquals(BootState.Ready, repo.bootState.value)
            assertTrue(repo.isBooted.value)
            assertEquals(2, attempts.get())
            assertEquals(2, repo.accounts.value.size)
        }

    @Test
    fun `moveThreadsWithUndo uses single batch calls for move and undo and reloads mailboxes once`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val moveThreadsCalls = AtomicInteger(0)
            val moveThreadCalls = AtomicInteger(0)
            val moveEmailsBatchCalls = AtomicInteger(0)
            val moveEmailsCalls = AtomicInteger(0)
            val listMailboxesCalls = AtomicInteger(0)

            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                        listMailboxesCalls.incrementAndGet()
                        return delegate.listMailboxes(accountId)
                    }

                    override suspend fun moveThread(
                        mailboxId: String,
                        threadId: String,
                        destination: Destination,
                        holdMs: Int,
                    ): Relocation {
                        moveThreadCalls.incrementAndGet()
                        return delegate.moveThread(mailboxId, threadId, destination, holdMs)
                    }

                    override suspend fun moveThreads(
                        threads: List<ThreadKey>,
                        destination: Destination,
                        holdMs: Int,
                    ): List<ThreadRelocation> {
                        moveThreadsCalls.incrementAndGet()
                        return delegate.moveThreads(threads, destination, holdMs)
                    }

                    override suspend fun moveEmails(
                        emailIds: List<String>,
                        fromMailboxId: String,
                        destination: Destination,
                        holdMs: Int,
                    ): Relocation {
                        moveEmailsCalls.incrementAndGet()
                        return delegate.moveEmails(emailIds, fromMailboxId, destination, holdMs)
                    }

                    override suspend fun moveEmailsBatch(
                        moves: List<EmailMove>,
                        holdMs: Int,
                    ): List<Relocation> {
                        moveEmailsBatchCalls.incrementAndGet()
                        return delegate.moveEmailsBatch(moves, holdMs)
                    }
                }

            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot()
            runCurrent()

            val unifiedThreads = repo.listThreads(ThreadScope.Unified).threads
            assertTrue(unifiedThreads.size >= 2)
            assertTrue(unifiedThreads.map { it.accountId }.distinct().size >= 2)

            val reloadsBeforeMove = listMailboxesCalls.get()
            repo.moveThreadsWithUndo(
                threads = unifiedThreads,
                destination = Destination.Archive,
            )
            runCurrent()

            assertEquals(1, moveThreadsCalls.get())
            assertEquals(0, moveThreadCalls.get())
            assertEquals(1, listMailboxesCalls.get() - reloadsBeforeMove)
            assertTrue(repo.listThreads(ThreadScope.Unified).threads.isEmpty())

            val reloadsBeforeUndo = listMailboxesCalls.get()
            assertTrue(undo.undo())
            runCurrent()

            assertEquals(1, moveEmailsBatchCalls.get())
            assertEquals(0, moveEmailsCalls.get())
            assertEquals(1, listMailboxesCalls.get() - reloadsBeforeUndo)
            assertEquals(
                unifiedThreads.map { it.key }.toSet(),
                repo
                    .listThreads(ThreadScope.Unified)
                    .threads
                    .map { it.key }
                    .toSet(),
            )
        }

    @Test
    fun `sendWithUndo delays gateway send until hold expires and cancels on undo`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore(mapOf("acc-1" to "s1"))
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            val draft1 =
                Draft(
                    accountId = "acc-1",
                    to = listOf(Address(name = "Alice", email = "alice@example.com")),
                    subject = "Hold and send",
                    bodyText = "Hello",
                )
            repo.sendWithUndo(draft1, holdMs = 5_000L)
            assertEquals(0, gateway.sentDrafts.size)
            assertEquals(MailRepository.DEFAULT_SENDING_UNDO_MESSAGE, undo.activeEntry.value?.message)
            assertTrue(undo.activeEntry.value?.showProgress == true)

            advanceTimeBy(5_001L)
            runCurrent()
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals("Hold and send", gateway.sentDrafts.first().subject)

            var undoInvoked = false
            val draft2 = draft1.copy(subject = "Cancelled draft")
            repo.sendWithUndo(draft2, holdMs = 5_000L) { undoInvoked = true }
            assertTrue(undo.undo())
            assertTrue(undoInvoked)

            advanceTimeBy(6_000L)
            runCurrent()
            assertEquals(1, gateway.sentDrafts.size)
        }

    @Test
    fun `onBackground commits pending sendWithUndo immediately`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore(mapOf("acc-1" to "s1"))
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

            repo.boot()
            runCurrent()

            val draft =
                Draft(
                    accountId = "acc-1",
                    to = listOf(Address(name = null, email = "bg@example.com")),
                    subject = "Backgrounded send",
                    bodyText = "Should not be lost",
                )
            repo.sendWithUndo(draft, holdMs = 10_000L)
            assertEquals(0, gateway.sentDrafts.size)

            repo.onBackground()
            runCurrent()

            assertEquals(1, gateway.sentDrafts.size)
            assertEquals("Backgrounded send", gateway.sentDrafts.first().subject)
            assertNull(undo.activeEntry.value)
        }

    @Test
    fun `boot prefetches listInboxItems into inboxPages and MailboxViewModel consumes it without redundant query`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val listInboxItemsCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: top.xihale.puremail.core.Category?,
                        cursor: String?,
                        limit: Int,
                        config: top.xihale.puremail.core.BurstBundleConfig,
                        groupByThread: Boolean,
                    ): top.xihale.puremail.core.InboxListPage {
                        listInboxItemsCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config, groupByThread)
                    }
                }
            val secrets = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2"))
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(countingGateway, secrets, settings, undo, backgroundScope)

            repo.boot(prefetchUi = true)
            runCurrent()

            assertEquals(1, listInboxItemsCalls.get())
            val initialConfig = repo.defaultBurstBundleConfig()
            val cached =
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Unified,
                    filter = ThreadFilter(),
                    category = top.xihale.puremail.core.Category.PRIMARY,
                    burstConfig = initialConfig,
                )
            assertNotNull(cached)

            // MailboxViewModel.init consumes the prefetched inboxPages entry without another listInboxItems call
            val vm =
                top.xihale.puremail.feature.inbox.MailboxViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = ThreadScope.Unified,
                )
            runCurrent()

            assertEquals(1, listInboxItemsCalls.get())
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(cached!!.rawThreadCount, vm.uiState.value.rawThreadCount)

            // Unbundling a stream invalidates previously cached inboxPages in MailRepository
            settings.unbundleBurst("acc-1", "1", "list:builds.example.org")
            runCurrent()
            assertNull(
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Unified,
                    filter = ThreadFilter(),
                    category = top.xihale.puremail.core.Category.PRIMARY,
                    burstConfig = initialConfig,
                ),
            )
        }

    @Test
    fun `setThreadsKeywordsWithUndo and handled mutations dismiss coalesced stream notifications only when burst is clear`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val handledEmailBatches = mutableListOf<List<String>>()
            val cancelledStreamIds = mutableListOf<List<Int>>()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    onEmailsHandled = { ids -> handledEmailBatches.add(ids.toList()) },
                    onStreamNotificationsHandled = { summaryIds -> cancelledStreamIds.add(summaryIds.toList()) },
                )
            repo.boot()
            runCurrent()

            val inboxThreads = repo.listThreads(ThreadScope.Unified).threads
            assertTrue("Expected at least 4 inbox threads, got ${inboxThreads.size}", inboxThreads.size >= 4)

            val t0 = inboxThreads[0]
            val t1 = inboxThreads[1]
            val t2 = inboxThreads[2]
            val t3 = inboxThreads[3]
            val e0 = repo.threadEmails(t0.threadId, t0.mailboxId).map { it.id }
            val e1 = repo.threadEmails(t1.threadId, t1.mailboxId).map { it.id }
            val e2 = repo.threadEmails(t2.threadId, t2.mailboxId).map { it.id }
            val e3 = repo.threadEmails(t3.threadId, t3.mailboxId).map { it.id }

            // Ensure all 4 threads start unread so burst-window unread checks exercise active notifications.
            repo.setKeywords(e0 + e1 + e2 + e3, remove = listOf(Keyword.SEEN))
            handledEmailBatches.clear()
            cancelledStreamIds.clear()

            // Seed stream A containing t0 + t1 (summaryId = 201_001), stream B containing t2 (summaryId = 201_002),
            // and stream C containing t3 (summaryId = 201_003).
            val streamAId = 201_001
            val streamBId = 201_002
            val streamCId = 201_003
            repo.persistNotificationRoutingBatch(
                streamStates =
                    listOf(
                        top.xihale.puremail.core.StreamNotificationState(
                            accountId = "acc-1",
                            streamKey = "list:stream-a.example.test",
                            windowStartedAt = 1_000L,
                            lastAlertedAt = 1_000L,
                            burstCount = 2,
                            summaryNotificationId = streamAId,
                            recentSubjects = listOf("A2", "A1"),
                            burstEmailIds = e0 + e1,
                        ),
                        top.xihale.puremail.core.StreamNotificationState(
                            accountId = "acc-1",
                            streamKey = "list:stream-b.example.test",
                            windowStartedAt = 1_000L,
                            lastAlertedAt = 1_000L,
                            burstCount = 1,
                            summaryNotificationId = streamBId,
                            recentSubjects = listOf("B1"),
                            burstEmailIds = e2,
                        ),
                        top.xihale.puremail.core.StreamNotificationState(
                            accountId = "acc-1",
                            streamKey = "list:stream-c.example.test",
                            windowStartedAt = 1_000L,
                            lastAlertedAt = 1_000L,
                            burstCount = 1,
                            summaryNotificationId = streamCId,
                            recentSubjects = listOf("C1"),
                            burstEmailIds = e3,
                        ),
                    ),
                digestItems = emptyList(),
            )

            // 1. Handling only t0 via setKeywords leaves t1 unread -> streamA card must NOT be cancelled yet.
            repo.setKeywords(e0, add = listOf(Keyword.SEEN))
            assertEquals(listOf(e0), handledEmailBatches)
            assertTrue("Stream A must stay active while t1 is still unread", cancelledStreamIds.isEmpty())

            // 2. Handling t1 via setThreadsKeywordsWithUndo (Keyword.SEEN in add) fires notifyEmailsHandled AND cancels streamA!
            handledEmailBatches.clear()
            val changed =
                repo.setThreadsKeywordsWithUndo(
                    threads = listOf(t1),
                    add = listOf(Keyword.SEEN),
                )
            assertEquals(e1, changed)
            assertEquals(listOf(e1), handledEmailBatches)
            assertEquals(listOf(listOf(streamAId)), cancelledStreamIds)

            // 3. Re-seed stream A on t0 (mark unread first) and verify setThreadKeywords(add=[SEEN]) cancels it.
            repo.setKeywords(e0, remove = listOf(Keyword.SEEN))
            repo.persistNotificationRoutingBatch(
                streamStates =
                    listOf(
                        top.xihale.puremail.core.StreamNotificationState(
                            accountId = "acc-1",
                            streamKey = "list:stream-a.example.test",
                            windowStartedAt = 2_000L,
                            lastAlertedAt = 2_000L,
                            burstCount = 1,
                            summaryNotificationId = streamAId,
                            recentSubjects = listOf("A3"),
                            burstEmailIds = e0,
                        ),
                    ),
                digestItems = emptyList(),
            )
            handledEmailBatches.clear()
            cancelledStreamIds.clear()
            repo.setThreadKeywords(t0.mailboxId, t0.threadId, add = listOf(Keyword.SEEN))
            assertEquals(listOf(e0), handledEmailBatches)
            assertEquals(listOf(listOf(streamAId)), cancelledStreamIds)

            // 4. Archiving t2 cancels streamB.
            handledEmailBatches.clear()
            cancelledStreamIds.clear()
            repo.moveThreadWithUndo(t2.mailboxId, t2.threadId, Destination.Archive)
            assertEquals(listOf(listOf(streamBId)), cancelledStreamIds)

            // 5. Deleting (Trash) t3 cancels streamC.
            cancelledStreamIds.clear()
            repo.moveThreadWithUndo(t3.mailboxId, t3.threadId, Destination.Trash)
            assertEquals(listOf(listOf(streamCId)), cancelledStreamIds)
        }

    @Test
    fun `setThreadsKeywords batches into one FFI call, dismisses notifications on SEEN without threadEmails, and skips undo`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val setThreadsKeywordsCalls = AtomicInteger(0)
            val setThreadKeywordsCalls = AtomicInteger(0)
            val threadEmailsCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        setThreadsKeywordsCalls.incrementAndGet()
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }

                    override suspend fun setThreadKeywords(
                        mailboxId: String,
                        threadId: String,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        setThreadKeywordsCalls.incrementAndGet()
                        delegate.setThreadKeywords(mailboxId, threadId, add, remove)
                    }

                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<top.xihale.puremail.core.EmailSummary> {
                        threadEmailsCalls.incrementAndGet()
                        return delegate.threadEmails(threadId, contextMailboxId)
                    }
                }

            val handledBatches = mutableListOf<List<String>>()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = undo,
                    scope = backgroundScope,
                    onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
                )
            repo.boot()
            runCurrent()

            val inboxThreads = repo.listThreads(ThreadScope.Mailbox("1")).threads.take(2)
            assertEquals(2, inboxThreads.size)
            // Ensure both threads are unread before testing batch mark-read
            delegate.setThreadsKeywords(
                threads = inboxThreads.map { ThreadKey(it.mailboxId, it.threadId) },
                remove = listOf(Keyword.SEEN),
            )
            setThreadsKeywordsCalls.set(0)
            setThreadKeywordsCalls.set(0)
            threadEmailsCalls.set(0)

            val changedIds =
                repo.setThreadsKeywords(
                    threads = inboxThreads,
                    add = listOf(Keyword.SEEN),
                )
            assertTrue(changedIds.isNotEmpty())
            assertEquals(1, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertEquals(listOf(changedIds), handledBatches)
            assertNull(undo.activeEntry.value)

            // Calling again when all are already read produces no changed IDs and does not fire onEmailsHandled
            handledBatches.clear()
            val secondChangedIds =
                repo.setThreadsKeywords(
                    threads = inboxThreads,
                    add = listOf(Keyword.SEEN),
                )
            assertTrue(secondChangedIds.isEmpty())
            assertTrue(handledBatches.isEmpty())

            // Removing SEEN or adding FLAGGED does not fire onEmailsHandled
            repo.setThreadsKeywords(threads = inboxThreads, remove = listOf(Keyword.SEEN))
            repo.setThreadsKeywords(threads = inboxThreads, add = listOf(Keyword.FLAGGED))
            assertTrue(handledBatches.isEmpty())

            // Empty thread list is a no-op
            val callsBeforeEmpty = setThreadsKeywordsCalls.get()
            assertTrue(repo.setThreadsKeywords(emptyList(), add = listOf(Keyword.SEEN)).isEmpty())
            assertEquals(callsBeforeEmpty, setThreadsKeywordsCalls.get())
        }

    @Test
    fun `setThreadsKeywordsWithUndo invokes onEmailsHandled on SEEN without extra threadEmails queries`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val setThreadsKeywordsCalls = AtomicInteger(0)
            val threadEmailsCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        setThreadsKeywordsCalls.incrementAndGet()
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }

                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<top.xihale.puremail.core.EmailSummary> {
                        threadEmailsCalls.incrementAndGet()
                        return delegate.threadEmails(threadId, contextMailboxId)
                    }
                }

            val handledBatches = mutableListOf<List<String>>()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2")),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = undo,
                    scope = backgroundScope,
                    onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
                )
            repo.boot()
            runCurrent()

            val inboxThreads = repo.listThreads(ThreadScope.Mailbox("1")).threads.take(2)
            assertEquals(2, inboxThreads.size)
            delegate.setThreadsKeywords(
                threads = inboxThreads.map { ThreadKey(it.mailboxId, it.threadId) },
                remove = listOf(Keyword.SEEN),
            )
            setThreadsKeywordsCalls.set(0)
            threadEmailsCalls.set(0)

            val changedIds =
                repo.setThreadsKeywordsWithUndo(
                    threads = inboxThreads,
                    add = listOf(Keyword.SEEN),
                    undoMessage = "2 marked as read",
                )
            assertTrue(changedIds.isNotEmpty())
            assertEquals(1, setThreadsKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertEquals(listOf(changedIds), handledBatches)
            assertNotNull(undo.activeEntry.value)
        }

    @Test
    fun `boot with prefetchUi true prefetches inboxPages once with settings and skips listThreads`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val listThreadsCalls = AtomicInteger(0)
            val listInboxItemsCalls = AtomicInteger(0)
            val capturedScope = AtomicReference<ThreadScope?>(null)
            val capturedFilter = AtomicReference<ThreadFilter?>(null)
            val capturedCategory = AtomicReference<Category?>(null)
            val capturedLimit = AtomicInteger(-1)
            val capturedConfig = AtomicReference<BurstBundleConfig?>(null)

            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls.incrementAndGet()
                        return delegate.listThreads(scope, filter, category, cursor, limit)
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
                        listInboxItemsCalls.incrementAndGet()
                        capturedScope.set(scope)
                        capturedFilter.set(filter)
                        capturedCategory.set(category)
                        capturedLimit.set(limit)
                        capturedConfig.set(config)
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config)
                    }
                }
            val unbundleRecord =
                UnbundledStreamRecord(
                    accountId = "acc-1",
                    mailboxId = "1",
                    streamKey = "stream:unbundled",
                    expiresAt = System.currentTimeMillis() + SettingsRepository.DEFAULT_UNBUNDLE_TTL_MS,
                )
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        categoriesEnabled = true,
                        filterEnabled = true,
                        filterCriteria = FilterCriteria(unread = true),
                        unbundledStreams = mapOf(unbundleRecord.key to unbundleRecord),
                        streamCadences =
                            mapOf(
                                "stream-instant" to StreamDeliveryCadence.INSTANT,
                                "stream-digest" to StreamDeliveryCadence.SCHEDULED_DIGEST,
                            ),
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            repo.boot(prefetchUi = true)
            runCurrent()

            val expectedFilter = ThreadFilter(unread = true)
            val expectedConfig =
                BurstBundleConfig(
                    unbundledBundleIds = listOf(unbundleRecord.key),
                    instantStreamRules =
                        listOf(InstantStreamRule(accountId = null, streamKey = "stream-instant")),
                )
            assertEquals(1, listInboxItemsCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(ThreadScope.Unified, capturedScope.get())
            assertEquals(expectedFilter, capturedFilter.get())
            assertEquals(Category.PRIMARY, capturedCategory.get())
            assertEquals(50, capturedLimit.get())
            assertEquals(expectedConfig, capturedConfig.get())
            assertEquals(expectedConfig, repo.defaultBurstBundleConfig())

            val cached =
                repo.memoryCache.getInboxListPage(
                    ThreadPageCacheKey(
                        scope = ThreadScope.Unified,
                        filter = expectedFilter,
                        category = Category.PRIMARY,
                        burstConfigFingerprint = expectedConfig.cacheFingerprint(),
                    ),
                )
            assertNotNull(cached)
            assertEquals(cached, repo.getCachedInboxListPage(ThreadScope.Unified, expectedFilter, Category.PRIMARY))
            assertEquals(1, repo.memoryCache.stats().threadPageCount)
        }

    @Test
    fun `boot with prefetchUi false skips listInboxItems and listThreads`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val listThreadsCalls = AtomicInteger(0)
            val listInboxItemsCalls = AtomicInteger(0)

            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls.incrementAndGet()
                        return delegate.listThreads(scope, filter, category, cursor, limit)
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
                        listInboxItemsCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config)
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            repo.boot(prefetchUi = false)
            runCurrent()

            assertEquals(0, listInboxItemsCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertNull(repo.getCachedInboxListPage(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY))
            assertEquals(0, repo.memoryCache.stats().threadPageCount)
        }

    @Test
    fun `boot migrates legacy DataStore streamCadences into stream_rule and clears DataStore`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            // Pre-seed an existing global rule that must NOT be overwritten by legacy DataStore data.
            gateway.setStreamRule(
                accountId = null,
                scopeKind = top.xihale.puremail.core.StreamScopeKind.STREAM,
                scopeValue = "list:existing.example.org",
                deliveryMode = top.xihale.puremail.core.DeliveryMode.INSTANT,
            )
            val settings =
                InMemorySettingsRepository(
                    initial =
                        UserSettings(
                            streamCadences =
                                mapOf(
                                    "list:existing.example.org" to StreamDeliveryCadence.SILENT_IN_INBOX,
                                    "list:ci.example.org" to StreamDeliveryCadence.SCHEDULED_DIGEST,
                                    "sender:alerts@example.com|updates|stem:deploy" to StreamDeliveryCadence.INSTANT,
                                    "stream:noreply@builds.example.org:pipeline" to StreamDeliveryCadence.SILENT_IN_INBOX,
                                ),
                        ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            repo.boot()
            runCurrent()

            // Legacy DataStore map is cleared once migrated.
            assertTrue(
                settings.settings.value.streamCadences
                    .isEmpty(),
            )

            val rulesByValue = repo.streamRules.value.associateBy { it.scopeValue }
            // Existing SQLite rule was preserved.
            assertEquals(
                top.xihale.puremail.core.DeliveryMode.INSTANT,
                rulesByValue["list:existing.example.org"]?.deliveryMode,
            )
            // Legacy entries were canonicalized and copied into stream_rule.
            assertEquals(
                top.xihale.puremail.core.DeliveryMode.SCHEDULED_DIGEST,
                rulesByValue["list:ci.example.org"]?.deliveryMode,
            )
            assertEquals(
                top.xihale.puremail.core.DeliveryMode.INSTANT,
                rulesByValue["sender:alerts@example.com"]?.deliveryMode,
            )
            assertEquals(
                top.xihale.puremail.core.DeliveryMode.SILENT_IN_INBOX,
                rulesByValue["sender:noreply@builds.example.org"]?.deliveryMode,
            )
            // Re-running migration is a safe no-op.
            repo.migrateLegacyStreamCadences()
            assertEquals(4, repo.streamRules.value.size)
        }

    @Test
    fun `setMailDeliveryMode updates flags atomically and reconciles sync`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            var reconcileCount = 0
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    onSyncReconcileRequested = { reconcileCount++ },
                )

            repo.setMailDeliveryMode(MailDeliveryMode.INSTANT)
            assertTrue(settings.settings.value.pushEnabled)
            assertFalse(settings.settings.value.backgroundSyncEnabled)
            assertEquals(1, reconcileCount)

            repo.setMailDeliveryMode(MailDeliveryMode.PERIODIC)
            assertFalse(settings.settings.value.pushEnabled)
            assertTrue(settings.settings.value.backgroundSyncEnabled)
            assertEquals(2, reconcileCount)

            repo.setMailDeliveryMode(MailDeliveryMode.MANUAL)
            assertFalse(settings.settings.value.pushEnabled)
            assertFalse(settings.settings.value.backgroundSyncEnabled)
            assertEquals(3, reconcileCount)
        }

    @Test
    fun `permanentDeleteReason identifies Trash, Junk, and Trash-less accounts`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val allMailboxes = repo.mailboxes.value
            val inbox = allMailboxes.first { it.role == MailboxRole.INBOX }
            val trash = allMailboxes.first { it.accountId == inbox.accountId && it.role == MailboxRole.TRASH }
            val junk = allMailboxes.first { it.accountId == inbox.accountId && it.role == MailboxRole.JUNK }

            assertNull(repo.permanentDeleteReason(inbox.id))
            assertFalse(repo.willDeletePermanently(inbox.id))
            assertEquals(PermanentDeleteReason.TRASH_OR_JUNK, repo.permanentDeleteReason(trash.id))
            assertEquals(PermanentDeleteReason.TRASH_OR_JUNK, repo.permanentDeleteReason(junk.id))
            assertTrue(repo.willDeletePermanently(trash.id))

            val withoutTrashSnapshot = allMailboxes.filterNot { it.accountId == inbox.accountId && it.role == MailboxRole.TRASH }
            assertEquals(
                PermanentDeleteReason.NO_TRASH_MAILBOX,
                repo.permanentDeleteReason(inbox.id, withoutTrashSnapshot),
            )
            assertTrue(repo.willDeletePermanently(inbox.id, withoutTrashSnapshot))
            assertEquals(
                PermanentDeleteReason.NO_TRASH_MAILBOX,
                repo.permanentDeleteReasonForMailboxes(listOf(trash.id, inbox.id), withoutTrashSnapshot),
            )
        }

    @Test
    fun `permanent delete emits brief non-undoable snackbar and rejects unconfirmed Trash expunge`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val trash = repo.mailboxes.value.first { it.accountId == inbox.accountId && it.role == MailboxRole.TRASH }
            val threads = gateway.listThreads(ThreadScope.Mailbox(inbox.id)).threads
            val first = threads[0]
            val second = threads[1]

            // Move both to Trash first.
            repo.moveThreadWithUndo(inbox.id, first.threadId, Destination.Trash, undoMessage = "Moved to Trash")
            repo.moveThreadWithUndo(inbox.id, second.threadId, Destination.Trash, undoMessage = "Moved to Trash")

            // Unconfirmed Destination.Trash from Trash must be rejected by the gateway.
            val trashThreads = gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads
            assertTrue(
                runCatching {
                    repo.moveThreadWithUndo(trash.id, trashThreads.first().threadId, Destination.Trash)
                }.isFailure,
            )

            // Confirmed Destination.PermanentDelete expunges and emits a non-undoable snackbar.
            val relocation =
                repo.moveThreadWithUndo(
                    mailboxId = trash.id,
                    threadId = trashThreads.first().threadId,
                    destination = Destination.PermanentDelete,
                    undoMessage = "Deleted forever",
                )
            assertNull(relocation.targetMailboxId)
            assertEquals("Deleted forever", undo.activeEntry.value?.message)
            assertNull(undo.activeEntry.value?.actionLabel)
            assertFalse(undo.undo())

            // Batch permanent delete also emits non-undoable snackbar.
            val remainingTrash = gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads
            val batchRelocations =
                repo.moveThreadsWithUndo(
                    threads = remainingTrash,
                    destination = Destination.PermanentDelete,
                    undoMessage = "1 conversation deleted forever",
                )
            assertTrue(batchRelocations.all { it.targetMailboxId == null })
            assertEquals("1 conversation deleted forever", undo.activeEntry.value?.message)
            assertNull(undo.activeEntry.value?.actionLabel)
            assertFalse(undo.undo())
        }

    @Test
    fun `processMailboxRefresh and refreshMailboxesAndSnoozedCount overlap FFI calls and do not wait for nextReminderAt`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            var delaysEnabled = false
            val reminderAlarmGate = CompletableDeferred<Long?>()
            val reminderAlarmNotifications = AtomicInteger(0)

            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> {
                        if (delaysEnabled) delay(100)
                        return delegate.listMailboxes(accountId)
                    }

                    override suspend fun starredThreadCount(): Int {
                        if (delaysEnabled) delay(100)
                        return delegate.starredThreadCount()
                    }

                    override suspend fun pendingReminderCount(): Int {
                        if (delaysEnabled) delay(100)
                        return delegate.pendingReminderCount()
                    }

                    override suspend fun mutedThreadCount(): Int {
                        if (delaysEnabled) delay(100)
                        return delegate.mutedThreadCount()
                    }

                    override suspend fun nextReminderAt(): Long? = if (delaysEnabled) reminderAlarmGate.await() else delegate.nextReminderAt()
                }

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    onReminderChanged = {
                        reminderAlarmNotifications.incrementAndGet()
                    },
                )

            repo.boot(prefetchUi = false)
            runCurrent()
            reminderAlarmNotifications.set(0)
            delaysEnabled = true

            // 1. processMailboxRefresh should overlap all 4 FFI queries (100ms, not 400ms)
            //    and emit mailboxChanges without waiting for nextReminderAt().
            val refreshStart = currentTime
            var emittedIds: Set<String>? = null
            var refreshElapsed = -1L
            val collector =
                backgroundScope.launch {
                    repo.mailboxChanges.collect { ids ->
                        if (emittedIds == null) {
                            emittedIds = ids
                            refreshElapsed = currentTime - refreshStart
                        }
                    }
                }
            runCurrent()

            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
            advanceTimeBy(100)
            runCurrent()
            collector.cancel()

            assertEquals(setOf("1"), emittedIds)
            assertEquals(
                "Expected parallel refresh (~100ms) instead of sequential waterfall (400ms), got ${refreshElapsed}ms",
                100L,
                refreshElapsed,
            )
            assertEquals(0, reminderAlarmNotifications.get())

            // Releasing nextReminderAt completes the decoupled alarm notification asynchronously.
            reminderAlarmGate.complete(42_000L)
            runCurrent()
            assertEquals(1, reminderAlarmNotifications.get())

            // 2. refreshMailboxesAndSnoozedCount (invoked by unmuteThread) should overlap all 4 FFI queries.
            val secondaryStart = currentTime
            repo.unmuteThread("201")
            val secondaryElapsed = currentTime - secondaryStart
            assertEquals(
                "Expected parallel refreshMailboxesAndSnoozedCount (~100ms) instead of 400ms, got ${secondaryElapsed}ms",
                100L,
                secondaryElapsed,
            )
        }

    @Test
    fun `boot, processMailboxRefresh, refreshSnoozedCount, and refreshMailboxesAndSnoozedCount use pendingReminderCount`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            delegate.setReminder("101", remindAt = 9_999_999.0)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            val pendingReminderCountCalls = AtomicInteger(0)
            val pendingRemindersCalls = AtomicInteger(0)

            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun pendingReminderCount(): Int {
                        pendingReminderCountCalls.incrementAndGet()
                        return delegate.pendingReminderCount()
                    }

                    override suspend fun pendingReminders(): List<String> {
                        pendingRemindersCalls.incrementAndGet()
                        return delegate.pendingReminders()
                    }
                }

            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            // boot()
            repo.boot(prefetchUi = false)
            runCurrent()
            assertEquals(1, pendingReminderCountCalls.get())
            assertEquals(0, pendingRemindersCalls.get())
            assertEquals(1, repo.snoozedCount.value)

            // processMailboxRefresh()
            assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
            runCurrent()
            assertEquals(2, pendingReminderCountCalls.get())
            assertEquals(0, pendingRemindersCalls.get())
            assertEquals(1, repo.snoozedCount.value)

            // refreshSnoozedCount() via CoreEvent.AccountsChanged
            assertTrue(eventsFlow.tryEmit(CoreEvent.AccountsChanged))
            runCurrent()
            assertEquals(3, pendingReminderCountCalls.get())
            assertEquals(0, pendingRemindersCalls.get())
            assertEquals(1, repo.snoozedCount.value)

            // refreshMailboxesAndSnoozedCount() via unmuteThread()
            repo.unmuteThread("201")
            assertEquals(4, pendingReminderCountCalls.get())
            assertEquals(0, pendingRemindersCalls.get())
            assertEquals(1, repo.snoozedCount.value)

            // Existing pendingReminders() API remains intact.
            assertEquals(listOf("101"), repo.pendingReminders())
            assertEquals(1, pendingRemindersCalls.get())
        }

    @Test
    fun `processMailboxRefresh keeps previous counts when individual count queries fail`() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            delegate.setReminder("101", remindAt = 9_999_999.0)
            val eventsFlow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
            var failCounts = false

            val gateway =
                object : MailCoreGateway by delegate {
                    override val events: SharedFlow<CoreEvent> = eventsFlow.asSharedFlow()

                    override suspend fun starredThreadCount(): Int {
                        if (failCounts) throw IllegalStateException("starred query failed")
                        return delegate.starredThreadCount()
                    }

                    override suspend fun pendingReminderCount(): Int {
                        if (failCounts) throw IllegalStateException("reminder count failed")
                        return delegate.pendingReminderCount()
                    }

                    override suspend fun mutedThreadCount(): Int {
                        if (failCounts) throw IllegalStateException("muted query failed")
                        return delegate.mutedThreadCount()
                    }
                }

            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)
            runCurrent()

            val initialStarred = repo.starredCount.value
            val initialSnoozed = repo.snoozedCount.value
            val initialMuted = repo.mutedCount.value
            assertEquals(1, initialSnoozed)

            failCounts = true
            repo.mailboxChanges.test {
                assertTrue(eventsFlow.tryEmit(CoreEvent.MailboxesChanged(listOf("1"))))
                assertEquals(setOf("1"), awaitItem())
                assertEquals(initialStarred, repo.starredCount.value)
                assertEquals(initialSnoozed, repo.snoozedCount.value)
                assertEquals(initialMuted, repo.mutedCount.value)
                cancelAndIgnoreRemainingEvents()
            }
        }
}
