package top.xihale.puremail.push

import top.xihale.puremail.core.BypassSignals
import top.xihale.puremail.core.Category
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
    fun shouldNotifyAccountBypassesCategorySuppressionForActiveBypassSignals() {
        val base = UserSettings(
            notificationsEnabled = true,
            silencedAccountIds = setOf("acc-muted"),
            notificationCategories = setOf(Category.PRIMARY),
        )
        val signals = listOf(
            BypassSignals(otpCode = true),
            BypassSignals(securityAlert = true),
            BypassSignals(hasCalendar = true),
            BypassSignals(humanCorrespondent = true),
            BypassSignals(userRepliedOrStarred = true),
        )

        for (bypass in signals) {
            assertTrue(
                "Expected bypass $bypass to notify for excluded category",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-1",
                    category = Category.PROMOTIONS,
                    settings = base,
                    bypassSignals = bypass,
                ),
            )
            assertFalse(
                "Expected global mute to override bypass $bypass",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-1",
                    category = Category.UPDATES,
                    settings = base.copy(notificationsEnabled = false),
                    bypassSignals = bypass,
                ),
            )
            assertFalse(
                "Expected silenced account to override bypass $bypass",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-muted",
                    category = Category.UPDATES,
                    settings = base,
                    bypassSignals = bypass,
                ),
            )
        }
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
}
