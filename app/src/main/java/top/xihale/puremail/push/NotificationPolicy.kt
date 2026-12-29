package top.xihale.puremail.push

import top.xihale.puremail.core.BypassSignals
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamRuleIndex
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.resolveEffectiveRule
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.PickupCodeExtractor
import top.xihale.puremail.util.ScheduleExtractor
import top.xihale.puremail.util.VerificationCodeExtractor
import java.time.Instant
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
 * Pure-JVM notification filtering, quiet-hours, grouping, ID band allocation,
 * PendingIntent request-code generation, lock-screen redaction,
 * burst coalescing, and digest routing helpers.
 */
object NotificationPolicy {
    /** Disjoint notification ID bands by category. */
    val SYSTEM_SERVICE_ID_RANGE: IntRange = 1_000..1_999
    val LIVE_UPDATE_ID_RANGE: IntRange = 4_000..4_999
    val EMAIL_ID_RANGE: IntRange = 100_000..199_999
    val STREAM_DIGEST_ID_RANGE: IntRange = 200_000..299_999
    val REMINDER_ID_RANGE: IntRange = 300_000..399_999

    /** Named PendingIntent action slots (3-bit values 0..7). */
    const val ACTION_SLOT_OPEN: Int = 0
    const val ACTION_SLOT_MARK_READ: Int = 1
    const val ACTION_SLOT_ARCHIVE: Int = 2
    const val ACTION_SLOT_INLINE_REPLY: Int = 3
    const val ACTION_SLOT_COPY_CODE: Int = 4
    const val ACTION_SLOT_STREAM_TO_DIGEST: Int = 5
    const val ACTION_SLOT_STREAM_TO_SILENT: Int = 6
    const val ACTION_SLOT_DELETE: Int = 7

    const val ACCOUNT_GROUP_PREFIX: String = "puremail_acc_"

    private fun allocateInBand(
        key: String,
        range: IntRange,
    ): Int {
        val bandSize = range.last - range.first + 1
        return range.first + ((key.hashCode() and 0x7FFFFFFF) % bandSize)
    }

    private val SECURITY_ALERT_KEYWORDS =
        listOf(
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

    private val CALENDAR_INVITE_KEYWORDS =
        listOf(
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
     * 1. Master notification toggle, silenced account check, and allowed category check
     *    (with persisted [BypassSignals] bypassing category suppression).
     * 2. Urgent safety escape hatch (persisted OTP/security/calendar/starred-or-replied signals,
     *    code/schedule extractors for Live Update promotion, and flag/keyword fallbacks).
     * 3. Effective delivery mode resolved from `stream_rule` in strict precedence order
     *    (`stream` -> `sender` -> `domain` -> `category`, account-specific before global),
     *    giving explicit SILENT_IN_INBOX and SCHEDULED_DIGEST overrides precedence over generic HUMAN_PRIMARY.
     * 4. Sliding burst window check using runtime-only [StreamNotificationState].
     */
    fun decideNotification(
        message: NewMessage,
        settings: UserSettings,
        streamState: StreamNotificationState?,
        nowMs: Long,
        currentHour: Int,
        sdkInt: Int = 36,
        timeZone: TimeZone = TimeZone.getDefault(),
        streamRules: List<StreamRule> = emptyList(),
    ): NotificationDecision =
        decideNotificationInternal(
            message = message,
            settings = settings,
            streamState = streamState,
            nowMs = nowMs,
            currentHour = currentHour,
            sdkInt = sdkInt,
            timeZone = timeZone,
        ) { accountId, streamKey, senderEmail, category ->
            resolveDeliveryModeOverride(
                accountId = accountId,
                streamKey = streamKey,
                senderEmail = senderEmail,
                category = category,
                rules = streamRules,
            )
        }

    /**
     * Pure-JVM routing engine using a pre-built [StreamRuleIndex] so batch routing evaluates each
     * message in O(1) time per precedence tier.
     */
    fun decideNotification(
        message: NewMessage,
        settings: UserSettings,
        streamState: StreamNotificationState?,
        nowMs: Long,
        currentHour: Int,
        sdkInt: Int = 36,
        timeZone: TimeZone = TimeZone.getDefault(),
        streamRuleIndex: StreamRuleIndex,
    ): NotificationDecision =
        decideNotificationInternal(
            message = message,
            settings = settings,
            streamState = streamState,
            nowMs = nowMs,
            currentHour = currentHour,
            sdkInt = sdkInt,
            timeZone = timeZone,
        ) { accountId, streamKey, senderEmail, category ->
            resolveDeliveryModeOverride(
                accountId = accountId,
                streamKey = streamKey,
                senderEmail = senderEmail,
                category = category,
                ruleIndex = streamRuleIndex,
            )
        }

    private inline fun decideNotificationInternal(
        message: NewMessage,
        settings: UserSettings,
        streamState: StreamNotificationState?,
        nowMs: Long,
        currentHour: Int,
        sdkInt: Int,
        timeZone: TimeZone,
        resolveMode: (accountId: String, streamKey: String?, senderEmail: String?, category: Category) -> DeliveryMode?,
    ): NotificationDecision {
        val canonicalKey = canonicalStreamKey(message)
        val streamKey = canonicalKey.orEmpty()

        // 1. Master toggle, silenced account, and allowed category check.
        if (!shouldNotifyAccount(
                accountId = message.email.accountId,
                category = message.category,
                settings = settings,
                bypassSignals = message.bypassSignals,
            )
        ) {
            return NotificationDecision.SuppressSilent(streamKey = streamKey, reason = "filtered")
        }

        val quietNow = isSilentNow(settings, currentHour)

        // 1b. Blocked sender guard: never alert or bypass for blocked senders, even via urgent escape hatch.
        val senderEmail = senderEmailFor(message.email)
        val matchedRuleMode =
            resolveMode(
                message.email.accountId,
                canonicalKey,
                senderEmail,
                message.category,
            )
        if (matchedRuleMode == DeliveryMode.BLOCK) {
            return NotificationDecision.SuppressSilent(
                streamKey = streamKey,
                reason = "sender_blocked",
            )
        }

        // 1c. Muted thread guard: suppress alerts silently for replies on muted threads
        // that did not trigger direct-address unmute during inbox sync.
        if (message.isMuted) {
            return NotificationDecision.SuppressSilent(
                streamKey = streamKey,
                reason = "thread_muted",
            )
        }

        // 2. Urgent safety escape hatch: bypass burst coalescing, digest queuing, and stream mute.
        val urgentDecision =
            evaluateUrgentEscapeHatch(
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

        // 3. Per-stream delivery mode override from unified `stream_rule`.
        // Only default to BURST_COALESCED when the message is genuinely automated or a mailing list;
        // normal/human emails default to INSTANT, while explicit SILENT_IN_INBOX/SCHEDULED_DIGEST
        // overrides take precedence over generic HUMAN_PRIMARY.
        val isAutomatedStream = message.signals.hasAnyAutomatedSignal() || !message.listId.isNullOrBlank()
        val isHumanPrimary = message.category == Category.PRIMARY && !isAutomatedStream
        val rawEffectiveMode =
            matchedRuleMode
                ?: if (isAutomatedStream) DeliveryMode.BURST_COALESCED else DeliveryMode.INSTANT
        val effectiveMode =
            if (rawEffectiveMode == DeliveryMode.SCHEDULED_DIGEST && !settings.notificationDigestEnabled) {
                if (isAutomatedStream) DeliveryMode.BURST_COALESCED else DeliveryMode.INSTANT
            } else {
                rawEffectiveMode
            }
        when (effectiveMode) {
            DeliveryMode.BLOCK -> {
                return NotificationDecision.SuppressSilent(
                    streamKey = streamKey,
                    reason = "sender_blocked",
                )
            }

            DeliveryMode.SILENT_IN_INBOX -> {
                return NotificationDecision.SuppressSilent(
                    streamKey = streamKey,
                    reason = "stream_silent",
                )
            }

            DeliveryMode.SCHEDULED_DIGEST -> {
                return NotificationDecision.EnqueueDigest(
                    streamKey = streamKey,
                    scheduledForMs =
                        nextDigestTriggerMillis(
                            settings = settings,
                            nowMs = nowMs,
                            timeZone = timeZone,
                        ),
                )
            }

            DeliveryMode.INSTANT -> {
                return NotificationDecision.ImmediateAlert(
                    streamKey = streamKey,
                    silent = quietNow,
                    urgentReason = if (isHumanPrimary) UrgentReason.HUMAN_PRIMARY else null,
                )
            }

            DeliveryMode.BURST_COALESCED -> {
                if (isHumanPrimary) {
                    return NotificationDecision.ImmediateAlert(
                        streamKey = streamKey,
                        silent = quietNow,
                        urgentReason = UrgentReason.HUMAN_PRIMARY,
                    )
                }
                // Fall through to sliding burst window evaluation.
            }
        }

        // 4. Sliding burst window check across arrivals.
        val windowMs = settings.notificationBurstWindowMinutes.coerceIn(1, 120) * 60_000L
        val summaryKey = streamKey.ifEmpty { senderEmailFor(message.email) ?: message.email.threadId }
        val summaryId =
            streamState?.summaryNotificationId?.takeIf { it > 0 }
                ?: streamSummaryNotificationId(message.email.accountId, summaryKey)

        val withinActiveWindow =
            streamState != null &&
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
        val bypass = message.bypassSignals
        val email = message.email
        val preview = email.preview.orEmpty()

        // Persisted bypass signals take first priority while preserving Live Update promotion
        // when extractors find a valid code or future event time.
        if (bypass.otpCode) {
            val extractedOtp =
                VerificationCodeExtractor.extract(
                    subject = email.subject,
                    text = preview,
                )
            return if (extractedOtp != null &&
                LiveUpdatePolicy.shouldPromoteOtp(settings, extractedOtp.code, sdkInt)
            ) {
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

        if (bypass.securityAlert) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.SECURITY_ALERT,
            )
        }

        if (bypass.hasCalendar) {
            val extractedSchedule =
                ScheduleExtractor.extract(
                    subject = email.subject,
                    text = preview,
                    nowMillis = nowMs,
                )
            return if (extractedSchedule != null &&
                extractedSchedule.eventTimeMillis > nowMs &&
                LiveUpdatePolicy.shouldPromoteSchedule(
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
                    urgentReason = UrgentReason.CALENDAR_INVITE,
                )
            }
        }

        if (bypass.userRepliedOrStarred) {
            return NotificationDecision.ImmediateAlert(
                streamKey = streamKey,
                silent = quietNow,
                urgentReason = UrgentReason.STARRED_OR_REPLIED,
            )
        }

        val extractedOtp =
            VerificationCodeExtractor.extract(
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

        val extractedPickup =
            PickupCodeExtractor.extract(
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

        val extractedSchedule =
            ScheduleExtractor.extract(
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

        return null
    }

    /**
     * Deterministic notification ID keyed by `(accountId, streamKey)` for coalesced summaries.
     */
    fun streamSummaryNotificationId(
        accountId: String,
        streamKey: String,
    ): Int = notificationIdForStream("$accountId\u0000$streamKey")

    /**
     * Deterministic per-account notification ID for scheduled digest summaries.
     */
    fun digestNotificationId(accountId: String): Int = notificationIdForStream("digest\u0000$accountId")

    /**
     * Advances [timestampMs] to the end of the active quiet-hours window (`quietHoursEndHour:00`)
     * in [timeZone] when [timestampMs] falls inside quiet hours; otherwise returns [timestampMs]
     * unchanged.
     */
    fun advancePastQuietHours(
        timestampMs: Long,
        settings: UserSettings,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        if (!settings.notificationQuietHoursEnabled) return timestampMs
        val zdt = Instant.ofEpochMilli(timestampMs).atZone(timeZone.toZoneId())
        val hour = zdt.hour
        if (!isSilentNow(settings, hour)) return timestampMs

        val startHour = settings.quietHoursStartHour.coerceIn(0, 23)
        val endHour = settings.quietHoursEndHour.coerceIn(0, 23)
        val targetDate =
            if (startHour > endHour && hour >= startHour) {
                zdt.plusDays(1)
            } else {
                zdt
            }
        return targetDate
            .withHour(endHour)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
            .toInstant()
            .toEpochMilli()
    }

    /**
     * Computes the next scheduled digest trigger timestamp strictly after [nowMs],
     * shifting any trigger inside active quiet hours to `quietHoursEndHour:00` in [timeZone].
     */
    fun nextDigestTriggerMillis(
        settings: UserSettings,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val zoneId = timeZone.toZoneId()
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val digestHour = settings.notificationDigestHour.coerceIn(0, 23)
        val digestMinute = settings.notificationDigestMinute.coerceIn(0, 59)
        for (dayOffset in -1L..1L) {
            val candidateMs =
                nowZdt
                    .plusDays(dayOffset)
                    .withHour(digestHour)
                    .withMinute(digestMinute)
                    .withSecond(0)
                    .withNano(0)
                    .toInstant()
                    .toEpochMilli()
            val adjustedMs = advancePastQuietHours(candidateMs, settings, timeZone)
            if (adjustedMs > nowMs) {
                return adjustedMs
            }
        }
        val fallbackMs =
            nowZdt
                .plusDays(2L)
                .withHour(digestHour)
                .withMinute(digestMinute)
                .withSecond(0)
                .withNano(0)
                .toInstant()
                .toEpochMilli()
        return advancePastQuietHours(fallbackMs, settings, timeZone)
    }

    /**
     * Returns true if [hour] (0..23) falls inside the half-open interval [[startHour], [endHour]).
     * Supports overnight spans such as 22..7 (22, 23, 0, 1, 2, 3, 4, 5, 6).
     * When [startHour] == [endHour], quiet hours is treated as empty and returns false.
     */
    fun isWithinQuietHours(
        hour: Int,
        startHour: Int,
        endHour: Int,
    ): Boolean {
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

    fun isSilentNow(
        settings: UserSettings,
        currentHour: Int,
    ): Boolean =
        settings.notificationQuietHoursEnabled &&
            isWithinQuietHours(currentHour, settings.quietHoursStartHour, settings.quietHoursEndHour)

    fun shouldNotifyAccount(
        accountId: String,
        category: Category,
        settings: UserSettings,
        bypassSignals: BypassSignals = BypassSignals(),
    ): Boolean {
        if (!settings.notificationsEnabled) return false
        if (accountId in settings.silencedAccountIds) return false
        if (bypassSignals.any()) return true
        return category in settings.notificationCategories
    }

    /**
     * Returns the canonical Rust-derived `StreamKey` provided over FFI, if present.
     */
    fun canonicalStreamKey(email: EmailSummary): String? = email.streamKey?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Returns the canonical Rust-derived `StreamKey` provided over FFI, if present.
     */
    fun canonicalStreamKey(message: NewMessage): String? = message.streamKey?.trim()?.takeIf { it.isNotEmpty() } ?: canonicalStreamKey(message.email)

    fun senderEmailFor(email: EmailSummary): String? =
        email.from
            .firstOrNull()
            ?.email
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }

    fun senderDomainFor(senderEmail: String?): String? =
        senderEmail
            ?.trim()
            ?.lowercase()
            ?.substringAfterLast('@', "")
            ?.takeIf { it.isNotEmpty() }

    fun categoryScopeValue(category: Category): String =
        when (category) {
            Category.PRIMARY -> "primary"
            Category.TRANSACTIONS -> "transactions"
            Category.UPDATES -> "updates"
            Category.PROMOTIONS -> "promotions"
        }

    private fun hasActiveSenderBlock(
        accountId: String,
        normalizedSender: String?,
        rules: List<StreamRule>,
    ): Boolean {
        if (normalizedSender == null) return false
        val normalizedAccountId = accountId.trim().takeIf { it.isNotEmpty() }
        return rules.any { rule ->
            if (rule.scopeKind != StreamScopeKind.SENDER || rule.deliveryMode != DeliveryMode.BLOCK) {
                return@any false
            }
            if (rule.scopeValue.trim().lowercase() != normalizedSender) {
                return@any false
            }
            val ruleAccountId = rule.accountId?.trim()?.takeIf { it.isNotEmpty() }
            ruleAccountId == null || (normalizedAccountId != null && ruleAccountId == normalizedAccountId)
        }
    }

    /**
     * Resolves an explicit [DeliveryMode] override from [rules] using block-first precedence:
     * 0. Active `sender` [DeliveryMode.BLOCK] rule (global or scoped to [accountId]) always wins
     *    over any cadence rule so blocking a sender silences notifications reliably.
     * 1. `stream` (canonical Rust stream key)
     * 2. `sender` (exact sender email)
     * 3. `domain` (sender domain)
     * 4. `category` (email category)
     *
     * At each non-block precedence tier, a rule scoped to [accountId] takes precedence over a
     * global all-accounts rule (`accountId == null`). Rules scoped to other accounts are ignored.
     * Returns `null` when no rule matches.
     */
    fun resolveDeliveryModeOverride(
        accountId: String,
        streamKey: String?,
        senderEmail: String?,
        category: Category,
        rules: List<StreamRule>,
    ): DeliveryMode? {
        val normalizedSender = senderEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedDomain = senderDomainFor(normalizedSender)
        val normalizedCategory = categoryScopeValue(category)

        if (hasActiveSenderBlock(accountId, normalizedSender, rules)) {
            return DeliveryMode.BLOCK
        }
        rules.resolveEffectiveRule(accountId, StreamScopeKind.STREAM, streamKey)?.let { return it.deliveryMode }
        rules.resolveEffectiveRule(accountId, StreamScopeKind.SENDER, normalizedSender)?.let { return it.deliveryMode }
        rules.resolveEffectiveRule(accountId, StreamScopeKind.DOMAIN, normalizedDomain)?.let { return it.deliveryMode }
        return rules.resolveEffectiveRule(accountId, StreamScopeKind.CATEGORY, normalizedCategory)?.deliveryMode
    }

    /**
     * Indexed O(1) counterpart of [resolveDeliveryModeOverride] backed by a pre-built [StreamRuleIndex].
     */
    fun resolveDeliveryModeOverride(
        accountId: String,
        streamKey: String?,
        senderEmail: String?,
        category: Category,
        ruleIndex: StreamRuleIndex,
    ): DeliveryMode? {
        val normalizedSender = senderEmail?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val normalizedDomain = senderDomainFor(normalizedSender)
        val normalizedCategory = categoryScopeValue(category)

        if (ruleIndex.hasActiveSenderBlock(accountId, normalizedSender)) {
            return DeliveryMode.BLOCK
        }
        ruleIndex.resolveEffectiveRule(accountId, StreamScopeKind.STREAM, streamKey)?.let { return it.deliveryMode }
        ruleIndex.resolveEffectiveRule(accountId, StreamScopeKind.SENDER, normalizedSender)?.let { return it.deliveryMode }
        ruleIndex.resolveEffectiveRule(accountId, StreamScopeKind.DOMAIN, normalizedDomain)?.let { return it.deliveryMode }
        return ruleIndex.resolveEffectiveRule(accountId, StreamScopeKind.CATEGORY, normalizedCategory)?.deliveryMode
    }

    fun redactedTitle(appName: String = "PureMail"): String = appName

    fun redactedText(count: Int = 1): String =
        when {
            count <= 1 -> "New email"
            else -> "$count new emails"
        }

    fun groupKeyForAccount(
        accountId: String,
        groupByAccount: Boolean,
    ): String = if (groupByAccount) "$ACCOUNT_GROUP_PREFIX$accountId" else NotificationHelper.GROUP_NEW_MAIL

    fun isMailNotificationGroup(groupKey: String?): Boolean =
        groupKey != null &&
            (groupKey.startsWith(NotificationHelper.GROUP_NEW_MAIL) || groupKey.startsWith(ACCOUNT_GROUP_PREFIX))

    fun notificationIdForEmail(emailId: String): Int = allocateInBand(emailId, EMAIL_ID_RANGE)

    fun notificationIdForStream(streamId: String): Int = allocateInBand(streamId, STREAM_DIGEST_ID_RANGE)

    fun notificationIdForReminder(threadId: String): Int = allocateInBand(threadId, REMINDER_ID_RANGE)

    fun pendingIntentRequestCode(
        notificationId: Int,
        actionSlot: Int,
    ): Int = (notificationId shl 3) or (actionSlot and 0x7)

    fun formatHour(hour: Int): String {
        val normalized = hour.coerceIn(0, 23)
        return "%02d:00".format(normalized)
    }

    fun formatTime(
        hour: Int,
        minute: Int,
    ): String {
        val normalizedHour = hour.coerceIn(0, 23)
        val normalizedMinute = minute.coerceIn(0, 59)
        return "%02d:%02d".format(normalizedHour, normalizedMinute)
    }
}
