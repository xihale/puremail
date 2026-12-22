package top.xihale.puremail.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.UserSettings

class PushReceiversAndSyncTest {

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

        // Distributor sender validation
        assertTrue(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = null,
                expectedDistributorPackage = "io.heckel.ntfy",
                installedDistributorPackages = setOf("io.heckel.ntfy"),
            ),
        )
        assertTrue(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "io.heckel.ntfy",
                expectedDistributorPackage = "io.heckel.ntfy",
                installedDistributorPackages = setOf("io.heckel.ntfy"),
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "com.evil.spoof",
                expectedDistributorPackage = "io.heckel.ntfy",
                installedDistributorPackages = setOf("io.heckel.ntfy"),
            ),
        )
        assertTrue(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "io.heckel.ntfy",
                expectedDistributorPackage = "",
                installedDistributorPackages = setOf("io.heckel.ntfy"),
            ),
        )
        assertFalse(
            UnifiedPushReceiver.isValidDistributorSender(
                senderPackage = "com.evil.spoof",
                expectedDistributorPackage = "",
                installedDistributorPackages = setOf("io.heckel.ntfy"),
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

        // Legacy token auto-migration only fires for trusted distributors when push relay is enabled
        assertTrue(
            UnifiedPushReceiver.shouldMigrateLegacyToken(
                receivedToken = UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
                pushRelayEnabled = true,
                trustedSender = true,
            ),
        )
        assertFalse(
            UnifiedPushReceiver.shouldMigrateLegacyToken(
                receivedToken = UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
                pushRelayEnabled = false,
                trustedSender = true,
            ),
        )
        assertFalse(
            UnifiedPushReceiver.shouldMigrateLegacyToken(
                receivedToken = UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN,
                pushRelayEnabled = true,
                trustedSender = false,
            ),
        )
        assertFalse(
            UnifiedPushReceiver.shouldMigrateLegacyToken(
                receivedToken = randomToken,
                pushRelayEnabled = true,
                trustedSender = true,
            ),
        )
    }

    @Test
    fun unifiedPushReceiver_wakeupRateLimiterEnforcesPersistedCooldownAndBudget() {
        var now = 1_000L
        val sharedStore = UnifiedPushReceiver.InMemoryWakeupLimiterStore()
        val limiter1 = UnifiedPushReceiver.WakeupRateLimiter(
            minIntervalMs = 10_000L,
            maxWakeupsPerWindow = 2,
            windowDurationMs = 60_000L,
            clock = { now },
            store = sharedStore,
        )

        assertTrue(limiter1.tryAcquire())
        now += 5_000L
        // Simulate process restart with a new WakeupRateLimiter backed by the same persisted store
        val limiterAfterRestart = UnifiedPushReceiver.WakeupRateLimiter(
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
    fun syncWorkerPendingQueue_retainsUnackedMessagesUntilNotificationSucceeds() {
        val queue = SyncWorker.PendingNewMailQueue(maxEntries = 10)
        val msg1 = NewMessage(
            mailboxId = "mb-1",
            category = Category.PRIMARY,
            email = EmailSummary(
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
        )
        val msg2 = msg1.copy(email = msg1.email.copy(id = "email-2", subject = "Second"))

        queue.enqueue(listOf(msg1))
        assertEquals(listOf("email-1"), queue.snapshot().map { it.email.id })

        // Simulate failed notification (no acknowledge) followed by retry with a second message
        queue.enqueue(listOf(msg2))
        assertEquals(listOf("email-1", "email-2"), queue.snapshot().map { it.email.id })

        // Acknowledge after notification succeeds
        queue.acknowledge(setOf("email-1", "email-2"))
        assertTrue(queue.snapshot().isEmpty())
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
    fun notificationActionReceiver_buildsStreamWorkDataForDigestAndMarkRead() {
        val digestData = NotificationActionReceiver.buildStreamWorkData(
            action = NotificationActionReceiver.ACTION_DIGEST_STREAM,
            accountId = "acc-1",
            streamKey = "stream:alerts@ci.example.com",
            emailIds = arrayOf("e-1", "e-2"),
            notificationId = 9001,
        )
        assertEquals(
            NotificationActionReceiver.ACTION_DIGEST_STREAM,
            digestData.getString(NotificationActionReceiver.KEY_ACTION),
        )
        assertEquals("acc-1", digestData.getString(NotificationActionReceiver.KEY_ACCOUNT_ID))
        assertEquals(
            "stream:alerts@ci.example.com",
            digestData.getString(NotificationActionReceiver.KEY_STREAM_KEY),
        )
        assertEquals(
            listOf("e-1", "e-2"),
            digestData.getStringArray(NotificationActionReceiver.KEY_EMAIL_IDS)?.toList(),
        )
        assertEquals(9001, digestData.getInt(NotificationActionReceiver.KEY_NOTIFICATION_ID, -1))

        val markReadData = NotificationActionReceiver.buildStreamWorkData(
            action = NotificationActionReceiver.ACTION_MARK_STREAM_READ,
            accountId = "acc-1",
            streamKey = "stream:alerts@ci.example.com",
            emailIds = arrayOf("e-1", "e-2"),
            notificationId = 9001,
        )
        assertEquals(
            NotificationActionReceiver.ACTION_MARK_STREAM_READ,
            markReadData.getString(NotificationActionReceiver.KEY_ACTION),
        )
    }
}
