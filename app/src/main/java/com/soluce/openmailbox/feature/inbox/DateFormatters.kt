package com.soluce.openmailbox.feature.inbox

import com.soluce.openmailbox.core.Address
import com.soluce.openmailbox.data.TimeFormatPreference
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun formatThreadTimestamp(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
): String {
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochMilli(epochMillis.toLong())
    val zoned = instant.atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val date = zoned.toLocalDate()

    val use24h = when (timeFormat) {
        TimeFormatPreference.H24 -> true
        TimeFormatPreference.H12 -> false
        TimeFormatPreference.SYSTEM -> is24HourSystem
    }

    return when {
        date == today -> {
            val pattern = if (use24h) "HH:mm" else "h:mm a"
            zoned.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
        }
        date == today.minusDays(1) -> "Yesterday"
        date.year == today.year -> zoned.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))
        else -> zoned.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()))
    }
}

internal fun formatFullDateTime(
    epochMillis: Double,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
): String {
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zone)
    val use24h = when (timeFormat) {
        TimeFormatPreference.H24 -> true
        TimeFormatPreference.H12 -> false
        TimeFormatPreference.SYSTEM -> is24HourSystem
    }
    val pattern = if (use24h) "EEE, MMM d, yyyy · HH:mm" else "EEE, MMM d, yyyy · h:mm a"
    return zoned.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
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

internal fun primarySenderLabel(addresses: List<Address>): String {
    val first = addresses.firstOrNull() ?: return "Unknown"
    return first.name?.takeIf { it.isNotBlank() } ?: first.email.ifBlank { "Unknown" }
}

internal fun primarySenderEmail(addresses: List<Address>): String =
    addresses.firstOrNull()?.email.orEmpty()
