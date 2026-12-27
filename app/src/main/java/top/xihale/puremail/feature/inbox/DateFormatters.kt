package top.xihale.puremail.feature.inbox

import top.xihale.puremail.core.Address
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.util.LocalizedDateFormatters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private class CachedDayBounds(
    val zone: ZoneId,
    val startMillis: Long,
    val endMillis: Long,
    val today: LocalDate,
    val yesterday: LocalDate,
)

@Volatile
private var cachedDayBounds: CachedDayBounds? = null

private fun resolveTodayBounds(
    nowMillis: Long,
    zone: ZoneId,
): CachedDayBounds {
    val existing = cachedDayBounds
    if (existing != null &&
        existing.zone == zone &&
        nowMillis >= existing.startMillis &&
        nowMillis < existing.endMillis
    ) {
        return existing
    }
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val startMillis = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val endMillis =
        today
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()
    return CachedDayBounds(
        zone = zone,
        startMillis = startMillis,
        endMillis = endMillis,
        today = today,
        yesterday = today.minusDays(1),
    ).also { cachedDayBounds = it }
}

internal fun resolveUse24HourClock(
    timeFormat: TimeFormatPreference,
    is24HourSystem: Boolean,
): Boolean =
    top.xihale.puremail.util
        .resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)

internal fun formatThreadTimestamp(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
    nowMillis: Long = System.currentTimeMillis(),
    yesterdayLabel: String = "Yesterday",
    locale: Locale = Locale.getDefault(),
): String {
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochMilli(epochMillis.toLong())
    val zoned = instant.atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val date = zoned.toLocalDate()

    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)

    return when {
        date == bounds.today -> LocalizedDateFormatters.formatTime(zoned, use24h = use24h, locale = locale)
        date == bounds.yesterday -> yesterdayLabel
        date.year == bounds.today.year -> LocalizedDateFormatters.formatMonthDay(zoned, locale = locale)
        else -> LocalizedDateFormatters.formatMonthDayYear(zoned, locale = locale)
    }
}

internal fun formatFullDateTime(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
    locale: Locale = Locale.getDefault(),
): String {
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone)
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    return LocalizedDateFormatters.formatFullDateTime(zoned, use24h = use24h, locale = locale)
}

internal fun formatTimeWindow(
    windowStartMillis: Double,
    windowEndMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
    nowMillis: Long = System.currentTimeMillis(),
    yesterdayLabel: String = "Yesterday",
    locale: Locale = Locale.getDefault(),
): String {
    val zone = ZoneId.systemDefault()
    val startZoned = Instant.ofEpochMilli(windowStartMillis.toLong()).atZone(zone)
    val endZoned = Instant.ofEpochMilli(windowEndMillis.toLong()).atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val startTime = LocalizedDateFormatters.formatTime(startZoned, use24h = use24h, locale = locale)
    val endTime = LocalizedDateFormatters.formatTime(endZoned, use24h = use24h, locale = locale)
    val rangeText = if (startTime == endTime) endTime else "$startTime - $endTime"
    val endDate = endZoned.toLocalDate()
    return when {
        endDate == bounds.today -> rangeText
        endDate == bounds.yesterday -> "$yesterdayLabel · $rangeText"
        endDate.year == bounds.today.year -> "${LocalizedDateFormatters.formatMonthDay(endZoned, locale = locale)} · $rangeText"
        else -> "${LocalizedDateFormatters.formatMonthDayYear(endZoned, locale = locale)} · $rangeText"
    }
}

internal fun formatFileSize(bytes: Double): String {
    if (bytes < 1024.0) return "${bytes.toLong()} B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.getDefault(), "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.getDefault(), "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.getDefault(), "%.2f GB", gb)
}

internal enum class SnoozeWakeBucket {
    LATER_TODAY,
    TOMORROW,
    THIS_WEEK,
    LATER,
}

internal fun snoozeWakeBucket(
    epochMillis: Double,
    nowMillis: Long = System.currentTimeMillis(),
): SnoozeWakeBucket {
    val zone = ZoneId.systemDefault()
    val bounds = resolveTodayBounds(nowMillis, zone)
    val date = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone).toLocalDate()
    val tomorrow = bounds.today.plusDays(1)
    val weekEnd = bounds.today.plusDays(6)
    return when {
        !date.isAfter(bounds.today) -> SnoozeWakeBucket.LATER_TODAY
        date == tomorrow -> SnoozeWakeBucket.TOMORROW
        !date.isAfter(weekEnd) -> SnoozeWakeBucket.THIS_WEEK
        else -> SnoozeWakeBucket.LATER
    }
}

internal fun formatSnoozeWakeTime(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
    nowMillis: Long = System.currentTimeMillis(),
    todayLabel: String = "Today",
    tomorrowLabel: String = "Tomorrow",
    locale: Locale = Locale.getDefault(),
): String {
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val date = zoned.toLocalDate()
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val timeText = LocalizedDateFormatters.formatTime(zoned, use24h = use24h, locale = locale)
    val relativeSeparator = if (locale.language == Locale.CHINESE.language) " " else ", "
    val tomorrow = bounds.today.plusDays(1)
    val weekEnd = bounds.today.plusDays(6)
    return when {
        !date.isAfter(bounds.today) -> "$todayLabel$relativeSeparator$timeText"
        date == tomorrow -> "$tomorrowLabel$relativeSeparator$timeText"
        !date.isAfter(weekEnd) -> LocalizedDateFormatters.formatWeekdayTime(zoned, use24h = use24h, locale = locale)
        else -> LocalizedDateFormatters.formatMonthDayTime(zoned, use24h = use24h, locale = locale)
    }
}

internal fun primarySenderLabel(
    addresses: List<Address>,
    unknownLabel: String = "Unknown",
): String {
    val first = addresses.firstOrNull() ?: return unknownLabel
    return first.name?.takeIf { it.isNotBlank() } ?: first.email.ifBlank { unknownLabel }
}

internal fun primarySenderEmail(addresses: List<Address>): String = addresses.firstOrNull()?.email.orEmpty()
