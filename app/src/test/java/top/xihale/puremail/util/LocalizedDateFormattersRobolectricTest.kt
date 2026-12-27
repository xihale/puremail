package top.xihale.puremail.util

import android.text.format.DateFormat
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.compose.formatScheduledSendTimestamp
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.formatSnoozeWakeTime
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.remind.buildRemindPresets
import top.xihale.puremail.feature.settings.formatBackupExportTimestamp
import top.xihale.puremail.feature.thread.parseCalendarEvent
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalizedDateFormattersRobolectricTest {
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
    fun androidIcuResolvesDistinctPatternsForEnUsAndZhCn() {
        val enMonthDay = DateFormat.getBestDateTimePattern(Locale.US, LocalizedDateFormatters.Slot.MONTH_DAY.skeleton)
        val zhMonthDay =
            DateFormat.getBestDateTimePattern(Locale.SIMPLIFIED_CHINESE, LocalizedDateFormatters.Slot.MONTH_DAY.skeleton)

        assertTrue("Expected non-blank ICU pattern for en_US", !enMonthDay.isNullOrBlank())
        assertTrue("Expected non-blank ICU pattern for zh_CN", !zhMonthDay.isNullOrBlank())
        assertNotEquals(enMonthDay, zhMonthDay)
        assertTrue("Expected Chinese month/day units in '$zhMonthDay'", zhMonthDay.contains("月") && zhMonthDay.contains("日"))
    }

    @Test
    fun zhCnRendersNaturalChineseOrderWithoutEnglishCommasAcrossAllFiveModules() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 10, 25, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val earlierThisYear = ZonedDateTime.of(2026, 6, 10, 15, 5, 0, 0, zone)
        val previousYear = ZonedDateTime.of(2025, 11, 9, 9, 30, 0, 0, zone)
        val evening = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)

        val inboxMonthDay =
            formatThreadTimestamp(
                epochMillis = earlierThisYear.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected Chinese month-day in '$inboxMonthDay'", inboxMonthDay.contains("6月10日"))
        assertFalse(inboxMonthDay.contains(","))

        val inboxPrevYear =
            formatThreadTimestamp(
                epochMillis = previousYear.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected Chinese year-month-day in '$inboxPrevYear'", inboxPrevYear.contains("2025年11月9日"))
        assertFalse(inboxPrevYear.contains(","))

        val full24 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        assertTrue("Expected Chinese full date in '$full24'", full24.contains("2026年6月18日"))
        assertTrue("Expected 24h time in '$full24'", full24.contains("21:00"))
        assertFalse("Expected no English comma in '$full24'", full24.contains(","))

        val full12 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )
        assertTrue("Expected Chinese full date in '$full12'", full12.contains("2026年6月18日"))
        assertTrue("Expected 12h time in '$full12'", full12.contains("9:00"))
        assertFalse("Expected no English comma in '$full12'", full12.contains(","))

        val snooze =
            formatSnoozeWakeTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
                todayLabel = "今天",
                tomorrowLabel = "明天",
            )
        assertTrue(snooze.contains("今天") && snooze.contains("21:00"))
        assertFalse(snooze.contains(","))

        val ics =
            """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:icu-zh@puremail.app
            DTSTART:20261015T140000Z
            DTEND:20261015T150000Z
            SUMMARY:评审会
            ORGANIZER:mailto:maya@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()
        val cal24 =
            parseCalendarEvent(
                ics = ics,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.SIMPLIFIED_CHINESE,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        val cal24Label = requireNotNull(cal24.startLabel)
        assertTrue("Expected Chinese date in '$cal24Label'", cal24Label.contains("10月15日"))
        assertTrue("Expected 24h range in '$cal24Label'", cal24Label.contains("14:00 – 15:00"))
        assertFalse("Expected no English comma in '$cal24Label'", cal24Label.contains(","))

        val cal12 =
            parseCalendarEvent(
                ics = ics,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.SIMPLIFIED_CHINESE,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )
        val cal12Label = requireNotNull(cal12.startLabel)
        assertTrue("Expected Chinese date in '$cal12Label'", cal12Label.contains("10月15日"))
        assertTrue("Expected 12h time in '$cal12Label'", cal12Label.contains("2:00"))
        assertFalse("Expected no English comma in '$cal12Label'", cal12Label.contains(","))

        val backupEpoch = ZonedDateTime.of(2026, 6, 18, 21, 5, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val backup24 =
            formatBackupExportTimestamp(
                exportedAtEpochMs = backupEpoch,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertTrue("Expected Chinese date in '$backup24'", backup24.contains("2026年6月18日"))
        assertTrue("Expected 24h time in '$backup24'", backup24.contains("21:05"))
        assertFalse(backup24.contains(","))

        val presets =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                now = now,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertTrue(presets.isNotEmpty())
        assertTrue("Expected no English commas in reminder presets: $presets", presets.none { it.subtitle.contains(",") })

        val scheduledEpoch = ZonedDateTime.of(2026, 12, 25, 13, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val scheduled24 =
            formatScheduledSendTimestamp(
                epochMillis = scheduledEpoch,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.SIMPLIFIED_CHINESE,
            )
        assertTrue("Expected Chinese month-day in '$scheduled24'", scheduled24.contains("12月25日"))
        assertTrue("Expected 24h time in '$scheduled24'", scheduled24.contains("13:00"))
        assertFalse(scheduled24.contains(","))
    }

    @Test
    fun enUsPreservesClarityAnd12hVs24hBehaviorUnderRealAndroidIcu() {
        Locale.setDefault(Locale.US)
        val zone = ZoneId.systemDefault()
        val evening = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)
        val now = ZonedDateTime.of(2026, 6, 18, 10, 25, 0, 0, zone)

        val full12 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            ).replace('\u202F', ' ')
        assertTrue("Expected English date in '$full12'", full12.contains("Jun 18, 2026"))
        assertTrue("Expected 12h time in '$full12'", full12.contains("9:00 PM"))

        val full24 =
            formatFullDateTime(
                epochMillis = evening.toInstant().toEpochMilli().toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
            )
        assertTrue("Expected English date in '$full24'", full24.contains("Jun 18, 2026"))
        assertTrue("Expected 24h time in '$full24'", full24.contains("21:00"))

        val scheduledEpoch = ZonedDateTime.of(2026, 12, 25, 13, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val sched12 =
            formatScheduledSendTimestamp(
                epochMillis = scheduledEpoch,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                zone = ZoneOffset.UTC,
                locale = Locale.US,
            ).replace('\u202F', ' ')
        assertTrue("Expected English month-day in '$sched12'", sched12.contains("Dec 25"))
        assertTrue("Expected 12h time in '$sched12'", sched12.contains("1:00 PM"))

        val sched24 =
            formatScheduledSendTimestamp(
                epochMillis = scheduledEpoch,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                zone = ZoneOffset.UTC,
                locale = Locale.US,
            )
        assertTrue("Expected English month-day in '$sched24'", sched24.contains("Dec 25"))
        assertTrue("Expected 24h time in '$sched24'", sched24.contains("13:00"))

        val presets12 =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                now = now,
                locale = Locale.US,
            )
        assertTrue(presets12[0].subtitle.replace('\u202F', ' ').contains("1:00 PM"))
        assertTrue(presets12[1].subtitle.replace('\u202F', ' ').contains("Fri"))
    }

    @Test
    fun switchingLocaleAtRuntimeUpdatesIcuCachedFormattersWithoutStalePatterns() {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val earlierThisYear = ZonedDateTime.of(2026, 5, 4, 15, 5, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val epochMillis = earlierThisYear.toInstant().toEpochMilli().toDouble()

        Locale.setDefault(Locale.US)
        val usResult =
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected English month-day in '$usResult'", usResult.contains("May 4"))

        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        val zhResult =
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected Chinese month-day in '$zhResult'", zhResult.contains("5月4日"))

        Locale.setDefault(Locale.US)
        val usResultAgain =
            formatThreadTimestamp(
                epochMillis = epochMillis,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
                nowMillis = nowMillis,
            )
        assertTrue("Expected English month-day again in '$usResultAgain'", usResultAgain.contains("May 4"))
    }
}
