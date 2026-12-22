package top.xihale.puremail.push

import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyTest {

    @Test
    fun quietHoursOvernightSpan() {
        // 22:00 to 07:00
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 21, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 22, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 23, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 0, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 6, startHour = 22, endHour = 7))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 7, startHour = 22, endHour = 7))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 14, startHour = 22, endHour = 7))
    }

    @Test
    fun quietHoursDaytimeSpanAndEqualBounds() {
        // 09:00 to 17:00
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 8, startHour = 9, endHour = 17))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 9, startHour = 9, endHour = 17))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 16, startHour = 9, endHour = 17))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 17, startHour = 9, endHour = 17))

        // Equal start and end -> disabled / empty
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 22, startHour = 22, endHour = 22))
    }

    @Test
    fun isSilentNowRespectsToggle() {
        val disabled = UserSettings(
            notificationQuietHoursEnabled = false,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
        )
        assertFalse(NotificationPolicy.isSilentNow(disabled, currentHour = 23))

        val enabled = disabled.copy(notificationQuietHoursEnabled = true)
        assertTrue(NotificationPolicy.isSilentNow(enabled, currentHour = 23))
        assertFalse(NotificationPolicy.isSilentNow(enabled, currentHour = 12))
    }

    @Test
    fun shouldNotifyAccountFiltersMasterSilencedAndCategory() {
        val base = UserSettings(
            notificationsEnabled = true,
            silencedAccountIds = setOf("acc-muted"),
            notificationCategories = setOf(Category.PRIMARY, Category.TRANSACTIONS),
        )

        assertTrue(NotificationPolicy.shouldNotifyAccount("acc-1", Category.PRIMARY, base))
        assertFalse(NotificationPolicy.shouldNotifyAccount("acc-muted", Category.PRIMARY, base))
        assertFalse(NotificationPolicy.shouldNotifyAccount("acc-1", Category.PROMOTIONS, base))
        assertFalse(
            NotificationPolicy.shouldNotifyAccount(
                "acc-1",
                Category.PRIMARY,
                base.copy(notificationsEnabled = false),
            ),
        )
    }

    @Test
    fun redactedTextAndGroupKeys() {
        assertEquals("PureMail", NotificationPolicy.redactedTitle())
        assertEquals("New email", NotificationPolicy.redactedText(1))
        assertEquals("4 new emails", NotificationPolicy.redactedText(4))

        assertEquals(
            "puremail_acc_acc1",
            NotificationPolicy.groupKeyForAccount("acc1", groupByAccount = true),
        )
        assertEquals(
            NotificationHelper.GROUP_NEW_MAIL,
            NotificationPolicy.groupKeyForAccount("acc1", groupByAccount = false),
        )
        assertEquals("07:00", NotificationPolicy.formatHour(7))
        assertEquals("22:00", NotificationPolicy.formatHour(22))
    }

    @Test
    fun resolveDeliveryMode_followsStrictPrecedenceAndDefaultsToBurstCoalesced() {
        val msg = NewMessage(
            mailboxId = "mb-1",
            category = Category.UPDATES,
            email = EmailSummary(
                id = "e-1",
                threadId = "t-1",
                accountId = "acc-1",
                from = listOf(Address(name = "CI Bot", email = "Alerts@CI.Example.com")),
                to = emptyList(),
                cc = emptyList(),
                replyTo = emptyList(),
                subject = "Build passed",
                preview = "All checks green",
                receivedAt = 1000.0,
            ),
        )

        // Default with no rules is BURST_COALESCED
        assertEquals(
            DeliveryMode.BURST_COALESCED,
            NotificationPolicy.resolveDeliveryMode(msg, emptyList()),
        )

        val categoryRule = StreamRule("r-cat", "acc-1", StreamScopeKind.CATEGORY, "updates", DeliveryMode.SILENT_IN_INBOX, 1.0)
        val domainRule = StreamRule("r-dom", "acc-1", StreamScopeKind.DOMAIN, "ci.example.com", DeliveryMode.SCHEDULED_DIGEST, 2.0)
        val senderRule = StreamRule("r-snd", "acc-1", StreamScopeKind.SENDER, "alerts@ci.example.com", DeliveryMode.INSTANT, 3.0)
        val streamRule = StreamRule("r-str", "acc-1", StreamScopeKind.STREAM, "stream:alerts@ci.example.com", DeliveryMode.SILENT_IN_INBOX, 4.0)

        // Category alone
        assertEquals(
            DeliveryMode.SILENT_IN_INBOX,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(categoryRule)),
        )
        // Domain beats category
        assertEquals(
            DeliveryMode.SCHEDULED_DIGEST,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(categoryRule, domainRule)),
        )
        // Sender beats domain and category
        assertEquals(
            DeliveryMode.INSTANT,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(categoryRule, domainRule, senderRule)),
        )
        // Stream beats sender, domain, and category
        assertEquals(
            DeliveryMode.SILENT_IN_INBOX,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(categoryRule, domainRule, senderRule, streamRule)),
        )
    }

    @Test
    fun resolveDeliveryMode_isolatesAcrossAccountsAndPrefersPerAccountOverGlobal() {
        val msg = NewMessage(
            mailboxId = "mb-1",
            category = Category.PRIMARY,
            email = EmailSummary(
                id = "e-2",
                threadId = "t-2",
                accountId = "acc-1",
                from = listOf(Address(name = "Ops", email = "ops@example.com")),
                to = emptyList(),
                cc = emptyList(),
                replyTo = emptyList(),
                subject = "Alert",
                preview = "CPU high",
                receivedAt = 2000.0,
            ),
        )

        val otherAccountRule = StreamRule("r-other", "acc-2", StreamScopeKind.SENDER, "ops@example.com", DeliveryMode.SILENT_IN_INBOX, 1.0)
        val globalRule = StreamRule("r-global", null, StreamScopeKind.SENDER, "ops@example.com", DeliveryMode.SCHEDULED_DIGEST, 2.0)
        val localRule = StreamRule("r-local", "acc-1", StreamScopeKind.SENDER, "ops@example.com", DeliveryMode.INSTANT, 3.0)

        // Other account rule is ignored -> falls back to default BURST_COALESCED
        assertEquals(
            DeliveryMode.BURST_COALESCED,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(otherAccountRule)),
        )
        // Global rule applies when no per-account rule exists
        assertEquals(
            DeliveryMode.SCHEDULED_DIGEST,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(otherAccountRule, globalRule)),
        )
        // Per-account rule overrides global rule at the same scope
        assertEquals(
            DeliveryMode.INSTANT,
            NotificationPolicy.resolveDeliveryMode(msg, listOf(otherAccountRule, globalRule, localRule)),
        )
    }

    @Test
    fun shouldNotifyMessage_suppressesDigestAndSilentModes() {
        val settings = UserSettings(
            notificationsEnabled = true,
            notificationCategories = setOf(Category.PRIMARY),
        )
        val msg = NewMessage(
            mailboxId = "mb-1",
            category = Category.PRIMARY,
            email = EmailSummary(
                id = "e-3",
                threadId = "t-3",
                accountId = "acc-1",
                from = listOf(Address(name = "Bot", email = "bot@example.com")),
                to = emptyList(),
                cc = emptyList(),
                replyTo = emptyList(),
                subject = "Update",
                preview = "Body",
                receivedAt = 3000.0,
            ),
        )

        val digestRule = StreamRule("r-1", "acc-1", StreamScopeKind.SENDER, "bot@example.com", DeliveryMode.SCHEDULED_DIGEST, 1.0)
        val silentRule = StreamRule("r-2", "acc-1", StreamScopeKind.SENDER, "bot@example.com", DeliveryMode.SILENT_IN_INBOX, 1.0)
        val instantRule = StreamRule("r-3", "acc-1", StreamScopeKind.SENDER, "bot@example.com", DeliveryMode.INSTANT, 1.0)

        assertTrue(NotificationPolicy.shouldNotifyMessage(msg, settings, emptyList()))
        assertTrue(NotificationPolicy.shouldNotifyMessage(msg, settings, listOf(instantRule)))
        assertFalse(NotificationPolicy.shouldNotifyMessage(msg, settings, listOf(digestRule)))
        assertFalse(NotificationPolicy.shouldNotifyMessage(msg, settings, listOf(silentRule)))
    }
}
