package top.xihale.puremail.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.compose.formatScheduledSendTimestamp
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.formatSnoozeWakeTime
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.inbox.formatTimeWindow
import top.xihale.puremail.feature.remind.buildRemindPresets
import top.xihale.puremail.feature.settings.formatBackupExportTimestamp
import top.xihale.puremail.feature.thread.parseCalendarEvent
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale

class LocalizedDateFormattersTest {
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        LocalizedDateFormatters.clearCacheForTesting()
    }

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
        LocalizedDateFormatters.clearCacheForTesting()
    }

    @Test
    fun `chinese fallback formats all five feature modules in natural chinese order without english commas`() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 10, 25, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()

        // 1. Inbox: same year, previous year, full date-time, time window, snooze wake time
        val earlierThisYear = ZonedDateTime.of(2026, 5, 4, 15, 5, 0, 0, zone)
        val previousYear = ZonedDateTime.of(2025, 11, 9, 9, 30, 0, 0, zone)
        val evening = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)
        val nextWeek = ZonedDateTime.of(2026, 6, 22, 9, 0, 0, 0, zone)
        val laterMonth = ZonedDateTime.of(2026, 7, 10, 14, 30, 0, 0, zone)

        val monthDay =
            formatThreadTimestamp(
                epochMillis = earlierThisYear.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertEquals("5月4日", monthDay)
        assertFalse(monthDay.contains(","))

        val monthDayYear =
            formatThreadTimestamp(
                epochMillis = previousYear.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertEquals("2025年11月9日", monthDayYear)
        assertFalse(monthDayYear.contains(","))

        val full24 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        assertTrue("Expected Chinese year/month/day in '$full24'", full24.startsWith("2026年6月18日"))
        assertTrue("Expected 24h time in '$full24'", full24.endsWith("· 21:00"))
        assertFalse("Expected no English comma in '$full24'", full24.contains(","))

        val full12 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )
        assertTrue("Expected Chinese year/month/day in '$full12'", full12.startsWith("2026年6月18日"))
        assertTrue("Expected 12h time with 9:00 in '$full12'", full12.contains("9:00"))
        assertFalse("Expected no English comma in '$full12'", full12.contains(","))

        val windowSameYear =
            formatTimeWindow(
                windowStartMillis = earlierThisYear.toInstant().toEpochMilli().toDouble(),
                windowEndMillis =
                    earlierThisYear
                        .plusHours(1)
                        .toInstant()
                        .toEpochMilli()
                        .toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertEquals("5月4日 · 15:05 - 16:05", windowSameYear)

        val snoozeToday =
            formatSnoozeWakeTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
                todayLabel = "今天",
                tomorrowLabel = "明天",
            )
        assertEquals("今天 21:00", snoozeToday)
        assertFalse(snoozeToday.contains(","))

        val snoozeWeekday =
            formatSnoozeWakeTime(
                epochMillis = nextWeek.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected 09:00 in '$snoozeWeekday'", snoozeWeekday.endsWith("09:00"))
        assertFalse("Expected no English comma in '$snoozeWeekday'", snoozeWeekday.contains(","))

        val snoozeLater =
            formatSnoozeWakeTime(
                epochMillis = laterMonth.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertEquals("7月10日 14:30", snoozeLater)
        assertFalse(snoozeLater.contains(","))

        // 2. Calendar invite range (timed 24h, timed 12h, all-day)
        val timedIcs =
            """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:zh-sync@puremail.app
            DTSTART:20261015T140000Z
            DTEND:20261015T150000Z
            SUMMARY:产品评审
            ORGANIZER:mailto:maya@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()
        val cal24 =
            parseCalendarEvent(
                ics = timedIcs,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.SIMPLIFIED_CHINESE,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        val cal24Label = requireNotNull(cal24.startLabel)
        assertTrue("Expected Chinese month/day in '$cal24Label'", cal24Label.startsWith("10月15日"))
        assertTrue("Expected 24h range in '$cal24Label'", cal24Label.contains("14:00 – 15:00"))
        assertFalse("Expected no English comma in '$cal24Label'", cal24Label.contains(","))

        val cal12 =
            parseCalendarEvent(
                ics = timedIcs,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.SIMPLIFIED_CHINESE,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )
        val cal12Label = requireNotNull(cal12.startLabel)
        assertTrue("Expected Chinese month/day in '$cal12Label'", cal12Label.startsWith("10月15日"))
        assertTrue("Expected 12h time in '$cal12Label'", cal12Label.contains("2:00"))
        assertFalse("Expected no English comma in '$cal12Label'", cal12Label.contains(","))

        // 3. Backup preview export date
        val backupEpoch = ZonedDateTime.of(2026, 6, 18, 21, 5, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val backup24 =
            formatBackupExportTimestamp(
                exportedAtEpochMs = backupEpoch,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertEquals("2026年6月18日 · 21:05", backup24)
        assertFalse(backup24.contains(","))

        val backup12 =
            formatBackupExportTimestamp(
                exportedAtEpochMs = backupEpoch,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertTrue("Expected Chinese date in '$backup12'", backup12.startsWith("2026年6月18日 · "))
        assertTrue("Expected 12h time in '$backup12'", backup12.contains("9:05"))
        assertFalse(backup12.contains(","))

        // 4. Reminder presets
        val presets24 =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                now = now,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertEquals("13:00", presets24[0].subtitle)
        assertTrue(presets24[1].subtitle.endsWith("09:00"))
        assertTrue(presets24.none { it.subtitle.contains(",") })

        // 5. Schedule send timestamp
        val scheduledEpoch = ZonedDateTime.of(2026, 12, 25, 13, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val sched24 =
            formatScheduledSendTimestamp(
                epochMillis = scheduledEpoch,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertEquals("12月25日 13:00", sched24)
        assertFalse(sched24.contains(","))

        val sched12 =
            formatScheduledSendTimestamp(
                epochMillis = scheduledEpoch,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertTrue("Expected Chinese date in '$sched12'", sched12.startsWith("12月25日 "))
        assertTrue("Expected 12h time in '$sched12'", sched12.contains("1:00"))
        assertFalse(sched12.contains(","))
    }

    @Test
    fun `switching default locale immediately invalidates cached formatters`() {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val earlierThisYear = ZonedDateTime.of(2026, 5, 4, 15, 5, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val epochMillis = earlierThisYear.toInstant().toEpochMilli().toDouble()

        Locale.setDefault(Locale.US)
        assertEquals(
            "May 4",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )

        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        assertEquals(
            "5月4日",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )

        Locale.setDefault(Locale.US)
        assertEquals(
            "May 4",
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            ),
        )
    }

    @Test
    fun `calendar and backup formatters respect H12 H24 and SYSTEM time preferences in en_US`() {
        val timedIcs =
            """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:us-sync@puremail.app
            DTSTART:20261015T140000Z
            DTEND:20261015T150000Z
            SUMMARY:Sync
            ORGANIZER:mailto:maya@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()

        val cal12 =
            parseCalendarEvent(
                ics = timedIcs,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.US,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )
        assertEquals("Thu, Oct 15 · 2:00 PM – 3:00 PM", cal12.startLabel)

        val cal24 =
            parseCalendarEvent(
                ics = timedIcs,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.US,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        assertEquals("Thu, Oct 15 · 14:00 – 15:00", cal24.startLabel)

        val backupEpoch = ZonedDateTime.of(2026, 6, 18, 21, 5, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(
            "Jun 18, 2026 · 9:05 PM",
            formatBackupExportTimestamp(
                exportedAtEpochMs = backupEpoch,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.US,
            ),
        )
        assertEquals(
            "Jun 18, 2026 · 21:05",
            formatBackupExportTimestamp(
                exportedAtEpochMs = backupEpoch,
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = true,
                zone = ZoneOffset.UTC,
                locale = Locale.US,
            ),
        )
    }
}
