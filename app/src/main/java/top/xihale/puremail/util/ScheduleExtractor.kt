package top.xihale.puremail.util

import java.util.Calendar
import java.util.TimeZone

/**
 * Result of extracting a near-term flight/train/meeting countdown from an email notification.
 */
data class ExtractedScheduleEvent(
    val label: String,
    val eventTimeMillis: Long,
)

/**
 * Pure-JVM extractor for upcoming flight, high-speed train, and meeting timestamps
 * within the next 24 hours, suitable for Android 16+ chronometer countdown Live Updates.
 */
object ScheduleExtractor {
    private const val MAX_SCAN_CHARS = 1200
    const val MAX_LOOKAHEAD_MS: Long = 24 * 60 * 60_000L
    const val MIN_LOOKAHEAD_MS: Long = 60_000L

    private val FLIGHT_CODE_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""\b([A-Z]{2}\d{3,4})\b""")
    }

    private val TRAIN_CODE_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""\b([GCDZTK]\d{1,4})\b""")
    }

    private val KEYWORD_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(
            pattern = """航班|登机|起飞|高铁|动车|车次|发车|会议|日程|预约|flight|boarding|departure|train|meeting|appointment""",
            option = RegexOption.IGNORE_CASE,
        )
    }

    // Matches: 2026-12-20 14:30, 2026/12/20 14:30, 2026年12月20日 14:30
    private val FULL_DATE_TIME_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""((?:19|20)\d{2})[-/年](\d{1,2})[-/月](\d{1,2})日?\s*(?:[T\s]+)?(\d{1,2}):(\d{2})""")
    }

    // Matches: 12月20日 14:30, 12-20 14:30
    private val MONTH_DAY_TIME_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(\d{1,2})[-/月](\d{1,2})日?\s+(\d{1,2}):(\d{2})""")
    }

    // Matches standalone HH:mm (only when strong keyword like 发车/起飞/登机/meeting is present)
    private val TIME_ONLY_REGEX by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")
    }

    private fun mightContainScheduleKeyword(raw: String): Boolean =
        raw.contains("航班") ||
            raw.contains("登机") ||
            raw.contains("起飞") ||
            raw.contains("高铁") ||
            raw.contains("动车") ||
            raw.contains("车次") ||
            raw.contains("发车") ||
            raw.contains("会议") ||
            raw.contains("日程") ||
            raw.contains("预约") ||
            raw.contains("flight", ignoreCase = true) ||
            raw.contains("boarding", ignoreCase = true) ||
            raw.contains("train", ignoreCase = true) ||
            raw.contains("meeting", ignoreCase = true) ||
            raw.contains("departure", ignoreCase = true)

    fun extract(
        subject: String? = null,
        text: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): ExtractedScheduleEvent? {
        val combined =
            buildString {
                if (!subject.isNullOrBlank()) append(subject.trim()).append('\n')
                if (!text.isNullOrBlank()) append(text.trim())
            }.take(MAX_SCAN_CHARS)

        if (combined.isBlank() || !mightContainScheduleKeyword(combined)) return null
        if (!KEYWORD_REGEX.containsMatchIn(combined)) return null

        val eventMillis = parseUpcomingTimeMillis(combined, nowMillis, timeZone) ?: return null
        val label =
            TRAIN_CODE_REGEX.find(combined)?.groupValues?.getOrNull(1)
                ?: FLIGHT_CODE_REGEX.find(combined)?.groupValues?.getOrNull(1)
                ?: KEYWORD_REGEX.find(combined)?.value
                ?: return null

        return ExtractedScheduleEvent(
            label = label,
            eventTimeMillis = eventMillis,
        )
    }

    private fun parseUpcomingTimeMillis(
        text: String,
        nowMillis: Long,
        timeZone: TimeZone,
    ): Long? {
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }

        FULL_DATE_TIME_REGEX.find(text)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return@let
            val month = (m.groupValues[2].toIntOrNull() ?: return@let) - 1
            val day = m.groupValues[3].toIntOrNull() ?: return@let
            val hour = m.groupValues[4].toIntOrNull() ?: return@let
            val minute = m.groupValues[5].toIntOrNull() ?: return@let
            return buildCandidateMillis(year, month, day, hour, minute, timeZone, nowMillis)
        }

        MONTH_DAY_TIME_REGEX.find(text)?.let { m ->
            val month = (m.groupValues[1].toIntOrNull() ?: return@let) - 1
            val day = m.groupValues[2].toIntOrNull() ?: return@let
            val hour = m.groupValues[3].toIntOrNull() ?: return@let
            val minute = m.groupValues[4].toIntOrNull() ?: return@let
            return buildCandidateMillis(
                year = nowCal.get(Calendar.YEAR),
                month = month,
                day = day,
                hour = hour,
                minute = minute,
                timeZone = timeZone,
                nowMillis = nowMillis,
            )
        }

        TIME_ONLY_REGEX.find(text)?.let { m ->
            val hour = m.groupValues[1].toIntOrNull() ?: return@let
            val minute = m.groupValues[2].toIntOrNull() ?: return@let
            if (hour !in 0..23 || minute !in 0..59) return@let
            val today =
                buildCandidateMillis(
                    year = nowCal.get(Calendar.YEAR),
                    month = nowCal.get(Calendar.MONTH),
                    day = nowCal.get(Calendar.DAY_OF_MONTH),
                    hour = hour,
                    minute = minute,
                    timeZone = timeZone,
                    nowMillis = nowMillis,
                )
            if (today != null) return today
        }

        return null
    }

    private fun buildCandidateMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        timeZone: TimeZone,
        nowMillis: Long,
    ): Long? {
        if (month !in 0..11 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
        val cal =
            Calendar.getInstance(timeZone).apply {
                isLenient = false
                clear()
                set(year, month, day, hour, minute, 0)
            }
        val ts = runCatching { cal.timeInMillis }.getOrNull() ?: return null
        val delta = ts - nowMillis
        return ts.takeIf { delta in MIN_LOOKAHEAD_MS..MAX_LOOKAHEAD_MS }
    }
}
