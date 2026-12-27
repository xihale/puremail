package top.xihale.puremail.feature.remind

import androidx.compose.material3.ExperimentalMaterial3Api
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.ui.components.createFutureSelectableDates
import top.xihale.puremail.ui.components.resolveFutureDateTimeMillis
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class RemindSheetLogicTest {
    private val zone: ZoneId = ZoneId.of("UTC")

    @Test
    fun `buildRemindPresets before 17h shows Later today rounded to now plus 3h`() {
        // Thursday, 2026-06-18 10:25 UTC
        val now = ZonedDateTime.of(2026, 6, 18, 10, 25, 0, 0, zone)

        val presets =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.SYSTEM,
                is24HourSystem = false,
                now = now,
                locale = Locale.US,
            )

        assertEquals(4, presets.size)
        assertEquals(R.string.remind_later_today, presets[0].titleRes)
        assertEquals("1:00 PM", presets[0].subtitle)
        assertEquals(R.string.remind_tomorrow, presets[1].titleRes)
        assertEquals("Fri, 9:00 AM", presets[1].subtitle)
        assertEquals(R.string.remind_this_weekend, presets[2].titleRes)
        assertEquals("Sat, 9:00 AM", presets[2].subtitle)
        assertEquals(R.string.remind_next_week, presets[3].titleRes)
        assertEquals("Mon, 9:00 AM", presets[3].subtitle)
        assertStrictlyDistinctFutureTimestamps(presets, now)
    }

    @Test
    fun `buildRemindPresets at 17h00 and 20h59 shows This evening at 21h00`() {
        val at1700 = ZonedDateTime.of(2026, 6, 18, 17, 0, 0, 0, zone)
        val at2059 = ZonedDateTime.of(2026, 6, 18, 20, 59, 0, 0, zone)

        for (now in listOf(at1700, at2059)) {
            val presets12h =
                buildRemindPresets(
                    timeFormat = TimeFormatPreference.SYSTEM,
                    is24HourSystem = false,
                    now = now,
                    locale = Locale.US,
                )
            assertEquals(4, presets12h.size)
            assertEquals(R.string.remind_this_evening, presets12h[0].titleRes)
            assertEquals("9:00 PM", presets12h[0].subtitle)
            assertEquals(R.string.remind_tomorrow, presets12h[1].titleRes)
            assertEquals("Fri, 9:00 AM", presets12h[1].subtitle)
            assertStrictlyDistinctFutureTimestamps(presets12h, now)

            val presets24h =
                buildRemindPresets(
                    timeFormat = TimeFormatPreference.SYSTEM,
                    is24HourSystem = true,
                    now = now,
                    locale = Locale.US,
                )
            assertEquals("21:00", presets24h[0].subtitle)
            assertEquals("Fri, 09:00", presets24h[1].subtitle)
            assertStrictlyDistinctFutureTimestamps(presets24h, now)
        }
    }

    @Test
    fun `buildRemindPresets at or after 21h00 omits same-day preset and starts with Tomorrow`() {
        val at2100 = ZonedDateTime.of(2026, 6, 18, 21, 0, 0, 0, zone)
        val at2330 = ZonedDateTime.of(2026, 6, 18, 23, 30, 0, 0, zone)

        for (now in listOf(at2100, at2330)) {
            val presets =
                buildRemindPresets(
                    timeFormat = TimeFormatPreference.SYSTEM,
                    is24HourSystem = false,
                    now = now,
                    locale = Locale.US,
                )
            assertEquals(3, presets.size)
            assertEquals(R.string.remind_tomorrow, presets[0].titleRes)
            assertEquals("Fri, 9:00 AM", presets[0].subtitle)
            assertEquals(R.string.remind_this_weekend, presets[1].titleRes)
            assertEquals(R.string.remind_next_week, presets[2].titleRes)
            assertStrictlyDistinctFutureTimestamps(presets, now)
        }
    }

    @Test
    fun `buildRemindPresets never duplicates timestamps on any day of week or hour`() {
        // Test every day of a full week at every hour 0..23
        for (dayOffset in 0L..6L) {
            for (hour in 0..23) {
                val now = ZonedDateTime.of(2026, 6, 15, hour, 30, 0, 0, zone).plusDays(dayOffset)
                val presets =
                    buildRemindPresets(
                        timeFormat = TimeFormatPreference.SYSTEM,
                        is24HourSystem = true,
                        now = now,
                        locale = Locale.US,
                    )
                assertStrictlyDistinctFutureTimestamps(presets, now)
            }
        }
    }

    @Test
    fun `buildRemindPresets respects H12 and H24 overrides over system clock`() {
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)

        val forced12h =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
                now = now,
                locale = Locale.US,
            )
        assertEquals("9:00 PM", forced12h[0].subtitle)
        assertEquals("Fri, 9:00 AM", forced12h[1].subtitle)

        val forced24h =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                now = now,
                locale = Locale.US,
            )
        assertEquals("21:00", forced24h[0].subtitle)
        assertEquals("Fri, 09:00", forced24h[1].subtitle)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `createFutureSelectableDates disables yesterday and past years while allowing today and future`() {
        val today = LocalDate.of(2026, 6, 18)
        val selectableDates = createFutureSelectableDates(today)

        val yesterdayMillis =
            today
                .minusDays(1)
                .atStartOfDay(ZoneId.of("UTC"))
                .toInstant()
                .toEpochMilli()
        val todayMillis = today.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val tomorrowMillis =
            today
                .plusDays(1)
                .atStartOfDay(ZoneId.of("UTC"))
                .toInstant()
                .toEpochMilli()

        assertFalse(selectableDates.isSelectableDate(yesterdayMillis))
        assertTrue(selectableDates.isSelectableDate(todayMillis))
        assertTrue(selectableDates.isSelectableDate(tomorrowMillis))
        assertFalse(selectableDates.isSelectableYear(2025))
        assertTrue(selectableDates.isSelectableYear(2026))
        assertTrue(selectableDates.isSelectableYear(2027))
    }

    @Test
    fun `resolveFutureDateTimeMillis rejects past or current times today and allows future times today or tomorrow`() {
        val now = ZonedDateTime.of(2026, 6, 18, 18, 30, 0, 0, zone)
        val nowMillis = now.toInstant().toEpochMilli()
        val today = now.toLocalDate()
        val tomorrow = today.plusDays(1)

        // Past and equal times on today are rejected
        assertNull(resolveFutureDateTimeMillis(today, hour = 9, minute = 0, zone = zone, nowMillis = nowMillis))
        assertNull(resolveFutureDateTimeMillis(today, hour = 18, minute = 30, zone = zone, nowMillis = nowMillis))

        // Future time on today is allowed
        assertNotNull(resolveFutureDateTimeMillis(today, hour = 18, minute = 31, zone = zone, nowMillis = nowMillis))

        // Earlier wall-clock hour on tomorrow is allowed
        assertNotNull(resolveFutureDateTimeMillis(tomorrow, hour = 9, minute = 0, zone = zone, nowMillis = nowMillis))
    }

    @Test
    fun `buildFollowUpPresets returns Tomorrow, In 2 days, and Next week strictly distinct on every day of week`() {
        for (dayOffset in 0L..6L) {
            for (hour in listOf(8, 12, 20, 23)) {
                val now = ZonedDateTime.of(2026, 6, 15, hour, 30, 0, 0, zone).plusDays(dayOffset)
                val presets =
                    buildFollowUpPresets(
                        timeFormat = TimeFormatPreference.SYSTEM,
                        is24HourSystem = false,
                        now = now,
                        locale = Locale.US,
                    )
                assertEquals(3, presets.size)
                assertEquals(R.string.remind_tomorrow, presets[0].titleRes)
                assertEquals(R.string.follow_up_in_2_days, presets[1].titleRes)
                assertEquals(R.string.remind_next_week, presets[2].titleRes)
                assertTrue(
                    "Presets must be strictly ascending at $now",
                    presets[0].targetEpochMillis < presets[1].targetEpochMillis &&
                        presets[1].targetEpochMillis < presets[2].targetEpochMillis,
                )
                assertStrictlyDistinctFutureTimestamps(presets, now)
            }
        }
    }

    private fun assertStrictlyDistinctFutureTimestamps(
        presets: List<RemindPreset>,
        now: ZonedDateTime,
    ) {
        val nowMillis = now.toInstant().toEpochMilli().toDouble()
        val timestamps = presets.map { it.targetEpochMillis }
        assertEquals(
            "Expected strictly distinct preset timestamps at $now",
            timestamps.size,
            timestamps.toSet().size,
        )
        assertTrue(
            "Expected all preset timestamps to be strictly after $now",
            timestamps.all { it > nowMillis },
        )
    }
}
