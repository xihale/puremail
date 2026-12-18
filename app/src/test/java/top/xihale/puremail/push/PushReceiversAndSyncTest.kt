package top.xihale.puremail.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage

class PushReceiversAndSyncTest {

    @Test
    fun unifiedPushReceiver_validatesTokenEndpointAndRegistration() {
        assertTrue(UnifiedPushReceiver.isValidInstanceToken(UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken(null))
        assertFalse(UnifiedPushReceiver.isValidInstanceToken("spoofed-token"))

        assertTrue(UnifiedPushReceiver.isValidEndpointUrl("https://ntfy.sh/up_abc123"))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl(""))
        assertFalse(UnifiedPushReceiver.isValidEndpointUrl("javascript:alert(1)"))

        assertTrue(UnifiedPushReceiver.isRegisteredForWakeups(true, "https://ntfy.sh/up_abc123"))
        assertFalse(UnifiedPushReceiver.isRegisteredForWakeups(false, "https://ntfy.sh/up_abc123"))
        assertFalse(UnifiedPushReceiver.isRegisteredForWakeups(true, ""))
    }

    @Test
    fun unifiedPushReceiver_wakeupRateLimiterEnforcesCooldown() {
        var now = 1_000L
        val limiter = UnifiedPushReceiver.WakeupRateLimiter(
            minIntervalMs = 10_000L,
            clock = { now },
        )

        assertTrue(limiter.tryAcquire())
        now += 5_000L
        assertFalse(limiter.tryAcquire())
        now += 5_000L
        assertTrue(limiter.tryAcquire())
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
}
