package top.xihale.puremail.feature.onboarding

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.push.BackgroundDeliveryMode
import top.xihale.puremail.push.resolveBackgroundDeliveryMode

class PermissionSetupLogicTest {
    @Test
    fun `first-run user enabling notifications defaults to auto-refresh and activates periodic poll`() =
        runTest {
            val repo = InMemorySettingsRepository()
            val initial =
                resolveInitialBackgroundOption(
                    fromSettings = false,
                    settings = repo.settings.value,
                )
            assertEquals(BackgroundSetupOption.AUTO_REFRESH, initial)

            val afterOptIn =
                resolveBackgroundOptionOnNotificationsEnabled(
                    currentOption = BackgroundSetupOption.MANUAL,
                    fromSettings = false,
                    relayConnected = false,
                )
            assertEquals(BackgroundSetupOption.AUTO_REFRESH, afterOptIn)

            val choices =
                resolveSetupGuideChoices(
                    skip = false,
                    notificationsEnabled = true,
                    notificationGranted = true,
                    backgroundOption = afterOptIn,
                    relayConnected = false,
                    existingPushEnabled = repo.settings.value.pushEnabled,
                    syncIntervalMinutes = repo.settings.value.backgroundSyncIntervalMinutes,
                )
            repo.applySetupGuideChoices(
                notificationsEnabled = choices.notificationsEnabled,
                backgroundSyncEnabled = choices.backgroundSyncEnabled,
                pushEnabled = choices.pushEnabled,
                backgroundSyncIntervalMinutes = choices.backgroundSyncIntervalMinutes,
            )

            val saved = repo.settings.value
            assertTrue(saved.notificationsEnabled)
            assertTrue(saved.backgroundSyncEnabled)
            assertFalse(saved.pushEnabled)
            assertEquals(30, saved.backgroundSyncIntervalMinutes)
            assertEquals(BackgroundDeliveryMode.PERIODIC_POLL, resolveBackgroundDeliveryMode(saved))
        }

    @Test
    fun `first-run user with connected UnifiedPush keeps UnifiedPush selected`() {
        val connectedSettings =
            UserSettings(
                pushRelayEnabled = true,
                unifiedPushEndpoint = "https://ntfy.sh/up_token",
            )
        assertEquals(
            BackgroundSetupOption.UNIFIED_PUSH,
            resolveInitialBackgroundOption(fromSettings = false, settings = connectedSettings),
        )
        assertEquals(
            BackgroundSetupOption.UNIFIED_PUSH,
            resolveBackgroundOptionOnNotificationsEnabled(
                currentOption = BackgroundSetupOption.UNIFIED_PUSH,
                fromSettings = false,
                relayConnected = true,
            ),
        )
    }

    @Test
    fun `fromSettings preserves existing Manual only choice`() {
        val manualSettings =
            UserSettings(
                notificationsEnabled = true,
                backgroundSyncEnabled = false,
                pushEnabled = false,
                pushRelayEnabled = false,
            )
        assertEquals(
            BackgroundSetupOption.MANUAL,
            resolveInitialBackgroundOption(fromSettings = true, settings = manualSettings),
        )
        assertEquals(
            BackgroundSetupOption.MANUAL,
            resolveBackgroundOptionOnNotificationsEnabled(
                currentOption = BackgroundSetupOption.MANUAL,
                fromSettings = true,
                relayConnected = false,
            ),
        )
    }

    @Test
    fun `recommended badge belongs to UnifiedPush only when connected or distributor exists`() {
        assertFalse(isUnifiedPushRecommended(relayConnected = false, hasDistributors = false))
        assertTrue(isUnifiedPushRecommended(relayConnected = false, hasDistributors = true))
        assertTrue(isUnifiedPushRecommended(relayConnected = true, hasDistributors = false))
        assertTrue(isUnifiedPushRecommended(relayConnected = true, hasDistributors = true))
    }

    @Test
    fun `auto-refresh battery status is positive and exemption-free for intervals of 15 minutes or more`() {
        listOf(15, 20, 30, 45, 60).forEach { minutes ->
            val state =
                resolveAutoRefreshBatteryUiState(
                    syncIntervalMinutes = minutes,
                    batteryIgnored = false,
                    isSelected = true,
                )
            assertEquals(AutoRefreshBatteryStatus.BATTERY_FRIENDLY, state.status)
            assertTrue(state.isPositive)
            assertFalse(state.showAllowAction)
        }
    }

    @Test
    fun `auto-refresh reveals optional Allow button only when interval is below 15 minutes and not exempted`() {
        listOf(1, 3, 5, 10).forEach { minutes ->
            val needsExemptionSelected =
                resolveAutoRefreshBatteryUiState(
                    syncIntervalMinutes = minutes,
                    batteryIgnored = false,
                    isSelected = true,
                )
            assertEquals(AutoRefreshBatteryStatus.NEEDS_EXEMPTION, needsExemptionSelected.status)
            assertFalse(needsExemptionSelected.isPositive)
            assertTrue(needsExemptionSelected.showAllowAction)

            val needsExemptionUnselected =
                resolveAutoRefreshBatteryUiState(
                    syncIntervalMinutes = minutes,
                    batteryIgnored = false,
                    isSelected = false,
                )
            assertEquals(AutoRefreshBatteryStatus.NEEDS_EXEMPTION, needsExemptionUnselected.status)
            assertFalse(needsExemptionUnselected.isPositive)
            assertFalse(needsExemptionUnselected.showAllowAction)

            val exempted =
                resolveAutoRefreshBatteryUiState(
                    syncIntervalMinutes = minutes,
                    batteryIgnored = true,
                    isSelected = true,
                )
            assertEquals(AutoRefreshBatteryStatus.UNRESTRICTED, exempted.status)
            assertTrue(exempted.isPositive)
            assertFalse(exempted.showAllowAction)
        }
    }

    @Test
    fun `continuing with UnifiedPush selected while relay is disconnected falls back to periodic poll`() =
        runTest {
            val repo = InMemorySettingsRepository()
            val choices =
                resolveSetupGuideChoices(
                    skip = false,
                    notificationsEnabled = true,
                    notificationGranted = true,
                    backgroundOption = BackgroundSetupOption.UNIFIED_PUSH,
                    relayConnected = false,
                    existingPushEnabled = false,
                    syncIntervalMinutes = 30,
                )
            repo.applySetupGuideChoices(
                notificationsEnabled = choices.notificationsEnabled,
                backgroundSyncEnabled = choices.backgroundSyncEnabled,
                pushEnabled = choices.pushEnabled,
                backgroundSyncIntervalMinutes = choices.backgroundSyncIntervalMinutes,
            )

            val saved = repo.settings.value
            assertTrue(saved.notificationsEnabled)
            assertTrue(saved.backgroundSyncEnabled)
            assertFalse(saved.pushEnabled)
            assertEquals(BackgroundDeliveryMode.PERIODIC_POLL, resolveBackgroundDeliveryMode(saved))
        }

    @Test
    fun `continuing with UnifiedPush selected while relay is connected disables polling fallback`() =
        runTest {
            val repo = InMemorySettingsRepository()
            repo.update {
                it.copy(
                    pushRelayEnabled = true,
                    unifiedPushEndpoint = "https://ntfy.sh/up_connected",
                )
            }
            val choices =
                resolveSetupGuideChoices(
                    skip = false,
                    notificationsEnabled = true,
                    notificationGranted = true,
                    backgroundOption = BackgroundSetupOption.UNIFIED_PUSH,
                    relayConnected = true,
                    existingPushEnabled = false,
                    syncIntervalMinutes = 30,
                )
            assertFalse(choices.backgroundSyncEnabled)
            assertNull(choices.backgroundSyncIntervalMinutes)

            repo.applySetupGuideChoices(
                notificationsEnabled = choices.notificationsEnabled,
                backgroundSyncEnabled = choices.backgroundSyncEnabled,
                pushEnabled = choices.pushEnabled,
                backgroundSyncIntervalMinutes = choices.backgroundSyncIntervalMinutes,
            )
            assertEquals(BackgroundDeliveryMode.UNIFIED_PUSH, resolveBackgroundDeliveryMode(repo.settings.value))
        }

    @Test
    fun `continuing with Manual only or skipping disables background sync`() =
        runTest {
            val manualChoices =
                resolveSetupGuideChoices(
                    skip = false,
                    notificationsEnabled = true,
                    notificationGranted = true,
                    backgroundOption = BackgroundSetupOption.MANUAL,
                    relayConnected = false,
                    existingPushEnabled = false,
                    syncIntervalMinutes = 30,
                )
            assertTrue(manualChoices.notificationsEnabled)
            assertFalse(manualChoices.backgroundSyncEnabled)
            assertNull(manualChoices.backgroundSyncIntervalMinutes)

            val skipChoices =
                resolveSetupGuideChoices(
                    skip = true,
                    notificationsEnabled = true,
                    notificationGranted = true,
                    backgroundOption = BackgroundSetupOption.AUTO_REFRESH,
                    relayConnected = false,
                    existingPushEnabled = true,
                    syncIntervalMinutes = 30,
                )
            assertFalse(skipChoices.notificationsEnabled)
            assertFalse(skipChoices.backgroundSyncEnabled)
            assertFalse(skipChoices.pushEnabled)
            assertNull(skipChoices.backgroundSyncIntervalMinutes)
        }
}
