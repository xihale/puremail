package top.xihale.puremail.feature.inbox

import android.content.Context
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.EmailMove
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.Relocation
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadRelocation
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.navigation.buildDigestBundleId
import top.xihale.puremail.push.NotificationDecision
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.theme.segmentedItemShape

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BurstDigestActionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    private fun sampleThread(
        id: String,
        mailboxId: String = "1",
        accountId: String = "acc-1",
        unreadCount: Int = 1,
    ): ThreadSummary =
        ThreadSummary(
            key = "$mailboxId:$id",
            threadId = id,
            accountId = accountId,
            mailboxId = mailboxId,
            latest =
                EmailSummary(
                    id = "e-$id",
                    accountId = accountId,
                    threadId = id,
                    subject = "Build #$id",
                    from = listOf(Address("CI", "ci@example.org")),
                    receivedAt = 1_700_000_000_000.0,
                    preview = "Build passed",
                ),
            messageCount = 1,
            unreadCount = unreadCount,
            isFlagged = false,
            hasAttachment = false,
            lastReceivedAt = 1_700_000_000_000.0,
            category = Category.UPDATES,
        )

    @Test
    fun `resolveBurstDigestCadence prefers account-scoped stream rule over global rule and defaults to BURST_COALESCED`() {
        val streamKey = "stream:ci@example.org"
        val rules =
            listOf(
                StreamRule("1", null, StreamScopeKind.STREAM, streamKey, DeliveryMode.SCHEDULED_DIGEST, 1.0),
                StreamRule("2", "acc-2", StreamScopeKind.STREAM, streamKey, DeliveryMode.INSTANT, 2.0),
                StreamRule("3", "acc-1", StreamScopeKind.SENDER, streamKey, DeliveryMode.SILENT_IN_INBOX, 3.0),
            )

        // Matches global rule when no account-scoped STREAM rule exists for acc-1.
        assertEquals(
            DeliveryMode.SCHEDULED_DIGEST,
            resolveBurstDigestCadence("acc-1", "  STREAM:CI@EXAMPLE.ORG ", rules),
        )

        // Prefers account-scoped STREAM rule over global rule.
        val withAccountRule =
            rules +
                StreamRule(
                    id = "4",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamKey,
                    deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                    updatedAt = 4.0,
                )
        assertEquals(
            DeliveryMode.SILENT_IN_INBOX,
            resolveBurstDigestCadence("acc-1", streamKey, withAccountRule),
        )

        // Defaults to BURST_COALESCED when no matching STREAM rule exists.
        assertEquals(
            DeliveryMode.BURST_COALESCED,
            resolveBurstDigestCadence("acc-1", "sender:other@example.org", withAccountRule),
        )
    }

    @Test
    fun `saveCadence persists account-scoped STREAM rule and suppresses immediate alerts for Digest and Silent`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()

            val streamKey = "sender:ci@example.org"
            var confirmCount = 0
            var backCalled = false

            assertFalse(settings.settings.value.notificationDigestEnabled)
            val outcome =
                BurstDigestActions.saveCadence(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = "acc-1",
                    streamKey = streamKey,
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    onConfirmHaptic = { confirmCount++ },
                    onBundleDissolved = { backCalled = true },
                )

            assertTrue(outcome is BurstDigestActionOutcome.Success)
            assertTrue((outcome as BurstDigestActionOutcome.Success).digestAutoEnabled)
            assertTrue(settings.settings.value.notificationDigestEnabled)
            assertEquals(1, confirmCount)
            assertFalse(backCalled)
            assertEquals(1, repo.streamRules.value.size)
            val saved = repo.streamRules.value.single()
            assertEquals("acc-1", saved.accountId)
            assertEquals(StreamScopeKind.STREAM, saved.scopeKind)
            assertEquals(streamKey, saved.scopeValue)
            assertEquals(DeliveryMode.SCHEDULED_DIGEST, saved.deliveryMode)

            val incoming =
                NewMessage(
                    mailboxId = "1",
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "e-new",
                            accountId = "acc-1",
                            threadId = "t-new",
                            subject = "CI build failed",
                            from = listOf(Address("CI", "ci@example.org")),
                            receivedAt = 1_700_000_000_000.0,
                            preview = "Logs",
                            streamKey = streamKey,
                        ),
                    streamKey = streamKey,
                )
            val routingSettings =
                settings.settings.value.copy(
                    notificationsEnabled = true,
                    notificationCategories = Category.entries.toSet(),
                )
            val digestDecision =
                NotificationPolicy.decideNotification(
                    message = incoming,
                    settings = routingSettings,
                    streamState = null,
                    nowMs = 1_700_000_000_000L,
                    currentHour = 12,
                    streamRules = repo.streamRules.value,
                )
            assertTrue(digestDecision is NotificationDecision.EnqueueDigest)

            // Updating to SILENT_IN_INBOX also suppresses immediate alerts.
            BurstDigestActions.saveCadence(
                mailRepository = repo,
                settingsRepository = settings,
                accountId = "acc-1",
                streamKey = streamKey,
                deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                onConfirmHaptic = { confirmCount++ },
                onBundleDissolved = { backCalled = true },
            )
            val silentDecision =
                NotificationPolicy.decideNotification(
                    message = incoming,
                    settings = routingSettings,
                    streamState = null,
                    nowMs = 1_700_000_000_000L,
                    currentHour = 12,
                    streamRules = repo.streamRules.value,
                )
            assertTrue(silentDecision is NotificationDecision.SuppressSilent)

            // Updating to INSTANT always invokes onBundleDissolved (single-pane and two-pane).
            BurstDigestActions.saveCadence(
                mailRepository = repo,
                settingsRepository = settings,
                accountId = "acc-1",
                streamKey = streamKey,
                deliveryMode = DeliveryMode.INSTANT,
                onConfirmHaptic = { confirmCount++ },
                onBundleDissolved = { backCalled = true },
            )
            assertTrue(backCalled)
            assertEquals(3, confirmCount)
        }

    @Test
    fun `archiveBundle failure suppresses confirmation haptics, preserves threads, and maps localized error`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun moveThreads(
                        threads: List<ThreadKey>,
                        destination: Destination,
                        holdMs: Int,
                    ): List<ThreadRelocation> = throw MailCoreException.Server("server: 500 internal error")
                }
            val repo =
                MailRepository(
                    failingGateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                    testDispatcher,
                )

            val initialThreads = listOf(sampleThread("t-1"), sampleThread("t-2"))
            var currentThreads = initialThreads
            var confirmCount = 0
            var backCalled = false

            val outcome =
                BurstDigestActions.archiveBundle(
                    mailRepository = repo,
                    memberThreads = currentThreads,
                    archiveUndoMessage = "2 archived",
                    showBackButton = true,
                    onConfirmHaptic = { confirmCount++ },
                    onBack = { backCalled = true },
                    onClearThreads = { currentThreads = emptyList() },
                )

            assertEquals(0, confirmCount)
            assertFalse(backCalled)
            assertEquals(initialThreads, currentThreads)
            val failure = outcome as BurstDigestActionOutcome.Failure
            assertEquals(R.string.error_server, failure.error.messageRes)
        }

    @Test
    fun `saveCadence failure suppresses confirmation haptics, does not navigate back, and maps localized error`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setStreamRule(
                        accountId: String?,
                        scopeKind: StreamScopeKind,
                        scopeValue: String,
                        deliveryMode: DeliveryMode,
                    ): StreamRule = throw MailCoreException.Storage("storage: sqlite busy")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    failingGateway,
                    InMemorySecretStore(),
                    settings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                    testDispatcher,
                )

            var confirmCount = 0
            var backCalled = false

            val outcome =
                BurstDigestActions.saveCadence(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = "acc-1",
                    streamKey = "sender:ci@example.org",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    onConfirmHaptic = { confirmCount++ },
                    onBundleDissolved = { backCalled = true },
                )

            assertEquals(0, confirmCount)
            assertFalse(backCalled)
            assertFalse(settings.settings.value.notificationDigestEnabled)
            val failure = outcome as BurstDigestActionOutcome.Failure
            assertEquals(R.string.error_storage, failure.error.messageRes)
        }

    @Test
    fun `archiveBundle triggers confirmation haptics and updates state on success`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    undo,
                    backgroundScope,
                    testDispatcher,
                )
            repo.boot()

            val initialThreads =
                repo
                    .listThreads(
                        top.xihale.puremail.core.ThreadScope
                            .Mailbox("1"),
                    ).threads
                    .take(2)
            assertTrue(initialThreads.isNotEmpty())

            var currentThreads = initialThreads
            var confirmCount = 0
            val archiveOutcome =
                BurstDigestActions.archiveBundle(
                    mailRepository = repo,
                    memberThreads = currentThreads,
                    archiveUndoMessage = "2 archived",
                    showBackButton = false,
                    onConfirmHaptic = { confirmCount++ },
                    onBack = {},
                    onClearThreads = { currentThreads = emptyList() },
                )
            assertTrue(archiveOutcome is BurstDigestActionOutcome.Success)
            assertEquals(1, confirmCount)
            assertTrue(currentThreads.isEmpty())
        }

    @Test
    fun `burstDigestThreadItems registers 200 individual keyed lazy items instead of one eager block`() {
        val threads = List(200) { index -> sampleThread(id = "t-$index") }
        val queueItems = threads.map { ThreadQueueItem(threadId = it.threadId, mailboxId = it.mailboxId) }
        var singleItemCalls = 0
        var lazyItemsCount = 0
        var keyProvider: ((Int) -> Any)? = null
        var contentTypeProvider: ((Int) -> Any?)? = null

        val recordingScope =
            object : LazyListScope {
                override fun item(
                    key: Any?,
                    contentType: Any?,
                    content: @Composable LazyItemScope.() -> Unit,
                ) {
                    singleItemCalls++
                }

                override fun items(
                    count: Int,
                    key: ((index: Int) -> Any)?,
                    contentType: (index: Int) -> Any?,
                    itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
                ) {
                    lazyItemsCount += count
                    keyProvider = key
                    contentTypeProvider = contentType
                }
            }

        recordingScope.burstDigestThreadItems(
            memberThreads = threads,
            queueItems = queueItems,
            timeFormat = TimeFormatPreference.SYSTEM,
            onOpenThread = { _, _, _ -> },
        )

        assertEquals(0, singleItemCalls)
        assertEquals(200, lazyItemsCount)

        val keys = (0 until 200).map { index -> keyProvider?.invoke(index) }
        assertEquals(200, keys.toSet().size)
        assertEquals("digest_thread_1:t-0", keys.first())
        assertEquals("digest_thread_1:t-199", keys.last())
        assertTrue((0 until 200).all { index -> contentTypeProvider?.invoke(index) == "digest_thread" })

        val navQueue =
            ThreadNavQueue.fromItems(
                items = queueItems,
                selectedThreadId = "t-123",
                selectedMailboxId = "1",
            )
        assertEquals(200, navQueue.items.size)
        assertEquals(123, navQueue.initialIndex)
    }

    @Test
    fun `segmentedItemShape applies expected outer and inner corners for single and 200-thread digests`() {
        assertEquals(RoundedCornerShape(20.dp), segmentedItemShape(index = 0, count = 1))
        assertEquals(
            RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 4.dp),
            segmentedItemShape(index = 0, count = 200),
        )
        assertEquals(
            RoundedCornerShape(4.dp),
            segmentedItemShape(index = 1, count = 200),
        )
        assertEquals(
            RoundedCornerShape(4.dp),
            segmentedItemShape(index = 198, count = 200),
        )
        assertEquals(
            RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 20.dp, bottomEnd = 20.dp),
            segmentedItemShape(index = 199, count = 200),
        )
    }

    @Test
    fun `unbundle registers reversible undo that calls rebundleBurst and surfaces failures`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(clock = { 1_000_000L })
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)

            var segmentHaptics = 0
            var dissolved = 0
            val outcome =
                BurstDigestActions.unbundle(
                    mailRepository = repo,
                    settingsRepository = settings,
                    accountId = "acc-1",
                    mailboxId = "1",
                    streamKey = "sender:ci@example.org",
                    undoMessage = "Bundle unbundled",
                    onSegmentHaptic = { segmentHaptics++ },
                    onBundleDissolved = { dissolved++ },
                )

            assertTrue(outcome is BurstDigestActionOutcome.Success)
            assertEquals(1, segmentHaptics)
            assertEquals(1, dissolved)
            assertEquals(1, settings.activeUnbundledStreamKeys().size)
            assertEquals("Bundle unbundled", undo.activeEntry.value?.message)

            // Invoking undo restores bundling by removing the UnbundledStreamRecord.
            assertTrue(undo.undo())
            assertTrue(settings.activeUnbundledStreamKeys().isEmpty())

            // Simulated storage failure maps localized fallback and suppresses haptics & dismissal.
            val failingSettings =
                object : SettingsRepository by settings {
                    override suspend fun unbundleBurst(
                        accountId: String,
                        mailboxId: String,
                        streamKey: String,
                        ttlMs: Long,
                    ): Unit = throw IllegalStateException("prefs write failed")
                }
            val failedOutcome =
                BurstDigestActions.unbundle(
                    mailRepository = repo,
                    settingsRepository = failingSettings,
                    accountId = "acc-1",
                    mailboxId = "1",
                    streamKey = "sender:ci@example.org",
                    undoMessage = "Bundle unbundled",
                    onSegmentHaptic = { segmentHaptics++ },
                    onBundleDissolved = { dissolved++ },
                )
            assertEquals(1, segmentHaptics)
            assertEquals(1, dissolved)
            val failure = failedOutcome as BurstDigestActionOutcome.Failure
            assertEquals(R.string.burst_error_unbundle, failure.error.messageRes)
        }

    @Test
    fun `observeBurstBundle with notif_digest updates live on setThreadsKeywordsWithUndo, moveThreadsWithUndo, and Undo`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    undo,
                    backgroundScope,
                    testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val targetThreads =
                repo
                    .listThreads(
                        top.xihale.puremail.core.ThreadScope
                            .Mailbox("1"),
                    ).threads
                    .take(2)
            assertEquals(2, targetThreads.size)

            // Ensure both target threads start unread so unreadCount transitions are deterministic.
            repo.setThreadsKeywords(threads = targetThreads, remove = listOf(Keyword.SEEN))
            advanceTimeBy(200)
            advanceUntilIdle()

            val memberIds = targetThreads.map { it.threadId }
            val bundleId =
                buildDigestBundleId(
                    accountId = targetThreads.first().accountId,
                    streamKey = "",
                    threadIds = memberIds,
                )

            val emissions = mutableListOf<InboxListItem.BurstBundle?>()
            val collectJob =
                launch {
                    repo
                        .observeBurstBundle(
                            accountId = targetThreads.first().accountId,
                            mailboxId = "",
                            streamKey = "",
                            bundleId = bundleId,
                            memberThreadIds = memberIds,
                            fallbackStreamLabel = "Scheduled Digest",
                        ).collect { emissions.add(it) }
                }
            advanceUntilIdle()

            val initial = emissions.lastOrNull()
            assertNotNull(initial)
            assertEquals(2, initial!!.totalCount)
            assertEquals(2, initial.unreadCount)
            assertEquals(memberIds.toSet(), initial.threads.map { it.threadId }.toSet())

            // Mark all read with undo -> live unreadCount drops to 0.
            repo.setThreadsKeywordsWithUndo(
                threads = initial.threads,
                add = listOf(Keyword.SEEN),
            )
            advanceTimeBy(200)
            advanceUntilIdle()

            val afterMarkRead = emissions.lastOrNull()
            assertNotNull(afterMarkRead)
            assertEquals(2, afterMarkRead!!.totalCount)
            assertEquals(0, afterMarkRead.unreadCount)

            // Undo mark all read -> live unreadCount returns to 2.
            repo.undoManager.undo()
            advanceTimeBy(200)
            advanceUntilIdle()

            val afterUndoRead = emissions.lastOrNull()
            assertNotNull(afterUndoRead)
            assertEquals(2, afterUndoRead!!.totalCount)
            assertEquals(2, afterUndoRead.unreadCount)

            // Archive bundle with undo -> hydrated digest becomes null (EmptyState).
            repo.moveThreadsWithUndo(
                threads = afterUndoRead.threads,
                destination = Destination.Archive,
            )
            advanceTimeBy(200)
            advanceUntilIdle()

            assertNull(emissions.last())

            // Undo archive -> member threads and unreadCount are restored reactively.
            repo.undoManager.undo()
            advanceTimeBy(200)
            advanceUntilIdle()

            val afterUndoArchive = emissions.lastOrNull()
            assertNotNull(afterUndoArchive)
            assertEquals(2, afterUndoArchive!!.totalCount)
            assertEquals(2, afterUndoArchive.unreadCount)
            assertEquals(memberIds.toSet(), afterUndoArchive.threads.map { it.threadId }.toSet())

            collectJob.cancel()
        }

    @Test
    fun `archiveBundle in unthreaded mode archives only member latest emails and preserves siblings`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.setConversationView(false)
            val undo = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undo, backgroundScope, testDispatcher)
            repo.boot()
            advanceUntilIdle()

            // Thread 201 in mailbox "1" has emails 101 and 102; pass only the unthreaded row for 102.
            val row102 =
                gateway
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox("1"),
                        groupByThread = false,
                    ).threads
                    .first { it.latest.id == "102" }

            val outcome =
                BurstDigestActions.archiveBundle(
                    mailRepository = repo,
                    memberThreads = listOf(row102),
                    archiveUndoMessage = "Archived",
                    showBackButton = true,
                    onConfirmHaptic = {},
                    onBack = {},
                    onClearThreads = {},
                    conversationView = false,
                )
            advanceUntilIdle()

            assertTrue(outcome is BurstDigestActionOutcome.Success)
            val remainingInInbox = gateway.threadEmails("201", contextMailboxId = "1").map { it.id }
            assertEquals(listOf("101"), remainingInInbox)
        }

    @Test
    fun `burstDigestScreen archive prompts when confirmBeforeArchiving is enabled and respects confirm or dismiss`() {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(confirmBeforeArchiving = true),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(appScope),
                    scope = appScope,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val targetThreads =
                runBlocking {
                    repo.boot()
                    repo
                        .listThreads(
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox("1"),
                        ).threads
                        .take(2)
                }
            assertEquals(2, targetThreads.size)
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
                    category = null,
                    initialStreamLabel = "Scheduled Digest",
                    initialWindowStart = 0.0,
                    initialWindowEnd = 0.0,
                    initialMemberThreadIds = memberIds,
                )
            var backCalled = false

            composeRule.setContent {
                MaterialTheme {
                    BurstDigestScreen(
                        accountId = targetThreads.first().accountId,
                        mailboxId = "",
                        streamKey = "",
                        bundleId = bundleId,
                        mailRepository = repo,
                        settingsRepository = settings,
                        onOpenThread = { _, _, _ -> },
                        onBack = { backCalled = true },
                        initialStreamLabel = "Scheduled Digest",
                        initialMemberThreadIds = memberIds,
                        showBackButton = true,
                        viewModel = vm,
                    )
                }
            }
            composeRule.waitForIdle()

            val context = ApplicationProvider.getApplicationContext<Context>()
            val archiveCd = context.getString(R.string.burst_action_archive_bundle)
            val expectedTitle = context.resources.getQuantityString(R.plurals.confirm_action_archive_count_title, 2, 2)
            val expectedMessage = context.resources.getQuantityString(R.plurals.confirm_action_archive_count_message, 2, 2)
            val cancelLabel = context.getString(R.string.common_cancel)
            val confirmLabel = context.getString(R.string.confirm_action_archive_button)

            // Tapping Archive opens ConfirmDialog instead of archiving immediately.
            composeRule.onNodeWithContentDescription(archiveCd).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expectedTitle).assertIsDisplayed()
            composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
            assertFalse(backCalled)
            assertEquals(2, vm.uiState.value.memberThreads.size)

            // Dismissing keeps the bundle unarchived.
            composeRule.onNodeWithText(cancelLabel).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expectedTitle).assertDoesNotExist()
            assertFalse(backCalled)
            assertEquals(2, vm.uiState.value.memberThreads.size)

            // Confirming archives the bundle and navigates back.
            composeRule.onNodeWithContentDescription(archiveCd).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(confirmLabel).performClick()
            composeRule.waitForIdle()
            assertTrue(backCalled)
            assertNotNull(repo.undoManager.activeEntry.value)
        } finally {
            appScope.cancel()
        }
    }
}
