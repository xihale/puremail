package top.xihale.puremail.widget

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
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
import org.w3c.dom.Element
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.accounts.EmailProvider
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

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
                loadStatus = WidgetLoadStatus.LOAD_ERROR,
                offlineNoticeAtEpochMillis = 1_797_600_000_000L,
                localeTag = "zh-CN",
            )

        val encoded = PureMailWidgetUpdater.encodeSnapshot(original)
        val decoded = PureMailWidgetUpdater.decodeSnapshot(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun decodeSnapshotDefaultsNewFieldsForLegacyJson() {
        val legacyJson =
            """{"isLocked":false,"hasAccounts":true,"unreadCount":3,"threads":[],"useDynamicColor":false,"pureDark":false}"""
        val decoded = PureMailWidgetUpdater.decodeSnapshot(legacyJson)
        assertNotNull(decoded)
        assertFalse(decoded!!.isSyncing)
        assertEquals(WidgetLoadStatus.OK, decoded.loadStatus)
        assertEquals(0L, decoded.offlineNoticeAtEpochMillis)
        assertEquals("", decoded.localeTag)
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
            "Apr 9, 2025",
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
            "2025年4月9日",
            PureMailWidgetUpdater.formatWidgetTimestamp(
                epochMillis = previousYearMillis,
                nowInstant = now,
                zoneId = zone,
                is24Hour = true,
                yesterdayLabel = "昨天",
                locale = Locale.SIMPLIFIED_CHINESE,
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
    fun offlineRefreshGuardSkipsSyncingAndRecordsOfflineNotice() =
        runTest {
            val dummyContext: Context = ContextWrapper(null)
            val syncingStates = mutableListOf<Boolean>()
            var enqueueCount = 0
            var offlineNoticeCount = 0

            RefreshInboxWidgetAction.executeRefreshAction(
                context = dummyContext,
                isOnline = { false },
                setSyncingState = { _, syncing -> syncingStates += syncing },
                enqueueImmediateSync = { enqueueCount++ },
                setOfflineNoticeState = { offlineNoticeCount++ },
            )

            assertTrue(syncingStates.isEmpty())
            assertEquals(0, enqueueCount)
            assertEquals(1, offlineNoticeCount)
        }

    @Test
    fun onlineRefreshSetsSyncingAndEnqueuesImmediateSync() =
        runTest {
            val dummyContext: Context = ContextWrapper(null)
            val syncingStates = mutableListOf<Boolean>()
            var enqueueCount = 0
            var offlineNoticeCount = 0

            RefreshInboxWidgetAction.executeRefreshAction(
                context = dummyContext,
                isOnline = { true },
                setSyncingState = { _, syncing -> syncingStates += syncing },
                enqueueImmediateSync = { enqueueCount++ },
                setOfflineNoticeState = { offlineNoticeCount++ },
            )

            assertEquals(listOf(true), syncingStates)
            assertEquals(1, enqueueCount)
            assertEquals(0, offlineNoticeCount)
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
                setOfflineNoticeState = {},
            )

            assertEquals(listOf(true, false), syncingStates)
        }

    @Test
    fun buildWidgetSnapshotRecordsLoadErrorOnBootFailure() =
        runTest {
            val snapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false, dynamicColor = true, pureDark = false),
                    isBooted = false,
                    bootRepository = { error("SQLite open failed") },
                    readAccounts = { emptyList() },
                    readMailboxes = { emptyList() },
                    listInboxThreads = { emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    onError = { _, _ -> },
                )

            assertFalse(snapshot.isLocked)
            assertEquals(WidgetLoadStatus.LOAD_ERROR, snapshot.loadStatus)
            assertTrue(snapshot.hasAccounts)
            assertTrue(snapshot.threads.isEmpty())
            assertEquals("en-US", snapshot.localeTag)
        }

    @Test
    fun buildWidgetSnapshotRecordsLoadErrorOnListThreadsFailure() =
        runTest {
            val account =
                Account(
                    id = "acc-1",
                    email = "alice@puremail.dev",
                    displayName = "Alice",
                    username = "alice@puremail.dev",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.puremail.dev", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.puremail.dev", 465, Security.TLS),
                    color = 0xFF1B66D8L,
                    authentication = Authentication.PASSWORD,
                )
            val inbox =
                Mailbox(
                    id = "mb-inbox",
                    accountId = "acc-1",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                    unreadCount = 4,
                )

            val snapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox) },
                    listInboxThreads = { error("Query timeout") },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.SIMPLIFIED_CHINESE,
                    onError = { _, _ -> },
                )

            assertFalse(snapshot.isLocked)
            assertEquals(WidgetLoadStatus.LOAD_ERROR, snapshot.loadStatus)
            assertTrue(snapshot.hasAccounts)
            assertEquals(4, snapshot.unreadCount)
            assertTrue(snapshot.threads.isEmpty())
            assertEquals("zh-CN", snapshot.localeTag)
        }

    @Test
    fun appLockTakesPrecedenceOverBootErrorAndOfflineNotice() =
        runTest {
            var bootCalled = false
            val snapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = true),
                    isBooted = false,
                    bootRepository = {
                        bootCalled = true
                        error("Should not boot while locked")
                    },
                    readAccounts = { emptyList() },
                    readMailboxes = { emptyList() },
                    listInboxThreads = { emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    onError = { _, _ -> },
                )

            assertFalse(bootCalled)
            assertTrue(snapshot.isLocked)
            assertEquals(WidgetLoadStatus.OK, snapshot.loadStatus)
            assertFalse(snapshot.hasActiveOfflineNotice())

            val lockedOfflineAttempt =
                PureMailWidgetUpdater.applyOfflineNoticeState(
                    snapshot = snapshot,
                    nowEpochMillis = 1_797_600_000_000L,
                )
            assertTrue(lockedOfflineAttempt.isLocked)
            assertEquals(0L, lockedOfflineAttempt.offlineNoticeAtEpochMillis)
            assertFalse(lockedOfflineAttempt.hasActiveOfflineNotice(nowEpochMillis = 1_797_600_000_000L))
        }

    @Test
    fun offlineNoticePreservesCachedThreadsExpiresAndClearsOnSync() {
        val startEpochMs = 1_797_600_000_000L
        val cachedThread =
            WidgetThreadItem(
                threadId = "t-1",
                mailboxId = "mb-inbox",
                sender = "Alice Chen",
                subject = "Q4 Design Review",
                timestampLabel = "09:42",
                isUnread = true,
            )
        val base =
            PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = true,
                unreadCount = 3,
                threads = listOf(cachedThread),
                isSyncing = true,
                syncStartedAtEpochMillis = startEpochMs - 5_000L,
            )

        val offline =
            PureMailWidgetUpdater.applyOfflineNoticeState(
                snapshot = base,
                nowEpochMillis = startEpochMs,
            )
        assertFalse(offline.isSyncing)
        assertEquals(0L, offline.syncStartedAtEpochMillis)
        assertEquals(startEpochMs, offline.offlineNoticeAtEpochMillis)
        assertEquals(listOf(cachedThread), offline.threads)
        assertEquals(3, offline.unreadCount)

        // Active within expiry window.
        assertTrue(offline.hasActiveOfflineNotice(nowEpochMillis = startEpochMs))
        assertTrue(offline.hasActiveOfflineNotice(nowEpochMillis = startEpochMs + PureMailWidgetUpdater.OFFLINE_NOTICE_EXPIRY_MS))

        // Expired past expiry window or on clock rollback.
        assertFalse(offline.hasActiveOfflineNotice(nowEpochMillis = startEpochMs + PureMailWidgetUpdater.OFFLINE_NOTICE_EXPIRY_MS + 1L))
        assertFalse(offline.hasActiveOfflineNotice(nowEpochMillis = startEpochMs - 1L))

        // Suppressed when loadStatus is LOAD_ERROR.
        assertFalse(offline.copy(loadStatus = WidgetLoadStatus.LOAD_ERROR).hasActiveOfflineNotice(nowEpochMillis = startEpochMs))

        // Starting an online sync clears the offline notice immediately.
        val syncing =
            PureMailWidgetUpdater.applySyncingState(
                snapshot = offline,
                isSyncing = true,
                nowEpochMillis = startEpochMs + 1_000L,
            )
        assertEquals(0L, syncing.offlineNoticeAtEpochMillis)
        assertFalse(syncing.hasActiveOfflineNotice(nowEpochMillis = startEpochMs + 1_000L))
    }

    @Test
    fun resolveInitialSnapshotReloadsWhenCachedLocaleDiffers() =
        runTest {
            val cachedEn =
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 2,
                    localeTag = "en-US",
                )
            val freshZh =
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 2,
                    localeTag = "zh-CN",
                )
            val cachedJson = PureMailWidgetUpdater.encodeSnapshot(cachedEn)

            var freshLoadsForSameLocale = 0
            val sameLocale =
                PureMailInboxWidget.resolveInitialSnapshot(
                    readCachedJson = { cachedJson },
                    loadFreshSnapshot = {
                        freshLoadsForSameLocale++
                        freshZh
                    },
                    currentLocaleTag = "en-US",
                )
            assertEquals(cachedEn, sameLocale)
            assertEquals(0, freshLoadsForSameLocale)

            var freshLoadsForChangedLocale = 0
            val changedLocale =
                PureMailInboxWidget.resolveInitialSnapshot(
                    readCachedJson = { cachedJson },
                    loadFreshSnapshot = {
                        freshLoadsForChangedLocale++
                        freshZh
                    },
                    currentLocaleTag = "zh-CN",
                )
            assertEquals(freshZh, changedLocale)
            assertEquals(1, freshLoadsForChangedLocale)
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
            val localeTag = MutableStateFlow("en-US")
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
                    localeTag = localeTag,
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

            // Locale switches trigger an immediate widget snapshot rebuild.
            localeTag.value = "zh-CN"
            runCurrent()
            assertEquals(4, updateCount)

            // Mailbox changes before the 1500ms cold-start delay do not fire prematurely.
            isBooted.value = true
            mailboxChanges.tryEmit(setOf("mb-inbox"))
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(4, updateCount)

            // Past the 1500ms cold-start delay + 750ms debounce, initial booted state triggers once.
            advanceTimeBy(500L + PureMailWidgetObserver.MAILBOX_DEBOUNCE_MS + 1L)
            runCurrent()
            assertEquals(5, updateCount)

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
            assertEquals(5, updateCount)

            advanceTimeBy(101L)
            runCurrent()
            assertEquals(6, updateCount)

            jobs.forEach { it.cancel() }
        }

    @Test
    fun buildWidgetSnapshotLoadsPerScopeUnreadCountAndThreads() =
        runTest {
            val workAccount =
                Account(
                    id = "acc-work",
                    email = "alex@acme.dev",
                    displayName = "Work",
                    username = "alex@acme.dev",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.acme.dev", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.acme.dev", 465, Security.TLS),
                    color = 0xFF1B66D8L,
                    authentication = Authentication.PASSWORD,
                )
            val personalAccount =
                Account(
                    id = "acc-personal",
                    email = "alex@gmail.com",
                    displayName = "Personal",
                    username = "alex@gmail.com",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.gmail.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.gmail.com", 465, Security.TLS),
                    color = 0xFF10B981L,
                    authentication = Authentication.GOOGLE,
                )
            val workInbox =
                Mailbox(
                    id = "mb-work-inbox",
                    accountId = "acc-work",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                    unreadCount = 3,
                )
            val workReceipts =
                Mailbox(
                    id = "mb-work-receipts",
                    accountId = "acc-work",
                    name = "Receipts",
                    depth = 0,
                    role = null,
                    unreadCount = 1,
                )
            val personalInbox =
                Mailbox(
                    id = "mb-personal-inbox",
                    accountId = "acc-personal",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                    unreadCount = 4,
                )
            val recordedScopes = mutableListOf<ThreadScope>()
            val workThread =
                ThreadSummary(
                    key = "k-work",
                    threadId = "t-work-1",
                    mailboxId = "mb-work-inbox",
                    accountId = "acc-work",
                    latest =
                        EmailSummary(
                            id = "e-work-1",
                            accountId = "acc-work",
                            threadId = "t-work-1",
                            subject = "Q4 Roadmap Review",
                            from = listOf(Address(name = "Sarah Chen", email = "sarah@acme.dev")),
                            receivedAt = 1_797_600_000_000.0,
                        ),
                    messageCount = 1,
                    unreadCount = 1,
                    isFlagged = false,
                    hasAttachment = false,
                    lastReceivedAt = 1_797_600_000_000.0,
                    category = Category.PRIMARY,
                )

            // 1. Unified scope sums both INBOX unread counts (3 + 4 = 7).
            val unifiedSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(workAccount, personalAccount) },
                    readMailboxes = { listOf(workInbox, workReceipts, personalInbox) },
                    listThreads = { scope, _ ->
                        recordedScopes += scope
                        listOf(workThread)
                    },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig = WidgetScopeConfig.Unified,
                    appWidgetId = 10,
                    unifiedTitle = "Inbox",
                )
            assertEquals(WidgetLoadStatus.OK, unifiedSnapshot.loadStatus)
            assertEquals(WidgetScopeType.UNIFIED, unifiedSnapshot.scopeType)
            assertEquals(7, unifiedSnapshot.unreadCount)
            assertEquals("Inbox", unifiedSnapshot.displayTitle)
            assertEquals("", unifiedSnapshot.accountSubtitle)
            assertNull(unifiedSnapshot.accountId)
            assertNull(unifiedSnapshot.mailboxId)
            assertEquals(10, unifiedSnapshot.appWidgetId)
            assertEquals(ThreadScope.Unified, recordedScopes.last())

            // 2. Scoped mailbox computes unread count & title for that exact folder only.
            val receiptsSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(workAccount, personalAccount) },
                    readMailboxes = { listOf(workInbox, workReceipts, personalInbox) },
                    listThreads = { scope, _ ->
                        recordedScopes += scope
                        listOf(workThread.copy(mailboxId = "mb-work-receipts"))
                    },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig =
                        WidgetScopeConfig(
                            scopeType = WidgetScopeType.MAILBOX,
                            accountId = "acc-work",
                            mailboxId = "mb-work-receipts",
                        ),
                    appWidgetId = 11,
                    unifiedTitle = "Inbox",
                )
            assertEquals(WidgetLoadStatus.OK, receiptsSnapshot.loadStatus)
            assertEquals(WidgetScopeType.MAILBOX, receiptsSnapshot.scopeType)
            assertEquals(1, receiptsSnapshot.unreadCount)
            assertEquals("Work · Receipts", receiptsSnapshot.displayTitle)
            assertEquals("alex@acme.dev", receiptsSnapshot.accountSubtitle)
            assertEquals("acc-work", receiptsSnapshot.accountId)
            assertEquals("mb-work-receipts", receiptsSnapshot.mailboxId)
            assertEquals(11, receiptsSnapshot.appWidgetId)
            assertEquals(ThreadScope.Mailbox("mb-work-receipts"), recordedScopes.last())

            // 3. Custom title overrides default scoped title while retaining account subtitle.
            val customTitleSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(workAccount) },
                    readMailboxes = { listOf(workInbox) },
                    listThreads = { _, _ -> emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig =
                        WidgetScopeConfig(
                            scopeType = WidgetScopeType.MAILBOX,
                            accountId = "acc-work",
                            mailboxId = "mb-work-inbox",
                            customTitle = "Acme Urgent",
                        ),
                    appWidgetId = 12,
                )
            assertEquals("Acme Urgent", customTitleSnapshot.displayTitle)
            assertEquals("alex@acme.dev", customTitleSnapshot.accountSubtitle)
        }

    @Test
    fun buildWidgetSnapshotReturnsScopeUnavailableWhenPinnedMailboxOrAccountDeleted() =
        runTest {
            val remainingAccount =
                Account(
                    id = "acc-personal",
                    email = "alex@gmail.com",
                    displayName = "Personal",
                    username = "alex@gmail.com",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.gmail.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.gmail.com", 465, Security.TLS),
                    color = 0xFF10B981L,
                    authentication = Authentication.GOOGLE,
                )
            val remainingInbox =
                Mailbox(
                    id = "mb-personal-inbox",
                    accountId = "acc-personal",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                    unreadCount = 9,
                )
            var listThreadsCalled = false

            val snapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(remainingAccount) },
                    readMailboxes = { listOf(remainingInbox) },
                    listThreads = { _, _ ->
                        listThreadsCalled = true
                        emptyList()
                    },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig =
                        WidgetScopeConfig(
                            scopeType = WidgetScopeType.MAILBOX,
                            accountId = "acc-work",
                            mailboxId = "mb-work-deleted",
                            customTitle = "Work · VIP",
                        ),
                    appWidgetId = 25,
                )

            assertFalse(listThreadsCalled)
            assertEquals(WidgetLoadStatus.SCOPE_UNAVAILABLE, snapshot.loadStatus)
            assertEquals(0, snapshot.unreadCount)
            assertTrue(snapshot.threads.isEmpty())
            assertNull(snapshot.accountId)
            assertNull(snapshot.mailboxId)
            assertEquals("", snapshot.accountSubtitle)
            assertEquals(25, snapshot.appWidgetId)
            // Unavailable widgets do not enter syncing or offline states.
            assertFalse(PureMailWidgetUpdater.applySyncingState(snapshot, isSyncing = true).isSyncing)
            assertEquals(0L, PureMailWidgetUpdater.applyOfflineNoticeState(snapshot).offlineNoticeAtEpochMillis)
        }

    @Test
    fun appLockRedactsScopedWidgetMetadata() =
        runTest {
            val snapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = true),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { emptyList() },
                    readMailboxes = { emptyList() },
                    listThreads = { _, _ -> emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig =
                        WidgetScopeConfig(
                            scopeType = WidgetScopeType.MAILBOX,
                            accountId = "acc-work",
                            mailboxId = "mb-work-inbox",
                            customTitle = "Secret Project",
                        ),
                    appWidgetId = 31,
                )

            assertTrue(snapshot.isLocked)
            assertEquals("", snapshot.displayTitle)
            assertEquals("", snapshot.accountSubtitle)
            assertNull(snapshot.accountId)
            assertNull(snapshot.mailboxId)
            assertEquals(0, snapshot.unreadCount)
            assertTrue(snapshot.threads.isEmpty())
        }

    @Test
    fun scopeConfigDataStorePreferencesRoundTripAndLegacyDefaultsToUnified() {
        // Legacy widget with no scope keys defaults seamlessly to Unified.
        assertEquals(WidgetScopeConfig.Unified, PureMailWidgetUpdater.readScopeConfig(emptyPreferences()))

        val prefs = mutablePreferencesOf()
        val mailboxConfig =
            WidgetScopeConfig(
                scopeType = WidgetScopeType.MAILBOX,
                accountId = "acc-work",
                mailboxId = "mb-vip",
                customTitle = "VIP Mail",
            )
        PureMailWidgetUpdater.writeScopeConfig(prefs, mailboxConfig)
        assertEquals(mailboxConfig, PureMailWidgetUpdater.readScopeConfig(prefs))

        // Switching back to Unified clears accountId and mailboxId keys.
        PureMailWidgetUpdater.writeScopeConfig(prefs, WidgetScopeConfig.Unified)
        assertEquals(WidgetScopeConfig.Unified, PureMailWidgetUpdater.readScopeConfig(prefs))
        assertNull(prefs[PureMailWidgetUpdater.KEY_SCOPE_ACCOUNT_ID])
        assertNull(prefs[PureMailWidgetUpdater.KEY_SCOPE_MAILBOX_ID])
        assertNull(prefs[PureMailWidgetUpdater.KEY_SCOPE_TITLE])
    }

    @Test
    fun resolveInitialSnapshotInvalidatesCacheWhenScopeOrWidgetIdChanges() =
        runTest {
            val cachedUnified =
                PureMailWidgetSnapshot(
                    hasAccounts = true,
                    unreadCount = 5,
                    localeTag = "en-US",
                    scopeType = WidgetScopeType.UNIFIED,
                    appWidgetId = 10,
                )
            val freshScoped =
                PureMailWidgetSnapshot(
                    hasAccounts = true,
                    unreadCount = 2,
                    localeTag = "en-US",
                    scopeType = WidgetScopeType.MAILBOX,
                    accountId = "acc-work",
                    mailboxId = "mb-work-inbox",
                    displayTitle = "Work · Inbox",
                    appWidgetId = 10,
                )
            val cachedJson = PureMailWidgetUpdater.encodeSnapshot(cachedUnified)

            var loads = 0
            val resolved =
                PureMailInboxWidget.resolveInitialSnapshot(
                    readCachedJson = { cachedJson },
                    loadFreshSnapshot = {
                        loads++
                        freshScoped
                    },
                    currentLocaleTag = "en-US",
                    scopeConfig =
                        WidgetScopeConfig(
                            scopeType = WidgetScopeType.MAILBOX,
                            accountId = "acc-work",
                            mailboxId = "mb-work-inbox",
                        ),
                    appWidgetId = 10,
                )
            assertEquals(freshScoped, resolved)
            assertEquals(1, loads)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun widgetObserverReactsToCustomFolderUnreadChanges() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val settingsLoaded = MutableStateFlow(true)
            val settings = MutableStateFlow(UserSettings(appLockEnabled = false))
            val isBooted = MutableStateFlow(true)
            val accounts = MutableStateFlow<List<Account>>(emptyList())
            val customFolder =
                Mailbox(
                    id = "mb-vip",
                    accountId = "acc-1",
                    name = "VIP",
                    depth = 0,
                    role = null,
                    unreadCount = 1,
                )
            val mailboxes = MutableStateFlow(listOf(customFolder))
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

            // Wait past cold start + initial booted debounce.
            advanceTimeBy(PureMailWidgetObserver.COLD_START_DELAY_MS + PureMailWidgetObserver.MAILBOX_DEBOUNCE_MS + 1L)
            runCurrent()
            assertEquals(1, updateCount)

            // Mutate unread count on a non-INBOX custom folder.
            mailboxes.value = listOf(customFolder.copy(unreadCount = 2))
            advanceTimeBy(PureMailWidgetObserver.MAILBOX_DEBOUNCE_MS + 1L)
            runCurrent()
            assertEquals(2, updateCount)

            jobs.forEach { it.cancel() }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun widgetObserverReactsToConversationViewToggle() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val settingsLoaded = MutableStateFlow(true)
            val settings = MutableStateFlow(UserSettings(appLockEnabled = false, conversationView = true))
            val isBooted = MutableStateFlow(true)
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

            runCurrent()
            assertEquals(0, updateCount)

            settings.value = settings.value.copy(conversationView = false)
            runCurrent()
            assertEquals(1, updateCount)

            settings.value = settings.value.copy(conversationView = true)
            runCurrent()
            assertEquals(2, updateCount)

            jobs.forEach { it.cancel() }
        }

    @Test
    fun buildWidgetSnapshotPopulatesFocusedEmailIdOnlyWhenConversationViewDisabled() =
        runTest {
            val account =
                Account(
                    id = "acc-1",
                    email = "me@example.com",
                    displayName = "Me",
                    username = "me@example.com",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                    color = 0L,
                    authentication = Authentication.PASSWORD,
                )
            val inbox =
                Mailbox(
                    id = "mb-1",
                    accountId = "acc-1",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                    unreadCount = 2,
                )
            val threadA =
                ThreadSummary(
                    key = "mb-1:email:e-2",
                    threadId = "t-201",
                    accountId = "acc-1",
                    mailboxId = "mb-1",
                    latest =
                        EmailSummary(
                            id = "e-2",
                            accountId = "acc-1",
                            threadId = "t-201",
                            subject = "Sibling 2",
                            from = listOf(Address("Alice", "alice@example.com")),
                            receivedAt = 1_700_000_000_000.0,
                            preview = "Second",
                        ),
                    messageCount = 1,
                    unreadCount = 1,
                    isFlagged = false,
                    hasAttachment = false,
                    lastReceivedAt = 1_700_000_000_000.0,
                    category = Category.PRIMARY,
                )
            val threadB =
                threadA.copy(
                    key = "mb-1:email:e-1",
                    latest = threadA.latest.copy(id = "e-1", subject = "Sibling 1"),
                )

            val unthreadedSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false, conversationView = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox) },
                    listInboxThreads = { listOf(threadA, threadB) },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown",
                    noSubject = "(No subject)",
                    nowInstant = Instant.ofEpochMilli(1_700_000_000_000L),
                    zoneId = ZoneId.of("UTC"),
                    locale = Locale.US,
                )
            assertEquals(listOf("e-2", "e-1"), unthreadedSnapshot.threads.map { it.focusedEmailId })

            val groupedSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false, conversationView = true),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox) },
                    listInboxThreads = { listOf(threadA) },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown",
                    noSubject = "(No subject)",
                    nowInstant = Instant.ofEpochMilli(1_700_000_000_000L),
                    zoneId = ZoneId.of("UTC"),
                    locale = Locale.US,
                )
            assertEquals(listOf<String?>(null), groupedSnapshot.threads.map { it.focusedEmailId })
        }

    @Test
    fun decodeSnapshotDefaultsFocusedEmailIdToNullForLegacyThreadItemJson() {
        val legacyJson =
            """{"isLocked":false,"hasAccounts":true,"unreadCount":1,"threads":[{"threadId":"t-1","mailboxId":"m-1","sender":"Alice","subject":"Hello","timestampLabel":"09:00","isUnread":true}],"useDynamicColor":false,"pureDark":false}"""
        val decoded = PureMailWidgetUpdater.decodeSnapshot(legacyJson)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.threads.size)
        assertNull(decoded.threads.single().focusedEmailId)
    }

    @Test
    fun buildOpenThreadUriStringDistinguishesSiblingEmailsAndPreservesLegacyGroupedUri() {
        val groupedUri =
            PureMailWidgetIntents.buildOpenThreadUriString(
                mailboxId = "mb-1",
                threadId = "t-201",
                focusedEmailId = null,
                encode = { it },
            )
        assertEquals("puremail-widget://thread/mb-1/t-201", groupedUri)

        val sibling1Uri =
            PureMailWidgetIntents.buildOpenThreadUriString(
                mailboxId = "mb-1",
                threadId = "t-201",
                focusedEmailId = "e-101",
                encode = { it },
            )
        val sibling2Uri =
            PureMailWidgetIntents.buildOpenThreadUriString(
                mailboxId = "mb-1",
                threadId = "t-201",
                focusedEmailId = "e-102",
                encode = { it },
            )
        assertEquals("puremail-widget://thread/mb-1/t-201/e-101", sibling1Uri)
        assertEquals("puremail-widget://thread/mb-1/t-201/e-102", sibling2Uri)
        assertFalse(sibling1Uri == sibling2Uri)
    }

    @Test
    fun inferEmailProviderMatchesKnownProvidersAndCustomImap() {
        fun accountWith(
            email: String,
            imapHost: String,
            auth: Authentication = Authentication.PASSWORD,
        ) = Account(
            id = "acc",
            email = email,
            displayName = email,
            username = email,
            smtpUsername = null,
            imap = ServerEndpoint(imapHost, 993, Security.TLS),
            smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            color = 0L,
            authentication = auth,
        )

        assertEquals(EmailProvider.GOOGLE, inferEmailProvider(accountWith("a@gmail.com", "imap.gmail.com")))
        assertEquals(EmailProvider.MICROSOFT, inferEmailProvider(accountWith("a@outlook.com", "outlook.office365.com")))
        assertEquals(EmailProvider.QQ_MAIL, inferEmailProvider(accountWith("a@qq.com", "imap.qq.com")))
        assertEquals(EmailProvider.NETEASE_163, inferEmailProvider(accountWith("a@163.com", "imap.163.com")))
        assertEquals(EmailProvider.FASTMAIL, inferEmailProvider(accountWith("a@fastmail.com", "imap.fastmail.com")))
        assertEquals(EmailProvider.ICLOUD, inferEmailProvider(accountWith("a@icloud.com", "imap.mail.me.com")))
        assertEquals(EmailProvider.CUSTOM, inferEmailProvider(accountWith("alex@acme.dev", "imap.acme.dev")))
    }

    @Test
    fun resolveInitialWidgetConfigStateResetsDeletedFolderAndClearsStaleTitle() {
        val workAccount =
            Account(
                id = "acc-work",
                email = "alex@acme.dev",
                displayName = "Work",
                username = "alex@acme.dev",
                smtpUsername = null,
                imap = ServerEndpoint("imap.acme.dev", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.acme.dev", 465, Security.TLS),
                color = 0xFF1B66D8L,
                authentication = Authentication.PASSWORD,
            )
        val workInbox =
            Mailbox(
                id = "mb-work-inbox",
                accountId = "acc-work",
                name = "INBOX",
                depth = 0,
                role = MailboxRole.INBOX,
                unreadCount = 2,
            )
        val nonSelectableFolder =
            Mailbox(
                id = "mb-noselect",
                accountId = "acc-work",
                name = "Projects",
                depth = 0,
                role = null,
                selectable = false,
            )

        // 1. Deleted mailbox falls back to Unified, clears stale customTitle, and flags notice.
        val deletedState =
            resolveInitialWidgetConfigState(
                existingConfig =
                    WidgetScopeConfig(
                        scopeType = WidgetScopeType.MAILBOX,
                        accountId = "acc-work",
                        mailboxId = "mb-deleted",
                        customTitle = "Old VIP Label",
                    ),
                accounts = listOf(workAccount),
                mailboxes = listOf(workInbox),
                unifiedDefaultLabel = "All Inboxes",
                mailboxDisplayNameResolver = { it.name },
                scopedTitleFormat = { acc, folder -> "$acc · $folder" },
            )
        assertEquals(SelectedWidgetScope.Unified, deletedState.scope)
        assertEquals("All Inboxes", deletedState.labelText)
        assertFalse(deletedState.hasCustomLabel)
        assertTrue(deletedState.folderWasRemoved)

        // 2. Missing account or non-selectable folder also falls back cleanly with notice.
        val nonSelectableState =
            resolveInitialWidgetConfigState(
                existingConfig =
                    WidgetScopeConfig(
                        scopeType = WidgetScopeType.MAILBOX,
                        accountId = "acc-work",
                        mailboxId = "mb-noselect",
                        customTitle = "Projects",
                    ),
                accounts = listOf(workAccount),
                mailboxes = listOf(workInbox, nonSelectableFolder),
                unifiedDefaultLabel = "All Inboxes",
                mailboxDisplayNameResolver = { it.name },
                scopedTitleFormat = { acc, folder -> "$acc · $folder" },
            )
        assertEquals(SelectedWidgetScope.Unified, nonSelectableState.scope)
        assertEquals("All Inboxes", nonSelectableState.labelText)
        assertFalse(nonSelectableState.hasCustomLabel)
        assertTrue(nonSelectableState.folderWasRemoved)

        // 3. Valid mailbox preserves selection and custom title without showing removal notice.
        val validFolderState =
            resolveInitialWidgetConfigState(
                existingConfig =
                    WidgetScopeConfig(
                        scopeType = WidgetScopeType.MAILBOX,
                        accountId = "acc-work",
                        mailboxId = "mb-work-inbox",
                        customTitle = "Urgent Work",
                    ),
                accounts = listOf(workAccount),
                mailboxes = listOf(workInbox),
                unifiedDefaultLabel = "All Inboxes",
                mailboxDisplayNameResolver = { "Inbox" },
                scopedTitleFormat = { acc, folder -> "$acc · $folder" },
            )
        assertEquals(SelectedWidgetScope.Folder("acc-work", "mb-work-inbox"), validFolderState.scope)
        assertEquals("Urgent Work", validFolderState.labelText)
        assertTrue(validFolderState.hasCustomLabel)
        assertFalse(validFolderState.folderWasRemoved)

        // 4. Unified config preserves custom title and does not show removal notice.
        val unifiedCustomState =
            resolveInitialWidgetConfigState(
                existingConfig =
                    WidgetScopeConfig(
                        scopeType = WidgetScopeType.UNIFIED,
                        customTitle = "My Mail",
                    ),
                accounts = listOf(workAccount),
                mailboxes = listOf(workInbox),
                unifiedDefaultLabel = "All Inboxes",
                mailboxDisplayNameResolver = { it.name },
                scopedTitleFormat = { acc, folder -> "$acc · $folder" },
            )
        assertEquals(SelectedWidgetScope.Unified, unifiedCustomState.scope)
        assertEquals("My Mail", unifiedCustomState.labelText)
        assertTrue(unifiedCustomState.hasCustomLabel)
        assertFalse(unifiedCustomState.folderWasRemoved)
    }

    @Test
    fun executeWidgetConfigSaveOnlyInvokesOnSuccessWhenPersistenceSucceeds() =
        runTest {
            var successCount = 0
            var failureMessage: String? = null

            val failed =
                executeWidgetConfigSave(
                    persist = { error("Glance ID lookup failed") },
                    onSuccess = { successCount++ },
                    onFailure = { failureMessage = it.message },
                )
            assertFalse(failed)
            assertEquals(0, successCount)
            assertEquals("Glance ID lookup failed", failureMessage)

            val succeeded =
                executeWidgetConfigSave(
                    persist = {},
                    onSuccess = { successCount++ },
                    onFailure = { failureMessage = "unexpected" },
                )
            assertTrue(succeeded)
            assertEquals(1, successCount)
            assertEquals("Glance ID lookup failed", failureMessage)
        }

    @Test
    fun buildWidgetSnapshotTracksInboxVsNonInboxScopeAndSelectsScopeAwareStrings() =
        runTest {
            val account =
                Account(
                    id = "acc-1",
                    email = "alex@acme.dev",
                    displayName = "Work",
                    username = "alex@acme.dev",
                    smtpUsername = null,
                    imap = ServerEndpoint("imap.acme.dev", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.acme.dev", 465, Security.TLS),
                    color = 0xFF1B66D8L,
                    authentication = Authentication.PASSWORD,
                )
            val inbox =
                Mailbox(
                    id = "mb-inbox",
                    accountId = "acc-1",
                    name = "INBOX",
                    depth = 0,
                    role = MailboxRole.INBOX,
                )
            val sent =
                Mailbox(
                    id = "mb-sent",
                    accountId = "acc-1",
                    name = "Sent",
                    depth = 0,
                    role = MailboxRole.SENT,
                )
            val custom =
                Mailbox(
                    id = "mb-custom",
                    accountId = "acc-1",
                    name = "Receipts",
                    depth = 0,
                    role = null,
                )

            val unifiedSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox, sent, custom) },
                    listThreads = { _, _ -> emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig = WidgetScopeConfig.Unified,
                    unifiedTitle = "All Inboxes",
                )
            assertTrue(unifiedSnapshot.isInboxScope)
            assertEquals("All Inboxes", unifiedSnapshot.displayTitle)

            val inboxSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox, sent, custom) },
                    listThreads = { _, _ -> emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig = WidgetScopeConfig(WidgetScopeType.MAILBOX, "acc-1", "mb-inbox"),
                )
            assertTrue(inboxSnapshot.isInboxScope)

            val sentSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox, sent, custom) },
                    listThreads = { _, _ -> emptyList() },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig = WidgetScopeConfig(WidgetScopeType.MAILBOX, "acc-1", "mb-sent"),
                )
            assertFalse(sentSnapshot.isInboxScope)

            val customErrorSnapshot =
                PureMailWidgetUpdater.buildWidgetSnapshot(
                    settingsLoaded = true,
                    settings = UserSettings(appLockEnabled = false),
                    isBooted = true,
                    bootRepository = {},
                    readAccounts = { listOf(account) },
                    readMailboxes = { listOf(inbox, sent, custom) },
                    listThreads = { _, _ -> error("Query failed") },
                    is24Hour = true,
                    yesterdayLabel = "Yesterday",
                    unknownSender = "Unknown sender",
                    noSubject = "(No subject)",
                    locale = Locale.US,
                    scopeConfig = WidgetScopeConfig(WidgetScopeType.MAILBOX, "acc-1", "mb-custom"),
                    onError = { _, _ -> },
                )
            assertEquals(WidgetLoadStatus.LOAD_ERROR, customErrorSnapshot.loadStatus)
            assertFalse(customErrorSnapshot.isInboxScope)

            assertEquals(R.string.widget_empty_title, PureMailInboxWidget.emptyTitleResForScope(true))
            assertEquals(R.string.widget_empty_folder_title, PureMailInboxWidget.emptyTitleResForScope(false))
            assertEquals(R.string.widget_load_error_title, PureMailInboxWidget.loadErrorTitleResForScope(true))
            assertEquals(R.string.widget_load_error_folder_title, PureMailInboxWidget.loadErrorTitleResForScope(false))

            // Legacy JSON without isInboxScope defaults to true for backward compatibility.
            val legacyDecoded =
                PureMailWidgetUpdater.decodeSnapshot(
                    """{"isLocked":false,"hasAccounts":true,"unreadCount":0,"threads":[]}""",
                )
            assertNotNull(legacyDecoded)
            assertTrue(legacyDecoded!!.isInboxScope)
        }

    @Test
    fun enAndZhWidgetStringsMaintainExactKeyPluralAndFormatSpecifierParity() {
        val enFile = resolveWidgetStringsFile("values/strings_widget.xml")
        val zhFile = resolveWidgetStringsFile("values-zh/strings_widget.xml")

        val enStrings = parseXmlStrings(enFile)
        val zhStrings = parseXmlStrings(zhFile)

        assertEquals("Keys missing in values-zh/strings_widget.xml", emptySet<String>(), enStrings.keys - zhStrings.keys)
        assertEquals("Extra keys in values-zh/strings_widget.xml", emptySet<String>(), zhStrings.keys - enStrings.keys)

        val formatSpecifierRegex = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]""")
        for ((key, enValue) in enStrings) {
            val zhValue = zhStrings.getValue(key)
            val enSpecs =
                formatSpecifierRegex
                    .findAll(enValue)
                    .map { it.value }
                    .sorted()
                    .toList()
            val zhSpecs =
                formatSpecifierRegex
                    .findAll(zhValue)
                    .map { it.value }
                    .sorted()
                    .toList()
            assertEquals("Format specifiers mismatch for widget string key '$key'", enSpecs, zhSpecs)
        }

        val enPlurals = parseXmlPlurals(enFile)
        val zhPlurals = parseXmlPlurals(zhFile)
        assertEquals("Plurals missing in values-zh/strings_widget.xml", emptySet<String>(), enPlurals - zhPlurals)
        assertEquals("Extra plurals in values-zh/strings_widget.xml", emptySet<String>(), zhPlurals - enPlurals)
    }

    private fun resolveWidgetStringsFile(relativePath: String): File {
        val candidates =
            listOf(
                File("src/main/res/$relativePath"),
                File("app/src/main/res/$relativePath"),
            )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from working directory ${File(".").absolutePath}")
    }

    private fun parseXmlStrings(file: File): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            result[element.getAttribute("name")] = element.textContent
        }
        return result
    }

    private fun parseXmlPlurals(file: File): Set<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("plurals")
        val result = linkedSetOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            result += element.getAttribute("name")
        }
        return result
    }
}
