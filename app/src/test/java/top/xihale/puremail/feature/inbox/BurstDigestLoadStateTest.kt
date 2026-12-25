package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.util.UserFacingError
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BurstDigestLoadStateTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun seedAccount(gateway: FakeMailCoreGateway): Pair<String, String> {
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
        return inbox.accountId to inbox.id
    }

    private suspend fun seedBurstThreads(
        gateway: FakeMailCoreGateway,
        count: Int = 3,
    ): Pair<String, String> {
        val (accountId, inboxId) = seedAccount(gateway)
        val baseTime = 1_700_000_000_000.0
        for (i in 0 until count) {
            gateway.seedEmail(
                mailboxId = inboxId,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "ci-$i",
                        accountId = accountId,
                        threadId = "t-ci-$i",
                        subject = "[pipeline] Build #$i completed",
                        from = listOf(Address("Build System", "noreply@builds.example.org")),
                        receivedAt = baseTime + i * 60_000.0,
                        preview = "Workflow #$i succeeded",
                    ),
            )
        }
        return accountId to inboxId
    }

    @Test
    fun `observeDigestLoadState emits Loading then Loaded for non-empty bundle`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedBurstThreads(gateway, count = 3)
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
            advanceUntilIdle()

            val streamKey = "sender:noreply@builds.example.org"
            val bundleId = "burst:$accountId:$inboxId:$streamKey:1700000000000"
            val states = mutableListOf<DigestLoadState>()
            val job =
                launch {
                    observeDigestLoadState(
                        mailRepository = repo,
                        accountId = accountId,
                        mailboxId = inboxId,
                        streamKey = streamKey,
                        bundleId = bundleId,
                    ).collect { states.add(it) }
                }
            advanceUntilIdle()

            assertTrue(states.size >= 2)
            assertEquals(DigestLoadState.Loading, states.first())
            val loaded = states.last() as DigestLoadState.Loaded
            assertNotNull(loaded.bundle)
            assertEquals(3, loaded.bundle!!.threads.size)
            job.cancel()
        }

    @Test
    fun `observeDigestLoadState emits Loading then Loaded with null bundle when empty`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedAccount(gateway)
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
            advanceUntilIdle()

            val states = mutableListOf<DigestLoadState>()
            val job =
                launch {
                    observeDigestLoadState(
                        mailRepository = repo,
                        accountId = accountId,
                        mailboxId = inboxId,
                        streamKey = "sender:missing@example.org",
                        bundleId = "burst:$accountId:$inboxId:sender:missing@example.org:1700000000000",
                    ).collect { states.add(it) }
                }
            advanceUntilIdle()

            assertTrue(states.size >= 2)
            assertEquals(DigestLoadState.Loading, states.first())
            val loaded = states.last() as DigestLoadState.Loaded
            assertNull(loaded.bundle)
            job.cancel()
        }

    @Test
    fun `observeDigestLoadState emits Error on repository failure and recovers to Loading then Loaded on retry`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedBurstThreads(delegate, count = 4)
            val shouldFail = AtomicBoolean(true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun getBurstBundle(
                        accountId: String,
                        mailboxId: String,
                        streamKey: String,
                        bundleId: String,
                        category: Category?,
                        config: BurstBundleConfig,
                    ): InboxListItem.BurstBundle? {
                        if (shouldFail.get()) {
                            throw MailCoreException.Network("network: connection reset")
                        }
                        return delegate.getBurstBundle(accountId, mailboxId, streamKey, bundleId, category, config)
                    }
                }
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val streamKey = "sender:noreply@builds.example.org"
            val bundleId = "burst:$accountId:$inboxId:$streamKey:1700000000000"
            val retryTriggers = MutableStateFlow(0)
            val states = mutableListOf<DigestLoadState>()
            val job =
                launch {
                    observeDigestLoadState(
                        mailRepository = repo,
                        accountId = accountId,
                        mailboxId = inboxId,
                        streamKey = streamKey,
                        bundleId = bundleId,
                        retryTriggers = retryTriggers,
                    ).collect { states.add(it) }
                }
            advanceUntilIdle()

            assertEquals(2, states.size)
            assertEquals(DigestLoadState.Loading, states[0])
            val errorState = states[1] as DigestLoadState.Error
            assertEquals(R.string.error_network, errorState.error.messageRes)

            // Recover gateway and trigger manual retry.
            shouldFail.set(false)
            retryTriggers.value += 1
            advanceUntilIdle()

            assertEquals(4, states.size)
            assertEquals(DigestLoadState.Loading, states[2])
            val recovered = states[3] as DigestLoadState.Loaded
            assertNotNull(recovered.bundle)
            assertEquals(4, recovered.bundle!!.threads.size)
            job.cancel()
        }

    @Test
    fun `hydrateDigestMemberThreads propagates repository exceptions instead of returning empty list`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                    ): ThreadPage = throw MailCoreException.Storage("storage: database locked")
                }
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )

            try {
                hydrateDigestMemberThreads(
                    mailRepository = repo,
                    accountId = "acc-1",
                    mailboxId = "1",
                    memberThreadIds = setOf("t-1", "t-2"),
                )
                fail("Expected MailCoreException.Storage to propagate from hydrateDigestMemberThreads")
            } catch (expected: MailCoreException.Storage) {
                assertTrue(expected.detail.contains("database locked"))
            }
        }

    @Test
    fun `resolveDigestSubtitle avoids zero-thread flash during Loading and Error states`() {
        val formatUnread: (String, Int) -> String = { w, c -> "$w · $c unread" }
        val formatAllRead: (String, Int) -> String = { w, c -> "$w · $c threads" }

        assertEquals(
            "09:15 - 11:40",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Loading,
                windowText = "09:15 - 11:40",
                hasTimeWindow = true,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 0,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "Loading…",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Loading,
                windowText = "",
                hasTimeWindow = false,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 0,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "09:15 - 11:40",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Error(UserFacingError(R.string.error_network)),
                windowText = "09:15 - 11:40",
                hasTimeWindow = true,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 0,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Error(UserFacingError(R.string.error_network)),
                windowText = "",
                hasTimeWindow = false,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 0,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "09:15 - 11:40 · 2 unread",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Loaded(bundle = null),
                windowText = "09:15 - 11:40",
                hasTimeWindow = true,
                loadingLabel = "Loading…",
                unreadCount = 2,
                memberCount = 4,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "09:15 - 11:40 · 4 threads",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Loaded(bundle = null),
                windowText = "09:15 - 11:40",
                hasTimeWindow = true,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 4,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
        assertEquals(
            "09:15 - 11:40",
            resolveDigestSubtitle(
                loadState = DigestLoadState.Loaded(bundle = null),
                windowText = "09:15 - 11:40",
                hasTimeWindow = true,
                loadingLabel = "Loading…",
                unreadCount = 0,
                memberCount = 0,
                formatUnread = formatUnread,
                formatAllRead = formatAllRead,
            ),
        )
    }

    @Test
    fun `shouldShowDigestOverflowMenu hides overflow when streamKey is blank`() {
        assertTrue(shouldShowDigestOverflowMenu("sender:noreply@builds.example.org"))
        assertFalse(shouldShowDigestOverflowMenu(""))
        assertFalse(shouldShowDigestOverflowMenu("   "))
    }

    @Test
    fun `updating a stream cadence rule triggers MailboxViewModel loadThreads once instead of twice`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedBurstThreads(delegate, count = 4)
            val listInboxCalls = AtomicInteger(0)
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
                        listInboxCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = MailboxViewModel(repo, settings, ThreadScope.Mailbox(inboxId), testDispatcher)
            vm.selectCategory(Category.UPDATES)
            advanceUntilIdle()

            // Reset counter after initial ViewModel load completes.
            listInboxCalls.set(0)

            repo.setStreamRule(
                accountId = accountId,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "sender:noreply@builds.example.org",
                deliveryMode = DeliveryMode.INSTANT,
            )
            advanceUntilIdle()

            assertEquals(
                "Updating a stream cadence rule should trigger exactly one inbox reload",
                1,
                listInboxCalls.get(),
            )
            assertEquals(4, vm.uiState.value.displayItems.size)
        }

    @Test
    fun `BurstDigestViewModel surfaces Error loadState on failure and recovers via retryLoad`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedBurstThreads(delegate, count = 3)
            val shouldFail = AtomicBoolean(true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun getBurstBundle(
                        accountId: String,
                        mailboxId: String,
                        streamKey: String,
                        bundleId: String,
                        category: Category?,
                        config: BurstBundleConfig,
                    ): InboxListItem.BurstBundle? {
                        if (shouldFail.get()) {
                            throw MailCoreException.Network("network: timeout")
                        }
                        return delegate.getBurstBundle(accountId, mailboxId, streamKey, bundleId, category, config)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val streamKey = "sender:noreply@builds.example.org"
            val bundleId = "burst:$accountId:$inboxId:$streamKey:1700000000000"
            val vm =
                BurstDigestViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = accountId,
                    mailboxId = inboxId,
                    streamKey = streamKey,
                    bundleId = bundleId,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            val errorState = vm.uiState.value.loadState as DigestLoadState.Error
            assertEquals(R.string.error_network, errorState.error.messageRes)
            assertTrue(
                vm.uiState.value.memberThreads
                    .isEmpty(),
            )

            shouldFail.set(false)
            vm.retryLoad()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            val loadedState = vm.uiState.value.loadState as DigestLoadState.Loaded
            assertNotNull(loadedState.bundle)
            assertEquals(3, vm.uiState.value.memberThreads.size)
        }
}
