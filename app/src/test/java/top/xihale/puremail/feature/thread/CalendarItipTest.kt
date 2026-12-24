package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class CalendarItipTest {
    @Test
    fun parseCalendarEventExtractsAllFieldsAndUnfoldsLines() {
        val ics =
            listOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "METHOD:REQUEST",
                "BEGIN:VTIMEZONE",
                "TZID:America/New_York",
                "BEGIN:STANDARD",
                "DTSTART:19701101T020000",
                "END:STANDARD",
                "END:VTIMEZONE",
                "BEGIN:VEVENT",
                "UID:review-2026-10-15@puremail.app",
                "SEQUENCE:2",
                "RECURRENCE-ID:20261015T140000Z",
                "DTSTART:20261015T140000Z",
                "DTEND:20261015T150000Z",
                "SUMMARY:Q3 Product Review\\, Final",
                "LOCATION:Studio B / Meet",
                "DESCRIPTION:Please review the updated roadmap slides\\n",
                " before Thursday's session\\; bring notes\\\\feedback.",
                "ORGANIZER;SENT-BY=\"mailto:assistant@puremail.app\";CN=\"Maya Chen\":MAILTO:maya@puremail.app",
                "BEGIN:VALARM",
                "ACTION:DISPLAY",
                "DESCRIPTION:Alarm description should be ignored",
                "SUMMARY:Alarm summary should be ignored",
                "END:VALARM",
                "END:VEVENT",
                "END:VCALENDAR",
            ).joinToString("\r\n")

        val event =
            parseCalendarEvent(
                ics = ics,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.US,
            )

        assertEquals("Q3 Product Review, Final", event.summary)
        assertEquals("review-2026-10-15@puremail.app", event.uid)
        assertEquals(2, event.sequence)
        assertEquals("RECURRENCE-ID:20261015T140000Z", event.recurrenceIdLine)
        assertEquals("Studio B / Meet", event.location)
        assertEquals(
            "Please review the updated roadmap slides\nbefore Thursday's session; bring notes\\feedback.",
            event.description,
        )
        assertEquals("maya@puremail.app", event.organizerEmail)
        assertEquals("Maya Chen", event.organizerName)
        assertEquals("Maya Chen (maya@puremail.app)", event.organizerDisplay)
        assertTrue(event.canReply)
        assertFalse(event.isAllDay)
        assertEquals(Instant.parse("2026-10-15T14:00:00Z").toEpochMilli(), event.startTimeMillis)
        assertEquals(Instant.parse("2026-10-15T15:00:00Z").toEpochMilli(), event.endTimeMillis)
        assertEquals("Thu, Oct 15 · 14:00 – 15:00", event.startLabel)
    }

    @Test
    fun parseCalendarEventComputesEndTimeFromDuration() {
        val ics =
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:duration-test@puremail.app
            DTSTART:20261015T140000Z
            DURATION:PT1H30M
            SUMMARY:Design Critique
            ORGANIZER:mailto:maya@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()

        val event =
            parseCalendarEvent(
                ics = ics,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.US,
            )

        assertEquals("PT1H30M", event.durationRaw)
        assertEquals(Instant.parse("2026-10-15T14:00:00Z").toEpochMilli(), event.startTimeMillis)
        assertEquals(Instant.parse("2026-10-15T15:30:00Z").toEpochMilli(), event.endTimeMillis)
        assertEquals("Thu, Oct 15 · 14:00 – 15:30", event.startLabel)
        assertEquals("maya@puremail.app", event.organizerDisplay)
    }

    @Test
    fun parseCalendarEventHandlesTzidAndAllDayEvents() {
        val tzidIcs =
            """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:tzid-1@puremail.app
            DTSTART;TZID=America/New_York:20261015T100000
            DTEND;TZID=America/New_York:20261015T110000
            SUMMARY:NYC Sync
            ORGANIZER:mailto:nyc@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()

        val tzEvent =
            parseCalendarEvent(
                ics = tzidIcs,
                displayZone = ZoneId.of("America/New_York"),
                displayLocale = Locale.US,
            )
        assertFalse(tzEvent.isAllDay)
        assertEquals("DTSTART;TZID=America/New_York:20261015T100000", tzEvent.dtStartLine)
        assertEquals("DTEND;TZID=America/New_York:20261015T110000", tzEvent.dtEndLine)
        assertEquals("Thu, Oct 15 · 10:00 – 11:00", tzEvent.startLabel)

        val allDayIcs =
            """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:allday-1@puremail.app
            DTSTART;VALUE=DATE:20261015
            DTEND;VALUE=DATE:20261016
            SUMMARY:Offsite Day
            ORGANIZER:mailto:team@puremail.app
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()

        val allDayEvent =
            parseCalendarEvent(
                ics = allDayIcs,
                displayZone = ZoneOffset.UTC,
                displayLocale = Locale.US,
            )
        assertTrue(allDayEvent.isAllDay)
        assertEquals(
            LocalDate
                .of(2026, 10, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            allDayEvent.startTimeMillis,
        )
        assertEquals(
            LocalDate
                .of(2026, 10, 16)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            allDayEvent.endTimeMillis,
        )
        assertEquals("Thu, Oct 15", allDayEvent.startLabel)
    }

    @Test
    fun parseCalendarEventMarksCannotReplyWhenUidOrOrganizerMissing() {
        val missingOrganizer =
            parseCalendarEvent(
                """
                BEGIN:VCALENDAR
                BEGIN:VEVENT
                UID:no-org@puremail.app
                SUMMARY:Solo Event
                END:VEVENT
                END:VCALENDAR
                """.trimIndent(),
            )
        assertFalse(missingOrganizer.canReply)
        assertNull(missingOrganizer.organizerEmail)

        val missingUid =
            parseCalendarEvent(
                """
                BEGIN:VCALENDAR
                BEGIN:VEVENT
                ORGANIZER:mailto:maya@puremail.app
                SUMMARY:No UID Event
                END:VEVENT
                END:VCALENDAR
                """.trimIndent(),
            )
        assertFalse(missingUid.canReply)
        assertNull(missingUid.uid)
    }

    @Test
    fun buildItipReplyProducesValidRfc5546ReplyPayload() {
        val event =
            parseCalendarEvent(
                listOf(
                    "BEGIN:VCALENDAR",
                    "VERSION:2.0",
                    "METHOD:REQUEST",
                    "BEGIN:VEVENT",
                    "UID:q3-review@puremail.app",
                    "SEQUENCE:3",
                    "RECURRENCE-ID;TZID=UTC:20261015T140000",
                    "DTSTART:20261015T140000Z",
                    "DTEND:20261015T150000Z",
                    "SUMMARY:Q3 Product Review",
                    "ORGANIZER;CN=\"Maya Chen\":mailto:maya@puremail.app",
                    "END:VEVENT",
                    "END:VCALENDAR",
                ).joinToString("\r\n"),
            )

        val fixedStamp = Instant.parse("2026-10-14T10:24:00Z")
        val reply =
            buildItipReply(
                event = event,
                partstat = "ACCEPTED",
                attendeeEmail = "alex@puremail.app",
                attendeeName = "Alex Mercer",
                dtStamp = fixedStamp,
            )

        assertNotNull(reply)
        val lines = reply!!.split("\r\n")
        assertTrue(lines.contains("BEGIN:VCALENDAR"))
        assertTrue(lines.contains("VERSION:2.0"))
        assertTrue(lines.contains("METHOD:REPLY"))
        assertTrue(lines.contains("UID:q3-review@puremail.app"))
        assertTrue(lines.contains("DTSTAMP:20261014T102400Z"))
        assertTrue(lines.contains("SEQUENCE:3"))
        assertTrue(lines.contains("RECURRENCE-ID;TZID=UTC:20261015T140000"))
        assertTrue(lines.contains("DTSTART:20261015T140000Z"))
        assertTrue(lines.contains("DTEND:20261015T150000Z"))
        assertTrue(lines.contains("SUMMARY:Q3 Product Review"))
        assertTrue(lines.contains("ORGANIZER;CN=\"Maya Chen\":mailto:maya@puremail.app"))
        assertTrue(lines.contains("ATTENDEE;CN=\"Alex Mercer\";PARTSTAT=ACCEPTED:mailto:alex@puremail.app"))
        assertTrue(lines.contains("END:VEVENT"))
        assertTrue(lines.contains("END:VCALENDAR"))
    }

    @Test
    fun buildItipReplySupportsTentativeDeclinedAndRejectsInvalidInputs() {
        val event =
            ParsedCalendarEvent(
                summary = "Sync",
                uid = "sync-1@puremail.app",
                organizerEmail = "org@puremail.app",
            )
        val tentative = buildItipReply(event, "TENTATIVE", "me@puremail.app")
        assertNotNull(tentative)
        assertTrue(tentative!!.contains("ATTENDEE;PARTSTAT=TENTATIVE:mailto:me@puremail.app"))
        assertTrue(tentative.contains("SEQUENCE:0"))

        val declined = buildItipReply(event, "DECLINED", "me@puremail.app")
        assertNotNull(declined)
        assertTrue(declined!!.contains("ATTENDEE;PARTSTAT=DECLINED:mailto:me@puremail.app"))

        assertNull(buildItipReply(event, "MAYBE", "me@puremail.app"))
        assertNull(buildItipReply(event.copy(uid = null), "ACCEPTED", "me@puremail.app"))
        assertNull(buildItipReply(event.copy(organizerEmail = null), "ACCEPTED", "me@puremail.app"))
        assertNull(buildItipReply(event, "ACCEPTED", "   "))
    }
}
