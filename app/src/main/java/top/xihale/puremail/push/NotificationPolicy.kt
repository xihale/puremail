package top.xihale.puremail.push

import top.xihale.puremail.core.BurstStreamSummary
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.UserSettings

/**
 * Pure-JVM notification filtering, quiet-hours, grouping, and lock-screen redaction helpers.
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

    fun streamKeyFor(message: NewMessage): String? =
        message.streamKey ?: message.email.streamKey

    fun listIdFor(message: NewMessage): String? =
        message.listId ?: message.email.listId

    fun matchingActiveBurst(
        message: NewMessage,
        activeBursts: List<BurstStreamSummary>,
    ): BurstStreamSummary? {
        if (message.category == Category.PRIMARY) return null
        val key = streamKeyFor(message) ?: return null
        return activeBursts.firstOrNull { burst ->
            burst.accountId == message.email.accountId &&
                burst.mailboxId == message.mailboxId &&
                burst.streamKey == key
        }
    }
}
