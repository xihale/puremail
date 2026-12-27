package top.xihale.puremail.util

import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting
import top.xihale.puremail.data.TimeFormatPreference
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal fun resolveUse24HourClock(
    timeFormat: TimeFormatPreference,
    is24HourSystem: Boolean,
): Boolean =
    when (timeFormat) {
        TimeFormatPreference.H24 -> true
        TimeFormatPreference.H12 -> false
        TimeFormatPreference.SYSTEM -> is24HourSystem
    }

/**
 * Shared skeleton-based date and time formatter backed by Android ICU's
 * [DateFormat.getBestDateTimePattern].
 *
 * Resolved [DateTimeFormatter] instances are cached per [Locale] and automatically
 * follow [Locale.getDefault] changes (for example, per-app language switches via
 * [PureMailLocaleManager]). Under host JVM unit tests where `DateFormat.getBestDateTimePattern`
 * returns `null` or blank, a deterministic locale-aware fallback pattern resolver is used.
 */
internal object LocalizedDateFormatters {
    private const val MAX_CACHED_LOCALES = 16

    internal enum class Slot(
        val skeleton: String,
    ) {
        TIME_24H("Hm"),
        TIME_12H("hm"),
        MONTH_DAY("MMMd"),
        MONTH_DAY_YEAR("yMMMd"),
        WEEKDAY_MONTH_DAY("EMMMd"),
        WEEKDAY_MONTH_DAY_YEAR("yEMMMd"),
        WEEKDAY_TIME_24H("EHm"),
        WEEKDAY_TIME_12H("Ehm"),
        MONTH_DAY_TIME_24H("MMMdHm"),
        MONTH_DAY_TIME_12H("MMMdhm"),
    }

    private class LocaleFormatterSet(
        locale: Locale,
    ) {
        val time24h: DateTimeFormatter = buildFormatter(locale, Slot.TIME_24H)
        val time12h: DateTimeFormatter = buildFormatter(locale, Slot.TIME_12H)
        val monthDay: DateTimeFormatter = buildFormatter(locale, Slot.MONTH_DAY)
        val monthDayYear: DateTimeFormatter = buildFormatter(locale, Slot.MONTH_DAY_YEAR)
        val weekdayMonthDay: DateTimeFormatter = buildFormatter(locale, Slot.WEEKDAY_MONTH_DAY)
        val weekdayMonthDayYear: DateTimeFormatter = buildFormatter(locale, Slot.WEEKDAY_MONTH_DAY_YEAR)
        val weekdayTime24h: DateTimeFormatter = buildFormatter(locale, Slot.WEEKDAY_TIME_24H)
        val weekdayTime12h: DateTimeFormatter = buildFormatter(locale, Slot.WEEKDAY_TIME_12H)
        val monthDayTime24h: DateTimeFormatter = buildFormatter(locale, Slot.MONTH_DAY_TIME_24H)
        val monthDayTime12h: DateTimeFormatter = buildFormatter(locale, Slot.MONTH_DAY_TIME_12H)
    }

    private val cache = ConcurrentHashMap<Locale, LocaleFormatterSet>()

    private fun formattersFor(locale: Locale): LocaleFormatterSet {
        cache[locale]?.let { return it }
        if (cache.size >= MAX_CACHED_LOCALES) {
            cache.clear()
        }
        return cache.computeIfAbsent(locale) { LocaleFormatterSet(it) }
    }

    internal fun resolvePattern(
        locale: Locale,
        slot: Slot,
    ): String {
        val icuPattern =
            try {
                DateFormat.getBestDateTimePattern(locale, slot.skeleton)
            } catch (_: RuntimeException) {
                null
            } catch (_: LinkageError) {
                null
            }
        return icuPattern?.takeIf { it.isNotBlank() } ?: fallbackPattern(locale, slot)
    }

    internal fun fallbackPattern(
        locale: Locale,
        slot: Slot,
    ): String =
        if (locale.language == Locale.CHINESE.language) {
            when (slot) {
                Slot.TIME_24H -> "HH:mm"
                Slot.TIME_12H -> "ah:mm"
                Slot.MONTH_DAY -> "M月d日"
                Slot.MONTH_DAY_YEAR -> "yyyy年M月d日"
                Slot.WEEKDAY_MONTH_DAY -> "M月d日 EEE"
                Slot.WEEKDAY_MONTH_DAY_YEAR -> "yyyy年M月d日 EEE"
                Slot.WEEKDAY_TIME_24H -> "EEE HH:mm"
                Slot.WEEKDAY_TIME_12H -> "EEE ah:mm"
                Slot.MONTH_DAY_TIME_24H -> "M月d日 HH:mm"
                Slot.MONTH_DAY_TIME_12H -> "M月d日 ah:mm"
            }
        } else {
            when (slot) {
                Slot.TIME_24H -> "HH:mm"
                Slot.TIME_12H -> "h:mm a"
                Slot.MONTH_DAY -> "MMM d"
                Slot.MONTH_DAY_YEAR -> "MMM d, yyyy"
                Slot.WEEKDAY_MONTH_DAY -> "EEE, MMM d"
                Slot.WEEKDAY_MONTH_DAY_YEAR -> "EEE, MMM d, yyyy"
                Slot.WEEKDAY_TIME_24H -> "EEE, HH:mm"
                Slot.WEEKDAY_TIME_12H -> "EEE, h:mm a"
                Slot.MONTH_DAY_TIME_24H -> "MMM d, HH:mm"
                Slot.MONTH_DAY_TIME_12H -> "MMM d, h:mm a"
            }
        }

    private fun buildFormatter(
        locale: Locale,
        slot: Slot,
    ): DateTimeFormatter {
        val pattern = resolvePattern(locale, slot)
        return try {
            DateTimeFormatter.ofPattern(pattern, locale)
        } catch (_: IllegalArgumentException) {
            DateTimeFormatter.ofPattern(fallbackPattern(locale, slot), locale)
        }
    }

    fun formatTime(
        temporal: TemporalAccessor,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        return (if (use24h) set.time24h else set.time12h).format(temporal)
    }

    fun formatMonthDay(
        temporal: TemporalAccessor,
        locale: Locale = Locale.getDefault(),
    ): String = formattersFor(locale).monthDay.format(temporal)

    fun formatMonthDayYear(
        temporal: TemporalAccessor,
        locale: Locale = Locale.getDefault(),
    ): String = formattersFor(locale).monthDayYear.format(temporal)

    fun formatWeekdayMonthDay(
        temporal: TemporalAccessor,
        locale: Locale = Locale.getDefault(),
    ): String = formattersFor(locale).weekdayMonthDay.format(temporal)

    fun formatWeekdayMonthDayYear(
        temporal: TemporalAccessor,
        locale: Locale = Locale.getDefault(),
    ): String = formattersFor(locale).weekdayMonthDayYear.format(temporal)

    fun formatWeekdayTime(
        temporal: TemporalAccessor,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        return (if (use24h) set.weekdayTime24h else set.weekdayTime12h).format(temporal)
    }

    fun formatMonthDayTime(
        temporal: TemporalAccessor,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        return (if (use24h) set.monthDayTime24h else set.monthDayTime12h).format(temporal)
    }

    fun formatFullDateTime(
        temporal: TemporalAccessor,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        val dateText = set.weekdayMonthDayYear.format(temporal)
        val timeText = (if (use24h) set.time24h else set.time12h).format(temporal)
        return "$dateText · $timeText"
    }

    fun formatMonthDayYearTime(
        temporal: TemporalAccessor,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        val dateText = set.monthDayYear.format(temporal)
        val timeText = (if (use24h) set.time24h else set.time12h).format(temporal)
        return "$dateText · $timeText"
    }

    fun formatCalendarAllDayRange(
        startDate: LocalDate,
        endDateExclusive: LocalDate?,
        locale: Locale = Locale.getDefault(),
    ): String {
        val dateFmt = formattersFor(locale).weekdayMonthDay
        val startStr = startDate.format(dateFmt)
        if (endDateExclusive != null && endDateExclusive.isAfter(startDate.plusDays(1))) {
            // DTEND for all-day events is exclusive per RFC 5545
            val inclusiveEnd = endDateExclusive.minusDays(1)
            return "$startStr – ${inclusiveEnd.format(dateFmt)}"
        }
        return startStr
    }

    fun formatCalendarTimedRange(
        startZdt: ZonedDateTime,
        endZdt: ZonedDateTime?,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val set = formattersFor(locale)
        val dateFmt = set.weekdayMonthDay
        val timeFmt = if (use24h) set.time24h else set.time12h
        val startStr = "${startZdt.format(dateFmt)} · ${startZdt.format(timeFmt)}"
        if (endZdt == null) return startStr
        return if (endZdt.toLocalDate() == startZdt.toLocalDate()) {
            "$startStr – ${endZdt.format(timeFmt)}"
        } else {
            "$startStr – ${endZdt.format(dateFmt)} · ${endZdt.format(timeFmt)}"
        }
    }

    @VisibleForTesting
    internal fun clearCacheForTesting() {
        cache.clear()
    }
}
