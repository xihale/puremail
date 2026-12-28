package top.xihale.puremail.push

import android.annotation.SuppressLint
import android.content.Intent
import androidx.work.ListenableWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.DigestEnqueueItem
import top.xihale.puremail.core.DigestItem
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.inbox.hydrateDigestMemberThreads
import top.xihale.puremail.navigation.buildDigestBundleId
import java.util.concurrent.atomic.AtomicInteger

class PushReceiversAndSyncTest {
    @SuppressLint("AuthLeak")
    @Test
    fun unifiedPushReceiver_validatesTokenSenderEndpointAndRegistration() {
        val randomToken = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"
        assertTrue(UnifiedPushReceiver.isValidInstanceToken(randomToken, randomToken))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken(null, randomToken))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken(randomToken, null))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken("", randomToken))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken("   ", randomToken))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken(randomToken, "   "))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken("spoofed-token", randomToken))
        // Legacy hardcoded public constant must NEVER be accepted
        assertFalse(
            UnifiedPushReceiver.isValidInstanceToken(
                UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
                UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidInstanceToken(
                UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
                randomToken,
            ),
        )

        // Transport mode gating: UnifiedPushReceiver only processes broadcasts when enabled and in UNIFIED_PUSH mode
        assertTrue(UnifiedPushReceiver.isUnifiedPushActive(true, PushTransportMode.UNIFIED_PUSH))
        assertFalse(UnifiedPushReceiver.isUnifiedPushActive(false, PushTransportMode.UNIFIED_PUSH))
        assertFalse(UnifiedPushReceiver.isUnifiedPushActive(true, PushTransportMode.WEBHOOK_POLL))
        assertFalse(UnifiedPushReceiver.isUnifiedPushActive(false, PushTransportMode.WEBHOOK_POLL))

        // Distributor sender validation (strict pinning on Android 14+ where senderPackage != null)
        assertTrue(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = null,
                expectedDistributorPackage = "io.heckel.ntfy",
            ),
        )
        assertTrue(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "io.heckel.ntfy",
                expectedDistributorPackage = "io.heckel.ntfy",
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "com.evil.spoof",
                expectedDistributorPackage = "io.heckel.ntfy",
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "io.heckel.ntfy",
                expectedDistributorPackage = "",
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "io.heckel.ntfy",
                expectedDistributorPackage = "   ",
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "com.evil.spoof",
                expectedDistributorPackage = "",
            ),
        )

        assertTrue(UnifiedPushReceiver.isValidEndpointUrl("https://ntfy.sh/up_abc123"))
        assertTrue(UnifiedPushReceiver.isValidEndpointUrl("https://ntfy.xeed.ink/upSWoiMTqrvPGF?up=1"))
        assertTrue(UnifiedPushReceiver.isValidEndpointUrl("https://gotify.example/UP?token=abc123"))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl(""))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl("javascript:alert(1)"))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl("https://user:pass@ntfy.example/topic?up=1"))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl("https://ntfy.example/topic?up=1#frag"))

        assertTrue(UnifiedPushReceiver.isRegisteredForWakeups(true, "https://ntfy.sh/up_abc123"))
        assertFalse(UnifiedPushReceiver.isRegisteredForWakeups(false, "https://ntfy.sh/up_abc123"))
        assertFalse(UnifiedPushReceiver.isRegisteredForWakeups(true, ""))
    }

    @Test
    fun bootReceiver_migratesLegacyRegistrationOnlyOnUpgradeInUnifiedPushMode() {
        val unifiedPushSettings =
            UserSettings(
                pushRelayEnabled = true,
                pushRelayMode = PushTransportMode.UNIFIED_PUSH,
                unifiedPushEndpoint = "https://ntfy.sh/up_legacy",
            )
        assertTrue(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                settings = unifiedPushSettings,
                existingInstanceToken = null,
            ),
        )
        assertFalse(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_BOOT_COMPLETED,
                settings = unifiedPushSettings,
                existingInstanceToken = null,
            ),
        )
        assertFalse(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                settings = unifiedPushSettings.copy(pushRelayMode = PushTransportMode.WEBHOOK_POLL),
                existingInstanceToken = null,
            ),
        )
        assertFalse(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                settings = unifiedPushSettings.copy(pushRelayEnabled = false),
                existingInstanceToken = null,
            ),
        )
        assertFalse(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                settings = unifiedPushSettings.copy(unifiedPushEndpoint = ""),
                existingInstanceToken = null,
            ),
        )
        assertFalse(
            BootReceiver.shouldMigrateLegacyRegistrationOnUpgrade(
                action = Intent.ACTION_MY_PACKAGE_REPLACED,
                settings = unifiedPushSettings,
                existingInstanceToken = "already-migrated-token",
            ),
        )
    }

    @Test
    fun unifiedPushReceiver_wakeupRateLimiterEnforcesPersistedCooldownAndBudget() {
        var now = 1_000L
        val sharedStore = UnifiedPushReceiver.InMemoryWakeupLimiterStore()
        val limiter1 =
            UnifiedPushReceiver.WakeupRateLimiter(
                minIntervalMs = 10_000L,
                maxWakeupsPerWindow = 2,
                windowDurationMs = 60_000L,
                clock = { now },
                store = sharedStore,
            )

        assertTrue(limiter1.tryAcquire())
        now += 5_000L
        // Simulate process restart with a new WakeupRateLimiter backed by the same persisted store
        val limiterAfterRestart =
            UnifiedPushReceiver.WakeupRateLimiter(
                minIntervalMs = 10_000L,
                maxWakeupsPerWindow = 2,
                windowDurationMs = 60_000L,
                clock = { now },
                store = sharedStore,
            )
        assertFalse(limiterAfterRestart.tryAcquire())

        now += 5_000L
        assertTrue(limiterAfterRestart.tryAcquire())

        // Budget of 2 per 60s window is now exhausted even after cooldown elapses
        now += 15_000L
        assertFalse(limiterAfterRestart.tryAcquire())

        // Once the window expires, budget resets
        now += 50_000L
        assertTrue(limiterAfterRestart.tryAcquire())
    }

    @Test
    fun persistentNotificationQueue_retainsUnackedMessagesUntilAcknowledgedAndIsolatesStreams() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val msg1 =
                NewMessage(
                    mailboxId = "mb-1",
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "email-1",
                            threadId = "th-1",
                            accountId = "acc-1",
                            from = emptyList(),
                            to = emptyList(),
                            cc = emptyList(),
                            replyTo = emptyList(),
                            subject = "First",
                            preview = "Body 1",
                            receivedAt = 1000.0,
                        ),
                    listId = "<updates.example.org>",
                )
            val msg2 = msg1.copy(email = msg1.email.copy(id = "email-2", subject = "Second", receivedAt = 2000.0))

            gateway.seedPendingNewMail("acc-1", listOf(msg1))
            gateway.takeNewMail("acc-1")
            assertEquals(listOf("email-1"), gateway.pendingNotifications("acc-1").map { it.email.id })

            // Simulate failed/unacknowledged notification followed by another sync arrival
            gateway.seedPendingNewMail("acc-1", listOf(msg2))
            gateway.takeNewMail("acc-1")
            assertEquals(listOf("email-1", "email-2"), gateway.pendingNotifications("acc-1").map { it.email.id })

            // Downgrade stream to digest and enqueue item, then verify digest drain
            gateway.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "list:updates.example.org",
                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
            )
            gateway.persistNotificationRoutingBatch(
                streamStates = emptyList(),
                digestItems =
                    listOf(
                        DigestEnqueueItem(
                            accountId = "acc-1",
                            emailId = "email-2",
                            streamKey = "list:updates.example.org",
                            threadId = "th-1",
                            mailboxId = "mb-1",
                            category = Category.UPDATES,
                            scheduledFor = 5_000L,
                        ),
                    ),
            )
            assertTrue(gateway.drainDueDigestItems(4_999L).isEmpty())
            val drained = gateway.drainDueDigestItems(5_000L)
            assertEquals(listOf("email-2"), drained.map { it.message.email.id })

            // Acknowledge after delivery succeeds
            gateway.acknowledgeNotifications(listOf("email-1", "email-2"))
            assertTrue(gateway.pendingNotifications("acc-1").isEmpty())
        }

    @Test
    fun resolveBackgroundDeliveryMode_respectsNotificationsRelayPushAndAutoRefresh() {
        assertEquals(
            BackgroundDeliveryMode.OFF,
            resolveBackgroundDeliveryMode(UserSettings(notificationsEnabled = false, backgroundSyncEnabled = true)),
        )
        assertEquals(
            BackgroundDeliveryMode.OFF,
            resolveBackgroundDeliveryMode(UserSettings(notificationsEnabled = true, backgroundSyncEnabled = false)),
        )
        assertEquals(
            BackgroundDeliveryMode.PERIODIC_POLL,
            resolveBackgroundDeliveryMode(UserSettings(notificationsEnabled = true, backgroundSyncEnabled = true)),
        )
        assertEquals(
            BackgroundDeliveryMode.INSTANT_PUSH,
            resolveBackgroundDeliveryMode(
                UserSettings(notificationsEnabled = true, backgroundSyncEnabled = true, pushEnabled = true),
            ),
        )
        assertEquals(
            BackgroundDeliveryMode.UNIFIED_PUSH,
            resolveBackgroundDeliveryMode(
                UserSettings(
                    notificationsEnabled = true,
                    backgroundSyncEnabled = false,
                    pushEnabled = true,
                    pushRelayEnabled = true,
                    unifiedPushEndpoint = "https://ntfy.sh/up_test",
                ),
            ),
        )
        // Without a registered endpoint, relay falls back to backgroundSync / manual setting
        assertEquals(
            BackgroundDeliveryMode.OFF,
            resolveBackgroundDeliveryMode(
                UserSettings(
                    notificationsEnabled = true,
                    backgroundSyncEnabled = false,
                    pushRelayEnabled = true,
                    unifiedPushEndpoint = "",
                ),
            ),
        )
    }

    @Test
    fun notificationActionWorker_savesDraftAndNotifiesAfterExhaustedInlineReplyRetries() =
        runBlocking {
            val draft =
                NotificationActionWorker.buildInlineReplyDraft(
                    accountId = "acc-1",
                    senderName = "Alice",
                    senderEmail = "alice@example.com",
                    subject = "Project update",
                    replyText = "Looks good, thanks!",
                    inReplyToEmailId = "email-42",
                )
            assertEquals("Re: Project update", draft.subject)

            val savedDrafts = mutableListOf<Draft>()
            val notifications = mutableListOf<Triple<String, String, Boolean>>()

            // Attempts 0, 1, 2 should return Result.retry() without saving a draft or notifying.
            for (attempt in 0 until NotificationActionWorker.MAX_RETRIES) {
                val result =
                    NotificationActionWorker.executeInlineReplyAttempt(
                        emailId = "email-42",
                        draft = draft,
                        recipient = "Alice",
                        runAttemptCount = attempt,
                        send = { throw IllegalStateException("SMTP unreachable") },
                        markReplied = {},
                        saveDraft = { savedDrafts += it },
                        notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                    )
                assertEquals(ListenableWorker.Result.retry(), result)
            }
            assertTrue(savedDrafts.isEmpty())
            assertTrue(notifications.isEmpty())

            // Final exhausted attempt persists the draft and posts failure notification with draftSaved = true.
            val finalResult =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-42",
                    draft = draft,
                    recipient = "Alice",
                    runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                    send = { throw IllegalStateException("SMTP unreachable") },
                    markReplied = {},
                    saveDraft = { savedDrafts += it },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )
            assertEquals(ListenableWorker.Result.failure(), finalResult)
            assertEquals(listOf(draft), savedDrafts)
            assertEquals(listOf(Triple("email-42", "Alice", true)), notifications)
        }

    @Test
    fun notificationActionWorker_stillNotifiesWhenSaveDraftThrows() =
        runBlocking {
            val draft =
                NotificationActionWorker.buildInlineReplyDraft(
                    accountId = "acc-1",
                    senderName = null,
                    senderEmail = "bob@example.com",
                    subject = "Re: Lunch",
                    replyText = "Count me in!",
                    inReplyToEmailId = "email-99",
                )
            val notifications = mutableListOf<Triple<String, String, Boolean>>()

            val result =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-99",
                    draft = draft,
                    recipient = "bob@example.com",
                    runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                    send = { throw IllegalStateException("Network offline") },
                    markReplied = {},
                    saveDraft = { throw RuntimeException("Storage unavailable") },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )

            assertEquals(ListenableWorker.Result.failure(), result)
            assertEquals(listOf(Triple("email-99", "bob@example.com", false)), notifications)
        }

    @Test
    fun notificationActionWorker_preSendFailureLogsRetriesAndUsesFallbackDraftWhenExhausted() =
        runBlocking {
            val fallbackDraft =
                NotificationActionWorker.buildInlineReplyDraft(
                    accountId = "acc-1",
                    senderName = "Carol",
                    senderEmail = "carol@example.com",
                    subject = "Status",
                    replyText = "On it",
                    inReplyToEmailId = "email-101",
                )
            val loggedErrors = mutableListOf<String>()
            val savedDrafts = mutableListOf<Draft>()
            val notifications = mutableListOf<Triple<String, String, Boolean>>()
            var sendCalls = 0
            var cancelCalls = 0

            val retryResult =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-101",
                    runAttemptCount = 0,
                    prepareReply = { throw IllegalStateException("boot failed") },
                    send = { sendCalls++ },
                    markReplied = {},
                    cancelNotification = { cancelCalls++ },
                    onFailureLog = { err -> loggedErrors += err.message.orEmpty() },
                    fallbackDraft = { fallbackDraft },
                    fallbackRecipient = { "Carol" },
                    saveDraft = { savedDrafts += it },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )

            assertEquals(ListenableWorker.Result.retry(), retryResult)
            assertEquals(listOf("boot failed"), loggedErrors)
            assertEquals(0, sendCalls)
            assertEquals(0, cancelCalls)
            assertTrue(savedDrafts.isEmpty())
            assertTrue(notifications.isEmpty())

            val exhaustedResult =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-101",
                    runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                    prepareReply = { throw IllegalStateException("boot failed") },
                    send = { sendCalls++ },
                    markReplied = {},
                    cancelNotification = { cancelCalls++ },
                    onFailureLog = { err -> loggedErrors += err.message.orEmpty() },
                    fallbackDraft = { fallbackDraft },
                    fallbackRecipient = { "Carol" },
                    saveDraft = { savedDrafts += it },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )

            assertEquals(ListenableWorker.Result.failure(), exhaustedResult)
            assertEquals(listOf("boot failed", "boot failed"), loggedErrors)
            assertEquals(0, sendCalls)
            assertEquals(0, cancelCalls)
            assertEquals(listOf(fallbackDraft), savedDrafts)
            assertEquals(listOf(Triple("email-101", "Carol", true)), notifications)
        }

    @Test
    fun notificationActionWorker_inlineReplyCancelsNotificationOnSuccessAndWhenSkipped() =
        runBlocking {
            val draft =
                NotificationActionWorker.buildInlineReplyDraft(
                    accountId = "acc-1",
                    senderName = "Dana",
                    senderEmail = "dana@example.com",
                    subject = "Sync",
                    replyText = "Done",
                    inReplyToEmailId = "email-102",
                )
            val events = mutableListOf<String>()

            val sentResult =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-102",
                    runAttemptCount = 0,
                    prepareReply = {
                        events += "prepare"
                        NotificationActionWorker.PreparedInlineReply(draft = draft, recipient = "Dana")
                    },
                    send = { events += "send:${it.bodyText}" },
                    markReplied = { events += "markReplied" },
                    cancelNotification = { events += "cancel" },
                    saveDraft = { events += "saveDraft" },
                    notifyFailure = { _, _, _, _ -> events += "notifyFailure" },
                )

            assertEquals(ListenableWorker.Result.success(), sentResult)
            assertEquals(listOf("prepare", "send:Done", "markReplied", "cancel"), events)

            events.clear()
            val skippedResult =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-102",
                    runAttemptCount = 0,
                    prepareReply = {
                        events += "prepare-empty"
                        null
                    },
                    send = { events += "send" },
                    markReplied = { events += "markReplied" },
                    cancelNotification = { events += "cancel" },
                    saveDraft = { events += "saveDraft" },
                    notifyFailure = { _, _, _, _ -> events += "notifyFailure" },
                )

            assertEquals(ListenableWorker.Result.success(), skippedResult)
            assertEquals(listOf("prepare-empty", "cancel"), events)
        }

    @Test
    fun notificationActionWorker_skipsRecoveryWhenPostSendStepsThrowAfterSendSucceeds() =
        runBlocking {
            val draft =
                NotificationActionWorker.buildInlineReplyDraft(
                    accountId = "acc-1",
                    senderName = "Eve",
                    senderEmail = "eve@example.com",
                    subject = "Follow-up",
                    replyText = "Sent it",
                    inReplyToEmailId = "email-103",
                )
            val loggedErrors = mutableListOf<String>()
            val savedDrafts = mutableListOf<Draft>()
            val notifications = mutableListOf<Triple<String, String, Boolean>>()

            val markRepliedFailure =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-103",
                    draft = draft,
                    recipient = "Eve",
                    runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                    send = {},
                    markReplied = { throw IllegalStateException("keywords failed") },
                    cancelNotification = {},
                    onFailureLog = { err -> loggedErrors += err.message.orEmpty() },
                    saveDraft = { savedDrafts += it },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )

            assertEquals(ListenableWorker.Result.failure(), markRepliedFailure)
            assertEquals(listOf("keywords failed"), loggedErrors)
            assertTrue(savedDrafts.isEmpty())
            assertTrue(notifications.isEmpty())

            val cancelFailure =
                NotificationActionWorker.executeInlineReplyAttempt(
                    emailId = "email-103",
                    draft = draft,
                    recipient = "Eve",
                    runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                    send = {},
                    markReplied = {},
                    cancelNotification = { throw IllegalStateException("cancel failed") },
                    onFailureLog = { err -> loggedErrors += err.message.orEmpty() },
                    saveDraft = { savedDrafts += it },
                    notifyFailure = { id, rec, _, saved -> notifications += Triple(id, rec, saved) },
                )

            assertEquals(ListenableWorker.Result.failure(), cancelFailure)
            assertEquals(listOf("keywords failed", "cancel failed"), loggedErrors)
            assertTrue(savedDrafts.isEmpty())
            assertTrue(notifications.isEmpty())
        }

    @Test
    fun notificationActionReceiver_routesStreamModeActionsAndDropsMissingExtras() {
        val digestWork =
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
                notificationId = 205_001,
            )
        assertTrue("Expected ACTION_STREAM_TO_DIGEST to produce worker data without EXTRA_EMAIL_ID", digestWork != null)
        assertEquals(
            NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
            digestWork!!.getString(NotificationActionReceiver.KEY_ACTION),
        )
        assertEquals("acc-1", digestWork.getString(NotificationActionReceiver.KEY_ACCOUNT_ID))
        assertEquals("list:ci.example.com", digestWork.getString(NotificationActionReceiver.KEY_STREAM_KEY))
        assertEquals(205_001, digestWork.getInt(NotificationActionReceiver.KEY_NOTIFICATION_ID, -1))

        val silentWork =
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
            )
        assertTrue("Expected ACTION_STREAM_TO_SILENT to produce worker data without EXTRA_EMAIL_ID", silentWork != null)
        assertEquals(
            NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
            silentWork!!.getString(NotificationActionReceiver.KEY_ACTION),
        )
        assertEquals(
            NotificationPolicy.streamSummaryNotificationId("acc-1", "list:ci.example.com"),
            silentWork.getInt(NotificationActionReceiver.KEY_NOTIFICATION_ID, -1),
        )

        // Missing required extras or unknown actions without emailId should be dropped safely.
        assertEquals(
            null,
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                accountId = "acc-1",
                streamKey = null,
            ),
        )
        assertEquals(
            null,
            NotificationActionReceiver.resolveWorkerInputData(
                action = "top.xihale.puremail.NOTIFICATION_UNKNOWN_LEGACY",
                emailId = null,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
            ),
        )
    }

    @Test
    fun notificationActionWorker_streamToDigestAutoEnablesDigestSchedulesAlarmAndRoutesToDigest() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob())
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settingsRepo = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(scope),
                    scope = scope,
                )
            assertFalse(settingsRepo.settings.value.notificationDigestEnabled)

            val scheduledWith = mutableListOf<UserSettings>()
            val cancelledIds = mutableListOf<Int>()

            NotificationActionWorker.executeStreamAction(
                action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
                notificationId = 205_001,
                mailRepository = repo,
                settingsRepository = settingsRepo,
                scheduleNextDigest = { scheduledWith.add(it) },
                cancelNotification = { cancelledIds.add(it) },
            )

            assertTrue(settingsRepo.settings.value.notificationDigestEnabled)
            assertEquals(1, scheduledWith.size)
            assertTrue(scheduledWith.single().notificationDigestEnabled)
            assertEquals(listOf(205_001), cancelledIds)

            val savedRule = repo.streamRules.value.single()
            assertEquals("acc-1", savedRule.accountId)
            assertEquals(StreamScopeKind.STREAM, savedRule.scopeKind)
            assertEquals("list:ci.example.com", savedRule.scopeValue)
            assertEquals(DeliveryMode.SCHEDULED_DIGEST, savedRule.deliveryMode)

            val incoming =
                NewMessage(
                    mailboxId = "mb-1",
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "email-digest-1",
                            threadId = "th-1",
                            accountId = "acc-1",
                            from = emptyList(),
                            to = emptyList(),
                            cc = emptyList(),
                            replyTo = emptyList(),
                            subject = "CI Run #42",
                            preview = "Passed",
                            receivedAt = 1_700_000_000.0,
                            streamKey = "list:ci.example.com",
                        ),
                    listId = "<ci.example.com>",
                    streamKey = "list:ci.example.com",
                )
            val decision =
                NotificationPolicy.decideNotification(
                    message = incoming,
                    settings = settingsRepo.settings.value.copy(notificationCategories = Category.entries.toSet()),
                    streamState = null,
                    nowMs = 1_700_000_000_000L,
                    currentHour = 10,
                    streamRules = repo.streamRules.value,
                )
            assertTrue("Expected EnqueueDigest after auto-enable, got $decision", decision is NotificationDecision.EnqueueDigest)
        }

    @Test
    fun notificationActionWorker_streamToDigestRespectsGlobalNotificationsOffAndSilentLeavesDigestOff() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob())
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settingsRepo = InMemorySettingsRepository(UserSettings(notificationsEnabled = false, notificationDigestEnabled = false))
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(scope),
                    scope = scope,
                )

            val scheduledWith = mutableListOf<UserSettings>()
            val cancelledIds = mutableListOf<Int>()

            // SILENT_IN_INBOX does not enable digest or schedule alarms.
            NotificationActionWorker.executeStreamAction(
                action = NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
                accountId = "acc-1",
                streamKey = "list:noisy.example.com",
                notificationId = 205_002,
                mailRepository = repo,
                settingsRepository = settingsRepo,
                scheduleNextDigest = { scheduledWith.add(it) },
                cancelNotification = { cancelledIds.add(it) },
            )
            assertFalse(settingsRepo.settings.value.notificationDigestEnabled)
            assertFalse(settingsRepo.settings.value.notificationsEnabled)
            assertTrue(scheduledWith.isEmpty())
            assertEquals(listOf(205_002), cancelledIds)

            // SCHEDULED_DIGEST flips notificationDigestEnabled without enabling global notificationsEnabled or scheduling alarm.
            NotificationActionWorker.executeStreamAction(
                action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
                notificationId = 205_003,
                mailRepository = repo,
                settingsRepository = settingsRepo,
                scheduleNextDigest = { scheduledWith.add(it) },
                cancelNotification = { cancelledIds.add(it) },
            )
            assertTrue(settingsRepo.settings.value.notificationDigestEnabled)
            assertFalse(settingsRepo.settings.value.notificationsEnabled)
            assertTrue(scheduledWith.isEmpty())
            assertEquals(listOf(205_002, 205_003), cancelledIds)
        }

    @Test
    fun notificationActionReceiver_preservesExtrasForActionDelete() {
        val deleteWork =
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_DELETE,
                emailId = "email-42",
                mailboxId = "mb-inbox",
                notificationId = 104_200,
            )
        assertTrue("Expected ACTION_DELETE to produce worker data", deleteWork != null)
        assertEquals(
            NotificationActionReceiver.ACTION_DELETE,
            deleteWork!!.getString(NotificationActionReceiver.KEY_ACTION),
        )
        assertEquals("email-42", deleteWork.getString(NotificationActionReceiver.KEY_EMAIL_ID))
        assertEquals("mb-inbox", deleteWork.getString(NotificationActionReceiver.KEY_MAILBOX_ID))
        assertEquals(104_200, deleteWork.getInt(NotificationActionReceiver.KEY_NOTIFICATION_ID, -1))

        val deleteWithoutMailbox =
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_DELETE,
                emailId = "email-43",
                mailboxId = null,
            )
        assertTrue("Expected ACTION_DELETE without mailboxId to still cancel notification", deleteWithoutMailbox != null)
        assertEquals("email-43", deleteWithoutMailbox!!.getString(NotificationActionReceiver.KEY_EMAIL_ID))
        assertEquals(null, deleteWithoutMailbox.getString(NotificationActionReceiver.KEY_MAILBOX_ID))
        assertEquals(
            NotificationHelper.notificationIdForEmail("email-43"),
            deleteWithoutMailbox.getInt(NotificationActionReceiver.KEY_NOTIFICATION_ID, -1),
        )

        assertEquals(
            null,
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_DELETE,
                emailId = null,
                mailboxId = "mb-inbox",
            ),
        )
    }

    @Test
    fun digestWorker_defersDrainWhenPermissionMissingOrQuietHoursActive() {
        val quietSettings =
            UserSettings(
                notificationsEnabled = true,
                notificationQuietHoursEnabled = true,
                quietHoursStartHour = 22,
                quietHoursEndHour = 7,
            )
        // Missing permission always defers regardless of hour
        assertTrue(DigestWorker.shouldDeferDrain(hasPermission = false, settings = quietSettings, currentHour = 10))
        // Quiet hours active defers even when permission is granted
        assertTrue(DigestWorker.shouldDeferDrain(hasPermission = true, settings = quietSettings, currentHour = 23))
        assertTrue(DigestWorker.shouldDeferDrain(hasPermission = true, settings = quietSettings, currentHour = 3))
        // Outside quiet hours with permission proceeds
        assertFalse(DigestWorker.shouldDeferDrain(hasPermission = true, settings = quietSettings, currentHour = 9))
        // Quiet hours disabled with permission proceeds at any hour
        assertFalse(
            DigestWorker.shouldDeferDrain(
                hasPermission = true,
                settings = quietSettings.copy(notificationQuietHoursEnabled = false),
                currentHour = 23,
            ),
        )
    }

    @Test
    fun digestWorker_filtersSilencedAccountsFromDeliverableDigestItems() {
        fun sampleDigestItem(
            accountId: String,
            emailId: String,
            threadId: String,
        ): DigestItem =
            DigestItem(
                streamKey = "list:news.example.org",
                enqueuedAt = 500L,
                scheduledFor = 1_000L,
                message =
                    NewMessage(
                        mailboxId = "mb-$accountId",
                        category = Category.UPDATES,
                        email =
                            EmailSummary(
                                id = emailId,
                                threadId = threadId,
                                accountId = accountId,
                                from = emptyList(),
                                to = emptyList(),
                                cc = emptyList(),
                                replyTo = emptyList(),
                                subject = "Digest $emailId",
                                preview = "Preview",
                                receivedAt = 1_000.0,
                            ),
                    ),
            )

        val items =
            listOf(
                sampleDigestItem("acc-active", "e-1", "t-1"),
                sampleDigestItem("acc-muted", "e-2", "t-2"),
                sampleDigestItem("acc-active", "e-3", "t-3"),
            )
        val settings =
            UserSettings(
                notificationsEnabled = true,
                silencedAccountIds = setOf("acc-muted"),
            )

        val deliverable = DigestWorker.filterDeliverableDigestItems(items, settings)
        assertEquals(setOf("acc-active"), deliverable.keys)
        assertEquals(listOf("e-1", "e-3"), deliverable["acc-active"]?.map { it.message.email.id })
    }

    @Test
    fun bootReceiver_supportsBootPackageReplaceTimezoneAndTimeChangeActions() {
        assertTrue(BootReceiver.isSupportedAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootReceiver.isSupportedAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(BootReceiver.isSupportedAction(Intent.ACTION_TIMEZONE_CHANGED))
        assertTrue(BootReceiver.isSupportedAction(Intent.ACTION_TIME_CHANGED))
        assertFalse(BootReceiver.isSupportedAction(Intent.ACTION_BATTERY_LOW))
        assertFalse(BootReceiver.isSupportedAction(null))

        assertTrue(BootReceiver.isTimeChangeAction(Intent.ACTION_TIMEZONE_CHANGED))
        assertTrue(BootReceiver.isTimeChangeAction(Intent.ACTION_TIME_CHANGED))
        assertFalse(BootReceiver.isTimeChangeAction(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(BootReceiver.isTimeChangeAction(Intent.ACTION_MY_PACKAGE_REPLACED))
    }

    @Test
    fun notificationHelper_boundedThreadIdsDeduplicatesTrimsAndCapsToLimit() {
        val raw =
            buildList {
                add("  ")
                add("")
                add("th-1")
                add(" th-1 ")
                for (i in 1..80) {
                    add("th-$i")
                }
            }
        val bounded = NotificationHelper.boundedThreadIds(raw)
        assertEquals(NotificationHelper.MAX_DIGEST_INTENT_THREAD_IDS, bounded.size)
        assertEquals("th-1", bounded.first())
        assertEquals("th-50", bounded.last())
        assertEquals(bounded.size, bounded.toSet().size)
    }

    @Test
    fun notificationPolicy_formatTimeClampsAndZeroPads() {
        assertEquals("08:05", NotificationPolicy.formatTime(8, 5))
        assertEquals("00:00", NotificationPolicy.formatTime(-3, -10))
        assertEquals("23:59", NotificationPolicy.formatTime(29, 99))
    }

    @Test
    fun digestMemberThreads_hydratesFromMailboxAndFallsBackToUnifiedOnColdStart() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val scope = CoroutineScope(SupervisorJob())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(scope), scope)
            repo.boot()

            val unified = repo.listThreads(scope = ThreadScope.Unified, limit = 50).threads
            assertTrue(unified.size >= 2)
            val first = unified[0]
            val second = unified[1]

            // Hydrate using explicit mailboxId
            val fromMailbox =
                hydrateDigestMemberThreads(
                    mailRepository = repo,
                    accountId = first.accountId,
                    mailboxId = first.mailboxId,
                    memberThreadIds = setOf(first.threadId),
                )
            assertEquals(listOf(first.threadId), fromMailbox.map { it.threadId })

            // Hydrate with blank mailboxId (cold-start fallback to Unified / account mailboxes)
            val fromFallback =
                hydrateDigestMemberThreads(
                    mailRepository = repo,
                    accountId = "",
                    mailboxId = "",
                    memberThreadIds = setOf(first.threadId, second.threadId),
                )
            assertEquals(setOf(first.threadId, second.threadId), fromFallback.map { it.threadId }.toSet())

            val bundleId =
                buildDigestBundleId(
                    accountId = first.accountId,
                    streamKey = "list:news.example.org",
                    threadIds = listOf(first.threadId, second.threadId),
                )
            assertTrue(bundleId.startsWith("${MailRepository.NOTIFICATION_DIGEST_BUNDLE_PREFIX}list:news.example.org:"))
        }

    @Test
    fun observeBurstBundle_hydratesSingleStreamCoalescedBurstAndMultiStreamScheduledDigest() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val scope = CoroutineScope(SupervisorJob())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(scope), scope)
            repo.boot()

            val unified = repo.listThreads(scope = ThreadScope.Unified, limit = 50).threads
            assertTrue(unified.size >= 2)
            val first = unified[0]
            val second = unified[1]

            // Single-stream coalesced burst launched from notification
            val singleStreamKey = "list:news.example.org"
            val singleBundleId =
                buildDigestBundleId(
                    accountId = first.accountId,
                    streamKey = singleStreamKey,
                    threadIds = listOf(first.threadId),
                )
            val singleBundle =
                repo
                    .observeBurstBundle(
                        accountId = first.accountId,
                        mailboxId = first.mailboxId,
                        streamKey = singleStreamKey,
                        bundleId = singleBundleId,
                        memberThreadIds = listOf(first.threadId),
                        fallbackStreamLabel = "News Digest",
                        fallbackWindowStart = 100.0,
                        fallbackWindowEnd = 200.0,
                    ).first()

            assertNotNull(singleBundle)
            assertEquals(singleBundleId, singleBundle!!.bundleId)
            assertEquals(singleStreamKey, singleBundle.streamKey)
            assertEquals("News Digest", singleBundle.streamLabel)
            assertEquals(1, singleBundle.totalCount)
            assertEquals(if (first.unreadCount > 0) 1 else 0, singleBundle.unreadCount)
            assertEquals(listOf(first.threadId), singleBundle.threads.map { it.threadId })
            assertEquals(first.lastReceivedAt, singleBundle.windowStart, 0.0)
            assertEquals(first.lastReceivedAt, singleBundle.windowEnd, 0.0)

            // Multi-stream scheduled digest with empty streamKey and blank mailboxId
            val multiBundleId =
                buildDigestBundleId(
                    accountId = "",
                    streamKey = "",
                    threadIds = listOf(first.threadId, second.threadId),
                )
            val multiBundle =
                repo
                    .observeBurstBundle(
                        accountId = "",
                        mailboxId = "",
                        streamKey = "",
                        bundleId = multiBundleId,
                        memberThreadIds = listOf(first.threadId, second.threadId),
                        fallbackStreamLabel = "Daily Digest",
                        fallbackWindowStart = 100.0,
                        fallbackWindowEnd = 200.0,
                    ).first()

            assertNotNull(multiBundle)
            assertEquals(multiBundleId, multiBundle!!.bundleId)
            assertEquals("", multiBundle.streamKey)
            assertEquals("Daily Digest", multiBundle.streamLabel)
            assertEquals(2, multiBundle.totalCount)
            assertEquals(
                listOf(first, second).count { it.unreadCount > 0 },
                multiBundle.unreadCount,
            )
            assertEquals(setOf(first.threadId, second.threadId), multiBundle.threads.map { it.threadId }.toSet())
            assertEquals(minOf(first.lastReceivedAt, second.lastReceivedAt), multiBundle.windowStart, 0.0)
            assertEquals(maxOf(first.lastReceivedAt, second.lastReceivedAt), multiBundle.windowEnd, 0.0)

            // Already-archived or missing thread IDs emit null so BurstDigestScreen renders EmptyState
            val emptyBundle =
                repo
                    .observeBurstBundle(
                        accountId = first.accountId,
                        mailboxId = first.mailboxId,
                        streamKey = "",
                        bundleId = "${MailRepository.NOTIFICATION_DIGEST_BUNDLE_PREFIX}digest:missing-1",
                        memberThreadIds = listOf("missing-1"),
                        fallbackStreamLabel = "Daily Digest",
                    ).first()
            assertNull(emptyBundle)
        }

    @Test
    fun digestSchedulingGates_requireBothMasterAndDigestToggles() {
        val bothOn = UserSettings(notificationsEnabled = true, notificationDigestEnabled = true)
        val digestOff = UserSettings(notificationsEnabled = true, notificationDigestEnabled = false)
        val masterOff = UserSettings(notificationsEnabled = false, notificationDigestEnabled = true)

        assertTrue(DigestWorker.shouldKeepDigestScheduled(bothOn))
        assertFalse(DigestWorker.shouldKeepDigestScheduled(digestOff))
        assertFalse(DigestWorker.shouldKeepDigestScheduled(masterOff))

        assertTrue(SyncScheduler.shouldScheduleDigest(bothOn))
        assertFalse(SyncScheduler.shouldScheduleDigest(digestOff))
        assertFalse(SyncScheduler.shouldScheduleDigest(masterOff))
    }

    @Test
    fun mailRepositoryMoveEmails_archivesWithoutUndoAndClearsStaleStreamSummary() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val scope = CoroutineScope(SupervisorJob())
            val undoManager = UndoManager(scope)
            val handledEmails = mutableListOf<List<String>>()
            val clearedStreamIds = mutableListOf<List<Int>>()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = scope,
                    onEmailsHandled = { handledEmails.add(it.toList()) },
                    onStreamNotificationsHandled = { clearedStreamIds.add(it.toList()) },
                )
            repo.boot()

            val inboxThread = repo.listThreads(scope = ThreadScope.Unified, limit = 10).threads.first()
            val threadEmails = repo.threadEmails(inboxThread.threadId, inboxThread.mailboxId)
            val targetEmail = threadEmails.first()
            val summaryId = NotificationPolicy.streamSummaryNotificationId(targetEmail.accountId, "list:ci.example.org")

            gateway.persistNotificationRoutingBatch(
                streamStates =
                    listOf(
                        StreamNotificationState(
                            accountId = targetEmail.accountId,
                            streamKey = "list:ci.example.org",
                            burstCount = 1,
                            windowStartedAt = 1_000L,
                            lastAlertedAt = 1_000L,
                            summaryNotificationId = summaryId,
                            recentSubjects = listOf(targetEmail.subject.orEmpty()),
                            burstEmailIds = listOf(targetEmail.id),
                        ),
                    ),
                digestItems = emptyList(),
            )

            repo.moveEmails(
                emailIds = listOf(targetEmail.id),
                fromMailboxId = inboxThread.mailboxId,
                destination = Destination.Archive,
            )

            assertEquals(listOf(listOf(targetEmail.id)), handledEmails)
            assertEquals(listOf(listOf(summaryId)), clearedStreamIds)
            assertEquals(null, undoManager.activeEntry.value)
        }

    @Test
    fun notificationActionWorker_deleteRoutesThroughRepositoryAndClearsPairedAndStaleStreamNotifications() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val scope = CoroutineScope(SupervisorJob())
            val undoManager = UndoManager(scope)
            val handledEmails = mutableListOf<List<String>>()
            val clearedStreamIds = mutableListOf<List<Int>>()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = scope,
                    onEmailsHandled = { handledEmails.add(it.toList()) },
                    onStreamNotificationsHandled = { clearedStreamIds.add(it.toList()) },
                )
            repo.boot()

            val inboxThread = repo.listThreads(scope = ThreadScope.Unified, limit = 10).threads.first()
            val targetEmail = repo.threadEmails(inboxThread.threadId, inboxThread.mailboxId).first()
            val summaryId = NotificationPolicy.streamSummaryNotificationId(targetEmail.accountId, "list:alerts.example.org")

            gateway.persistNotificationRoutingBatch(
                streamStates =
                    listOf(
                        StreamNotificationState(
                            accountId = targetEmail.accountId,
                            streamKey = "list:alerts.example.org",
                            burstCount = 1,
                            windowStartedAt = 1_000L,
                            lastAlertedAt = 1_000L,
                            summaryNotificationId = summaryId,
                            recentSubjects = listOf(targetEmail.subject.orEmpty()),
                            burstEmailIds = listOf(targetEmail.id),
                        ),
                    ),
                digestItems = emptyList(),
            )

            var cancelled = false
            val failures = mutableListOf<Pair<String?, Boolean>>()
            val result =
                NotificationActionWorker.executeEmailActionAttempt(
                    action = NotificationActionReceiver.ACTION_DELETE,
                    emailId = targetEmail.id,
                    mailboxId = inboxThread.mailboxId,
                    subject = targetEmail.subject,
                    runAttemptCount = 0,
                    markRead = {},
                    moveEmail = { id, fromMailboxId, destination ->
                        assertEquals(Destination.Trash, destination)
                        repo.moveEmails(
                            emailIds = listOf(id),
                            fromMailboxId = fromMailboxId,
                            destination = destination,
                            holdMs = 0,
                        )
                    },
                    cancelNotification = { cancelled = true },
                    notifyFailure = { subj, allowRetry -> failures += subj to allowRetry },
                )

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(cancelled)
            assertTrue(failures.isEmpty())
            assertEquals(listOf(listOf(targetEmail.id)), handledEmails)
            assertEquals(listOf(listOf(summaryId)), clearedStreamIds)
            assertEquals(null, undoManager.activeEntry.value)
        }

    @Test
    fun notificationActionWorker_recoversMissingMailboxIdFromThreadMetadata() =
        runBlocking {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val scope = CoroutineScope(SupervisorJob())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(scope), scope)
            repo.boot()

            val inboxThread = repo.listThreads(scope = ThreadScope.Unified, limit = 10).threads.first()
            val targetEmail = repo.threadEmails(inboxThread.threadId, inboxThread.mailboxId).first()

            val recovered =
                NotificationActionWorker.resolveMissingMailboxId(
                    mailRepository = repo,
                    emailId = targetEmail.id,
                    threadId = inboxThread.threadId,
                    accountId = null,
                )
            assertEquals(inboxThread.mailboxId, recovered.mailboxId)
            assertEquals(targetEmail.subject?.trim()?.takeIf { it.isNotEmpty() }, recovered.subject)

            val moved = mutableListOf<Triple<String, String, Destination>>()
            var cancelled = false
            val result =
                NotificationActionWorker.executeEmailActionAttempt(
                    action = NotificationActionReceiver.ACTION_ARCHIVE,
                    emailId = targetEmail.id,
                    mailboxId = null,
                    subject = null,
                    runAttemptCount = 0,
                    resolveMissingMailboxId = {
                        NotificationActionWorker
                            .resolveMissingMailboxId(
                                mailRepository = repo,
                                emailId = targetEmail.id,
                                threadId = inboxThread.threadId,
                                accountId = targetEmail.accountId,
                            ).mailboxId
                    },
                    markRead = {},
                    moveEmail = { id, fromMailboxId, destination ->
                        moved += Triple(id, fromMailboxId, destination)
                    },
                    cancelNotification = { cancelled = true },
                    notifyFailure = { _, _ -> throw AssertionError("Should not notify failure when mailboxId recovers") },
                )

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(cancelled)
            assertEquals(listOf(Triple(targetEmail.id, inboxThread.mailboxId, Destination.Archive)), moved)
        }

    @Test
    fun notificationActionWorker_failsWithoutCancellingOrRetryingWhenMailboxIdUnresolvable() =
        runBlocking {
            for (action in listOf(NotificationActionReceiver.ACTION_ARCHIVE, NotificationActionReceiver.ACTION_DELETE)) {
                for (missingMailboxId in listOf(null, "", "   ")) {
                    var cancelled = false
                    var moved = false
                    val failures = mutableListOf<Pair<String?, Boolean>>()

                    val result =
                        NotificationActionWorker.executeEmailActionAttempt(
                            action = action,
                            emailId = "email-missing-mb",
                            mailboxId = missingMailboxId,
                            subject = "Quarterly Report",
                            runAttemptCount = 0,
                            resolveMissingMailboxId = { null },
                            markRead = {},
                            moveEmail = { _, _, _ -> moved = true },
                            cancelNotification = { cancelled = true },
                            notifyFailure = { subj, allowRetry -> failures += subj to allowRetry },
                        )

                    assertEquals(ListenableWorker.Result.failure(), result)
                    assertFalse("Source notification must not be cancelled for $action", cancelled)
                    assertFalse("Move must not run when mailboxId is missing for $action", moved)
                    assertEquals(listOf("Quarterly Report" to false), failures)
                }
            }
        }

    @Test
    fun notificationActionWorker_postsRetryableFailureAlertAfterExhaustingRetriesForAllQuickActions() =
        runBlocking {
            val emailActions =
                listOf(
                    NotificationActionReceiver.ACTION_MARK_READ,
                    NotificationActionReceiver.ACTION_ARCHIVE,
                    NotificationActionReceiver.ACTION_DELETE,
                )
            for (action in emailActions) {
                var cancelled = false
                val failures = mutableListOf<Pair<String?, Boolean>>()

                for (attempt in 0 until NotificationActionWorker.MAX_RETRIES) {
                    val retryResult =
                        NotificationActionWorker.executeEmailActionAttempt(
                            action = action,
                            emailId = "email-1",
                            mailboxId = "mb-inbox",
                            subject = "Deploy notice",
                            runAttemptCount = attempt,
                            markRead = { throw IllegalStateException("Offline") },
                            moveEmail = { _, _, _ -> throw IllegalStateException("Offline") },
                            cancelNotification = { cancelled = true },
                            notifyFailure = { subj, allowRetry -> failures += subj to allowRetry },
                        )
                    assertEquals(ListenableWorker.Result.retry(), retryResult)
                }
                assertFalse(cancelled)
                assertTrue(failures.isEmpty())

                val finalResult =
                    NotificationActionWorker.executeEmailActionAttempt(
                        action = action,
                        emailId = "email-1",
                        mailboxId = "mb-inbox",
                        subject = "Deploy notice",
                        runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                        markRead = { throw IllegalStateException("Offline") },
                        moveEmail = { _, _, _ -> throw IllegalStateException("Offline") },
                        cancelNotification = { cancelled = true },
                        notifyFailure = { subj, allowRetry -> failures += subj to allowRetry },
                    )
                assertEquals(ListenableWorker.Result.failure(), finalResult)
                assertFalse(cancelled)
                assertEquals(listOf("Deploy notice" to true), failures)
            }

            val streamActions =
                listOf(
                    NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                    NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
                )
            for (action in streamActions) {
                var cancelled = false
                val failures = mutableListOf<String>()

                for (attempt in 0 until NotificationActionWorker.MAX_RETRIES) {
                    val retryResult =
                        NotificationActionWorker.executeStreamActionAttempt(
                            action = action,
                            accountId = "acc-1",
                            streamKey = "list:ci.example.com",
                            streamLabel = "GitHub CI",
                            runAttemptCount = attempt,
                            performAction = { throw IllegalStateException("Server unreachable") },
                            cancelNotification = { cancelled = true },
                            notifyFailure = { label -> failures += label },
                        )
                    assertEquals(ListenableWorker.Result.retry(), retryResult)
                }
                assertFalse(cancelled)
                assertTrue(failures.isEmpty())

                val finalResult =
                    NotificationActionWorker.executeStreamActionAttempt(
                        action = action,
                        accountId = "acc-1",
                        streamKey = "list:ci.example.com",
                        streamLabel = "GitHub CI",
                        runAttemptCount = NotificationActionWorker.MAX_RETRIES,
                        performAction = { throw IllegalStateException("Server unreachable") },
                        cancelNotification = { cancelled = true },
                        notifyFailure = { label -> failures += label },
                    )
                assertEquals(ListenableWorker.Result.failure(), finalResult)
                assertFalse(cancelled)
                assertEquals(listOf("GitHub CI"), failures)
            }
        }

    @Test
    fun notificationActionReceiver_preservesStreamLabelInStreamModeWorkData() {
        val work =
            NotificationActionReceiver.resolveWorkerInputData(
                action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                accountId = "acc-1",
                streamKey = "list:ci.example.com",
                streamLabel = "GitHub CI",
                notificationId = 205_001,
            )
        assertNotNull(work)
        assertEquals("GitHub CI", work!!.getString(NotificationActionReceiver.KEY_STREAM_LABEL))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun notificationActionWorker_ensureHeadlessBootSkipsUiPrefetchAndIsNoOpWhenAlreadyBooted() =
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

            assertFalse(repo.isBooted.value)

            NotificationActionWorker.ensureHeadlessBoot(repo)
            runCurrent()

            assertTrue(repo.isBooted.value)
            assertEquals(0, listInboxItemsCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertNull(repo.getCachedInboxListPage(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY))
            assertEquals(0, repo.memoryCache.stats().threadPageCount)

            // Calling again after boot is a no-op and triggers no additional UI prefetch.
            NotificationActionWorker.ensureHeadlessBoot(repo)
            runCurrent()

            assertTrue(repo.isBooted.value)
            assertEquals(0, listInboxItemsCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(0, repo.memoryCache.stats().threadPageCount)
        }
}
