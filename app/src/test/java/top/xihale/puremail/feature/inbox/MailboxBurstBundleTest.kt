package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.StreamDeliveryCadence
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
        vm.unbundleBurst(bundle)
        advanceTimeBy(200)
        advanceUntilIdle()

        assertEquals(4, vm.uiState.value.rawThreadCount)
        assertEquals(4, vm.uiState.value.displayItems.size)
        assertTrue(vm.uiState.value.displayItems.all { it is InboxListItem.SingleThread })

        // Verify per-stream cadence persistence also forces individual display.
        vm.setStreamCadence(bundle.streamKey, StreamDeliveryCadence.INSTANT)
        advanceUntilIdle()
        assertEquals(
            StreamDeliveryCadence.INSTANT,
            settings.settings.value.streamCadences[bundle.streamKey],
        )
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

            val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle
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
                email = EmailSummary(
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
            assertTrue(vm.uiState.value.displayItems.all { it is InboxListItem.SingleThread })

            // Advance clock past TTL -> stream re-bundles automatically
            now += top.xihale.puremail.data.SettingsRepository.DEFAULT_UNBUNDLE_TTL_MS + 1L
            vm.loadThreads(showLoading = false)
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.displayItems.size)
            assertTrue(vm.uiState.value.displayItems.first() is InboxListItem.BurstBundle)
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
            val bundle = vm.uiState.value.displayItems.first() as InboxListItem.BurstBundle

            // Cache both Mailbox(inboxId)+UPDATES and Unified+UPDATES
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.displayItems.size)
            assertTrue(vm.uiState.value.displayItems.first() is InboxListItem.BurstBundle)

            // Unbundle while viewing Unified
            vm.unbundleBurst(bundle)
            advanceTimeBy(200)
            advanceUntilIdle()

            // Immediately verify cache lookup for Mailbox(inboxId)+UPDATES does not return stale bundled page
            val cachedMailboxUpdates = repo.getCachedInboxListPage(
                scope = ThreadScope.Mailbox(inboxId),
                category = Category.UPDATES,
            )
            assertEquals(null, cachedMailboxUpdates)

            // Switching back to Mailbox(inboxId) must never flash stale bundled page
            vm.selectScope(ThreadScope.Mailbox(inboxId))
            assertTrue(
                "Switching scope after unbundleBurst must not render a stale BurstBundle",
                vm.uiState.value.displayItems.none { it is InboxListItem.BurstBundle },
            )
            advanceUntilIdle()
            assertEquals(4, vm.uiState.value.displayItems.size)
            assertTrue(vm.uiState.value.displayItems.all { it is InboxListItem.SingleThread })

            // Same guarantee for setStreamCadence: inactive Unified scope cache is invalidated
            // while active Mailbox(inboxId) scope reloads with fresh unbundled items.
            vm.setStreamCadence(bundle.streamKey, StreamDeliveryCadence.INSTANT)
            advanceUntilIdle()
            assertEquals(
                null,
                repo.getCachedInboxListPage(
                    scope = ThreadScope.Unified,
                    category = Category.UPDATES,
                ),
            )
            val refreshedMailbox = repo.getCachedInboxListPage(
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
    fun `cursor append past 500 threads merges boundary-straddling bursts`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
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
        // Seed 506 threads:
        // - 497 older/newer non-burst distinct streams (timestamps well separated)
        // - 6 burst threads straddling index 497..502 (3 on page 1 ending at 500, 3 on cursor page 2)
        // - 3 older single threads after the burst
        for (i in 0 until 497) {
            gateway.seedEmail(
                mailboxId = inbox.id,
                category = Category.UPDATES,
                email = EmailSummary(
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
                email = EmailSummary(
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
        val straddleBundles = state.displayItems
            .filterIsInstance<InboxListItem.BurstBundle>()
            .filter { it.streamKey == "stream:ci@builds.example.org" }
        assertEquals(
            "Straddling burst across 500-thread cursor boundary must merge into 1 bundle",
            1,
            straddleBundles.size,
        )
        assertEquals(6, straddleBundles.first().threadCount)
    }
}
