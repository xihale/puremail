package top.xihale.puremail.feature.inbox

import java.util.concurrent.atomic.AtomicInteger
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
import androidx.compose.runtime.saveable.SaverScope
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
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
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoManager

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
            config = AccountConfig(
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
                email = EmailSummary(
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
    fun `seven automated threads collapse into one burst bundle and preserve rawThreadCount`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val inboxId = seedBurstScenario(gateway, count = 7)
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
        repo.boot()
        advanceUntilIdle()

        val vm = MailboxViewModel(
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
    fun `multi-select fan-out toggles all member thread keys`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
        vm.toggleBundleSelection(bundle)
        assertEquals(5, vm.uiState.value.selectedThreadKeys.size)
        assertTrue(bundle.threads.all { it.key in vm.uiState.value.selectedThreadKeys })

        vm.toggleBundleSelection(bundle)
        assertTrue(vm.uiState.value.selectedThreadKeys.isEmpty())
    }

    @Test
    fun `swipe archive fans out across bundle with single reversible undo`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
    fun `unbundle and instant delivery cadence expand bundle into individual rows`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
        vm.unbundleBurst(bundle.bundleId)
        advanceTimeBy(200)
        advanceUntilIdle()

        assertEquals(4, vm.uiState.value.rawThreadCount)
        assertEquals(4, vm.uiState.value.displayItems.size)
        assertTrue(vm.uiState.value.displayItems.all { it is InboxListItem.SingleThread })

        // Verify per-stream cadence persistence writes to SQLite StreamRule.
        vm.setStreamCadence(bundle.streamKey, DeliveryMode.INSTANT, accountId = bundle.accountId)
        advanceUntilIdle()
        val savedRule = repo.streamRules.value.firstOrNull {
            it.accountId == bundle.accountId &&
                it.scopeKind == StreamScopeKind.STREAM &&
                it.scopeValue == bundle.streamKey.lowercase()
        }
        assertEquals(DeliveryMode.INSTANT, savedRule?.deliveryMode)
        assertTrue(settings.settings.value.streamCadences.isEmpty())
    }

    @Test
    fun `setting stream to INSTANT via repository stream rule unbundles inbox automatically`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
        assertTrue(vm.uiState.value.displayItems.all { it is InboxListItem.SingleThread })
    }

    @Test
    fun `markBundleRead and toggleBundleFlag reduce 2N FFI calls to 1 and dismiss notifications on mark read`() = runTest(testDispatcher) {
        val threadCount = 7
        val delegate = FakeMailCoreGateway(seedSampleData = false)
        val inboxId = seedBurstScenario(delegate, count = threadCount)

        val setThreadsKeywordsCalls = AtomicInteger(0)
        val setThreadKeywordsCalls = AtomicInteger(0)
        val threadEmailsCalls = AtomicInteger(0)
        val countingGateway = object : MailCoreGateway by delegate {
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
        val repo = MailRepository(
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
        val updatedBundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
    fun `BurstDigestScreen markBurstDigestAllRead batches N unread threads into one FFI call and zeroes unread counts`() = runTest(testDispatcher) {
        val threadCount = 6
        val delegate = FakeMailCoreGateway(seedSampleData = false)
        val inboxId = seedBurstScenario(delegate, count = threadCount)

        val setThreadsKeywordsCalls = AtomicInteger(0)
        val setThreadKeywordsCalls = AtomicInteger(0)
        val threadEmailsCalls = AtomicInteger(0)
        val countingGateway = object : MailCoreGateway by delegate {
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
        val repo = MailRepository(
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
    fun `BurstDigestScreen collectBurstDigestMemberChanges debounces rapid mailboxChanges within 80ms and uses latest-wins`() = runTest(testDispatcher) {
        val delegate = FakeMailCoreGateway(seedSampleData = false)
        val inboxId = seedBurstScenario(delegate, count = 5)

        val listThreadsCalls = AtomicInteger(0)
        var gateFirstRefresh: CompletableDeferred<Unit>? = null
        val countingGateway = object : MailCoreGateway by delegate {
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

        val repo = MailRepository(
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

        val collectorJob = backgroundScope.launch {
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
    fun `markBundleRead enqueues reversible undo and restores exact prior read state`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
        assertEquals(3, bundle.unreadCount)

        vm.markBundleRead(bundle, markRead = true, undoMessage = "Marked 4 as read")
        advanceTimeBy(200)
        advanceUntilIdle()

        val afterRead = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
        assertEquals(0, afterRead.unreadCount)
        assertEquals("Marked 4 as read", vm.activeUndo.value?.message)

        vm.undoLastAction()
        advanceTimeBy(200)
        advanceUntilIdle()

        val afterUndo = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
        assertEquals(3, afterUndo.unreadCount)
        val restoredById = afterUndo.threads.associateBy { it.latest.id }
        assertEquals(0, restoredById["ci-0"]?.unreadCount)
        assertEquals(1, restoredById["ci-1"]?.unreadCount)
        assertEquals(1, restoredById["ci-2"]?.unreadCount)
        assertEquals(1, restoredById["ci-3"]?.unreadCount)
    }

    @Test
    fun `toggleBundleFlag enqueues reversible undo and restores exact prior flag state`() = runTest(testDispatcher) {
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

        val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
    fun `observeBurstBundle reloads bundle beyond 100 newer threads and appends newly arriving burst mail`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val inboxId = seedBurstScenario(gateway, count = 4)
        val inbox = gateway.listMailboxes().first { it.id == inboxId }
        val baseTime = 1_700_000_000_000.0

        // Seed 115 newer unrelated threads so the burst sits past the newest 100 threads.
        for (i in 0 until 115) {
            gateway.seedEmail(
                mailboxId = inboxId,
                category = Category.PRIMARY,
                email = EmailSummary(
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

        val streamKey = "stream:noreply@builds.example.org"
        val bundleId = "burst:${inbox.accountId}:$inboxId:$streamKey:${baseTime.toLong()}"

        val emissions = mutableListOf<InboxListItem.BurstBundle?>()
        val collectJob = launch {
            repo.observeBurstBundle(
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
            email = EmailSummary(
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
    fun `DetailPaneTargetSaver round-trips Burst, Thread, and null targets`() {
        val scope = SaverScope { true }

        val burst = DetailPaneTarget.Burst(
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
}
