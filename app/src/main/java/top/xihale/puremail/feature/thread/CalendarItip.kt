package top.xihale.puremail.feature.thread

import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.runtime.Immutable
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.util.LocalizedDateFormatters
import top.xihale.puremail.util.resolveUse24HourClock
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class ParsedCalendarEvent(
    val summary: String,
    val uid: String? = null,
    val startLabel: String? = null,
    val startTimeMillis: Long? = null,
    val endTimeMillis: Long? = null,
    val isAllDay: Boolean = false,
    val dtStartLine: String? = null,
    val dtEndLine: String? = null,
    val durationRaw: String? = null,
    val sequence: Int? = null,
    val recurrenceIdLine: String? = null,
    val location: String? = null,
    val description: String? = null,
    val organizerEmail: String? = null,
    val organizerName: String? = null,
    val organizerLine: String? = null,
) {
    /**
     * Backward-compatible alias for the organizer email address.
     */
    val organizer: String?
        get() = organizerEmail

    /**
     * Display label for the organizer row in [CalendarInviteCard].
     */
    val organizerDisplay: String?
        get() {
            val email = organizerEmail?.takeIf { it.isNotBlank() }
            val name = organizerName?.takeIf { it.isNotBlank() }
            return when {
                name != null && email != null && !name.equals(email, ignoreCase = true) -> "$name ($email)"
                email != null -> email
                name != null -> name
                else -> null
            }
        }

    /**
     * RFC 5546 iTIP REPLY requires both `UID` and `ORGANIZER`.
     */
    val canReply: Boolean
        get() = !uid.isNullOrBlank() && !organizerEmail.isNullOrBlank()
}

private val VALID_PARTSTATS = setOf("ACCEPTED", "TENTATIVE", "DECLINED")

private val ICS_UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
private val ICS_LOCAL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
private val ICS_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

private data class ParsedIcsProperty(
    val name: String,
    val params: Map<String, String>,
    val value: String,
    val rawLine: String,
)

private data class ParsedIcsDateTime(
    val zonedDateTime: ZonedDateTime?,
    val localDate: LocalDate?,
    val isAllDay: Boolean,
    val epochMillis: Long?,
    val fallbackText: String,
)

internal fun parseCalendarEvent(
    ics: String,
    defaultSummary: String = "Calendar Invitation",
    displayZone: ZoneId = ZoneId.systemDefault(),
    displayLocale: Locale = Locale.getDefault(),
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
): ParsedCalendarEvent {
    val unfoldedLines = unfoldIcsLines(ics)
    val hasVEvent = unfoldedLines.any { it.trim().equals("BEGIN:VEVENT", ignoreCase = true) }

    var inVEvent = false
    var inVAlarm = false
    var parsedFirstVEvent = false

    var summary: String? = null
    var uid: String? = null
    var dtStartProp: ParsedIcsProperty? = null
    var dtEndProp: ParsedIcsProperty? = null
    var durationRaw: String? = null
    var sequence: Int? = null
    var recurrenceIdLine: String? = null
    var location: String? = null
    var description: String? = null
    var organizerEmail: String? = null
    var organizerName: String? = null
    var organizerLine: String? = null

    for (line in unfoldedLines) {
        if (line.isBlank()) continue
        val upper = line.trim().uppercase(Locale.ROOT)
        when (upper) {
            "BEGIN:VEVENT" -> {
                if (!parsedFirstVEvent) {
                    inVEvent = true
                }
                continue
            }

            "END:VEVENT" -> {
                if (inVEvent) {
                    inVEvent = false
                    parsedFirstVEvent = true
                }
                continue
            }

            "BEGIN:VALARM" -> {
                if (inVEvent) inVAlarm = true
                continue
            }

            "END:VALARM" -> {
                if (inVAlarm) inVAlarm = false
                continue
            }
        }

        if (hasVEvent && (!inVEvent || inVAlarm)) continue

        val prop = parseIcsProperty(line) ?: continue
        when (prop.name) {
            "SUMMARY" -> {
                if (summary == null) {
                    summary = unescapeIcsText(prop.value).trim().ifBlank { null }
                }
            }

            "UID" -> {
                if (uid == null) {
                    uid = prop.value.trim().ifBlank { null }
                }
            }

            "DTSTART" -> {
                if (dtStartProp == null) {
                    dtStartProp = prop
                }
            }

            "DTEND" -> {
                if (dtEndProp == null) {
                    dtEndProp = prop
                }
            }

            "DURATION" -> {
                if (durationRaw == null) {
                    durationRaw = prop.value.trim().ifBlank { null }
                }
            }

            "SEQUENCE" -> {
                if (sequence == null) {
                    sequence = prop.value.trim().toIntOrNull()
                }
            }

            "RECURRENCE-ID" -> {
                if (recurrenceIdLine == null) {
                    recurrenceIdLine = prop.rawLine.trim().ifBlank { null }
                }
            }

            "LOCATION" -> {
                if (location == null) {
                    location = unescapeIcsText(prop.value).trim().ifBlank { null }
                }
            }

            "DESCRIPTION" -> {
                if (description == null) {
                    description = unescapeIcsText(prop.value).trim().ifBlank { null }
                }
            }

            "ORGANIZER" -> {
                if (organizerEmail == null) {
                    val parsedEmail = stripMailto(prop.value).trim().ifBlank { null }
                    val parsedCn = prop.params["CN"]?.let { unescapeIcsText(it).trim() }?.ifBlank { null }
                    organizerEmail = parsedEmail
                    organizerName = parsedCn
                    organizerLine = prop.rawLine.trim().ifBlank { null }
                }
            }
        }
    }

    val startParsed = dtStartProp?.let { parseIcsDateTime(it, displayZone) }
    val endParsedFromDtEnd = dtEndProp?.let { parseIcsDateTime(it, displayZone) }
    val endParsed =
        endParsedFromDtEnd ?: if (startParsed != null && !durationRaw.isNullOrBlank()) {
            applyIcsDuration(startParsed, durationRaw)
        } else {
            null
        }

    val startLabel =
        formatDateRangeLabel(
            start = startParsed,
            end = endParsed,
            displayZone = displayZone,
            locale = displayLocale,
            timeFormat = timeFormat,
            is24HourSystem = is24HourSystem,
        )

    return ParsedCalendarEvent(
        summary = summary ?: defaultSummary,
        uid = uid,
        startLabel = startLabel,
        startTimeMillis = startParsed?.epochMillis,
        endTimeMillis = endParsed?.epochMillis,
        isAllDay = startParsed?.isAllDay == true,
        dtStartLine = dtStartProp?.rawLine?.trim(),
        dtEndLine = dtEndProp?.rawLine?.trim(),
        durationRaw = durationRaw,
        sequence = sequence,
        recurrenceIdLine = recurrenceIdLine,
        location = location,
        description = description,
        organizerEmail = organizerEmail,
        organizerName = organizerName,
        organizerLine = organizerLine,
    )
}

/**
 * Generates an RFC 5546 iTIP `METHOD:REPLY` VCALENDAR payload suitable for `text/calendar; method=REPLY`.
 * Returns `null` if required fields (`UID`, `ORGANIZER`, `attendeeEmail`, or valid `PARTSTAT`) are missing.
 */
internal fun buildItipReply(
    event: ParsedCalendarEvent,
    partstat: String,
    attendeeEmail: String,
    attendeeName: String? = null,
    dtStamp: Instant = Instant.now(),
): String? {
    val normalizedPartstat = partstat.trim().uppercase(Locale.ROOT)
    if (normalizedPartstat !in VALID_PARTSTATS) return null
    val uid = event.uid?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val organizerEmail = event.organizerEmail?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val cleanAttendeeEmail = stripMailto(attendeeEmail).trim().takeIf { it.isNotBlank() } ?: return null

    val dtStampFormatted = ICS_UTC_FORMATTER.format(dtStamp.atOffset(ZoneOffset.UTC))
    val organizerProp =
        event.organizerLine?.takeIf {
            it.startsWith("ORGANIZER", ignoreCase = true) && it.contains(':')
        } ?: buildAddressProperty(
            propertyName = "ORGANIZER",
            displayName = event.organizerName,
            email = organizerEmail,
            extraParams = emptyList(),
        )
    val attendeeProp =
        buildAddressProperty(
            propertyName = "ATTENDEE",
            displayName = attendeeName,
            email = cleanAttendeeEmail,
            extraParams = listOf("PARTSTAT=$normalizedPartstat"),
        )

    val lines =
        buildList {
            add("BEGIN:VCALENDAR")
            add("PRODID:-//PureMail//PureMail Android//EN")
            add("VERSION:2.0")
            add("CALSCALE:GREGORIAN")
            add("METHOD:REPLY")
            add("BEGIN:VEVENT")
            add("UID:$uid")
            add("DTSTAMP:$dtStampFormatted")
            add("SEQUENCE:${event.sequence ?: 0}")
            event.recurrenceIdLine?.takeIf { it.isNotBlank() }?.let { add(it) }
            event.dtStartLine?.takeIf { it.isNotBlank() }?.let { add(it) }
            event.dtEndLine?.takeIf { it.isNotBlank() }?.let { add(it) }
            add("SUMMARY:${escapeIcsText(event.summary)}")
            add(organizerProp)
            add(attendeeProp)
            add("END:VEVENT")
            add("END:VCALENDAR")
        }

    return lines.joinToString(separator = "\r\n", postfix = "\r\n")
}

internal fun buildItipReplySubject(
    summary: String,
    partstat: String,
): String {
    val prefix =
        when (partstat.trim().uppercase(Locale.ROOT)) {
            "ACCEPTED" -> "Accepted"
            "TENTATIVE" -> "Tentative"
            else -> "Declined"
        }
    return "$prefix: $summary"
}

internal fun buildItipReplyBodyText(
    event: ParsedCalendarEvent,
    partstat: String,
    attendeeLabel: String,
): String {
    val verb =
        when (partstat.trim().uppercase(Locale.ROOT)) {
            "ACCEPTED" -> "accepted"
            "TENTATIVE" -> "tentatively accepted"
            else -> "declined"
        }
    return buildString {
        append("$attendeeLabel has $verb the invitation: ${event.summary}")
        if (!event.startLabel.isNullOrBlank()) {
            append("\nWhen: ${event.startLabel}")
        }
        if (!event.location.isNullOrBlank()) {
            append("\nWhere: ${event.location}")
        }
    }
}

/**
 * Builds an Android system calendar insert [Intent] (`Intent.ACTION_INSERT` + `CalendarContract.Events.CONTENT_URI`)
 * prefilled with the parsed event metadata. Does not require `WRITE_CALENDAR` runtime permissions.
 */
internal fun createCalendarInsertIntent(event: ParsedCalendarEvent): Intent =
    Intent(Intent.ACTION_INSERT).apply {
        data = CalendarContract.Events.CONTENT_URI
        putExtra(CalendarContract.Events.TITLE, event.summary)
        if (event.startTimeMillis != null) {
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.startTimeMillis)
        }
        if (event.endTimeMillis != null) {
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endTimeMillis)
        }
        if (event.isAllDay) {
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        }
        if (!event.location.isNullOrBlank()) {
            putExtra(CalendarContract.Events.EVENT_LOCATION, event.location)
        }
        if (!event.description.isNullOrBlank()) {
            putExtra(CalendarContract.Events.DESCRIPTION, event.description)
        }
        event.organizerEmail?.takeIf { it.isNotBlank() }?.let {
            putExtra(Intent.EXTRA_EMAIL, it)
        }
    }

private fun unfoldIcsLines(ics: String): List<String> {
    val normalized = ics.replace("\r\n", "\n").replace("\r", "\n")
    val result = mutableListOf<String>()
    for (raw in normalized.split('\n')) {
        if ((raw.startsWith(' ') || raw.startsWith('\t')) && result.isNotEmpty()) {
            result[result.lastIndex] = result.last() + raw.drop(1)
        } else {
            result.add(raw)
        }
    }
    return result
}

private fun parseIcsProperty(line: String): ParsedIcsProperty? {
    val colonIdx = indexOfUnquoted(line, ':')
    if (colonIdx <= 0) return null
    val head = line.substring(0, colonIdx)
    val value = line.substring(colonIdx + 1)

    val parts = splitUnquoted(head, ';')
    val name =
        parts
            .firstOrNull()
            ?.trim()
            ?.uppercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() } ?: return null
    val params = linkedMapOf<String, String>()
    for (i in 1 until parts.size) {
        val part = parts[i]
        val eqIdx = part.indexOf('=')
        if (eqIdx > 0) {
            val key = part.substring(0, eqIdx).trim().uppercase(Locale.ROOT)
            val rawVal = part.substring(eqIdx + 1).trim()
            val unquoted =
                if (rawVal.length >= 2 && rawVal.startsWith('"') && rawVal.endsWith('"')) {
                    rawVal.substring(1, rawVal.length - 1)
                } else {
                    rawVal
                }
            params[key] = unquoted
        }
    }
    return ParsedIcsProperty(name = name, params = params, value = value, rawLine = line)
}

private fun indexOfUnquoted(
    text: String,
    target: Char,
): Int {
    var inQuotes = false
    for (i in text.indices) {
        val c = text[i]
        if (c == '"') {
            inQuotes = !inQuotes
        } else if (c == target && !inQuotes) {
            return i
        }
    }
    return -1
}

private fun splitUnquoted(
    text: String,
    delimiter: Char,
): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes = false
    for (c in text) {
        if (c == '"') {
            inQuotes = !inQuotes
            current.append(c)
        } else if (c == delimiter && !inQuotes) {
            result.add(current.toString())
            current.clear()
        } else {
            current.append(c)
        }
    }
    result.add(current.toString())
    return result
}

private fun stripMailto(raw: String): String = raw.trim().replaceFirst(Regex("^mailto:", RegexOption.IGNORE_CASE), "")

private fun unescapeIcsText(raw: String): String {
    if (!raw.contains('\\')) return raw
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c == '\\' && i + 1 < raw.length) {
            when (val next = raw[i + 1]) {
                'n', 'N' -> sb.append('\n')
                '\\' -> sb.append('\\')
                ',' -> sb.append(',')
                ';' -> sb.append(';')
                else -> sb.append(next)
            }
            i += 2
        } else {
            sb.append(c)
            i += 1
        }
    }
    return sb.toString()
}

private fun escapeIcsText(raw: String): String =
    buildString(raw.length) {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        for (c in normalized) {
            when (c) {
                '\\' -> append("\\\\")
                ';' -> append("\\;")
                ',' -> append("\\,")
                '\n' -> append("\\n")
                else -> append(c)
            }
        }
    }

private fun buildAddressProperty(
    propertyName: String,
    displayName: String?,
    email: String,
    extraParams: List<String>,
): String {
    val params =
        buildList {
            val cleanName =
                displayName
                    ?.replace("\r", "")
                    ?.replace("\n", " ")
                    ?.replace("\"", "")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            if (cleanName != null) {
                add("CN=\"$cleanName\"")
            }
            addAll(extraParams)
        }
    return if (params.isEmpty()) {
        "$propertyName:mailto:$email"
    } else {
        "$propertyName;${params.joinToString(";")}:mailto:$email"
    }
}

private fun parseIcsDateTime(
    prop: ParsedIcsProperty,
    defaultZone: ZoneId,
): ParsedIcsDateTime? {
    val cleaned = prop.value.trim()
    if (cleaned.isBlank()) return null

    val isDateValue =
        prop.params["VALUE"].equals("DATE", ignoreCase = true) ||
            (cleaned.length == 8 && cleaned.all(Char::isDigit))

    if (isDateValue) {
        return runCatching {
            val date = LocalDate.parse(cleaned.take(8), ICS_DATE_FORMATTER)
            val millis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            ParsedIcsDateTime(
                zonedDateTime = null,
                localDate = date,
                isAllDay = true,
                epochMillis = millis,
                fallbackText = cleaned,
            )
        }.getOrElse {
            ParsedIcsDateTime(
                zonedDateTime = null,
                localDate = null,
                isAllDay = true,
                epochMillis = null,
                fallbackText = cleaned,
            )
        }
    }

    return runCatching {
        val zdt =
            when {
                cleaned.endsWith("Z", ignoreCase = true) && cleaned.length >= 16 -> {
                    LocalDateTime.parse(cleaned.take(15), ICS_LOCAL_FORMATTER).atZone(ZoneOffset.UTC)
                }

                cleaned.contains('T') && cleaned.length >= 15 -> {
                    val zone =
                        prop.params["TZID"]?.let { tzid ->
                            try {
                                ZoneId.of(tzid)
                            } catch (_: DateTimeException) {
                                defaultZone
                            }
                        } ?: defaultZone
                    LocalDateTime.parse(cleaned.take(15), ICS_LOCAL_FORMATTER).atZone(zone)
                }

                else -> {
                    return ParsedIcsDateTime(
                        zonedDateTime = null,
                        localDate = null,
                        isAllDay = false,
                        epochMillis = null,
                        fallbackText = cleaned,
                    )
                }
            }
        ParsedIcsDateTime(
            zonedDateTime = zdt,
            localDate = zdt.toLocalDate(),
            isAllDay = false,
            epochMillis = zdt.toInstant().toEpochMilli(),
            fallbackText = cleaned,
        )
    }.getOrElse {
        ParsedIcsDateTime(
            zonedDateTime = null,
            localDate = null,
            isAllDay = false,
            epochMillis = null,
            fallbackText = cleaned,
        )
    }
}

private val ICS_DURATION_REGEX =
    Regex(
        """^([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$""",
        RegexOption.IGNORE_CASE,
    )

private fun applyIcsDuration(
    start: ParsedIcsDateTime,
    durationRaw: String,
): ParsedIcsDateTime? {
    val match = ICS_DURATION_REGEX.matchEntire(durationRaw.trim()) ?: return null
    val sign = if (match.groupValues[1] == "-") -1L else 1L
    val weeks = match.groupValues[2].toLongOrNull() ?: 0L
    val days = match.groupValues[3].toLongOrNull() ?: 0L
    val hours = match.groupValues[4].toLongOrNull() ?: 0L
    val minutes = match.groupValues[5].toLongOrNull() ?: 0L
    val seconds = match.groupValues[6].toLongOrNull() ?: 0L
    if (weeks == 0L && days == 0L && hours == 0L && minutes == 0L && seconds == 0L) return null

    if (start.isAllDay && start.localDate != null) {
        val totalDays = (weeks * 7L + days) * sign
        val endDate = start.localDate.plusDays(totalDays)
        return ParsedIcsDateTime(
            zonedDateTime = null,
            localDate = endDate,
            isAllDay = true,
            epochMillis = endDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            fallbackText = "",
        )
    }

    val startZdt = start.zonedDateTime ?: return null
    val endZdt =
        startZdt
            .plusWeeks(weeks * sign)
            .plusDays(days * sign)
            .plusHours(hours * sign)
            .plusMinutes(minutes * sign)
            .plusSeconds(seconds * sign)
    return ParsedIcsDateTime(
        zonedDateTime = endZdt,
        localDate = endZdt.toLocalDate(),
        isAllDay = false,
        epochMillis = endZdt.toInstant().toEpochMilli(),
        fallbackText = "",
    )
}

private fun formatDateRangeLabel(
    start: ParsedIcsDateTime?,
    end: ParsedIcsDateTime?,
    displayZone: ZoneId,
    locale: Locale,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
): String? {
    if (start == null) return null

    if (start.isAllDay) {
        val startDate = start.localDate ?: return start.fallbackText
        return LocalizedDateFormatters.formatCalendarAllDayRange(
            startDate = startDate,
            endDateExclusive = end?.localDate,
            locale = locale,
        )
    }

    val startZdt = start.zonedDateTime?.withZoneSameInstant(displayZone) ?: return start.fallbackText
    val endZdt = end?.zonedDateTime?.withZoneSameInstant(displayZone)
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    return LocalizedDateFormatters.formatCalendarTimedRange(
        startZdt = startZdt,
        endZdt = endZdt,
        use24h = use24h,
        locale = locale,
    )
}
