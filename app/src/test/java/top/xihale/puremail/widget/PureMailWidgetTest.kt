package top.xihale.puremail.widget

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings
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
    fun resolveInitialSnapshotSkipsFreshLoadOnValidCachedJson() =
        runTest {
            val cachedSnapshot =
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 5,
                    threads =
                        listOf(
                            WidgetThreadItem(
                                threadId = "t-cached",
                                mailboxId = "m-inbox",
                                sender = "Bob",
                                subject = "Cached subject",
                                timestampLabel = "10:15",
                                isUnread = true,
                            ),
                        ),
                    useDynamicColor = true,
                    pureDark = false,
                    isSyncing = true,
                    syncStartedAtEpochMillis = 1_797_600_000_000L,
                )
            val cachedJson = PureMailWidgetUpdater.encodeSnapshot(cachedSnapshot)
            var freshLoadCount = 0

            val resolved =
                PureMailInboxWidget.resolveInitialSnapshot(
                    readCachedJson = { cachedJson },
                    loadFreshSnapshot = {
                        freshLoadCount++
                        PureMailWidgetSnapshot(isLocked = true)
                    },
                )

            assertEquals(cachedSnapshot, resolved)
            assertEquals(0, freshLoadCount)
        }

    @Test
    fun resolveInitialSnapshotLoadsFreshOnMissingBlankCorruptOrFailedRead() =
        runTest {
            val freshSnapshot =
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 2,
                )

            for (invalidCached in listOf(null, "", "   ", "{not valid json")) {
                var freshLoadCount = 0
                val resolved =
                    PureMailInboxWidget.resolveInitialSnapshot(
                        readCachedJson = { invalidCached },
                        loadFreshSnapshot = {
                            freshLoadCount++
                            freshSnapshot
                        },
                    )
                assertEquals(freshSnapshot, resolved)
                assertEquals(1, freshLoadCount)
            }

            var errorFallbackCount = 0
            val resolvedAfterReadFailure =
                PureMailInboxWidget.resolveInitialSnapshot(
                    readCachedJson = { error("Glance state unavailable") },
                    loadFreshSnapshot = {
                        errorFallbackCount++
                        freshSnapshot
                    },
                )
            assertEquals(freshSnapshot, resolvedAfterReadFailure)
            assertEquals(1, errorFallbackCount)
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

    @Test
    fun resolveLockedSnapshotRedactsWhenAppLockEnabledOrSettingsUnloaded() {
        val unlockedSettings =
            UserSettings(
                appLockEnabled = false,
                dynamicColor = true,
                pureDark = true,
            )

        // Unloaded settings fail closed to a locked empty snapshot.
        val unloadedSnapshot =
            PureMailWidgetUpdater.resolveLockedSnapshotOrNull(
                settingsLoaded = false,
                settings = unlockedSettings,
            )
        assertNotNull(unloadedSnapshot)
        assertTrue(unloadedSnapshot!!.isLocked)
        assertEquals(0, unloadedSnapshot.unreadCount)
        assertTrue(unloadedSnapshot.threads.isEmpty())
        assertFalse(unloadedSnapshot.isSyncing)
        assertEquals(0L, unloadedSnapshot.syncStartedAtEpochMillis)

        // Loaded settings with App Lock enabled redact all previews and unread counts.
        val lockedSnapshot =
            PureMailWidgetUpdater.resolveLockedSnapshotOrNull(
                settingsLoaded = true,
                settings = unlockedSettings.copy(appLockEnabled = true),
            )
        assertNotNull(lockedSnapshot)
        assertTrue(lockedSnapshot!!.isLocked)
        assertEquals(0, lockedSnapshot.unreadCount)
        assertTrue(lockedSnapshot.threads.isEmpty())
        assertTrue(lockedSnapshot.useDynamicColor)
        assertTrue(lockedSnapshot.pureDark)

        // Loaded settings with App Lock disabled allow normal inbox loading.
        assertNull(
            PureMailWidgetUpdater.resolveLockedSnapshotOrNull(
                settingsLoaded = true,
                settings = unlockedSettings,
            ),
        )
    }

    @Test
    fun staleSyncingStateExpiresAfterNinetySecondsAndHandlesEdgeCases() {
        val startEpochMs = 1_797_600_000_000L
        val base =
            PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = true,
                unreadCount = 4,
            )

        val syncing =
            PureMailWidgetUpdater.applySyncingState(
                snapshot = base,
                isSyncing = true,
                nowEpochMillis = startEpochMs,
            )
        assertTrue(syncing.isSyncing)
        assertEquals(startEpochMs, syncing.syncStartedAtEpochMillis)

        // Active within the 90-second window.
        assertTrue(syncing.isEffectivelySyncing(nowEpochMillis = startEpochMs))
        assertTrue(syncing.isEffectivelySyncing(nowEpochMillis = startEpochMs + 30_000L))
        assertTrue(syncing.isEffectivelySyncing(nowEpochMillis = startEpochMs + PureMailWidgetUpdater.SYNC_STATE_EXPIRY_MS))

        // Expired once older than 90 seconds.
        assertFalse(syncing.isEffectivelySyncing(nowEpochMillis = startEpochMs + PureMailWidgetUpdater.SYNC_STATE_EXPIRY_MS + 1L))

        // Clock rollback does not keep the spinner stuck.
        assertFalse(syncing.isEffectivelySyncing(nowEpochMillis = startEpochMs - 1_000L))

        // Legacy snapshots with isSyncing = true and no start timestamp (0L) are treated as expired.
        val legacyStuck = base.copy(isSyncing = true, syncStartedAtEpochMillis = 0L)
        assertFalse(legacyStuck.isEffectivelySyncing(nowEpochMillis = startEpochMs))

        // Clearing syncing resets both flag and timestamp.
        val cleared = PureMailWidgetUpdater.applySyncingState(snapshot = syncing, isSyncing = false)
        assertFalse(cleared.isSyncing)
        assertEquals(0L, cleared.syncStartedAtEpochMillis)

        // Locked snapshots never enter syncing state.
        val lockedSyncAttempt =
            PureMailWidgetUpdater.applySyncingState(
                snapshot = base.copy(isLocked = true),
                isSyncing = true,
                nowEpochMillis = startEpochMs,
            )
        assertFalse(lockedSyncAttempt.isSyncing)
        assertEquals(0L, lockedSyncAttempt.syncStartedAtEpochMillis)

        // Round-trip serialization preserves syncStartedAtEpochMillis.
        val decoded = PureMailWidgetUpdater.decodeSnapshot(PureMailWidgetUpdater.encodeSnapshot(syncing))
        assertEquals(syncing, decoded)
    }

    @Test
    fun offlineRefreshGuardSkipsSyncingAndRefreshesFromLocalState() =
        runTest {
            val dummyContext: Context = ContextWrapper(null)
            val syncingStates = mutableListOf<Boolean>()
            var enqueueCount = 0
            var updateCount = 0

            RefreshInboxWidgetAction.executeRefreshAction(
                context = dummyContext,
                isOnline = { false },
                setSyncingState = { _, syncing -> syncingStates += syncing },
                enqueueImmediateSync = { enqueueCount++ },
                requestWidgetUpdate = { updateCount++ },
            )

            assertTrue(syncingStates.isEmpty())
            assertEquals(0, enqueueCount)
            assertEquals(1, updateCount)
        }

    @Test
    fun onlineRefreshSetsSyncingAndEnqueuesImmediateSync() =
        runTest {
            val dummyContext: Context = ContextWrapper(null)
            val syncingStates = mutableListOf<Boolean>()
            var enqueueCount = 0
            var updateCount = 0

            RefreshInboxWidgetAction.executeRefreshAction(
                context = dummyContext,
                isOnline = { true },
                setSyncingState = { _, syncing -> syncingStates += syncing },
                enqueueImmediateSync = { enqueueCount++ },
                requestWidgetUpdate = { updateCount++ },
            )

            assertEquals(listOf(true), syncingStates)
            assertEquals(1, enqueueCount)
            assertEquals(0, updateCount)
        }

    @Test
    fun onlineRefreshClearsSyncingWhenEnqueueFails() =
        runTest {
            val dummyContext: Context = ContextWrapper(null)
            val syncingStates = mutableListOf<Boolean>()

            RefreshInboxWidgetAction.executeRefreshAction(
                context = dummyContext,
                isOnline = { true },
                setSyncingState = { _, syncing -> syncingStates += syncing },
                enqueueImmediateSync = { error("WorkManager unavailable") },
                requestWidgetUpdate = {},
            )

            assertEquals(listOf(true, false), syncingStates)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun widgetObserverUpdatesImmediatelyOnAppLockAndDebouncesMailboxChanges() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val settingsLoaded = MutableStateFlow(true)
            val settings = MutableStateFlow(UserSettings(appLockEnabled = false))
            val isBooted = MutableStateFlow(false)
            val accounts = MutableStateFlow<List<Account>>(emptyList())
            val mailboxes = MutableStateFlow<List<Mailbox>>(emptyList())
            val mailboxChanges = MutableSharedFlow<Set<String>>(extraBufferCapacity = 16)
            val newMailEvents = MutableSharedFlow<List<NewMessage>>(extraBufferCapacity = 16)
            var updateCount = 0

            val jobs =
                PureMailWidgetObserver.start(
                    scope = backgroundScope,
                    dispatcher = dispatcher,
                    settingsLoaded = settingsLoaded,
                    settings = settings,
                    isBooted = isBooted,
                    accounts = accounts,
                    mailboxes = mailboxes,
                    mailboxChanges = mailboxChanges,
                    newMailEvents = newMailEvents,
                    requestUpdate = { updateCount++ },
                )

            // Initial unlocked emission does not trigger a cold-start widget update.
            runCurrent()
            assertEquals(0, updateCount)

            // Toggling App Lock ON updates immediately without waiting for isBooted or cold-start delay.
            settings.value = settings.value.copy(appLockEnabled = true)
            runCurrent()
            assertEquals(1, updateCount)

            // Toggling App Lock OFF also updates immediately.
            settings.value = settings.value.copy(appLockEnabled = false)
            runCurrent()
            assertEquals(2, updateCount)

            // Appearance & timeFormat changes update without waiting for isBooted; unrelated settings do not.
            settings.value = settings.value.copy(hapticsEnabled = false)
            runCurrent()
            assertEquals(2, updateCount)

            settings.value = settings.value.copy(timeFormat = TimeFormatPreference.H24)
            runCurrent()
            assertEquals(3, updateCount)

            // Mailbox changes before the 1500ms cold-start delay do not fire prematurely.
            isBooted.value = true
            mailboxChanges.tryEmit(setOf("mb-inbox"))
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(3, updateCount)

            // Past the 1500ms cold-start delay + 750ms debounce, initial booted state triggers once.
            advanceTimeBy(500L + PureMailWidgetObserver.MAILBOX_DEBOUNCE_MS + 1L)
            runCurrent()
            assertEquals(4, updateCount)

            // Rapid burst of mailbox unread update + mailboxChanges + newMailEvents coalesces into one update.
            mailboxes.value =
                listOf(
                    Mailbox(
                        id = "mb-inbox",
                        accountId = "acc-1",
                        name = "INBOX",
                        depth = 0,
                        role = MailboxRole.INBOX,
                        unreadCount = 3,
                    ),
                )
            advanceTimeBy(200L)
            mailboxChanges.tryEmit(setOf("mb-inbox"))
            advanceTimeBy(200L)
            newMailEvents.tryEmit(emptyList())
            advanceTimeBy(PureMailWidgetObserver.MAILBOX_DEBOUNCE_MS - 100L)
            runCurrent()
            assertEquals(4, updateCount)

            advanceTimeBy(101L)
            runCurrent()
            assertEquals(5, updateCount)

            jobs.forEach { it.cancel() }
        }
}
