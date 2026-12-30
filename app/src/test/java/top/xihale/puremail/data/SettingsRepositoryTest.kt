package top.xihale.puremail.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.ui.components.SyncBatteryWarning
import top.xihale.puremail.ui.components.SyncIntervalOptions
import java.io.File
import java.nio.file.Files

class SettingsRepositoryTest {
    @Test
    fun `updates theme, dynamic color, reading, swipe, and notification preferences`() =
        runTest {
            val repo = InMemorySettingsRepository()

            assertEquals(ThemePreference.SYSTEM, repo.settings.value.themePreference)
            assertFalse(repo.settings.value.dynamicColor)
            assertEquals(NotificationTriageAction.ARCHIVE, repo.settings.value.notificationPrimaryAction)

            repo.setThemePreference(ThemePreference.DARK)
            repo.setDynamicColor(true)
            repo.setPureDark(true)
            repo.setLoadRemoteImages(true)
            repo.setSwipeLeft(SwipeAction.DELETE)
            repo.setSwipeRight(SwipeAction.FLAG)
            repo.setAccountSilenced("acc-1", true)
            repo.setNotificationCategories(setOf(Category.PRIMARY))
            repo.setNotificationPrimaryAction(NotificationTriageAction.DELETE)

            val current = repo.settings.value
            assertEquals(ThemePreference.DARK, current.themePreference)
            assertTrue(current.dynamicColor)
            assertTrue(current.pureDark)
            assertTrue(current.loadRemoteImages)
            assertEquals(SwipeAction.DELETE, current.swipeLeft)
            assertEquals(SwipeAction.FLAG, current.swipeRight)
            assertTrue("acc-1" in current.silencedAccountIds)
            assertEquals(setOf(Category.PRIMARY), current.notificationCategories)
            assertEquals(NotificationTriageAction.DELETE, current.notificationPrimaryAction)
        }

    @Test
    fun `signatures, collapsed sections, filters, and resetAll behave deterministically`() =
        runTest {
            val repo = InMemorySettingsRepository()

            repo.setSignature("acc-1", "Best,\nAlex")
            assertEquals("Best,\nAlex", repo.settings.value.signatures["acc-1"])

            repo.setSignature("acc-1", "   ")
            assertNull(repo.settings.value.signatures["acc-1"])

            repo.toggleCollapsed("acc-1")
            assertTrue("acc-1" in repo.settings.value.collapsedIds)
            repo.toggleCollapsed("acc-1")
            assertFalse("acc-1" in repo.settings.value.collapsedIds)

            val criteria = FilterCriteria(unread = true, withAttachment = true)
            repo.setFilter(criteria)
            assertTrue(repo.settings.value.filterEnabled)
            assertTrue(repo.settings.value.filterCriteria.unread)
            assertTrue(
                repo.settings.value.filterCriteria
                    .toThreadFilter()
                    .withAttachment,
            )

            repo.clearFilter()
            assertFalse(repo.settings.value.filterEnabled)
            assertTrue(
                repo.settings.value.filterCriteria
                    .isEmpty(),
            )

            repo.setReduceMotion(true)
            repo.resetAll()
            assertEquals(UserSettings(), repo.settings.value)
        }

    @Test
    fun `setup guide choices persist notification, background sync, and completion state`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertFalse(repo.settings.value.setupGuideCompleted)
            assertTrue(repo.settings.value.backgroundSyncEnabled)

            repo.applySetupGuideChoices(
                notificationsEnabled = true,
                backgroundSyncEnabled = false,
                pushEnabled = false,
            )
            val afterUnifiedPush = repo.settings.value
            assertTrue(afterUnifiedPush.setupGuideCompleted)
            assertTrue(afterUnifiedPush.notificationsEnabled)
            assertFalse(afterUnifiedPush.backgroundSyncEnabled)
            assertFalse(afterUnifiedPush.pushEnabled)

            repo.setBackgroundSyncEnabled(true)
            assertTrue(repo.settings.value.backgroundSyncEnabled)

            repo.setSetupGuideCompleted(false)
            assertFalse(repo.settings.value.setupGuideCompleted)
        }

    @Test
    fun `setMailDeliveryMode updates push and background sync flags atomically`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(MailDeliveryMode.PERIODIC, repo.settings.value.selectedMailDeliveryMode)
            assertTrue(repo.settings.value.backgroundSyncEnabled)
            assertFalse(repo.settings.value.pushEnabled)

            repo.setMailDeliveryMode(MailDeliveryMode.INSTANT)
            assertEquals(MailDeliveryMode.INSTANT, repo.settings.value.selectedMailDeliveryMode)
            assertTrue(repo.settings.value.pushEnabled)
            assertFalse(repo.settings.value.backgroundSyncEnabled)

            repo.setMailDeliveryMode(MailDeliveryMode.PERIODIC)
            assertEquals(MailDeliveryMode.PERIODIC, repo.settings.value.selectedMailDeliveryMode)
            assertFalse(repo.settings.value.pushEnabled)
            assertTrue(repo.settings.value.backgroundSyncEnabled)

            repo.setMailDeliveryMode(MailDeliveryMode.MANUAL)
            assertEquals(MailDeliveryMode.MANUAL, repo.settings.value.selectedMailDeliveryMode)
            assertFalse(repo.settings.value.pushEnabled)
            assertFalse(repo.settings.value.backgroundSyncEnabled)
        }

    @Test
    fun `background sync interval clamps minimum 1 minute and reports battery warnings`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(30, repo.settings.value.backgroundSyncIntervalMinutes)

            repo.setBackgroundSyncIntervalMinutes(0)
            assertEquals(1, repo.settings.value.backgroundSyncIntervalMinutes)

            repo.setBackgroundSyncIntervalMinutes(120)
            assertEquals(60, repo.settings.value.backgroundSyncIntervalMinutes)

            repo.applySetupGuideChoices(
                notificationsEnabled = true,
                backgroundSyncEnabled = true,
                pushEnabled = false,
                backgroundSyncIntervalMinutes = 1,
            )
            assertEquals(1, repo.settings.value.backgroundSyncIntervalMinutes)

            assertEquals(1, SyncIntervalOptions.MIN_MINUTES)
            assertEquals(0, SyncIntervalOptions.indexOfMinutes(1))
            assertEquals(6, SyncIntervalOptions.indexOfMinutes(30))
            assertEquals(8, SyncIntervalOptions.indexOfMinutes(60))
            assertEquals(SyncBatteryWarning.HIGH, SyncIntervalOptions.batteryWarningLevel(1))
            assertEquals(SyncBatteryWarning.HIGH, SyncIntervalOptions.batteryWarningLevel(5))
            assertEquals(SyncBatteryWarning.MODERATE, SyncIntervalOptions.batteryWarningLevel(10))
            assertEquals(SyncBatteryWarning.NONE, SyncIntervalOptions.batteryWarningLevel(15))
            assertEquals(SyncBatteryWarning.NONE, SyncIntervalOptions.batteryWarningLevel(60))
        }

    @Test
    fun `recent search history deduplicates case-insensitively caps at 12 and supports remove and clear`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertTrue(
                repo.settings.value.recentSearchQueries
                    .isEmpty(),
            )

            repo.recordSearchQuery("   ")
            assertTrue(
                repo.settings.value.recentSearchQueries
                    .isEmpty(),
            )

            for (i in 1..14) {
                repo.recordSearchQuery("query-$i")
            }
            assertEquals(SettingsRepository.MAX_RECENT_SEARCH_QUERIES, repo.settings.value.recentSearchQueries.size)
            assertEquals(
                "query-14",
                repo.settings.value.recentSearchQueries
                    .first(),
            )
            assertEquals(
                "query-3",
                repo.settings.value.recentSearchQueries
                    .last(),
            )

            repo.recordSearchQuery("QUERY-5")
            assertEquals(
                "QUERY-5",
                repo.settings.value.recentSearchQueries
                    .first(),
            )
            assertEquals(SettingsRepository.MAX_RECENT_SEARCH_QUERIES, repo.settings.value.recentSearchQueries.size)
            assertEquals(
                1,
                repo.settings.value.recentSearchQueries
                    .count { it.equals("query-5", ignoreCase = true) },
            )

            repo.removeSearchQuery("QUERY-5")
            assertFalse(
                repo.settings.value.recentSearchQueries
                    .any { it.equals("query-5", ignoreCase = true) },
            )

            repo.clearSearchHistory()
            assertTrue(
                repo.settings.value.recentSearchQueries
                    .isEmpty(),
            )
        }

    @Test
    fun `auto-advance defaults to BACK_TO_LIST and persists updates`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(AutoAdvanceBehavior.BACK_TO_LIST, repo.settings.value.autoAdvance)

            repo.setAutoAdvance(AutoAdvanceBehavior.OLDER)
            assertEquals(AutoAdvanceBehavior.OLDER, repo.settings.value.autoAdvance)

            repo.setAutoAdvance(AutoAdvanceBehavior.NEWER)
            assertEquals(AutoAdvanceBehavior.NEWER, repo.settings.value.autoAdvance)

            repo.setAutoAdvance(AutoAdvanceBehavior.BACK_TO_LIST)
            assertEquals(AutoAdvanceBehavior.BACK_TO_LIST, repo.settings.value.autoAdvance)
        }

    @Test
    fun `unbundledStreams enforces TTL expiration on read and write and evicts oldest beyond cap`() =
        runTest {
            var now = 1_000_000L
            val repo = InMemorySettingsRepository(clock = { now })

            // Unbundle stream with 10s TTL
            repo.unbundleBurst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:builds.example.org",
                ttlMs = 10_000L,
            )
            assertEquals(
                listOf("burst:acc-1:mb-1:list:builds.example.org"),
                repo.activeUnbundledStreamKeys(),
            )

            // Advance past TTL: read automatically excludes expired entry
            now += 10_001L
            assertTrue(repo.activeUnbundledStreamKeys().isEmpty())

            // Write prunes expired entry and adds fresh entries up to cap + 5
            val totalToInsert = SettingsRepository.MAX_UNBUNDLED_STREAMS + 5
            for (i in 0 until totalToInsert) {
                now += 1_000L
                repo.unbundleBurst(
                    accountId = "acc-1",
                    mailboxId = "mb-1",
                    streamKey = "list:stream-$i.example.org",
                    ttlMs = 600_000L,
                )
            }
            val stored = repo.settings.value.unbundledStreams
            assertEquals(SettingsRepository.MAX_UNBUNDLED_STREAMS, stored.size)
            // Oldest 5 entries (0..4) and previously expired builds stream must be evicted
            assertFalse("burst:acc-1:mb-1:list:builds.example.org" in stored)
            for (i in 0 until 5) {
                assertFalse("burst:acc-1:mb-1:list:stream-$i.example.org" in stored)
            }
            // Newest entry is retained
            assertTrue("burst:acc-1:mb-1:list:stream-${totalToInsert - 1}.example.org" in stored)
        }

    @Test
    fun `rebundleBurst removes only matching UnbundledStreamRecord`() =
        runTest {
            val repo = InMemorySettingsRepository(clock = { 1_000_000L })
            repo.unbundleBurst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:builds.example.org",
            )
            repo.unbundleBurst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:alerts.example.org",
            )
            assertEquals(2, repo.activeUnbundledStreamKeys().size)

            repo.rebundleBurst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:builds.example.org",
            )
            assertEquals(
                listOf("burst:acc-1:mb-1:list:alerts.example.org"),
                repo.activeUnbundledStreamKeys(),
            )

            // Re-bundling an already absent key is a safe no-op.
            repo.rebundleBurst(
                accountId = "acc-1",
                mailboxId = "mb-1",
                streamKey = "list:builds.example.org",
            )
            assertEquals(
                listOf("burst:acc-1:mb-1:list:alerts.example.org"),
                repo.activeUnbundledStreamKeys(),
            )
        }

    @Test
    fun `legacy unbundledBundleIds JSON decodes cleanly without crashing`() {
        val json =
            kotlinx.serialization.json.Json {
                ignoreUnknownKeys = true
                encodeDefaults = false
            }
        val legacyJson = """{"themePreference":"DARK","unbundledBundleIds":["burst:acc:1:list:ci:1700000000"]}"""
        val decoded = json.decodeFromString<UserSettings>(legacyJson)
        assertEquals(ThemePreference.DARK, decoded.themePreference)
        assertTrue(decoded.unbundledStreams.isEmpty())
        assertTrue(decoded.allowedRemoteImageSenders.isEmpty())
        assertFalse(decoded.contactsPermissionRequested)
    }

    @Test
    fun `contactsPermissionRequested defaults to false, persists updates, and round-trips JSON`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertFalse(repo.settings.value.contactsPermissionRequested)

            repo.setContactsPermissionRequested(true)
            assertTrue(repo.settings.value.contactsPermissionRequested)

            val json =
                kotlinx.serialization.json.Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = false
                }
            val encoded = json.encodeToString(UserSettings.serializer(), repo.settings.value)
            val decoded = json.decodeFromString<UserSettings>(encoded)
            assertTrue(decoded.contactsPermissionRequested)

            repo.setContactsPermissionRequested(false)
            assertFalse(repo.settings.value.contactsPermissionRequested)
        }

    @Test
    fun `device contacts suggestions and banner dismissal persist and re-enabling clears dismissal`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertTrue(repo.settings.value.deviceContactsSuggestionsEnabled)
            assertFalse(repo.settings.value.contactsPermissionBannerDismissed)

            repo.setContactsPermissionBannerDismissed(true)
            assertTrue(repo.settings.value.contactsPermissionBannerDismissed)

            repo.setDeviceContactsSuggestionsEnabled(false)
            assertFalse(repo.settings.value.deviceContactsSuggestionsEnabled)
            assertTrue(repo.settings.value.contactsPermissionBannerDismissed)

            repo.setDeviceContactsSuggestionsEnabled(true)
            assertTrue(repo.settings.value.deviceContactsSuggestionsEnabled)
            assertFalse(repo.settings.value.contactsPermissionBannerDismissed)
        }

    @Test
    fun `allowedRemoteImageSenders normalizes, deduplicates, removes, clears, and round-trips JSON`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertTrue(
                repo.settings.value.allowedRemoteImageSenders
                    .isEmpty(),
            )

            // Blank and malformed addresses are ignored
            repo.allowRemoteImageSender("")
            repo.allowRemoteImageSender("   ")
            repo.allowRemoteImageSender("not-an-email")
            repo.allowRemoteImageSender("missing-tld@localhost")
            assertTrue(
                repo.settings.value.allowedRemoteImageSenders
                    .isEmpty(),
            )

            // Case-insensitive normalization and duplicate suppression
            repo.allowRemoteImageSender("  Digest@GitHub.COM ")
            repo.allowRemoteImageSender("digest@github.com")
            repo.allowRemoteImageSender("NEWS@Example.Org")
            assertEquals(
                setOf("digest@github.com", "news@example.org"),
                repo.settings.value.allowedRemoteImageSenders,
            )

            // JSON persistence round-trip
            val json =
                kotlinx.serialization.json.Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = false
                }
            val encoded = json.encodeToString(UserSettings.serializer(), repo.settings.value)
            val decoded = json.decodeFromString<UserSettings>(encoded)
            assertEquals(
                setOf("digest@github.com", "news@example.org"),
                decoded.allowedRemoteImageSenders,
            )

            // Case-insensitive removal
            repo.removeAllowedRemoteImageSender("  DIGEST@GITHUB.COM ")
            assertEquals(setOf("news@example.org"), repo.settings.value.allowedRemoteImageSenders)

            // Clear all
            repo.clearAllowedRemoteImageSenders()
            assertTrue(
                repo.settings.value.allowedRemoteImageSenders
                    .isEmpty(),
            )
        }

    @Test
    fun `inboxDensity and previewLines default, update, clamp, and round-trip JSON`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(InboxDensity.DEFAULT, repo.settings.value.inboxDensity)
            assertEquals(SettingsRepository.DEFAULT_PREVIEW_LINES, repo.settings.value.previewLines)

            repo.setInboxDensity(InboxDensity.COMPACT)
            repo.setPreviewLines(-5)
            assertEquals(InboxDensity.COMPACT, repo.settings.value.inboxDensity)
            assertEquals(0, repo.settings.value.previewLines)

            repo.setPreviewLines(9)
            assertEquals(3, repo.settings.value.previewLines)

            repo.setInboxDensity(InboxDensity.COMFORTABLE)
            repo.setPreviewLines(1)
            assertEquals(InboxDensity.COMFORTABLE, repo.settings.value.inboxDensity)
            assertEquals(1, repo.settings.value.previewLines)

            // JSON round-trip
            val encoded =
                SettingsRepository.settingsJson.encodeToString(
                    UserSettings.serializer(),
                    repo.settings.value,
                )
            val decoded = SettingsRepository.decodeUserSettings(encoded)
            assertEquals(InboxDensity.COMFORTABLE, decoded.inboxDensity)
            assertEquals(1, decoded.previewLines)

            // Legacy JSON without new fields falls back to defaults
            val legacyDecoded = SettingsRepository.decodeUserSettings("""{"pureDark":true}""")
            assertTrue(legacyDecoded.pureDark)
            assertEquals(InboxDensity.DEFAULT, legacyDecoded.inboxDensity)
            assertEquals(2, legacyDecoded.previewLines)

            // Corrupted or imported out-of-range previewLines is clamped to 0..3 during decode
            assertEquals(0, SettingsRepository.decodeUserSettings("""{"previewLines":-3}""").previewLines)
            assertEquals(3, SettingsRepository.decodeUserSettings("""{"previewLines":42}""").previewLines)
        }

    @Test
    fun `action confirmation toggles default to false, persist, round-trip JSON, and reset`() =
        runTest {
            val repo = InMemorySettingsRepository()

            assertFalse(repo.settings.value.confirmBeforeDeleting)
            assertFalse(repo.settings.value.confirmBeforeArchiving)
            assertFalse(repo.settings.value.confirmBeforeSending)

            repo.setConfirmBeforeDeleting(true)
            repo.setConfirmBeforeArchiving(true)
            repo.setConfirmBeforeSending(true)

            val updated = repo.settings.value
            assertTrue(updated.confirmBeforeDeleting)
            assertTrue(updated.confirmBeforeArchiving)
            assertTrue(updated.confirmBeforeSending)

            val encoded =
                SettingsRepository.settingsJson.encodeToString(
                    UserSettings.serializer(),
                    updated,
                )
            val decoded = SettingsRepository.decodeUserSettings(encoded)
            assertTrue(decoded.confirmBeforeDeleting)
            assertTrue(decoded.confirmBeforeArchiving)
            assertTrue(decoded.confirmBeforeSending)

            val legacyDecoded = SettingsRepository.decodeUserSettings("""{"undoSendDelaySeconds":10}""")
            assertFalse(legacyDecoded.confirmBeforeDeleting)
            assertFalse(legacyDecoded.confirmBeforeArchiving)
            assertFalse(legacyDecoded.confirmBeforeSending)

            repo.resetAll()
            assertFalse(repo.settings.value.confirmBeforeDeleting)
            assertFalse(repo.settings.value.confirmBeforeArchiving)
            assertFalse(repo.settings.value.confirmBeforeSending)
        }

    @Test
    fun `defaultReplyAction defaults to REPLY, persists in DataStore, and decodes legacy JSON cleanly`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(DefaultReplyAction.REPLY, repo.settings.value.defaultReplyAction)

            repo.setDefaultReplyAction(DefaultReplyAction.REPLY_ALL)
            assertEquals(DefaultReplyAction.REPLY_ALL, repo.settings.value.defaultReplyAction)

            val encoded =
                SettingsRepository.settingsJson.encodeToString(
                    UserSettings.serializer(),
                    repo.settings.value,
                )
            val decoded = SettingsRepository.decodeUserSettings(encoded)
            assertEquals(DefaultReplyAction.REPLY_ALL, decoded.defaultReplyAction)

            val legacyDecoded = SettingsRepository.decodeUserSettings("""{"pureDark":true}""")
            assertEquals(DefaultReplyAction.REPLY, legacyDecoded.defaultReplyAction)

            val tempDir = Files.createTempDirectory("settings-repo-test").toFile()
            try {
                val dataStoreFile = File(tempDir, "user_settings.preferences_pb")
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = backgroundScope,
                        produceFile = { dataStoreFile },
                    )
                val persistedRepo = DataStoreSettingsRepository(dataStore = dataStore, scope = backgroundScope)
                persistedRepo.isLoaded.first { it }
                assertEquals(DefaultReplyAction.REPLY, persistedRepo.settings.value.defaultReplyAction)

                persistedRepo.setDefaultReplyAction(DefaultReplyAction.REPLY_ALL)
                persistedRepo.settings.first { it.defaultReplyAction == DefaultReplyAction.REPLY_ALL }
                assertEquals(DefaultReplyAction.REPLY_ALL, persistedRepo.settings.value.defaultReplyAction)

                persistedRepo.setDefaultReplyAction(DefaultReplyAction.REPLY)
                persistedRepo.settings.first { it.defaultReplyAction == DefaultReplyAction.REPLY }
                assertEquals(DefaultReplyAction.REPLY, persistedRepo.settings.value.defaultReplyAction)
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `readingTextScalePercent defaults to 100, clamps to 75_200, decodes legacy JSON, and persists in DataStore`() =
        runTest {
            val repo = InMemorySettingsRepository()
            assertEquals(100, repo.settings.value.readingTextScalePercent)
            assertEquals(1.0f, SettingsRepository.readingTextScaleMultiplier(100), 0.0001f)
            assertEquals(listOf(85, 100, 115, 130, 150, 175, 200), SettingsRepository.READING_TEXT_SCALE_PRESETS)

            repo.setReadingTextScalePercent(130)
            assertEquals(130, repo.settings.value.readingTextScalePercent)

            repo.setReadingTextScalePercent(50)
            assertEquals(75, repo.settings.value.readingTextScalePercent)

            repo.setReadingTextScalePercent(350)
            assertEquals(200, repo.settings.value.readingTextScalePercent)

            val legacyDecoded = SettingsRepository.decodeUserSettings("""{"pureDark":true}""")
            assertEquals(100, legacyDecoded.readingTextScalePercent)

            val clampedLowDecoded = SettingsRepository.decodeUserSettings("""{"readingTextScalePercent":20}""")
            assertEquals(75, clampedLowDecoded.readingTextScalePercent)

            val clampedHighDecoded = SettingsRepository.decodeUserSettings("""{"readingTextScalePercent":400}""")
            assertEquals(200, clampedHighDecoded.readingTextScalePercent)

            val tempDir = Files.createTempDirectory("settings-reading-scale-test").toFile()
            try {
                val dataStoreFile = File(tempDir, "user_settings.preferences_pb")
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = backgroundScope,
                        produceFile = { dataStoreFile },
                    )
                val persistedRepo = DataStoreSettingsRepository(dataStore = dataStore, scope = backgroundScope)
                persistedRepo.isLoaded.first { it }
                assertEquals(100, persistedRepo.settings.value.readingTextScalePercent)

                persistedRepo.setReadingTextScalePercent(150)
                persistedRepo.settings.first { it.readingTextScalePercent == 150 }
                assertEquals(150, persistedRepo.settings.value.readingTextScalePercent)

                persistedRepo.setReadingTextScalePercent(999)
                persistedRepo.settings.first { it.readingTextScalePercent == 200 }
                assertEquals(200, persistedRepo.settings.value.readingTextScalePercent)
            } finally {
                tempDir.deleteRecursively()
            }
        }
}
