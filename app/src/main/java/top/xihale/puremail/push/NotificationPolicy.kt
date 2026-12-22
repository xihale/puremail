package top.xihale.puremail.push

import top.xihale.puremail.core.BurstStreamSummary
import top.xihale.puremail.core.BypassSignals
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.UserSettings

/**
 * Pure-JVM notification filtering, quiet-hours, grouping, ID band allocation,
 * PendingIntent request-code generation, and lock-screen redaction helpers.
 */
object NotificationPolicy {

    /** Disjoint notification ID bands by category. */
    val SYSTEM_SERVICE_ID_RANGE: IntRange = 1_000..1_999
    val GLOBAL_SUMMARY_ID_RANGE: IntRange = 2_000..3_999
    val LIVE_UPDATE_ID_RANGE: IntRange = 4_000..4_999
    val ACCOUNT_SUMMARY_ID_RANGE: IntRange = 5_000..9_999
    val EMAIL_ID_RANGE: IntRange = 100_000..199_999
    val STREAM_DIGEST_ID_RANGE: IntRange = 200_000..299_999
    val REMINDER_ID_RANGE: IntRange = 300_000..399_999

    /** Named PendingIntent action slots (3-bit values 0..7). */
    const val ACTION_SLOT_OPEN: Int = 0
    const val ACTION_SLOT_MARK_READ: Int = 1
    const val ACTION_SLOT_ARCHIVE: Int = 2
    const val ACTION_SLOT_INLINE_REPLY: Int = 3
    const val ACTION_SLOT_COPY_CODE: Int = 4

    const val ACCOUNT_GROUP_PREFIX: String = "puremail_acc_"

    private fun allocateInBand(key: String, range: IntRange): Int {
        val bandSize = range.last - range.first + 1
        return range.first + ((key.hashCode() and 0x7FFFFFFF) % bandSize)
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
        bypassSignals: BypassSignals = BypassSignals(),
    ): Boolean {
        if (!settings.notificationsEnabled) return false
        if (accountId in settings.silencedAccountIds) return false
        if (bypassSignals.any()) return true
        return category in settings.notificationCategories
    }

    fun redactedTitle(appName: String = "PureMail"): String = appName

    fun redactedText(count: Int = 1): String = when {
        count <= 1 -> "New email"
        else -> "$count new emails"
    }

    fun groupKeyForAccount(accountId: String, groupByAccount: Boolean): String =
        if (groupByAccount) "$ACCOUNT_GROUP_PREFIX$accountId" else NotificationHelper.GROUP_NEW_MAIL

    fun isMailNotificationGroup(groupKey: String?): Boolean =
        groupKey != null &&
            (groupKey.startsWith(NotificationHelper.GROUP_NEW_MAIL) || groupKey.startsWith(ACCOUNT_GROUP_PREFIX))

    fun summaryNotificationIdForAccount(accountId: String, groupByAccount: Boolean): Int =
        if (groupByAccount) {
            allocateInBand(accountId, ACCOUNT_SUMMARY_ID_RANGE)
        } else {
            NotificationHelper.SUMMARY_NOTIFICATION_ID
        }

    fun notificationIdForEmail(emailId: String): Int =
        allocateInBand(emailId, EMAIL_ID_RANGE)

    fun notificationIdForStream(streamId: String): Int =
        allocateInBand(streamId, STREAM_DIGEST_ID_RANGE)

    fun notificationIdForReminder(threadId: String): Int =
        allocateInBand(threadId, REMINDER_ID_RANGE)

    fun pendingIntentRequestCode(notificationId: Int, actionSlot: Int): Int =
        (notificationId shl 3) or (actionSlot and 0x7)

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
