package top.xihale.puremail.push

import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.UserSettings

/**
 * Pure-JVM notification filtering, stream delivery cadence resolution, quiet-hours,
 * grouping, and lock-screen redaction helpers.
 */
object NotificationPolicy {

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

    /**
     * Derives a vendor-agnostic normalized stream identifier from generic RFC signals:
     * 1. Explicit RFC `List-Id` header (when available)
     * 2. Generic `originalSender` header
     * 3. First `From` sender address
     */
    fun streamKeyFor(email: EmailSummary, listId: String? = null): String? {
        val normalizedListId = listId
            ?.trim()
            ?.removePrefix("<")
            ?.removeSuffix(">")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        if (normalizedListId != null) {
            return "list:$normalizedListId"
        }
        val normalizedOriginal = email.originalSender
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        if (normalizedOriginal != null) {
            return "stream:$normalizedOriginal"
        }
        val sender = senderEmailFor(email) ?: return null
        return "stream:$sender"
    }

    fun senderEmailFor(email: EmailSummary): String? =
        email.from.firstOrNull()?.email?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    fun senderDomainFor(senderEmail: String?): String? =
        senderEmail
            ?.trim()
            ?.lowercase()
            ?.substringAfterLast('@', "")
            ?.takeIf { it.isNotEmpty() }

    fun categoryScopeValue(category: Category): String = when (category) {
        Category.PRIMARY -> "primary"
        Category.TRANSACTIONS -> "transactions"
        Category.UPDATES -> "updates"
        Category.PROMOTIONS -> "promotions"
    }

    /**
     * Resolves the effective [DeliveryMode] in strict precedence order:
     * 1. `stream` (stream key)
     * 2. `sender` (exact sender email)
     * 3. `domain` (sender domain)
     * 4. `category` (email category)
     * 5. default [DeliveryMode.BURST_COALESCED]
     *
     * At each precedence tier, a rule scoped to [accountId] takes precedence over a global
     * all-accounts rule (`accountId == null`). Rules scoped to other accounts are ignored.
     */
    fun resolveDeliveryMode(
        accountId: String,
        streamKey: String?,
        senderEmail: String?,
        category: Category,
        rules: List<StreamRule>,
    ): DeliveryMode {
        val normalizedStream = streamKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedSender = senderEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedDomain = senderDomainFor(normalizedSender)
        val normalizedCategory = categoryScopeValue(category)

        fun findMatch(kind: StreamScopeKind, value: String): DeliveryMode? {
            var globalMatch: DeliveryMode? = null
            for (rule in rules) {
                if (rule.scopeKind != kind || rule.scopeValue.trim().lowercase() != value) continue
                when (rule.accountId) {
                    accountId -> return rule.deliveryMode
                    null -> globalMatch = rule.deliveryMode
                    else -> Unit
                }
            }
            return globalMatch
        }

        if (normalizedStream != null) {
            findMatch(StreamScopeKind.STREAM, normalizedStream)?.let { return it }
        }
        if (normalizedSender != null) {
            findMatch(StreamScopeKind.SENDER, normalizedSender)?.let { return it }
        }
        if (normalizedDomain != null) {
            findMatch(StreamScopeKind.DOMAIN, normalizedDomain)?.let { return it }
        }
        findMatch(StreamScopeKind.CATEGORY, normalizedCategory)?.let { return it }
        return DeliveryMode.BURST_COALESCED
    }

    fun resolveDeliveryMode(
        message: NewMessage,
        rules: List<StreamRule>,
        listId: String? = null,
    ): DeliveryMode = resolveDeliveryMode(
        accountId = message.email.accountId,
        streamKey = streamKeyFor(message.email, listId),
        senderEmail = senderEmailFor(message.email),
        category = message.category,
        rules = rules,
    )

    fun shouldNotifyImmediately(mode: DeliveryMode): Boolean = when (mode) {
        DeliveryMode.INSTANT,
        DeliveryMode.BURST_COALESCED,
        -> true
        DeliveryMode.SCHEDULED_DIGEST,
        DeliveryMode.SILENT_IN_INBOX,
        -> false
    }

    fun shouldNotifyMessage(
        message: NewMessage,
        settings: UserSettings,
        rules: List<StreamRule> = emptyList(),
        listId: String? = null,
    ): Boolean {
        if (!shouldNotifyAccount(message.email.accountId, message.category, settings)) return false
        val mode = resolveDeliveryMode(message, rules, listId)
        return shouldNotifyImmediately(mode)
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
