package top.xihale.puremail.feature.inbox

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.data.TimeFormatPreference
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class DateFormattersTest {
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `formatThreadTimestamp respects system 12h and 24h clocks and explicit overrides`() {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val messageTime = ZonedDateTime.of(2026, 6, 18, 15, 5, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val epochMillis = messageTime.toInstant().toEpochMilli().toDouble()

        assertEquals(
            "3:05 PM",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "15:05",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "3:05 PM",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "15:05",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                nowMillis = nowMillis,
            ),
        )
    }

    @Test
    fun `formatFullDateTime respects system 12h and 24h clocks`() {
        val zone = ZoneId.systemDefault()
        val messageTime = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)
        val epochMillis = messageTime.toInstant().toEpochMilli().toDouble()

        assertEquals(
            "Thu, Jun 18, 2026 · 9:00 PM",
            formatFullDateTime(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
            ),
        )
        assertEquals(
            "Thu, Jun 18, 2026 · 21:00",
            formatFullDateTime(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = true,
            ),
        )
    }

    @Test
    fun `formatTimeWindow respects system 12h and 24h clocks`() {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val start = ZonedDateTime.of(2026, 6, 18, 13, 15, 0, 0, zone)
        val end = ZonedDateTime.of(2026, 6, 18, 16, 45, 0, 0, zone)

        assertEquals(
            "1:15 PM - 4:45 PM",
            formatTimeWindow(
                windowStartMillis = start.toInstant().toEpochMilli().toDouble(),
                windowEndMillis = end.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                nowMillis = now.toInstant().toEpochMilli(),
            ),
        )
        assertEquals(
            "13:15 - 16:45",
            formatTimeWindow(
                windowStartMillis = start.toInstant().toEpochMilli().toDouble(),
                windowEndMillis = end.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = true,
                nowMillis = now.toInstant().toEpochMilli(),
            ),
        )
    }

    @Test
    fun `formatSnoozeWakeTime respects system 12h and 24h clocks across buckets`() {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val evening = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)
        val tomorrow = ZonedDateTime.of(2026, 6, 19, 9, 0, 0, 0, zone)
        val nextWeek = ZonedDateTime.of(2026, 6, 22, 9, 0, 0, 0, zone)

        assertEquals(
            "Today, 9:00 PM",
            formatSnoozeWakeTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "Tomorrow, 9:00 AM",
            formatSnoozeWakeTime(
                epochMillis = tomorrow.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "Mon, 9:00 AM",
            formatSnoozeWakeTime(
                epochMillis = nextWeek.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                nowMillis = nowMillis,
            ),
        )
        assertEquals(
            "Today, 21:00",
            formatSnoozeWakeTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )
    }
}
