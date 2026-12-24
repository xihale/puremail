package top.xihale.puremail.feature.inbox

import top.xihale.puremail.core.Address
import top.xihale.puremail.data.TimeFormatPreference
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private class LocaleDateFormatters(
    locale: Locale,
) {
    val time24h: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", locale)
    val time12h: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", locale)
    val monthDay: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", locale)
    val monthDayYear: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", locale)
    val full24h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy · HH:mm", locale)
    val full12h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy · h:mm a", locale)
    val weekday24h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, HH:mm", locale)
    val weekday12h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, h:mm a", locale)
    val monthDay24h: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", locale)
    val monthDay12h: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, h:mm a", locale)
}

@Volatile
private var cachedLocale: Locale? = null

@Volatile
private var cachedFormatters: LocaleDateFormatters? = null

private fun formattersForDefaultLocale(): LocaleDateFormatters {
    val locale = Locale.getDefault()
    val existing = cachedFormatters
    if (existing != null && cachedLocale == locale) {
        return existing
    }
    return LocaleDateFormatters(locale).also {
        cachedLocale = locale
        cachedFormatters = it
    }
}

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

internal fun formatThreadTimestamp(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
    yesterdayLabel: String = "Yesterday",
): String {
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochMilli(epochMillis.toLong())
    val zoned = instant.atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val date = zoned.toLocalDate()
    val formatters = formattersForDefaultLocale()

    val use24h =
        when (timeFormat) {
            TimeFormatPreference.H24 -> true
            TimeFormatPreference.H12 -> false
            TimeFormatPreference.SYSTEM -> is24HourSystem
        }

    return when {
        date == bounds.today -> zoned.format(if (use24h) formatters.time24h else formatters.time12h)
        date == bounds.yesterday -> yesterdayLabel
        date.year == bounds.today.year -> zoned.format(formatters.monthDay)
        else -> zoned.format(formatters.monthDayYear)
    }
}

internal fun formatFullDateTime(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
): String {
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone)
    val formatters = formattersForDefaultLocale()
    val use24h =
        when (timeFormat) {
            TimeFormatPreference.H24 -> true
            TimeFormatPreference.H12 -> false
            TimeFormatPreference.SYSTEM -> is24HourSystem
        }
    return zoned.format(if (use24h) formatters.full24h else formatters.full12h)
}

internal fun formatTimeWindow(
    windowStartMillis: Double,
    windowEndMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
    yesterdayLabel: String = "Yesterday",
): String {
    val zone = ZoneId.systemDefault()
    val startZoned = Instant.ofEpochMilli(windowStartMillis.toLong()).atZone(zone)
    val endZoned = Instant.ofEpochMilli(windowEndMillis.toLong()).atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val formatters = formattersForDefaultLocale()
    val use24h =
        when (timeFormat) {
            TimeFormatPreference.H24 -> true
            TimeFormatPreference.H12 -> false
            TimeFormatPreference.SYSTEM -> is24HourSystem
        }
    val timeFormatter = if (use24h) formatters.time24h else formatters.time12h
    val startTime = startZoned.format(timeFormatter)
    val endTime = endZoned.format(timeFormatter)
    val rangeText = if (startTime == endTime) endTime else "$startTime - $endTime"
    val endDate = endZoned.toLocalDate()
    return when {
        endDate == bounds.today -> rangeText
        endDate == bounds.yesterday -> "$yesterdayLabel · $rangeText"
        endDate.year == bounds.today.year -> "${endZoned.format(formatters.monthDay)} · $rangeText"
        else -> "${endZoned.format(formatters.monthDayYear)} · $rangeText"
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
    is24HourSystem: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
    todayLabel: String = "Today",
    tomorrowLabel: String = "Tomorrow",
): String {
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone)
    val bounds = resolveTodayBounds(nowMillis, zone)
    val date = zoned.toLocalDate()
    val formatters = formattersForDefaultLocale()
    val use24h =
        when (timeFormat) {
            TimeFormatPreference.H24 -> true
            TimeFormatPreference.H12 -> false
            TimeFormatPreference.SYSTEM -> is24HourSystem
        }
    val timeText = zoned.format(if (use24h) formatters.time24h else formatters.time12h)
    val tomorrow = bounds.today.plusDays(1)
    val weekEnd = bounds.today.plusDays(6)
    return when {
        !date.isAfter(bounds.today) -> "$todayLabel, $timeText"
        date == tomorrow -> "$tomorrowLabel, $timeText"
        !date.isAfter(weekEnd) -> zoned.format(if (use24h) formatters.weekday24h else formatters.weekday12h)
        else -> zoned.format(if (use24h) formatters.monthDay24h else formatters.monthDay12h)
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
