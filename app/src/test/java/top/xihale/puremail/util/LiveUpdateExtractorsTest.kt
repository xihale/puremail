package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class LiveUpdateExtractorsTest {
    @Test
    fun pickupCodeExtractorParsesChineseAndEnglishCodes() {
        val cn =
            PickupCodeExtractor.extract(
                subject = "菜鸟驿站取件通知",
                text = "您的包裹已到达菜鸟驿站，取件码：3-2-1048，请及时领取。",
            )
        assertNotNull(cn)
        assertEquals("3-2-1048", cn?.code)
        assertEquals("菜鸟驿站", cn?.stationHint)

        val hiveBox =
            PickupCodeExtractor.extract(
                subject = "丰巢快递柜",
                text = "凭取件码 884210 到 5号楼快递柜取件。",
            )
        assertNotNull(hiveBox)
        assertEquals("884210", hiveBox?.code)

        val en =
            PickupCodeExtractor.extract(
                subject = "Parcel arrived",
                text = "Your pickup code is A-1234 at the locker.",
            )
        assertNotNull(en)
        assertEquals("A-1234", en?.code)

        assertNull(PickupCodeExtractor.extract(subject = "Weekly newsletter", text = "2026-12-20 updates"))
    }

    @Test
    fun scheduleExtractorParsesUpcomingFlightTrainAndMeeting() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val now =
            Calendar
                .getInstance(tz)
                .apply {
                    clear()
                    set(2026, Calendar.DECEMBER, 20, 12, 0, 0)
                }.timeInMillis

        val train =
            ScheduleExtractor.extract(
                subject = "高铁 G1234 行程提醒",
                text = "2026-12-20 14:30 发车，请提前检票。",
                nowMillis = now,
                timeZone = tz,
            )
        assertNotNull(train)
        assertEquals("G1234", train?.label)
        assertEquals(now + (2 * 60 + 30) * 60_000L, train?.eventTimeMillis)

        val flight =
            ScheduleExtractor.extract(
                subject = "Flight CA1234 boarding reminder",
                text = "Departure at 2026/12/20 15:00",
                nowMillis = now,
                timeZone = tz,
            )
        assertNotNull(flight)
        assertEquals("CA1234", flight?.label)

        // Past event should be ignored
        assertNull(
            ScheduleExtractor.extract(
                subject = "高铁 G1234 行程提醒",
                text = "2026-12-20 10:00 发车",
                nowMillis = now,
                timeZone = tz,
            ),
        )
    }
}
