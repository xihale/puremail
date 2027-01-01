package top.xihale.puremail.push

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.DigestEnqueueItem
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.SendingSignals
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.StreamStateKey
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.util.Calendar

class NotificationRouterTest {
    private fun automatedMessage(
        id: String,
        subject: String,
        receivedAt: Double,
        streamName: String = "ci",
    ): NewMessage =
        NewMessage(
            mailboxId = "1",
            category = Category.UPDATES,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = "acc-1",
                    from = listOf(Address(name = "$streamName Bot", email = "$streamName@alerts.example.test")),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = "Build notification $id",
                    receivedAt = receivedAt,
                ),
            listId = "<$streamName.example.test>",
            streamKey = "list:$streamName.example.test",
            signals = SendingSignals(automated = true, bulk = true),
        )

    private fun humanPrimaryMessage(
        id: String,
        subject: String,
        receivedAt: Double,
    ): NewMessage =
        NewMessage(
            mailboxId = "1",
            category = Category.PRIMARY,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = "acc-1",
                    from = listOf(Address(name = "Alex", email = "alex@example.test")),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = "Hey, quick question $id",
                    receivedAt = receivedAt,
                ),
            listId = null,
            streamKey = null,
            signals = SendingSignals(),
        )

    @Test
    fun coalescedBurstSubjectsSurviveRouterRestartAndResetOnNewWindow() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            var nowMs = 1_700_000_000_000L
            val postedBursts = mutableListOf<Pair<NotificationDecision.CoalesceSummary, List<String>>>()

            fun createRouter() =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, decision, recentLines, _ ->
                        postedBursts += decision to recentLines
                    },
                    scheduleDigest = {},
                    nowMsProvider = { nowMs },
                )

            // First router instance processes 4 messages in the same burst window -> 1 coalesced post
            // with aggregated subjects and preserved initial-alert audibility.
            val routerBeforeRestart = createRouter()
            val batch1 =
                (1..4).map { idx ->
                    automatedMessage(id = "e-$idx", subject = "Build #$idx", receivedAt = (nowMs + idx * 1000).toDouble())
                }
            gateway.seedPendingNewMail("acc-1", batch1)
            gateway.takeNewMail("acc-1")
            routerBeforeRestart.processPendingNotifications("acc-1")

            assertEquals(1, postedBursts.size)
            assertTrue(postedBursts[0].first.isInitialAlert)
            assertFalse(postedBursts[0].first.silent)
            assertEquals(4, postedBursts[0].first.burstCount)
            assertEquals(listOf("Build #4", "Build #3", "Build #2", "Build #1"), postedBursts[0].second)

            // Simulate process death by constructing a brand-new NotificationRouter backed by the same repo/store.
            nowMs += 60_000L
            val routerAfterRestart = createRouter()
            val batch2 =
                (5..7).map { idx ->
                    automatedMessage(id = "e-$idx", subject = "Build #$idx", receivedAt = (nowMs + idx * 1000).toDouble())
                }
            gateway.seedPendingNewMail("acc-1", batch2)
            gateway.takeNewMail("acc-1")
            routerAfterRestart.processPendingNotifications("acc-1")

            assertEquals(2, postedBursts.size)
            assertFalse(postedBursts[1].first.isInitialAlert)
            assertTrue(postedBursts[1].first.silent)
            assertEquals(7, postedBursts[1].first.burstCount)
            assertEquals(
                listOf("Build #7", "Build #6", "Build #5", "Build #4", "Build #3", "Build #2"),
                postedBursts[1].second,
            )
            val persistedState =
                repo.streamNotificationStates(listOf(StreamStateKey("acc-1", "list:ci.example.test"))).single()
            assertEquals(
                listOf("Build #7", "Build #6", "Build #5", "Build #4", "Build #3", "Build #2"),
                persistedState.recentSubjects,
            )
            assertEquals(listOf("e-1", "e-2", "e-3", "e-4", "e-5", "e-6", "e-7"), persistedState.burstEmailIds)

            // Advance past the 15-minute burst window -> new burst window resets subjects and burstEmailIds.
            nowMs += 20 * 60_000L
            val batch3 = listOf(automatedMessage(id = "e-8", subject = "Fresh Build #8", receivedAt = nowMs.toDouble()))
            gateway.seedPendingNewMail("acc-1", batch3)
            gateway.takeNewMail("acc-1")
            routerAfterRestart.processPendingNotifications("acc-1")

            assertEquals(3, postedBursts.size)
            assertTrue(postedBursts[2].first.isInitialAlert)
            assertFalse(postedBursts[2].first.silent)
            assertEquals(1, postedBursts[2].first.burstCount)
            assertEquals(listOf("Fresh Build #8"), postedBursts[2].second)
            val resetState =
                repo.streamNotificationStates(listOf(StreamStateKey("acc-1", "list:ci.example.test"))).single()
            assertEquals(listOf("Fresh Build #8"), resetState.recentSubjects)
            assertEquals(listOf("e-8"), resetState.burstEmailIds)
        }

    @Test
    fun mixedBurstOf50MessagesUsesOneBatchReadOneBatchWriteAndOnePostPerStream() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            var batchStateReads = 0
            var batchPersistWrites = 0
            val eventOrder = mutableListOf<String>()

            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun streamNotificationStates(keys: List<StreamStateKey>): List<StreamNotificationState> {
                        batchStateReads += 1
                        eventOrder += "batch_read"
                        return delegate.streamNotificationStates(keys)
                    }

                    override suspend fun persistNotificationRoutingBatch(
                        streamStates: List<StreamNotificationState>,
                        digestItems: List<DigestEnqueueItem>,
                    ) {
                        batchPersistWrites += 1
                        eventOrder += "batch_write"
                        delegate.persistNotificationRoutingBatch(streamStates, digestItems)
                    }

                    override suspend fun acknowledgeNotifications(emailIds: List<String>) {
                        eventOrder += "acknowledge"
                        delegate.acknowledgeNotifications(emailIds)
                    }
                }

            // Route "digest-stream" to ScheduledDigest.
            delegate.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "list:digest-stream.example.test",
                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
            )

            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                        notificationDigestEnabled = true,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            val nowMs = 1_700_000_000_000L
            val postedImmediate = mutableListOf<String>()
            val postedCoalesced = mutableListOf<Pair<NotificationDecision.CoalesceSummary, List<String>>>()
            var scheduleDigestCalls = 0

            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { message, _, _, _ ->
                        postedImmediate += message.email.id
                        eventOrder += "post_immediate"
                        true
                    },
                    postCoalescedStream = { _, _, _, decision, recentLines, _ ->
                        postedCoalesced += decision to recentLines
                        eventOrder += "post_coalesced"
                    },
                    scheduleDigest = {
                        scheduleDigestCalls += 1
                        eventOrder += "schedule_digest"
                    },
                    nowMsProvider = { nowMs },
                )

            // Build a 50-message mixed burst:
            // - 35 coalesced messages across 5 streams (7 each)
            // - 10 scheduled digest messages
            // - 5 urgent human primary messages
            val batch =
                buildList {
                    var seq = 1
                    for (round in 1..7) {
                        for (streamIdx in 1..5) {
                            add(
                                automatedMessage(
                                    id = "burst-$seq",
                                    subject = "Stream $streamIdx #$round",
                                    receivedAt = (nowMs + seq * 100L).toDouble(),
                                    streamName = "stream-$streamIdx",
                                ),
                            )
                            seq += 1
                        }
                    }
                    for (idx in 1..10) {
                        add(
                            automatedMessage(
                                id = "digest-$idx",
                                subject = "Digest item #$idx",
                                receivedAt = (nowMs + seq * 100L).toDouble(),
                                streamName = "digest-stream",
                            ),
                        )
                        seq += 1
                    }
                    for (idx in 1..5) {
                        add(
                            humanPrimaryMessage(
                                id = "urgent-$idx",
                                subject = "Urgent human #$idx",
                                receivedAt = (nowMs + seq * 100L).toDouble(),
                            ),
                        )
                        seq += 1
                    }
                }
            assertEquals(50, batch.size)

            delegate.seedPendingNewMail("acc-1", batch)
            delegate.takeNewMail("acc-1")
            router.processPendingNotifications("acc-1")

            // O(1) FFI storage calls: 1 batch read, 1 batch write.
            assertEquals(1, batchStateReads)
            assertEquals(1, batchPersistWrites)

            // At most 1 coalesced summary notification per coalesced stream (5 streams).
            assertEquals(5, postedCoalesced.size)
            for ((decision, recentLines) in postedCoalesced) {
                assertTrue(decision.isInitialAlert)
                assertFalse(decision.silent)
                assertEquals(7, decision.burstCount)
                assertEquals(NotificationRouter.MAX_RECENT_SUBJECTS, recentLines.size)
            }

            // All 5 urgent messages posted immediately and digest alarm scheduled once.
            assertEquals(5, postedImmediate.size)
            assertEquals(1, scheduleDigestCalls)

            // All 10 digest items persisted and all 50 pending notifications acknowledged.
            assertEquals(10, delegate.drainDueDigestItems(Long.MAX_VALUE).size)
            assertTrue(delegate.pendingNotifications("acc-1").isEmpty())

            // Crash-recovery ordering: batch write commits before coalesced posts and digest scheduling,
            // and acknowledgement happens strictly last.
            val batchWriteIdx = eventOrder.indexOf("batch_write")
            val firstCoalescedIdx = eventOrder.indexOf("post_coalesced")
            val scheduleDigestIdx = eventOrder.indexOf("schedule_digest")
            val acknowledgeIdx = eventOrder.indexOf("acknowledge")
            assertTrue(batchWriteIdx in 0 until firstCoalescedIdx)
            assertTrue(batchWriteIdx < scheduleDigestIdx)
            assertEquals(eventOrder.lastIndex, acknowledgeIdx)
        }

    @Test
    fun initialAlertSilentFlagPreservedDuringQuietHoursInMultiMessageBatch() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val nowMs = 1_700_000_000_000L
            val currentHour =
                Calendar
                    .getInstance()
                    .apply { timeInMillis = nowMs }
                    .get(Calendar.HOUR_OF_DAY)
            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                        notificationQuietHoursEnabled = true,
                        quietHoursStartHour = currentHour,
                        quietHoursEndHour = (currentHour + 2) % 24,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            val posted = mutableListOf<NotificationDecision.CoalesceSummary>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, decision, _, _ -> posted += decision },
                    scheduleDigest = {},
                    nowMsProvider = { nowMs },
                )

            val batch =
                (1..3).map { idx ->
                    automatedMessage(id = "q-$idx", subject = "Quiet #$idx", receivedAt = (nowMs + idx * 1000).toDouble())
                }
            gateway.seedPendingNewMail("acc-1", batch)
            gateway.takeNewMail("acc-1")
            router.processPendingNotifications("acc-1")

            assertEquals(1, posted.size)
            assertTrue(posted[0].isInitialAlert)
            assertTrue(posted[0].silent)
            assertEquals(3, posted[0].burstCount)
        }

    @Test
    fun coalescedBlankSubjectUsesInjectedLocalizedNoSubjectFallback() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            val nowMs = 1_700_000_000_000L
            val postedLines = mutableListOf<List<String>>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, _, recentLines, _ -> postedLines += recentLines },
                    scheduleDigest = {},
                    nowMsProvider = { nowMs },
                    noSubjectProvider = { "（无主题）" },
                )

            val blankMsg = automatedMessage(id = "blank-1", subject = "   ", receivedAt = nowMs.toDouble())
            gateway.seedPendingNewMail("acc-1", listOf(blankMsg))
            gateway.takeNewMail("acc-1")
            router.processPendingNotifications("acc-1")

            assertEquals(1, postedLines.size)
            assertEquals(listOf("（无主题）"), postedLines[0])
        }

    @Test
    fun processDueReminders_postsSnoozeAndSeenFollowUpDefersWhenPermissionMissingAndDoesNotDuplicate() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val inboxId = gateway.listMailboxes(null).first().id
            val page =
                gateway.listThreads(
                    scope = ThreadScope.Mailbox(inboxId),
                    filter = ThreadFilter(),
                    category = null,
                    limit = 10,
                )
            val snoozeEmailId = page.threads[0].latest.id
            val followUpEmailId = page.threads[1].latest.id
            // Mark follow-up email as already seen (simulating an already-read sent message).
            gateway.setKeywords(listOf(followUpEmailId), add = listOf(Keyword.SEEN))

            val pastMs = System.currentTimeMillis() - 60_000L
            gateway.setReminder(snoozeEmailId, pastMs.toDouble())
            gateway.setFollowUpReminderForTest(followUpEmailId, (pastMs + 1_000L).toDouble())

            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationDigestEnabled = true,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            var hasPermission = false
            val postedReminders = mutableListOf<DueReminder>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { hasPermission },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, _, _, _ -> },
                    scheduleDigest = {},
                    postReminder = { reminder, _, _ ->
                        postedReminders += reminder
                        true
                    },
                )

            // Missing POST_NOTIFICATIONS -> surfaces due reminders but defers acknowledgment.
            val deferred = router.processDueReminders()
            assertEquals(2, deferred.size)
            assertTrue(postedReminders.isEmpty())

            // Grant permission -> both snooze and already-seen follow-up post and acknowledge.
            hasPermission = true
            val delivered = router.processDueReminders()
            assertEquals(2, delivered.size)
            assertEquals(2, postedReminders.size)
            assertEquals(setOf(ReminderKind.SNOOZE, ReminderKind.FOLLOW_UP), postedReminders.map { it.kind }.toSet())

            // Subsequent run produces zero duplicates.
            val secondRun = router.processDueReminders()
            assertTrue(secondRun.isEmpty())
            assertEquals(2, postedReminders.size)
        }

    @Test
    fun processDueReminders_acknowledgesWithoutPostingWhenMasterNotificationsDisabled() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val inboxId = gateway.listMailboxes(null).first().id
            val emailId =
                gateway
                    .listThreads(
                        scope = ThreadScope.Mailbox(inboxId),
                        filter = ThreadFilter(),
                        category = null,
                        limit = 10,
                    ).threads[0]
                    .latest
                    .id
            gateway.setReminder(emailId, (System.currentTimeMillis() - 10_000L).toDouble())

            val settingsRepo = InMemorySettingsRepository(UserSettings(notificationsEnabled = false))
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            val postedReminders = mutableListOf<DueReminder>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, _, _, _ -> },
                    scheduleDigest = {},
                    postReminder = { reminder, _, _ ->
                        postedReminders += reminder
                        true
                    },
                )

            router.processDueReminders()
            assertTrue(postedReminders.isEmpty())

            // Re-enabling notifications later must not fire the stale reminder.
            settingsRepo.setNotificationsEnabled(true)
            val afterReenable = router.processDueReminders()
            assertTrue(afterReenable.isEmpty())
            assertTrue(postedReminders.isEmpty())
        }

    @Test
    fun processDueReminders_failsClosedWithAppLockEnabledWhenSettingsNotLoaded() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val inboxId = gateway.listMailboxes(null).first().id
            val emailId =
                gateway
                    .listThreads(
                        scope = ThreadScope.Mailbox(inboxId),
                        filter = ThreadFilter(),
                        category = null,
                        limit = 10,
                    ).threads[0]
                    .latest
                    .id
            gateway.setReminder(emailId, (System.currentTimeMillis() - 10_000L).toDouble())

            val unloadedSettingsRepo =
                object : SettingsRepository {
                    private val _settings =
                        MutableStateFlow(UserSettings(notificationsEnabled = true, appLockEnabled = false))
                    override val settings: StateFlow<UserSettings> = _settings.asStateFlow()
                    private val _isLoaded = MutableStateFlow(false)
                    override val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

                    override suspend fun update(transform: (UserSettings) -> UserSettings) {
                        _settings.value = transform(_settings.value)
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = unloadedSettingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            val receivedSettings = mutableListOf<UserSettings>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = unloadedSettingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, _, _, _ -> },
                    scheduleDigest = {},
                    postReminder = { _, _, settings ->
                        receivedSettings += settings
                        true
                    },
                )

            val due = router.processDueReminders()
            assertEquals(1, due.size)
            assertEquals(1, receivedSettings.size)
            assertTrue(receivedSettings.single().appLockEnabled)
        }

    @Test
    fun largeCoalescedBurstPreservesOrderDeduplicatesResetsAndPersistsBeforePosting() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            val eventOrder = mutableListOf<String>()
            val persistedBurstSnapshots = mutableListOf<List<String>>()
            var pendingQueue = emptyList<NewMessage>()

            val observingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun pendingNotifications(accountId: String?): List<NewMessage> = pendingQueue

                    override suspend fun persistNotificationRoutingBatch(
                        streamStates: List<StreamNotificationState>,
                        digestItems: List<DigestEnqueueItem>,
                    ) {
                        eventOrder += "batch_write"
                        streamStates
                            .firstOrNull { it.streamKey == "list:ci.example.test" }
                            ?.let { persistedBurstSnapshots += it.burstEmailIds }
                        delegate.persistNotificationRoutingBatch(streamStates, digestItems)
                    }

                    override suspend fun acknowledgeNotifications(emailIds: List<String>) {
                        eventOrder += "acknowledge"
                        pendingQueue = emptyList()
                        delegate.acknowledgeNotifications(emailIds)
                    }
                }

            // Seed 250 unrelated stream rules so per-batch StreamRuleIndex is exercised at scale.
            for (idx in 1..250) {
                delegate.setStreamRule(
                    accountId = if (idx % 2 == 0) "acc-1" else null,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "list:noise-$idx.example.test",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                )
            }

            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = observingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            var nowMs = 1_700_000_000_000L
            val postedBursts = mutableListOf<NotificationDecision.CoalesceSummary>()
            val router =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, decision, _, _ ->
                        eventOrder += "post_coalesced"
                        postedBursts += decision
                    },
                    scheduleDigest = {},
                    nowMsProvider = { nowMs },
                )

            // Batch 1: 250 unique messages with repeated IDs interleaved in the same pending batch
            // to verify exact arrival order and O(1) in-batch deduplication.
            pendingQueue =
                buildList {
                    for (idx in 1..250) {
                        add(
                            automatedMessage(
                                id = "burst-$idx",
                                subject = "CI Build #$idx",
                                receivedAt = (nowMs + idx * 10L).toDouble(),
                            ),
                        )
                        if (idx % 50 == 0) {
                            add(
                                automatedMessage(
                                    id = "burst-${idx - 25}",
                                    subject = "CI Build duplicate #$idx",
                                    receivedAt = (nowMs + idx * 10L + 1L).toDouble(),
                                ),
                            )
                        }
                    }
                }
            router.processPendingNotifications("acc-1")

            val expectedBatch1Ids = (1..250).map { "burst-$it" }
            assertEquals(1, postedBursts.size)
            assertEquals(expectedBatch1Ids, persistedBurstSnapshots.single())
            val persistedBatch1 =
                repo.streamNotificationStates(listOf(StreamStateKey("acc-1", "list:ci.example.test"))).single()
            assertEquals(expectedBatch1Ids, persistedBatch1.burstEmailIds)
            assertEquals(listOf("batch_write", "post_coalesced", "acknowledge"), eventOrder)

            // Batch 2 (same burst window): continues existing burstEmailIds and deduplicates against prior batch.
            eventOrder.clear()
            nowMs += 60_000L
            pendingQueue =
                listOf(
                    automatedMessage(id = "burst-10", subject = "Duplicate from batch 1", receivedAt = nowMs.toDouble()),
                    automatedMessage(id = "burst-251", subject = "CI Build #251", receivedAt = (nowMs + 10L).toDouble()),
                    automatedMessage(id = "burst-252", subject = "CI Build #252", receivedAt = (nowMs + 20L).toDouble()),
                )
            router.processPendingNotifications("acc-1")

            val persistedBatch2 =
                repo.streamNotificationStates(listOf(StreamStateKey("acc-1", "list:ci.example.test"))).single()
            assertEquals(expectedBatch1Ids + listOf("burst-251", "burst-252"), persistedBatch2.burstEmailIds)
            assertEquals(listOf("batch_write", "post_coalesced", "acknowledge"), eventOrder)

            // Batch 3 (after burst window expires): resets burstEmailIds cleanly.
            eventOrder.clear()
            nowMs += 20 * 60_000L
            pendingQueue =
                listOf(
                    automatedMessage(id = "fresh-1", subject = "Fresh #1", receivedAt = nowMs.toDouble()),
                    automatedMessage(id = "fresh-2", subject = "Fresh #2", receivedAt = (nowMs + 10L).toDouble()),
                    automatedMessage(id = "fresh-1", subject = "Fresh #1 dup", receivedAt = (nowMs + 20L).toDouble()),
                )
            router.processPendingNotifications("acc-1")

            val persistedBatch3 =
                repo.streamNotificationStates(listOf(StreamStateKey("acc-1", "list:ci.example.test"))).single()
            assertEquals(listOf("fresh-1", "fresh-2"), persistedBatch3.burstEmailIds)
            assertEquals(listOf("batch_write", "post_coalesced", "acknowledge"), eventOrder)
        }
}
