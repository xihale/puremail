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
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadScope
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
}
