package top.xihale.puremail.feature.inbox

import top.xihale.puremail.core.Address
import top.xihale.puremail.data.TimeFormatPreference
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private class LocaleDateFormatters(locale: Locale) {
    val time24h: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", locale)
    val time12h: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", locale)
    val monthDay: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", locale)
    val monthDayYear: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", locale)
    val full24h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy · HH:mm", locale)
    val full12h: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy · h:mm a", locale)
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
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val date = zoned.toLocalDate()
    val formatters = formattersForDefaultLocale()

    val use24h = when (timeFormat) {
        TimeFormatPreference.H24 -> true
        TimeFormatPreference.H12 -> false
        TimeFormatPreference.SYSTEM -> is24HourSystem
    }

    return when {
        date == today -> zoned.format(if (use24h) formatters.time24h else formatters.time12h)
        date == today.minusDays(1) -> yesterdayLabel
        date.year == today.year -> zoned.format(formatters.monthDay)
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
    val use24h = when (timeFormat) {
        TimeFormatPreference.H24 -> true
        TimeFormatPreference.H12 -> false
        TimeFormatPreference.SYSTEM -> is24HourSystem
    }
    return zoned.format(if (use24h) formatters.full24h else formatters.full12h)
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

internal fun primarySenderLabel(
    addresses: List<Address>,
    unknownLabel: String = "Unknown",
): String {
    val first = addresses.firstOrNull() ?: return unknownLabel
    return first.name?.takeIf { it.isNotBlank() } ?: first.email.ifBlank { unknownLabel }
}

internal fun primarySenderEmail(addresses: List<Address>): String =
    addresses.firstOrNull()?.email.orEmpty()
