package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import top.xihale.puremail.core.ThreadSummary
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
                    override suspend fun threadSummariesByIds(
                        threadIds: List<String>,
                        accountId: String?,
                        preferredMailboxId: String?,
                    ): List<ThreadSummary> = throw MailCoreException.Storage("storage: database locked")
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

    @Test
    fun `hydrateDigestMemberThreads uses single batch lookup and never calls listThreads across 20 custom folders`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedAccount(delegate)
            val archiveId = delegate.listMailboxes(accountId).first { it.role == MailboxRole.ARCHIVE }.id
            val trashId = delegate.listMailboxes(accountId).first { it.role == MailboxRole.TRASH }.id
            val customMailboxes =
                (0 until 20).map { idx ->
                    delegate.createMailbox(accountId, "Custom-$idx")
                }
            val baseTime = 1_700_000_000_000.0
            delegate.seedEmail(
                mailboxId = inboxId,
                email =
                    EmailSummary(
                        id = "e-inbox",
                        accountId = accountId,
                        threadId = "t-inbox",
                        subject = "Inbox digest thread",
                        from = listOf(Address("News", "news@example.org")),
                        receivedAt = baseTime + 1_000.0,
                        isSeen = false,
                    ),
            )
            delegate.seedEmail(
                mailboxId = customMailboxes.last().id,
                email =
                    EmailSummary(
                        id = "e-custom-19",
                        accountId = accountId,
                        threadId = "t-custom-19",
                        subject = "Custom folder thread",
                        from = listOf(Address("News", "news@example.org")),
                        receivedAt = baseTime + 2_000.0,
                        isSeen = false,
                    ),
            )
            delegate.seedEmail(
                mailboxId = archiveId,
                email =
                    EmailSummary(
                        id = "e-archived",
                        accountId = accountId,
                        threadId = "t-archived",
                        subject = "Archived thread",
                        from = listOf(Address("News", "news@example.org")),
                        receivedAt = baseTime + 3_000.0,
                        isSeen = true,
                    ),
            )
            delegate.seedEmail(
                mailboxId = trashId,
                email =
                    EmailSummary(
                        id = "e-trashed",
                        accountId = accountId,
                        threadId = "t-trashed",
                        subject = "Trashed thread",
                        from = listOf(Address("News", "news@example.org")),
                        receivedAt = baseTime + 4_000.0,
                        isSeen = true,
                    ),
            )

            val listThreadsCalls = AtomicInteger(0)
            val batchLookupCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                    ): ThreadPage {
                        listThreadsCalls.incrementAndGet()
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun threadSummariesByIds(
                        threadIds: List<String>,
                        accountId: String?,
                        preferredMailboxId: String?,
                    ): List<ThreadSummary> {
                        batchLookupCalls.incrementAndGet()
                        return delegate.threadSummariesByIds(threadIds, accountId, preferredMailboxId)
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
            batchLookupCalls.set(0)

            val hydrated =
                hydrateDigestMemberThreads(
                    mailRepository = repo,
                    accountId = accountId,
                    mailboxId = inboxId,
                    memberThreadIds = setOf("t-inbox", "t-custom-19", "t-archived", "t-trashed", "t-deleted"),
                )

            assertEquals(listOf("t-custom-19", "t-inbox"), hydrated.map { it.threadId })
            assertEquals("Expected exactly 1 batch lookup call", 1, batchLookupCalls.get())
            assertEquals("Digest hydration must not fall back to listThreads", 0, listThreadsCalls.get())
        }

    @Test
    fun `observeBurstBundle tracks returned custom folder mailboxes and rehydrates on change`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedAccount(gateway)
            val customMailbox = gateway.createMailbox(accountId, "Alerts")
            gateway.seedEmail(
                mailboxId = customMailbox.id,
                email =
                    EmailSummary(
                        id = "e-alert-1",
                        accountId = accountId,
                        threadId = "t-alert-1",
                        subject = "Alert #1",
                        from = listOf(Address("Alerts", "alerts@example.org")),
                        receivedAt = 1_700_000_000_000.0,
                        isSeen = false,
                    ),
            )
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

            val bundles = mutableListOf<InboxListItem.BurstBundle?>()
            val job =
                launch {
                    repo
                        .observeBurstBundle(
                            accountId = accountId,
                            mailboxId = inboxId,
                            streamKey = "sender:alerts@example.org",
                            bundleId = "${MailRepository.NOTIFICATION_DIGEST_BUNDLE_PREFIX}sender:alerts@example.org:1",
                            memberThreadIds = listOf("t-alert-1"),
                        ).collect { bundles.add(it) }
                }
            advanceUntilIdle()

            assertEquals(1, bundles.last()?.unreadCount)

            // Mark thread read in the custom folder; trackedMailboxIds must trigger re-hydration
            gateway.setThreadKeywords(
                mailboxId = customMailbox.id,
                threadId = "t-alert-1",
                add = listOf(top.xihale.puremail.core.Keyword.SEEN),
            )
            advanceTimeBy(200)
            advanceUntilIdle()

            assertEquals(0, bundles.last()?.unreadCount)
            job.cancel()
        }

    @Test
    fun `benchmark digest hydration drops from 2+N listThreads queries to 1 batch lookup on 20 custom folders`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val (accountId, inboxId) = seedAccount(delegate)
            val archiveId = delegate.listMailboxes(accountId).first { it.role == MailboxRole.ARCHIVE }.id
            val customCount = 20
            val customMailboxes = (0 until customCount).map { idx -> delegate.createMailbox(accountId, "Folder-$idx") }
            val baseTime = 1_700_000_000_000.0

            for (i in 0 until 100) {
                delegate.seedEmail(
                    mailboxId = inboxId,
                    email =
                        EmailSummary(
                            id = "inbox-$i",
                            accountId = accountId,
                            threadId = "t-inbox-$i",
                            subject = "Inbox #$i",
                            from = listOf(Address("Sender", "sender@example.org")),
                            receivedAt = baseTime + i * 1_000.0,
                            isSeen = false,
                        ),
                )
            }
            for ((folderIdx, folder) in customMailboxes.withIndex()) {
                for (i in 0 until 50) {
                    delegate.seedEmail(
                        mailboxId = folder.id,
                        email =
                            EmailSummary(
                                id = "f-$folderIdx-$i",
                                accountId = accountId,
                                threadId = "t-f-$folderIdx-$i",
                                subject = "Folder $folderIdx #$i",
                                from = listOf(Address("Sender", "sender@example.org")),
                                receivedAt = baseTime + (folderIdx * 100 + i) * 1_000.0,
                                isSeen = false,
                            ),
                    )
                }
            }
            delegate.seedEmail(
                mailboxId = archiveId,
                email =
                    EmailSummary(
                        id = "archived-1",
                        accountId = accountId,
                        threadId = "t-archived-1",
                        subject = "Archived digest member",
                        from = listOf(Address("Sender", "sender@example.org")),
                        receivedAt = baseTime + 999_000.0,
                        isSeen = true,
                    ),
            )

            val memberIds = setOf("t-inbox-99", "t-f-19-49", "t-archived-1")
            val repo =
                MailRepository(
                    gateway = delegate,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            // Legacy 2 + N listThreads waterfall
            var waterfallQueries = 0
            val waterfallDurationsNs = mutableListOf<Long>()
            val batchDurationsNs = mutableListOf<Long>()
            repeat(10) {
                val t0 = System.nanoTime()
                val limit = maxOf(100, memberIds.size * 4)
                val byThreadId = LinkedHashMap<String, ThreadSummary>()
                var queries = 0
                for (scope in listOf(ThreadScope.Mailbox(inboxId), ThreadScope.Unified)) {
                    queries += 1
                    delegate.listThreads(scope = scope, limit = limit).threads.forEach { thread ->
                        if (thread.threadId in memberIds && thread.accountId == accountId) {
                            byThreadId.putIfAbsent(thread.threadId, thread)
                        }
                    }
                }
                if (byThreadId.size < memberIds.size) {
                    for (folder in customMailboxes) {
                        if (byThreadId.size >= memberIds.size) break
                        queries += 1
                        delegate.listThreads(scope = ThreadScope.Mailbox(folder.id), limit = limit).threads.forEach { thread ->
                            if (thread.threadId in memberIds && thread.accountId == accountId) {
                                byThreadId.putIfAbsent(thread.threadId, thread)
                            }
                        }
                    }
                }
                waterfallDurationsNs.add(System.nanoTime() - t0)
                waterfallQueries = queries

                val t1 = System.nanoTime()
                val batchThreads =
                    hydrateDigestMemberThreads(
                        mailRepository = repo,
                        accountId = accountId,
                        mailboxId = inboxId,
                        memberThreadIds = memberIds,
                    )
                batchDurationsNs.add(System.nanoTime() - t1)

                assertEquals(setOf("t-inbox-99", "t-f-19-49"), byThreadId.keys)
                assertEquals(setOf("t-inbox-99", "t-f-19-49"), batchThreads.map { it.threadId }.toSet())
            }

            waterfallDurationsNs.sort()
            batchDurationsNs.sort()
            val waterfallMedianUs = waterfallDurationsNs[waterfallDurationsNs.size / 2] / 1_000.0
            val batchMedianUs = batchDurationsNs[batchDurationsNs.size / 2] / 1_000.0
            println(
                "[BENCH Kotlin digest hydration 20 custom folders] " +
                    "waterfall_queries=$waterfallQueries batch_queries=1 " +
                    "waterfall_median_us=$waterfallMedianUs batch_median_us=$batchMedianUs",
            )
            assertEquals(2 + customCount, waterfallQueries)
            assertTrue(
                "Expected batch lookup ($batchMedianUs us) to be faster than waterfall ($waterfallMedianUs us)",
                batchMedianUs < waterfallMedianUs,
            )
        }
}
