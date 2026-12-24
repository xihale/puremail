package top.xihale.puremail.feature.inbox

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxBurstBundleTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun seedBurstScenario(
        gateway: FakeMailCoreGateway,
        count: Int = 7,
    ): String {
        gateway.addAccount(
            config =
                AccountConfig(
                    email = "dev@example.com",
                    displayName = "Dev",
                    username = "dev@example.com",
                    imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                ),
            secret = "imap",
            smtpSecret = "smtp",
        )
        val inbox = gateway.listMailboxes().first { it.role == MailboxRole.INBOX }
        val baseTime = 1_700_000_000_000.0
        for (i in 0 until count) {
            gateway.seedEmail(
                mailboxId = inbox.id,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "ci-$i",
                        accountId = inbox.accountId,
                        threadId = "t-ci-$i",
                        subject = "[pipeline] Build #$i completed",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = baseTime + i * 60_000.0,
                        preview = "Workflow #$i succeeded",
                    ),
            )
        }
        return inbox.id
    }

    @Test
    fun `seven automated threads collapse into one burst bundle and preserve rawThreadCount`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 7)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm =
                MailboxViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = ThreadScope.Mailbox(inboxId),
                    ioDispatcher = testDispatcher,
                )
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(7, state.rawThreadCount)
            assertEquals(7, state.threads.size)
            assertEquals(1, state.displayItems.size)
            val bundle = state.displayItems.first() as InboxListItem.BurstBundle
            assertEquals(7, bundle.threadCount)
            assertEquals(7, bundle.unreadCount)
        }

    @Test
    fun `multi-select fan-out toggles all member thread keys`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 5)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            vm.toggleBundleSelection(bundle)
            assertEquals(5, vm.uiState.value.selectedThreadKeys.size)
            assertTrue(bundle.threads.all { it.key in vm.uiState.value.selectedThreadKeys })

            vm.toggleBundleSelection(bundle)
            assertTrue(
                vm.uiState.value.selectedThreadKeys
                    .isEmpty(),
            )
        }

    @Test
    fun `swipe archive fans out across bundle with single reversible undo`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            vm.performBundleSwipeAction(bundle, SwipeAction.ARCHIVE, archiveUndoMessage = "4 archived")
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(0, vm.uiState.value.rawThreadCount)
            assertEquals("4 archived", vm.activeUndo.value?.message)

            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.rawThreadCount)
            assertEquals(1, vm.uiState.value.displayItems.size)
        }

    @Test
    fun `unbundle and instant delivery cadence expand bundle into individual rows`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            vm.unbundleBurst(bundle)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.rawThreadCount)
            assertEquals(4, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .all { it is InboxListItem.SingleThread },
            )

            // Verify per-stream cadence persistence writes to SQLite StreamRule.
            vm.setStreamCadence(bundle.streamKey, DeliveryMode.INSTANT, accountId = bundle.accountId)
            advanceUntilIdle()
            val savedRule =
                repo.streamRules.value.firstOrNull {
                    it.accountId == bundle.accountId &&
                        it.scopeKind == StreamScopeKind.STREAM &&
                        it.scopeValue == bundle.streamKey.lowercase()
                }
            assertEquals(DeliveryMode.INSTANT, savedRule?.deliveryMode)
            assertTrue(
                settings.settings.value.streamCadences
                    .isEmpty(),
            )
        }

    @Test
    fun `setting stream to INSTANT via repository stream rule unbundles inbox automatically`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(1, vm.uiState.value.displayItems.size)

            // Simulate ThreadViewModel.saveDeliveryCadence or Settings saving an INSTANT StreamRule.
            repo.setStreamRule(
                accountId = bundle.accountId,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = bundle.streamKey,
                deliveryMode = DeliveryMode.INSTANT,
            )
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.rawThreadCount)
            assertEquals(4, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .all { it is InboxListItem.SingleThread },
            )
        }

    @Test
    fun `markBundleRead and toggleBundleFlag reduce 2N FFI calls to 1 and dismiss notifications on mark read`() =
        runTest(testDispatcher) {
            val threadCount = 7
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(delegate, count = threadCount)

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
                    ): List<EmailSummary> {
                        threadEmailsCalls.incrementAndGet()
                        return delegate.threadEmails(threadId, contextMailboxId)
                    }
                }

            val handledBatches = mutableListOf<List<String>>()
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
                )
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(threadCount, bundle.threadCount)
            assertEquals(threadCount, bundle.unreadCount)

            // Mark bundle read: 1 batch FFI call instead of 2N (14) sequential FFI calls
            vm.markBundleRead(bundle, markRead = true)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(1, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertEquals(1, handledBatches.size)
            assertEquals((0 until threadCount).map { "ci-$it" }.toSet(), handledBatches.single().toSet())
            assertNotNull(vm.activeUndo.value)
            val updatedBundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(0, updatedBundle.unreadCount)

            // Mark bundle unread: still 1 batch call, no notification dismissal
            handledBatches.clear()
            vm.markBundleRead(updatedBundle, markRead = false)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(2, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertTrue(handledBatches.isEmpty())

            // Toggle bundle flag: 1 batch call, 0 per-thread or threadEmails calls
            vm.toggleBundleFlag(updatedBundle)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(3, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertTrue(handledBatches.isEmpty())
        }

    @Test
    fun `BurstDigestScreen markBurstDigestAllRead batches N unread threads into one FFI call and zeroes unread counts`() =
        runTest(testDispatcher) {
            val threadCount = 6
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(delegate, count = threadCount)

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
                    ): List<EmailSummary> {
                        threadEmailsCalls.incrementAndGet()
                        return delegate.threadEmails(threadId, contextMailboxId)
                    }
                }

            val handledBatches = mutableListOf<List<String>>()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    onEmailsHandled = { ids -> handledBatches.add(ids.toList()) },
                )
            repo.boot()
            advanceUntilIdle()

            val memberThreads = repo.listThreads(ThreadScope.Mailbox(inboxId)).threads
            assertEquals(threadCount, memberThreads.size)
            assertTrue(memberThreads.all { it.unreadCount > 0 })

            val result = markBurstDigestAllRead(repo, memberThreads)
            assertTrue(result.isSuccess)
            val updatedMembers = result.getOrThrow()
            assertEquals(threadCount, updatedMembers.size)
            assertTrue(updatedMembers.all { it.unreadCount == 0 })
            assertEquals(1, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())
            assertEquals(0, threadEmailsCalls.get())
            assertEquals(1, handledBatches.size)
            assertEquals((0 until threadCount).map { "ci-$it" }.toSet(), handledBatches.single().toSet())
        }

    @Test
    fun `BurstDigestScreen collectBurstDigestMemberChanges debounces rapid mailboxChanges within 80ms and uses latest-wins`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(delegate, count = 5)

            val listThreadsCalls = AtomicInteger(0)
            var gateFirstRefresh: CompletableDeferred<Unit>? = null
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                    ): ThreadPage {
                        val callNum = listThreadsCalls.incrementAndGet()
                        if (callNum == 2) {
                            gateFirstRefresh?.await()
                        }
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }
                }

            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()
            listThreadsCalls.set(0)

            val initialThreads = delegate.listThreads(ThreadScope.Mailbox(inboxId)).threads
            val memberIds = initialThreads.mapTo(LinkedHashSet()) { it.threadId }
            val updates = mutableListOf<List<ThreadSummary>>()

            val collectorJob =
                backgroundScope.launch {
                    collectBurstDigestMemberChanges(
                        mailRepository = repo,
                        mailboxId = inboxId,
                        memberThreadIds = memberIds,
                        onMembersUpdated = { updates.add(it) },
                    )
                }
            runCurrent()

            // Emit 5 rapid mailboxChanges within the 80ms debounce window
            repeat(5) {
                delegate.emitEvent(CoreEvent.MailboxesChanged(listOf(inboxId)))
                advanceTimeBy(15)
                runCurrent()
            }
            // Still within 80ms after the last emission -> no listThreads call yet
            assertEquals(0, listThreadsCalls.get())

            advanceTimeBy(BURST_DIGEST_RELOAD_DEBOUNCE_MS)
            runCurrent()
            assertEquals(1, listThreadsCalls.get())
            assertEquals(1, updates.size)
            assertEquals(5, updates.single().size)

            // Verify collectLatest cancels an in-flight stale refresh when a newer debounced event arrives
            val staleGate = CompletableDeferred<Unit>()
            gateFirstRefresh = staleGate
            delegate.emitEvent(CoreEvent.MailboxesChanged(listOf(inboxId)))
            advanceTimeBy(BURST_DIGEST_RELOAD_DEBOUNCE_MS)
            runCurrent()
            assertEquals(2, listThreadsCalls.get())
            assertEquals(1, updates.size)

            // Mutate state and emit a newer event while call #2 is still suspended
            delegate.setThreadsKeywords(
                threads = initialThreads.map { ThreadKey(it.mailboxId, it.threadId) },
                add = listOf(Keyword.SEEN),
            )
            advanceTimeBy(BURST_DIGEST_RELOAD_DEBOUNCE_MS)
            runCurrent()

            assertEquals(3, listThreadsCalls.get())
            assertEquals(2, updates.size)
            assertTrue(updates.last().all { it.unreadCount == 0 })

            // Completing the cancelled gate must not deliver a stale update
            staleGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, updates.size)

            collectorJob.cancel()
        }

    @Test
    fun `markBundleRead enqueues reversible undo and restores exact prior read state`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            // Pre-mark one thread as already read so undo must restore mixed read/unread state exactly.
            gateway.setKeywords(emailIds = listOf("ci-0"), add = listOf(Keyword.SEEN))

            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(3, bundle.unreadCount)

            vm.markBundleRead(bundle, markRead = true, undoMessage = "Marked 4 as read")
            advanceTimeBy(200)
            advanceUntilIdle()

            val afterRead =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(0, afterRead.unreadCount)
            assertEquals("Marked 4 as read", vm.activeUndo.value?.message)

            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            val afterUndo =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            assertEquals(3, afterUndo.unreadCount)
            val restoredById = afterUndo.threads.associateBy { it.latest.id }
            assertEquals(0, restoredById["ci-0"]?.unreadCount)
            assertEquals(1, restoredById["ci-1"]?.unreadCount)
            assertEquals(1, restoredById["ci-2"]?.unreadCount)
            assertEquals(1, restoredById["ci-3"]?.unreadCount)
        }

    @Test
    fun `toggleBundleFlag enqueues reversible undo and restores exact prior flag state`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            vm.toggleBundleFlag(bundle) { flagged, count -> if (flagged) "Flagged $count" else "Unflagged $count" }
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals("Flagged 4", vm.activeUndo.value?.message)
            val flaggedThreads = gateway.listThreads(ThreadScope.Mailbox(inboxId)).threads
            assertTrue(flaggedThreads.all { it.isFlagged })

            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            val restoredThreads = gateway.listThreads(ThreadScope.Mailbox(inboxId)).threads
            assertTrue(restoredThreads.none { it.isFlagged })
        }

    @Test
    fun `observeBurstBundle reloads bundle beyond 100 newer threads and appends newly arriving burst mail`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val inbox = gateway.listMailboxes().first { it.id == inboxId }
            val baseTime = 1_700_000_000_000.0

            // Seed 115 newer unrelated threads so the burst sits past the newest 100 threads.
            for (i in 0 until 115) {
                gateway.seedEmail(
                    mailboxId = inboxId,
                    category = Category.PRIMARY,
                    email =
                        EmailSummary(
                            id = "newer-$i",
                            accountId = inbox.accountId,
                            threadId = "t-newer-$i",
                            subject = "Newer message #$i",
                            from = listOf(Address("Alice", "alice@example.com")),
                            receivedAt = baseTime + 60 * 60_000.0 + i * 60_000.0,
                            preview = "Hello #$i",
                        ),
                )
            }

            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val streamKey = "sender:noreply@builds.example.org"
            val bundleId = "burst:${inbox.accountId}:$inboxId:$streamKey:${baseTime.toLong()}"

            val emissions = mutableListOf<InboxListItem.BurstBundle?>()
            val collectJob =
                launch {
                    repo
                        .observeBurstBundle(
                            accountId = inbox.accountId,
                            mailboxId = inboxId,
                            streamKey = streamKey,
                            bundleId = bundleId,
                        ).collect { emissions.add(it) }
                }
            advanceUntilIdle()

            val initial = emissions.lastOrNull()
            assertNotNull(initial)
            assertEquals(4, initial!!.threads.size)

            // Simulate a new burst thread arriving in the same stream/window.
            gateway.seedEmail(
                mailboxId = inboxId,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "ci-4",
                        accountId = inbox.accountId,
                        threadId = "t-ci-4",
                        subject = "[pipeline] Build #4 completed",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = baseTime + 4 * 60_000.0,
                        preview = "Workflow #4 succeeded",
                    ),
            )
            gateway.emitEvent(CoreEvent.MailboxesChanged(listOf(inboxId)))
            advanceTimeBy(200)
            advanceUntilIdle()

            val updated = emissions.lastOrNull()
            assertNotNull(updated)
            assertEquals(5, updated!!.threads.size)
            collectJob.cancel()
        }

    @Test
    fun `account A INSTANT rule leaves same stream bundled on account B in Unified Inbox and observeBurstBundle`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val accA =
                gateway.addAccount(
                    config =
                        AccountConfig(
                            email = "work@example.com",
                            displayName = "Work",
                            username = "work@example.com",
                            imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                            smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                        ),
                    secret = "imap",
                    smtpSecret = "smtp",
                )
            val accB =
                gateway.addAccount(
                    config =
                        AccountConfig(
                            email = "personal@example.com",
                            displayName = "Personal",
                            username = "personal@example.com",
                            imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                            smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                        ),
                    secret = "imap",
                    smtpSecret = "smtp",
                )
            val inboxA = gateway.listMailboxes(accA.id).first { it.role == MailboxRole.INBOX }
            val inboxB = gateway.listMailboxes(accB.id).first { it.role == MailboxRole.INBOX }
            val baseTime = 1_700_000_000_000.0
            val streamKey = "sender:noreply@builds.example.org"

            for (i in 0 until 3) {
                gateway.seedEmail(
                    mailboxId = inboxA.id,
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "a-ci-$i",
                            accountId = accA.id,
                            threadId = "t-a-ci-$i",
                            subject = "Work build #$i",
                            from = listOf(Address("Build System", "noreply@builds.example.org")),
                            receivedAt = baseTime + i * 60_000.0,
                            preview = "Workflow #$i succeeded",
                            streamKey = streamKey,
                        ),
                )
                gateway.seedEmail(
                    mailboxId = inboxB.id,
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "b-ci-$i",
                            accountId = accB.id,
                            threadId = "t-b-ci-$i",
                            subject = "Personal build #$i",
                            from = listOf(Address("Build System", "noreply@builds.example.org")),
                            receivedAt = baseTime + i * 60_000.0 + 10_000.0,
                            preview = "Workflow #$i succeeded",
                            streamKey = streamKey,
                        ),
                )
            }

            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            // Set INSTANT only for Account A
            repo.setStreamRule(
                accountId = accA.id,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = DeliveryMode.INSTANT,
            )
            advanceUntilIdle()

            // Unified Inbox: Account A threads are unbundled singles, Account B remains bundled
            val unifiedPage =
                repo.listInboxItems(
                    scope = ThreadScope.Unified,
                    filter = ThreadFilter(),
                    category = Category.UPDATES,
                    cursor = null,
                    limit = 50,
                    burstConfig = repo.defaultBurstBundleConfig(accountId = null),
                )
            val bundles = unifiedPage.items.filterIsInstance<InboxListItem.BurstBundle>()
            assertEquals(1, bundles.size)
            assertEquals(accB.id, bundles.single().accountId)
            assertEquals(3, bundles.single().threads.size)
            val accASingles =
                unifiedPage.items
                    .filterIsInstance<InboxListItem.SingleThread>()
                    .filter { it.thread.accountId == accA.id }
            assertEquals(3, accASingles.size)

            // observeBurstBundle for Account B still emits the active bundle; Account A emits null
            val bundleIdA = "burst:${accA.id}:${inboxA.id}:$streamKey:${baseTime.toLong()}"
            val bundleIdB = "burst:${accB.id}:${inboxB.id}:$streamKey:${(baseTime + 10_000.0).toLong()}"

            val emissionsA = mutableListOf<InboxListItem.BurstBundle?>()
            val emissionsB = mutableListOf<InboxListItem.BurstBundle?>()
            val jobA =
                launch {
                    repo
                        .observeBurstBundle(accA.id, inboxA.id, streamKey, bundleIdA)
                        .collect { emissionsA.add(it) }
                }
            val jobB =
                launch {
                    repo
                        .observeBurstBundle(accB.id, inboxB.id, streamKey, bundleIdB)
                        .collect { emissionsB.add(it) }
                }
            advanceUntilIdle()

            assertEquals(null, emissionsA.lastOrNull())
            assertNotNull(emissionsB.lastOrNull())
            assertEquals(3, emissionsB.lastOrNull()!!.threads.size)

            jobA.cancel()
            jobB.cancel()
        }

    @Test
    fun `DetailPaneTargetSaver round-trips Burst, Thread, and null targets`() {
        val scope = SaverScope { true }

        val burst =
            DetailPaneTarget.Burst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:builds.lists.example.org",
                bundleId = "burst:acc-1:mb-1:list:builds.lists.example.org:1700000000000",
                streamLabel = "Builds",
                windowStart = 1_700_000_000_000.0,
                windowEnd = 1_700_000_240_000.0,
            )
        val savedBurst = with(DetailPaneTargetSaver) { scope.save(burst) }
        assertNotNull(savedBurst)
        assertEquals(burst, DetailPaneTargetSaver.restore(savedBurst!!))

        val thread = DetailPaneTarget.Thread(threadId = "t-42", mailboxId = "mb-1")
        val savedThread = with(DetailPaneTargetSaver) { scope.save(thread) }
        assertNotNull(savedThread)
        assertEquals(thread, DetailPaneTargetSaver.restore(savedThread!!))

        val savedNull = with(DetailPaneTargetSaver) { scope.save(null) }
        assertNotNull(savedNull)
        assertNull(DetailPaneTargetSaver.restore(savedNull!!))
    }

    @Test
    fun `two-pane digest delegates undo snackbar ownership to MailboxScreen`() {
        assertTrue(shouldShowDigestUndoSnackbar(showBackButton = true))
        assertFalse(shouldShowDigestUndoSnackbar(showBackButton = false))
    }

    @Test
    fun `unbundled stream stays expanded after archiving oldest thread and receiving newer thread until TTL expires`() =
        runTest(testDispatcher) {
            var now = 1_700_000_000_000L
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository(clock = { now })
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            val oldestThread = bundle.threads.last()
            vm.unbundleBurst(bundle)
            advanceTimeBy(200)
            advanceUntilIdle()
            assertEquals(4, vm.uiState.value.displayItems.size)

            // Archive oldest thread and insert a newer thread in the same stream
            vm.archiveThread(oldestThread)
            gateway.seedEmail(
                mailboxId = inboxId,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "ci-newest",
                        accountId = bundle.accountId,
                        threadId = "t-ci-newest",
                        subject = "[pipeline] Build #99 completed",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = 1_700_000_000_000.0 + 5 * 60_000.0,
                        preview = "Workflow #99 succeeded",
                    ),
            )
            vm.loadThreads(showLoading = false)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.rawThreadCount)
            assertEquals(4, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .all { it is InboxListItem.SingleThread },
            )

            // Advance clock past TTL -> stream re-bundles automatically
            now += top.xihale.puremail.data.SettingsRepository.DEFAULT_UNBUNDLE_TTL_MS + 1L
            vm.loadThreads(showLoading = false)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .first() is InboxListItem.BurstBundle,
            )
        }

    @Test
    fun `switching scopes or categories after unbundleBurst or setStreamCadence never serves stale cached page`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()
            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle

            // Cache both Mailbox(inboxId)+UPDATES and Unified+UPDATES
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .first() is InboxListItem.BurstBundle,
            )

            // Unbundle while viewing Unified
            vm.unbundleBurst(bundle)
            advanceTimeBy(200)
            advanceUntilIdle()

            // Immediately verify cache lookup for Mailbox(inboxId)+UPDATES does not return stale bundled page
            val cachedMailboxUpdates =
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Mailbox(inboxId),
                    category = Category.UPDATES,
                )
            assertEquals(null, cachedMailboxUpdates)

            // Switching back to Mailbox(inboxId) must never flash stale bundled page
            vm.selectScope(ThreadScope.Mailbox(inboxId))
            assertTrue(
                "Switching scope after unbundleBurst must not render a stale BurstBundle",
                vm.uiState.value.displayItems
                    .none { it is InboxListItem.BurstBundle },
            )
            advanceUntilIdle()
            assertEquals(4, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .all { it is InboxListItem.SingleThread },
            )

            // Same guarantee for setStreamCadence: inactive Unified scope cache is invalidated
            // while active Mailbox(inboxId) scope reloads with fresh unbundled items.
            vm.setStreamCadence(bundle.streamKey, DeliveryMode.INSTANT, accountId = bundle.accountId)
            advanceUntilIdle()
            assertEquals(
                null,
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Unified,
                    category = Category.UPDATES,
                ),
            )
            val refreshedMailbox =
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Mailbox(inboxId),
                    category = Category.UPDATES,
                )
            assertTrue(refreshedMailbox != null && refreshedMailbox.items.none { it is InboxListItem.BurstBundle })
        }

    @Test
    fun `shouldTriggerLoadMore blocks collapsed initial page loop and fires only after scrolling filled list`() {
        // 50 raw threads collapsed into 5 bundles fitting in viewport -> must NOT trigger loadMore
        assertEquals(
            false,
            shouldTriggerLoadMore(
                totalItemsCount = 5,
                lastVisibleIndex = 4,
                firstVisibleIndex = 0,
                firstVisibleScrollOffset = 0,
                canScrollForward = false,
                canScrollBackward = false,
                hasUserScrolled = false,
            ),
        )
        // Even if total is 3 bundles fitting in viewport -> must NOT trigger
        assertEquals(
            false,
            shouldTriggerLoadMore(
                totalItemsCount = 3,
                lastVisibleIndex = 2,
                firstVisibleIndex = 0,
                firstVisibleScrollOffset = 0,
                canScrollForward = false,
                canScrollBackward = false,
                hasUserScrolled = true,
            ),
        )
        // Initial render of 50 threads filling viewport before user scrolls -> must NOT trigger
        assertEquals(
            false,
            shouldTriggerLoadMore(
                totalItemsCount = 50,
                lastVisibleIndex = 9,
                firstVisibleIndex = 0,
                firstVisibleScrollOffset = 0,
                canScrollForward = true,
                canScrollBackward = false,
                hasUserScrolled = false,
            ),
        )
        // User scrolled near end of a filled list -> MUST trigger
        assertEquals(
            true,
            shouldTriggerLoadMore(
                totalItemsCount = 50,
                lastVisibleIndex = 45,
                firstVisibleIndex = 36,
                firstVisibleScrollOffset = 120,
                canScrollForward = true,
                canScrollBackward = true,
                hasUserScrolled = true,
            ),
        )
    }

    @Test
    fun `cursor append past 500 threads merges boundary-straddling bursts`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            gateway.addAccount(
                config =
                    AccountConfig(
                        email = "dev@example.com",
                        displayName = "Dev",
                        username = "dev@example.com",
                        imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                    ),
                secret = "imap",
                smtpSecret = "smtp",
            )
            val inbox = gateway.listMailboxes().first { it.role == MailboxRole.INBOX }
            val baseTime = 1_700_000_000_000.0
            // Seed 506 threads:
            // - 497 older/newer non-burst distinct streams (timestamps well separated)
            // - 6 burst threads straddling index 497..502 (3 on page 1 ending at 500, 3 on cursor page 2)
            // - 3 older single threads after the burst
            for (i in 0 until 497) {
                gateway.seedEmail(
                    mailboxId = inbox.id,
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "sep-$i",
                            accountId = inbox.accountId,
                            threadId = "t-sep-$i",
                            subject = "Separate #$i",
                            from = listOf(Address("Sender $i", "sender$i@example.org")),
                            receivedAt = baseTime + (1000 - i) * 60_000.0,
                            preview = "Msg $i",
                        ),
                )
            }
            val burstBase = baseTime + 500 * 60_000.0
            for (i in 0 until 6) {
                gateway.seedEmail(
                    mailboxId = inbox.id,
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "straddle-$i",
                            accountId = inbox.accountId,
                            threadId = "t-straddle-$i",
                            subject = "[ci] Straddle #$i",
                            from = listOf(Address("CI Bot", "ci@builds.example.org")),
                            receivedAt = burstBase - i * 30_000.0,
                            preview = "CI #$i",
                        ),
                )
            }

            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inbox.id), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            // Paginate up to MAX_SOFT_RELOAD_LIMIT (500), then one more cursor append past 500
            while (vm.uiState.value.rawThreadCount < 503 && vm.uiState.value.nextCursor != null) {
                vm.loadMore()
                advanceUntilIdle()
            }

            val state = vm.uiState.value
            assertEquals(503, state.rawThreadCount)
            val straddleBundles =
                state.displayItems
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .filter { it.streamKey == "sender:ci@builds.example.org" }
            assertEquals(
                "Straddling burst across 500-thread cursor boundary must merge into 1 bundle",
                1,
                straddleBundles.size,
            )
            assertEquals(6, straddleBundles.first().threadCount)
        }

    @Test
    fun `unbundleBurst registers reversible undo that restores bundle and reports failure on error`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 4)
            val settings = InMemorySettingsRepository(clock = { 1_000_000L })
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            val bundle =
                vm.uiState.value.displayItems
                    .first() as InboxListItem.BurstBundle
            vm.unbundleBurst(bundle, undoMessage = "Bundle unbundled")
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.displayItems.size)
            assertEquals("Bundle unbundled", vm.activeUndo.value?.message)

            // Undoing calls rebundleBurst and collapses threads back into a BurstBundle.
            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            assertTrue(settings.activeUnbundledStreamKeys().isEmpty())
            assertEquals(1, vm.uiState.value.displayItems.size)
            assertTrue(
                vm.uiState.value.displayItems
                    .first() is InboxListItem.BurstBundle,
            )

            // Simulated unbundle failure reports localized errorMessageRes instead of crashing.
            val failingSettings =
                object : SettingsRepository by settings {
                    override suspend fun unbundleBurst(
                        accountId: String,
                        mailboxId: String,
                        streamKey: String,
                        ttlMs: Long,
                    ): Unit = throw IllegalStateException("disk error")
                }
            val failingVm = MailboxViewModel(repo, failingSettings, ThreadScope.Mailbox(inboxId), testDispatcher)
            failingVm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            failingVm.unbundleBurst(bundle)
            advanceUntilIdle()
            assertEquals(R.string.burst_error_unbundle, failingVm.uiState.value.errorMessageRes)
        }

    @Test
    fun `undoLastAction reports mapped error when undo fails`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(gateway, count = 3)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            advanceUntilIdle()

            undo.enqueue(message = "Bundle unbundled") {
                throw MailCoreException.Storage("storage: failed")
            }
            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(R.string.error_storage, vm.uiState.value.errorMessageRes)
        }

    @Test
    fun `streamRules update triggers single head-resetting reload without cancelling loadJob`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstScenario(delegate, count = 60)
            val listInboxItemsCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                    ): InboxListPage {
                        listInboxItemsCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(countingGateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot(prefetchUi = false)
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            // Load page 2 so we have > 50 threads before triggering a stream rule change.
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(60, vm.uiState.value.rawThreadCount)

            listInboxItemsCalls.set(0)
            repo.setStreamRule(
                accountId = null,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "sender:noreply@builds.example.org",
                deliveryMode = DeliveryMode.INSTANT,
            )
            advanceUntilIdle()

            assertEquals(
                "Updating streamRules must trigger exactly one loadThreads reload",
                1,
                listInboxItemsCalls.get(),
            )
            assertEquals(
                "Stream rule reload must preserve resetToHead = true (50-thread head page)",
                MailboxViewModel.DEFAULT_PAGE_SIZE,
                vm.uiState.value.rawThreadCount,
            )
        }
}
