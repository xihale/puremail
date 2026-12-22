package top.xihale.puremail.push

import top.xihale.puremail.core.Category
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamDeliveryMode
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.PickupCodeExtractor
import top.xihale.puremail.util.ScheduleExtractor
import top.xihale.puremail.util.VerificationCodeExtractor
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

enum class LiveUpdateKind {
    OTP,
    PICKUP,
    SCHEDULE,
}

enum class UrgentReason {
    HUMAN_PRIMARY,
    LIVE_UPDATE_OTP,
    LIVE_UPDATE_PICKUP,
    LIVE_UPDATE_SCHEDULE,
    SECURITY_ALERT,
    CALENDAR_INVITE,
    STARRED_OR_REPLIED,
}

sealed class NotificationDecision {
    abstract val streamKey: String

    data class ImmediateAlert(
        override val streamKey: String,
        val silent: Boolean,
        val urgentReason: UrgentReason? = null,
    ) : NotificationDecision()

    data class PromotedLiveUpdate(
        override val streamKey: String,
        val kind: LiveUpdateKind,
        val silent: Boolean,
    ) : NotificationDecision()

    data class CoalesceSummary(
        override val streamKey: String,
        val summaryNotificationId: Int,
        val burstCount: Int,
        val windowStartedAtMs: Long,
        val isInitialAlert: Boolean,
        val silent: Boolean,
    ) : NotificationDecision()

    data class EnqueueDigest(
        override val streamKey: String,
        val scheduledForMs: Long,
    ) : NotificationDecision()

    data class SuppressSilent(
        override val streamKey: String,
        val reason: String,
    ) : NotificationDecision()
}

/**
 * Pure-JVM notification filtering, quiet-hours, grouping, lock-screen redaction,
 * burst coalescing, and digest routing helpers.
 */
object NotificationPolicy {

    private val SECURITY_ALERT_KEYWORDS = listOf(
        "security alert",
        "suspicious sign-in",
        "suspicious login",
        "new sign-in",
        "new login",
        "unusual sign-in",
        "unusual activity",
        "unauthorized access",
        "password changed",
        "password reset",
        "two-factor",
        "2fa",
        "安全警报",
        "异常登录",
        "新设备登录",
        "密码已更改",
    )

    private val CALENDAR_INVITE_KEYWORDS = listOf(
        "invitation:",
        "updated invitation:",
        "canceled event:",
        "cancelled event:",
        "calendar invite",
        "meeting invitation",
        "event invitation",
        "日程邀请",
        "会议邀请",
    )

    /**
     * Pure-JVM routing engine evaluating rules in strict order:
     * 1. Master notification toggle, silenced account check, and allowed category check.
     * 2. Urgent escape hatch (OTP/pickup/schedule, starred/replied, security alert,
     *    calendar invite, human Primary without automated signals).
     * 3. Per-stream delivery mode override (INSTANT, BURST_COALESCED, SCHEDULED_DIGEST, SILENT).
     * 4. Sliding burst window check using persisted [StreamNotificationState].
     */
    fun decideNotification(
        message: NewMessage,
        settings: UserSettings,
        streamState: StreamNotificationState?,
        nowMs: Long,
        currentHour: Int,
        sdkInt: Int = 36,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): NotificationDecision {
        val streamKey = StreamKeyResolver.resolve(message)

        // 1. Master toggle, silenced account, and allowed category check.
        if (!shouldNotifyAccount(message.email.accountId, message.category, settings)) {
            return NotificationDecision.SuppressSilent(streamKey = streamKey, reason = "filtered")
        }

        val quietNow = isSilentNow(settings, currentHour)

        // 2. Urgent escape hatch: bypass burst coalescing and digest queuing.
        val urgentDecision = evaluateUrgentEscapeHatch(
            message = message,
            streamKey = streamKey,
            settings = settings,
            nowMs = nowMs,
            quietNow = quietNow,
            sdkInt = sdkInt,
        )
        if (urgentDecision != null) {
            return urgentDecision
        }

        // 3. Per-stream delivery mode override.
        val effectiveMode = streamState?.deliveryMode ?: StreamDeliveryMode.BURST_COALESCED
        when (effectiveMode) {
            StreamDeliveryMode.SILENT -> {
                return NotificationDecision.SuppressSilent(
                    streamKey = streamKey,
                    reason = "stream_silent",
                )
            }
            StreamDeliveryMode.SCHEDULED_DIGEST -> {
                return NotificationDecision.EnqueueDigest(
                    streamKey = streamKey,
                    scheduledForMs = nextDigestTriggerMillis(
                        settings = settings,
                        nowMs = nowMs,
                        timeZone = timeZone,
                    ),
                )
            }
            StreamDeliveryMode.INSTANT -> {
                return NotificationDecision.ImmediateAlert(
                    streamKey = streamKey,
                    silent = quietNow,
                )
            }
            StreamDeliveryMode.BURST_COALESCED -> {
                // Fall through to sliding burst window evaluation.
            }
        }

        // 4. Sliding burst window check across arrivals.
        val windowMs = settings.notificationBurstWindowMinutes.coerceIn(1, 120) * 60_000L
        val summaryId = streamState?.summaryNotificationId?.takeIf { it > 0 }
            ?: streamSummaryNotificationId(message.email.accountId, streamKey)

        val withinActiveWindow = streamState != null &&
            streamState.windowStartedAt > 0L &&
            streamState.lastAlertedAt > 0L &&
            nowMs >= streamState.windowStartedAt &&
            (nowMs - streamState.windowStartedAt) < windowMs

        return if (withinActiveWindow) {
            NotificationDecision.CoalesceSummary(
                streamKey = streamKey,
                summaryNotificationId = summaryId,
                burstCount = streamState.burstCount.coerceAtLeast(1) + 1,
                windowStartedAtMs = streamState.windowStartedAt,
                isInitialAlert = false,
                silent = true,
            )
        } else {
            NotificationDecision.CoalesceSummary(
                streamKey = streamKey,
                summaryNotificationId = summaryId,
                burstCount = 1,
                windowStartedAtMs = nowMs,
                isInitialAlert = true,
                silent = quietNow,
            )
        }
    }

    private fun evaluateUrgentEscapeHatch(
        message: NewMessage,
        streamKey: String,
        settings: UserSettings,
        nowMs: Long,
        quietNow: Boolean,
        sdkInt: Int,
    ): NotificationDecision? {
        val email = message.email
        val preview = email.preview.orEmpty()

        val extractedOtp = VerificationCodeExtractor.extract(
            subject = email.subject,
            text = preview,
        )
        if (extractedOtp != null) {
            return if (LiveUpdatePolicy.shouldPromoteOtp(settings, extractedOtp.code, sdkInt)) {
                NotificationDecision.PromotedLiveUpdate(
                    streamKey = streamKey,
                    kind = LiveUpdateKind.OTP,
                    silent = quietNow,
                )
            } else {
                NotificationDecision.ImmediateAlert(
                    streamKey = streamKey,
                    silent = quietNow,
                    urgentReason = UrgentReason.LIVE_UPDATE_OTP,
                )
            }
        }

        val extractedPickup = PickupCodeExtractor.extract(
            subject = email.subject,
            text = preview,
        )
        if (extractedPickup != null) {
            return if (LiveUpdatePolicy.shouldPromotePickupCode(settings, extractedPickup.code, sdkInt)) {
                NotificationDecision.PromotedLiveUpdate(
                    streamKey = streamKey,
                    kind = LiveUpdateKind.PICKUP,
                    silent = quietNow,
                )
            } else {
                NotificationDecision.ImmediateAlert(
                    streamKey = streamKey,
                    silent = quietNow,
                    urgentReason = UrgentReason.LIVE_UPDATE_PICKUP,
                )
            }
        }

        val extractedSchedule = ScheduleExtractor.extract(
            subject = email.subject,
            text = preview,
            nowMillis = nowMs,
        )
        if (extractedSchedule != null && extractedSchedule.eventTimeMillis > nowMs) {
            return if (LiveUpdatePolicy.shouldPromoteSchedule(
                    settings = settings,
                    eventTimeMillis = extractedSchedule.eventTimeMillis,
                    nowMillis = nowMs,
                    sdkInt = sdkInt,
                )
            ) {
                NotificationDecision.PromotedLiveUpdate(
                    streamKey = streamKey,
                    kind = LiveUpdateKind.SCHEDULE,
                    silent = quietNow,
                )
            } else {
                NotificationDecision.ImmediateAlert(
                    streamKey = streamKey,
                    silent = quietNow,
                    urgentReason = UrgentReason.LIVE_UPDATE_SCHEDULE,
                )
            }
        }

        if (email.isFlagged || email.isAnswered) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.STARRED_OR_REPLIED,
            )
        }

        val haystack = "${email.subject.orEmpty()} $preview".lowercase(Locale.ROOT)
        if (SECURITY_ALERT_KEYWORDS.any { haystack.contains(it) }) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.SECURITY_ALERT,
            )
        }

        if (CALENDAR_INVITE_KEYWORDS.any { haystack.contains(it) }) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.CALENDAR_INVITE,
            )
        }

        if (message.category == Category.PRIMARY &&
            !message.signals.hasAnyAutomatedSignal() &&
            message.listId.isNullOrBlank()
        ) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.HUMAN_PRIMARY,
            )
        }

        return null
    }

    /**
     * Deterministic notification ID keyed by `(accountId, streamKey)` for coalesced summaries.
     */
    fun streamSummaryNotificationId(accountId: String, streamKey: String): Int {
        val composite = "$accountId\u0000$streamKey"
        return 90_000 + (composite.hashCode() and 0x3FFF)
    }

    /**
     * Deterministic per-account notification ID for scheduled digest summaries.
     */
    fun digestNotificationId(accountId: String): Int =
        110_000 + (accountId.hashCode() and 0x3FFF)

    /**
     * Computes the next scheduled digest trigger timestamp strictly after [nowMs].
     */
    fun nextDigestTriggerMillis(
        settings: UserSettings,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, settings.notificationDigestHour.coerceIn(0, 23))
            set(Calendar.MINUTE, settings.notificationDigestMinute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowMs) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return cal.timeInMillis
    }

    /**
     * Returns true if [hour] (0..23) falls inside the half-open interval [[startHour], [endHour]).
     * Supports overnight spans such as 22..7 (22, 23, 0, 1, 2, 3, 4, 5, 6).
     * When [startHour] == [endHour], quiet hours is treated as empty and returns false.
     */
    fun isWithinQuietHours(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = hour.coerceIn(0, 23)
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(0, 23)
        if (start == end) return false
        return if (start < end) {
            h in start until end
        } else {
            // Overnight span (e.g. 22..7)
            h >= start || h < end
        }
    }

    fun isSilentNow(settings: UserSettings, currentHour: Int): Boolean =
        settings.notificationQuietHoursEnabled &&
            isWithinQuietHours(currentHour, settings.quietHoursStartHour, settings.quietHoursEndHour)

    fun shouldNotifyAccount(
        accountId: String,
        category: Category,
        settings: UserSettings,
    ): Boolean {
        if (!settings.notificationsEnabled) return false
        if (accountId in settings.silencedAccountIds) return false
        return category in settings.notificationCategories
    }

    fun redactedTitle(appName: String = "PureMail"): String = appName

    fun redactedText(count: Int = 1): String = when {
        count <= 1 -> "New email"
        else -> "$count new emails"
    }

    fun groupKeyForAccount(accountId: String, groupByAccount: Boolean): String =
        if (groupByAccount) "puremail_acc_$accountId" else NotificationHelper.GROUP_NEW_MAIL

    fun summaryNotificationIdForAccount(accountId: String, groupByAccount: Boolean): Int =
        if (groupByAccount) {
            30_000 + (accountId.hashCode() and 0x3FFF)
        } else {
            NotificationHelper.SUMMARY_NOTIFICATION_ID
        }

    fun formatHour(hour: Int): String {
        val normalized = hour.coerceIn(0, 23)
        return "%02d:00".format(normalized)
    }
}
