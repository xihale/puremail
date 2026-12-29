package top.xihale.puremail.feature.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.navigation.buildDigestBundleId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BurstDigestViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun seedBurstInbox(
        gateway: FakeMailCoreGateway,
        count: Int = 4,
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
                        subject = "[pipeline] Build #$i",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = baseTime + i * 60_000.0,
                        preview = "Workflow #$i succeeded",
                    ),
            )
        }
        return inbox.id
    }

    @Test
    fun `unbundle is reversible via undoLastAction and emits BundleDissolved`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 4)
            val settings = InMemorySettingsRepository(clock = { 1_000_000L })
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val bundle =
                repo
                    .listInboxItems(scope = ThreadScope.Mailbox(inboxId), category = Category.UPDATES)
                    .items
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .single()

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = bundle.accountId,
                    mailboxId = bundle.mailboxId,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    initialStreamLabel = bundle.streamLabel,
                    ioDispatcher = testDispatcher,
                )
            val events = mutableListOf<BurstDigestEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events.add(it) } }
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertEquals(4, vm.uiState.value.memberThreads.size)

            vm.unbundle(undoMessage = "Bundle unbundled")
            advanceUntilIdle()

            assertEquals(1, settings.activeUnbundledStreamKeys().size)
            assertEquals("Bundle unbundled", vm.activeUndo.value?.message)
            assertTrue(events.contains(BurstDigestEvent.HapticSegmentTick))
            assertTrue(events.contains(BurstDigestEvent.BundleDissolved))

            vm.undoLastAction()
            advanceTimeBy(200)
            advanceUntilIdle()

            assertTrue(settings.activeUnbundledStreamKeys().isEmpty())
            collector.cancel()
        }

    @Test
    fun `unbundle failure emits localized ShowError with retryAction and retry succeeds`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 4)
            val baseSettings = InMemorySettingsRepository(clock = { 1_000_000L })
            val shouldFail = AtomicBoolean(true)
            val flakySettings =
                object : SettingsRepository by baseSettings {
                    override suspend fun unbundleBurst(
                        accountId: String,
                        mailboxId: String,
                        streamKey: String,
                        ttlMs: Long,
                    ) {
                        if (shouldFail.get()) {
                            throw IllegalStateException("storage unavailable")
                        }
                        baseSettings.unbundleBurst(accountId, mailboxId, streamKey, ttlMs)
                    }
                }
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), flakySettings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val bundle =
                repo
                    .listInboxItems(scope = ThreadScope.Mailbox(inboxId), category = Category.UPDATES)
                    .items
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .single()

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = flakySettings,
                    accountId = bundle.accountId,
                    mailboxId = bundle.mailboxId,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    ioDispatcher = testDispatcher,
                )
            val events = mutableListOf<BurstDigestEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events.add(it) } }
            advanceUntilIdle()

            vm.unbundle(undoMessage = "Bundle unbundled")
            advanceUntilIdle()

            val errorEvent = events.filterIsInstance<BurstDigestEvent.ShowError>().single()
            assertEquals(R.string.burst_error_unbundle, errorEvent.error.messageRes)
            val retryAction = errorEvent.retryAction as? BurstDigestRetryAction.Unbundle
            assertNotNull(retryAction)
            assertFalse(events.contains(BurstDigestEvent.BundleDissolved))

            shouldFail.set(false)
            vm.retry(retryAction!!)
            advanceUntilIdle()

            assertEquals(1, baseSettings.activeUnbundledStreamKeys().size)
            assertTrue(events.contains(BurstDigestEvent.BundleDissolved))
            collector.cancel()
        }

    @Test
    fun `undoLastAction failure emits mapped UserFacingError instead of swallowing exception`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 3)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = "1",
                    mailboxId = inboxId,
                    streamKey = "sender:noreply@builds.example.org",
                    bundleId = "burst:1:$inboxId:sender:noreply@builds.example.org:1700000000000",
                    ioDispatcher = testDispatcher,
                )
            val events = mutableListOf<BurstDigestEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events.add(it) } }
            advanceUntilIdle()

            undo.enqueue(message = "Bundle unbundled") {
                throw MailCoreException.Storage("storage: disk full")
            }
            vm.undoLastAction()
            advanceUntilIdle()

            val errorEvent = events.filterIsInstance<BurstDigestEvent.ShowError>().single()
            assertEquals(R.string.error_storage, errorEvent.error.messageRes)
            collector.cancel()
        }

    @Test
    fun `saveCadence INSTANT emits BundleDissolved without snackbar while Digest emits ShowSnackbarRes`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 4)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val bundle =
                repo
                    .listInboxItems(scope = ThreadScope.Mailbox(inboxId), category = Category.UPDATES)
                    .items
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .single()

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = bundle.accountId,
                    mailboxId = bundle.mailboxId,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    ioDispatcher = testDispatcher,
                )
            val events = mutableListOf<BurstDigestEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events.add(it) } }
            advanceUntilIdle()

            assertFalse(settings.settings.value.notificationDigestEnabled)
            vm.saveCadence(DeliveryMode.SCHEDULED_DIGEST)
            advanceUntilIdle()

            assertEquals(DeliveryMode.SCHEDULED_DIGEST, vm.uiState.value.currentCadence)
            assertTrue(settings.settings.value.notificationDigestEnabled)
            assertTrue(
                "Expected ShowSnackbarRes with auto-enabled digest time in $events",
                events.contains(BurstDigestEvent.ShowSnackbarRes(R.string.cadence_digest_auto_enabled, formatArg = "08:00")),
            )
            assertFalse(events.contains(BurstDigestEvent.BundleDissolved))

            events.clear()
            vm.saveCadence(DeliveryMode.SILENT_IN_INBOX)
            advanceUntilIdle()

            assertEquals(DeliveryMode.SILENT_IN_INBOX, vm.uiState.value.currentCadence)
            assertTrue(
                "Expected ShowSnackbarRes in $events",
                events.contains(BurstDigestEvent.ShowSnackbarRes(R.string.burst_cadence_updated)),
            )

            events.clear()
            vm.saveCadence(DeliveryMode.SCHEDULED_DIGEST)
            advanceUntilIdle()
            assertTrue(
                "Expected ShowSnackbarRes with saved digest time in $events",
                events.contains(BurstDigestEvent.ShowSnackbarRes(R.string.cadence_digest_saved_at_time, formatArg = "08:00")),
            )

            events.clear()
            vm.saveCadence(DeliveryMode.INSTANT)
            advanceUntilIdle()

            assertEquals(DeliveryMode.INSTANT, vm.uiState.value.currentCadence)
            assertTrue(events.contains(BurstDigestEvent.BundleDissolved))
            assertTrue(events.filterIsInstance<BurstDigestEvent.ShowSnackbarRes>().isEmpty())
            collector.cancel()
        }

    @Test
    fun `markAllRead performs zero repository writes when unreadCount is zero`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(delegate, count = 3)
            val keywordWrites = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        keywordWrites.incrementAndGet()
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(countingGateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            // Mark all threads read before opening the ViewModel.
            val allThreads = repo.listThreads(ThreadScope.Mailbox(inboxId)).threads
            repo.setThreadsKeywords(allThreads, add = listOf(Keyword.SEEN))
            advanceTimeBy(200)
            advanceUntilIdle()
            keywordWrites.set(0)

            val bundle =
                repo
                    .listInboxItems(scope = ThreadScope.Mailbox(inboxId), category = Category.UPDATES)
                    .items
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .single()
            assertEquals(0, bundle.unreadCount)

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = bundle.accountId,
                    mailboxId = bundle.mailboxId,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    ioDispatcher = testDispatcher,
                )
            val events = mutableListOf<BurstDigestEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events.add(it) } }
            advanceUntilIdle()

            assertEquals(0, vm.uiState.value.unreadCount)
            vm.markAllRead(undoMessage = "Marked as read")
            advanceUntilIdle()

            assertEquals(0, keywordWrites.get())
            assertTrue(events.isEmpty())
            collector.cancel()
        }

    @Test
    fun `notif_digest hydrates initialMemberThreadIds reactively through BurstDigestViewModel`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 3)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val targetThreads = repo.listThreads(ThreadScope.Mailbox(inboxId)).threads.take(2)
            val memberIds = targetThreads.map { it.threadId }
            val bundleId =
                buildDigestBundleId(
                    accountId = targetThreads.first().accountId,
                    streamKey = "",
                    threadIds = memberIds,
                )

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = targetThreads.first().accountId,
                    mailboxId = "",
                    streamKey = "",
                    bundleId = bundleId,
                    initialStreamLabel = "Scheduled Digest",
                    initialMemberThreadIds = memberIds,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertEquals("Scheduled Digest", vm.uiState.value.streamLabel)
            assertEquals(
                memberIds.toSet(),
                vm.uiState.value.memberThreads
                    .map { it.threadId }
                    .toSet(),
            )
            assertEquals(2, vm.uiState.value.unreadCount)

            vm.markAllRead(undoMessage = "2 marked read")
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(0, vm.uiState.value.unreadCount)
        }

    private class UnrelatedViewModel : ViewModel()

    @Test
    fun `factory creates BurstDigestViewModel and rejects unrelated ViewModel types`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 3)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val bundle =
                repo
                    .listInboxItems(scope = ThreadScope.Mailbox(inboxId), category = Category.UPDATES)
                    .items
                    .filterIsInstance<InboxListItem.BurstBundle>()
                    .single()

            val factory =
                BurstDigestViewModel.factory(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = bundle.accountId,
                    mailboxId = bundle.mailboxId,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    category = Category.UPDATES,
                    initialStreamLabel = bundle.streamLabel,
                    initialWindowStart = bundle.windowStart,
                    initialWindowEnd = bundle.windowEnd,
                )
            val store = ViewModelStore()
            try {
                val provider = ViewModelProvider(store, factory)
                val vm = provider[BurstDigestViewModel::class.java]
                advanceUntilIdle()

                assertEquals(bundle.accountId, vm.accountId)
                assertEquals(bundle.mailboxId, vm.mailboxId)
                assertEquals(bundle.streamKey, vm.streamKey)
                assertEquals(bundle.bundleId, vm.bundleId)
                assertEquals(Category.UPDATES, vm.category)
                assertFalse(vm.uiState.value.isLoading)
                assertEquals(3, vm.uiState.value.memberThreads.size)

                assertThrows(IllegalArgumentException::class.java) {
                    provider[UnrelatedViewModel::class.java]
                }
            } finally {
                store.clear()
            }
        }

    @Test
    fun `markAllRead in unthreaded mode marks only member latest emails read and preserves unread siblings`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val inboxId = seedBurstInbox(gateway, count = 2)
            val accountId = gateway.listMailboxes().first { it.id == inboxId }.accountId
            // Add an older unread sibling in thread t-ci-0 so thread t-ci-0 has two unread messages.
            gateway.seedEmail(
                mailboxId = inboxId,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "ci-0-sibling",
                        accountId = accountId,
                        threadId = "t-ci-0",
                        subject = "[pipeline] Build #0",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = 1_699_999_900_000.0,
                        preview = "Earlier sibling",
                        isSeen = false,
                    ),
            )
            val settings = InMemorySettingsRepository()
            settings.setConversationView(false)
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = accountId,
                    mailboxId = inboxId,
                    streamKey = "sender:noreply@builds.example.org",
                    bundleId = "burst:$accountId:$inboxId:sender:noreply@builds.example.org:1700000000000",
                    initialMemberThreadIds = listOf("t-ci-0", "t-ci-1"),
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            vm.markAllRead(undoMessage = "Marked as read")
            advanceUntilIdle()

            val thread0Emails = gateway.threadEmails("t-ci-0", contextMailboxId = inboxId).associateBy { it.id }
            assertTrue(thread0Emails.getValue("ci-0").isSeen)
            assertFalse(thread0Emails.getValue("ci-0-sibling").isSeen)
        }
}
