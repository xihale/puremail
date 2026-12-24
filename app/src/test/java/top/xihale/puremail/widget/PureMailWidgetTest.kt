package top.xihale.puremail.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.ThreadSummary
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class PureMailWidgetTest {
    @Test
    fun snapshotSerializationRoundTripsCleanly() {
        val original =
            PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = true,
                unreadCount = 7,
                threads =
                    listOf(
                        WidgetThreadItem(
                            threadId = "t-1",
                            mailboxId = "m-inbox",
                            sender = "Alice",
                            subject = "Design review",
                            timestampLabel = "09:42",
                            isUnread = true,
                        ),
                    ),
                useDynamicColor = true,
                pureDark = false,
                isSyncing = true,
            )

        val encoded = PureMailWidgetUpdater.encodeSnapshot(original)
        val decoded = PureMailWidgetUpdater.decodeSnapshot(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun decodeSnapshotDefaultsIsSyncingToFalseForLegacyJson() {
        val legacyJson =
            """{"isLocked":false,"hasAccounts":true,"unreadCount":3,"threads":[],"useDynamicColor":false,"pureDark":false}"""
        val decoded = PureMailWidgetUpdater.decodeSnapshot(legacyJson)
        assertNotNull(decoded)
        assertFalse(decoded!!.isSyncing)
    }

    @Test
    fun decodeSnapshotReturnsNullForBlankOrCorruptJson() {
        assertNull(PureMailWidgetUpdater.decodeSnapshot(null))
        assertNull(PureMailWidgetUpdater.decodeSnapshot(""))
        assertNull(PureMailWidgetUpdater.decodeSnapshot("{not valid json"))
    }

    @Test
    fun responsiveBreakpointsClassifyCompactAndExpandedSizes() {
        assertTrue(PureMailInboxWidget.isCompactSize(DpSize(140.dp, 130.dp)))
        assertTrue(PureMailInboxWidget.isCompactSize(DpSize(200.dp, 180.dp)))
        assertTrue(PureMailInboxWidget.isCompactSize(DpSize(300.dp, 120.dp)))
        assertEquals(0, PureMailInboxWidget.maxVisibleThreadsForSize(DpSize(140.dp, 130.dp)))

        assertFalse(PureMailInboxWidget.isCompactSize(DpSize(280.dp, 160.dp)))
        assertEquals(2, PureMailInboxWidget.maxVisibleThreadsForSize(DpSize(280.dp, 160.dp)))
        assertEquals(3, PureMailInboxWidget.maxVisibleThreadsForSize(DpSize(280.dp, 220.dp)))
        assertEquals(4, PureMailInboxWidget.maxVisibleThreadsForSize(DpSize(280.dp, 280.dp)))
        assertEquals(5, PureMailInboxWidget.maxVisibleThreadsForSize(DpSize(320.dp, 340.dp)))
    }

    @Test
    fun formatWidgetTimestampHandlesTodayYesterdayAndOlderDates() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 18, 15, 30, 0, 0, zone).toInstant()

        val todayEpochMillis =
            ZonedDateTime
                .of(2026, 12, 18, 9, 5, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
                .toDouble()
        assertEquals(
            "09:05",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = todayEpochMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
            ),
        )

        val yesterdayEpochMillis =
            ZonedDateTime
                .of(2026, 12, 17, 18, 0, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
                .toDouble()
        assertEquals(
            "Yesterday",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = yesterdayEpochMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
            ),
        )

        val earlierThisYearMillis =
            ZonedDateTime
                .of(2026, 11, 3, 10, 0, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
                .toDouble()
        val formattedEarlierThisYear =
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = earlierThisYearMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
            )
        assertEquals("Nov 3", formattedEarlierThisYear)
        assertFalse(formattedEarlierThisYear.contains("57947"))

        assertEquals(
            "11月3日",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = earlierThisYearMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "昨天",
                locale = Locale.SIMPLIFIED_CHINESE,
            ),
        )

        val previousYearMillis =
            ZonedDateTime
                .of(2025, 4, 9, 12, 0, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
                .toDouble()
        assertEquals(
            "2025/04/09",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = previousYearMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
                locale = Locale.US,
            ),
        )

        assertEquals(
            "",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = 0.0,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
            ),
        )
        assertEquals(
            "",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = -1_000.0,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
            ),
        )
        assertEquals(
            "",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = Double.NaN,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
            ),
        )
        assertEquals(
            "",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = Double.POSITIVE_INFINITY,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
            ),
        )
        assertEquals(
            "",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = Double.NEGATIVE_INFINITY,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "Yesterday",
            ),
        )
    }

    @Test
    fun toWidgetThreadItemFallsBackCleanlyWhenSenderOrSubjectBlank() {
        val zone = ZoneId.of("UTC")
        val now = Instant.ofEpochMilli(1_797_600_000_000L)
        val thread =
            ThreadSummary(
                key = "k-1",
                threadId = "thread-42",
                mailboxId = "mb-inbox",
                accountId = "acc-1",
                latest =
                    EmailSummary(
                        id = "e-1",
                        accountId = "acc-1",
                        threadId = "thread-42",
                        subject = "   ",
                        from = listOf(Address(name = " ", email = "noreply@puremail.dev")),
                        receivedAt = 1_797_600_000_000.0,
                    ),
                messageCount = 1,
                unreadCount = 2,
                isFlagged = false,
                hasAttachment = false,
                lastReceivedAt = 1_797_600_000_000.0,
                category = Category.PRIMARY,
            )

        val item =
            PureMailWidgetUpdater.toWidgetThreadItem(
                thread = thread,
                unknownSender = "Unknown sender",
                noSubject = "(No subject)",
                yesterdayLabel = "Yesterday",
                is24Hour = true,
                nowInstant = now,
                zoneId = zone,
                locale = Locale.US,
            )

        assertEquals("thread-42", item.threadId)
        assertEquals("mb-inbox", item.mailboxId)
        assertEquals("noreply@puremail.dev", item.sender)
        assertEquals("(No subject)", item.subject)
        assertEquals("13:20", item.timestampLabel)
        assertTrue(item.isUnread)
    }

    @Test
    fun refreshActionHasPublicZeroArgConstructorForGlanceReflection() {
        val instance = RefreshInboxWidgetAction::class.java.getDeclaredConstructor().newInstance()
        assertNotNull(instance)
    }
}
