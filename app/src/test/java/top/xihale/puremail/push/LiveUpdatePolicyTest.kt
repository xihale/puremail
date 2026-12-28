package top.xihale.puremail.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.UserSettings

class LiveUpdatePolicyTest {
    @Test
    fun parseExpiryDurationMillisHandlesUnitsAndBounds() {
        assertEquals(LiveUpdatePolicy.DEFAULT_OTP_TIMEOUT_MS, LiveUpdatePolicy.parseExpiryDurationMillis(null))
        assertEquals(LiveUpdatePolicy.DEFAULT_OTP_TIMEOUT_MS, LiveUpdatePolicy.parseExpiryDurationMillis(""))
        assertEquals(10 * 60_000L, LiveUpdatePolicy.parseExpiryDurationMillis("10 分钟内有效"))
        assertEquals(3 * 60_000L, LiveUpdatePolicy.parseExpiryDurationMillis("valid for 3 mins"))
        assertEquals(45_000L, LiveUpdatePolicy.parseExpiryDurationMillis("45 seconds"))
        assertEquals(LiveUpdatePolicy.MIN_OTP_TIMEOUT_MS, LiveUpdatePolicy.parseExpiryDurationMillis("10s"))
        assertEquals(LiveUpdatePolicy.MAX_OTP_TIMEOUT_MS, LiveUpdatePolicy.parseExpiryDurationMillis("2 hours"))
        assertEquals(LiveUpdatePolicy.MAX_OTP_TIMEOUT_MS, LiveUpdatePolicy.parseExpiryDurationMillis("1 小时"))
    }

    @Test
    fun formatShortCriticalTextCompactsAndCapsLength() {
        assertEquals("482910", LiveUpdatePolicy.formatShortCriticalText("482 910"))
        assertEquals("123456", LiveUpdatePolicy.formatShortCriticalText(" 123456 "))
        assertEquals("ABCD1234", LiveUpdatePolicy.formatShortCriticalText("ABCD1234567"))
    }

    @Test
    fun containsOtpCodeIgnoresWhitespaceHyphensAndCase() {
        assertTrue(LiveUpdatePolicy.containsOtpCode("登录验证码：618290", "618290"))
        assertTrue(LiveUpdatePolicy.containsOtpCode("Code: 618 290", "618290"))
        assertTrue(LiveUpdatePolicy.containsOtpCode("Code: ab-1234", "AB1234"))
        assertFalse(LiveUpdatePolicy.containsOtpCode("GitHub sign-in request", "618290"))
        assertFalse(LiveUpdatePolicy.containsOtpCode("登录验证码", ""))
    }

    @Test
    fun shouldPromoteOtpRespectsSdkSettingsAndPrivacy() {
        val base =
            UserSettings(
                notificationsEnabled = true,
                liveUpdatesEnabled = true,
                notificationPrivacyHideContent = false,
            )

        assertTrue(LiveUpdatePolicy.shouldPromoteOtp(base, "482910", sdkInt = 36))
        assertTrue(LiveUpdatePolicy.shouldPromoteOtp(base, "482910", sdkInt = 37))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base, "482910", sdkInt = 35))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base.copy(notificationsEnabled = false), "482910", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base.copy(liveUpdatesEnabled = false), "482910", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base.copy(notificationPrivacyHideContent = true), "482910", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base.copy(appLockEnabled = true), "482910", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base, "", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteOtp(base, null, sdkInt = 36))

        assertTrue(LiveUpdatePolicy.shouldPromotePickupCode(base, "3-2-1048", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromotePickupCode(base.copy(notificationPrivacyHideContent = true), "3-2-1048", sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromotePickupCode(base.copy(appLockEnabled = true), "3-2-1048", sdkInt = 36))

        assertTrue(LiveUpdatePolicy.shouldPromoteSchedule(base, eventTimeMillis = 2000L, nowMillis = 1000L, sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteSchedule(base.copy(appLockEnabled = true), eventTimeMillis = 2000L, nowMillis = 1000L, sdkInt = 36))
        assertFalse(LiveUpdatePolicy.shouldPromoteSchedule(base, eventTimeMillis = 1000L, nowMillis = 1000L, sdkInt = 36))

        assertEquals(
            60_000L + LiveUpdatePolicy.SCHEDULE_GRACE_AFTER_EVENT_MS,
            LiveUpdatePolicy.scheduleTimeoutMillis(eventTimeMillis = 61_000L, nowMillis = 1_000L),
        )
    }
}
