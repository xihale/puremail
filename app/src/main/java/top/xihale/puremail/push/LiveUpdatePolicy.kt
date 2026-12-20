package top.xihale.puremail.push

import top.xihale.puremail.data.UserSettings
import java.util.Locale

/**
 * Pure-JVM rules for Android 16+ (API 36) native Live Updates (promoted ongoing notifications).
 */
object LiveUpdatePolicy {

    const val DEFAULT_OTP_TIMEOUT_MS: Long = 5 * 60_000L
    const val MIN_OTP_TIMEOUT_MS: Long = 30_000L
    const val MAX_OTP_TIMEOUT_MS: Long = 30 * 60_000L

    const val DEFAULT_PICKUP_TIMEOUT_MS: Long = 2 * 60 * 60_000L
    const val DEFAULT_REMINDER_TIMEOUT_MS: Long = 30 * 60_000L
    const val SCHEDULE_GRACE_AFTER_EVENT_MS: Long = 30 * 60_000L

    /** Maximum character length kept inside the status bar chip without truncation. */
    const val MAX_SHORT_CRITICAL_TEXT_CHARS: Int = 8

    private val DURATION_REGEX = Regex(
        pattern = """(\d{1,3})\s*(小时|hours?|hrs?|分钟|minutes?|mins?|秒钟|秒|seconds?|secs?|[hms](?![a-z]))""",
        option = RegexOption.IGNORE_CASE,
    )

    /**
     * Parses a human-readable OTP expiry hint (e.g. "10 分钟", "5 minutes", "60s")
     * into milliseconds, clamped to [MIN_OTP_TIMEOUT_MS]..[MAX_OTP_TIMEOUT_MS].
     * Falls back to [DEFAULT_OTP_TIMEOUT_MS] when absent or unparseable.
     */
    fun parseExpiryDurationMillis(expiryHint: String?): Long {
        if (expiryHint.isNullOrBlank()) return DEFAULT_OTP_TIMEOUT_MS
        val match = DURATION_REGEX.find(expiryHint) ?: return DEFAULT_OTP_TIMEOUT_MS
        val value = match.groupValues[1].toLongOrNull() ?: return DEFAULT_OTP_TIMEOUT_MS
        if (value <= 0L) return DEFAULT_OTP_TIMEOUT_MS

        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val rawMs = when {
            unit.startsWith("小时") || unit.startsWith("hour") || unit.startsWith("hr") || unit == "h" ->
                value * 60 * 60_000L
            unit.startsWith("分钟") || unit.startsWith("min") || unit == "m" ->
                value * 60_000L
            else ->
                value * 1_000L
        }
        return rawMs.coerceIn(MIN_OTP_TIMEOUT_MS, MAX_OTP_TIMEOUT_MS)
    }

    /**
     * Returns compact text suitable for Android 16's `setShortCriticalText` status bar chip.
     */
    fun formatShortCriticalText(code: String): String {
        val compact = code.filterNot { it.isWhitespace() }.trim()
        return if (compact.length <= MAX_SHORT_CRITICAL_TEXT_CHARS) {
            compact
        } else {
            compact.take(MAX_SHORT_CRITICAL_TEXT_CHARS)
        }
    }

    /**
     * Returns true when [text] already contains [code] (ignoring whitespace and case),
     * used to avoid repeating the verification code in notification summary lines.
     */
    fun containsOtpCode(text: String, code: String): Boolean {
        val compactCode = code.filterNot { it.isWhitespace() || it == '-' }
        if (compactCode.isEmpty()) return false
        val compactText = text.filterNot { it.isWhitespace() || it == '-' }
        return compactText.contains(compactCode, ignoreCase = true)
    }

    private fun canPromoteSensitiveContent(settings: UserSettings, sdkInt: Int): Boolean {
        if (sdkInt < 36) return false
        if (!settings.notificationsEnabled || !settings.liveUpdatesEnabled) return false
        return !settings.notificationPrivacyHideContent
    }

    /**
     * Determines whether an OTP email notification should be promoted to a native Live Update.
     *
     * Privacy guard: when [UserSettings.notificationPrivacyHideContent] is enabled, raw OTP
     * codes are never promoted to the status bar chip / lockscreen island.
     */
    fun shouldPromoteOtp(
        settings: UserSettings,
        otpCode: String?,
        sdkInt: Int,
    ): Boolean = canPromoteSensitiveContent(settings, sdkInt) && !otpCode.isNullOrBlank()

    /**
     * Determines whether a parcel pickup email should be promoted to a native Live Update.
     */
    fun shouldPromotePickupCode(
        settings: UserSettings,
        pickupCode: String?,
        sdkInt: Int,
    ): Boolean = canPromoteSensitiveContent(settings, sdkInt) && !pickupCode.isNullOrBlank()

    /**
     * Determines whether an upcoming flight/train/meeting countdown should be promoted.
     */
    fun shouldPromoteSchedule(
        settings: UserSettings,
        eventTimeMillis: Long?,
        nowMillis: Long,
        sdkInt: Int,
    ): Boolean = canPromoteSensitiveContent(settings, sdkInt) &&
        eventTimeMillis != null &&
        eventTimeMillis > nowMillis

    /**
     * Determines whether a scheduled follow-up reminder should be promoted.
     */
    fun shouldPromoteReminder(
        settings: UserSettings,
        sdkInt: Int,
    ): Boolean = canPromoteSensitiveContent(settings, sdkInt)

    /**
     * Timeout duration for a schedule countdown notification (auto-dismiss 30 min after event).
     */
    fun scheduleTimeoutMillis(eventTimeMillis: Long, nowMillis: Long): Long =
        ((eventTimeMillis - nowMillis).coerceAtLeast(0L) + SCHEDULE_GRACE_AFTER_EVENT_MS)
            .coerceAtLeast(MIN_OTP_TIMEOUT_MS)
}
