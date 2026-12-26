package top.xihale.puremail.feature.compose

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.settings.SettingsViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `appearance, reading, notifications, and accessibility preferences persist`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)

            vm.setThemePreference(ThemePreference.DARK)
            vm.setDynamicColor(false)
            vm.setPureDark(true)
            vm.setTimeFormat(TimeFormatPreference.H24)
            vm.setLoadRemoteImages(true)
            vm.setCategoriesEnabled(false)
            vm.setSwipeLeft(SwipeAction.DELETE)
            vm.setSwipeRight(SwipeAction.FLAG)
            vm.setNotificationsEnabled(true)
            vm.setPushEnabled(true)
            vm.toggleNotificationCategory(Category.PROMOTIONS)
            vm.setAccountSilenced("acc-1", silenced = true)
            vm.setReduceMotion(true)
            vm.setHapticsEnabled(false)
            vm.setContactsPermissionRequested(true)
            advanceUntilIdle()

            val updated = settings.settings.value
            assertEquals(ThemePreference.DARK, updated.themePreference)
            assertFalse(updated.dynamicColor)
            assertTrue(updated.pureDark)
            assertEquals(TimeFormatPreference.H24, updated.timeFormat)
            assertTrue(updated.loadRemoteImages)
            assertFalse(updated.categoriesEnabled)
            assertEquals(SwipeAction.DELETE, updated.swipeLeft)
            assertEquals(SwipeAction.FLAG, updated.swipeRight)
            assertTrue(updated.pushEnabled)
            assertTrue(gateway.backgroundWatchEnabled)
            assertTrue(Category.PROMOTIONS in updated.notificationCategories)
            assertTrue("acc-1" in updated.silencedAccountIds)
            assertTrue(updated.reduceMotion)
            assertFalse(updated.hapticsEnabled)
            assertTrue(updated.contactsPermissionRequested)
        }

    @Test
    fun `account rename, signature, aliases, server update, and removal work`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)

            vm.renameAccount("acc-1", "Personal Mail")
            vm.setSignature("acc-1", "Best,\nAlex")
            vm.addIdentity("acc-1", "Support", "support@openmailbox.dev")
            vm.updateServers(
                accountId = "acc-1",
                servers =
                    ServerConfig(
                        imap = ServerEndpoint("imap.new.dev", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.new.dev", 587, Security.START_TLS),
                        username = "alex@openmailbox.dev",
                    ),
                secret = "new-pass",
            )
            advanceUntilIdle()

            val account = repo.accounts.value.first { it.id == "acc-1" }
            assertEquals("Personal Mail", account.displayName)
            assertEquals("imap.new.dev", account.imap.host)
            assertEquals("new-pass", secrets.getAccountSecret("acc-1"))
            assertEquals("Best,\nAlex", settings.settings.value.signatures["acc-1"])
            assertEquals(
                1,
                settings.settings.value.identities["acc-1"]
                    ?.size,
            )

            val aliasId =
                settings.settings.value.identities["acc-1"]!!
                    .first()
                    .id
            vm.removeIdentity("acc-1", aliasId)
            advanceUntilIdle()
            assertTrue(
                settings.settings.value.identities["acc-1"]
                    .isNullOrEmpty(),
            )

            var removedCallbackInvoked = false
            vm.removeAccount("acc-2") { removedCallbackInvoked = true }
            advanceUntilIdle()
            assertTrue(removedCallbackInvoked)
            assertEquals(1, repo.accounts.value.size)
        }

    @Test
    fun `completeReauthorize invokes repository reauthorize and clears error`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            vm.completeReauthorize("acc-1", "puremail://oauth/callback?code=abc")
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isBusy)
            assertEquals(null, vm.uiState.value.error)
            assertFalse("acc-1" in repo.authRequiredAccountIds.value)
        }

    @Test
    fun `mutations emit transient feedback and clearStatusAndError resets them`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.renameAccount("acc-1", "Work Mail")
            advanceUntilIdle()
            assertEquals(R.string.settings_status_account_name_updated, vm.uiState.value.statusMessageRes)
            vm.clearStatusAndError()
            advanceUntilIdle()
            assertNull(vm.uiState.value.statusMessageRes)

            vm.setSignature("acc-1", "Regards,\nAlex")
            advanceUntilIdle()
            assertEquals(R.string.settings_status_signature_saved, vm.uiState.value.statusMessageRes)
            vm.clearStatusAndError()
            advanceUntilIdle()
            assertNull(vm.uiState.value.statusMessageRes)

            vm.addIdentity("acc-1", "Invalid", "a@b")
            advanceUntilIdle()
            assertEquals(R.string.settings_error_invalid_alias, vm.uiState.value.errorRes)
            vm.clearStatusAndError()
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorRes)

            vm.addIdentity("acc-1", "Support", "support@openmailbox.dev")
            advanceUntilIdle()
            assertEquals(R.string.settings_status_alias_added, vm.uiState.value.statusMessageRes)
            vm.clearStatusAndError()
            advanceUntilIdle()
            assertNull(vm.uiState.value.statusMessageRes)

            collectJob.cancel()
        }

    @Test
    fun `digest toggle, delivery time, and burst window minutes persist with bounds`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            vm.setNotificationDigestEnabled(true)
            vm.setNotificationDigestTime(21, 45)
            vm.setNotificationBurstWindowMinutes(30)
            advanceUntilIdle()

            val updated = settings.settings.value
            assertTrue(updated.notificationDigestEnabled)
            assertEquals(21, updated.notificationDigestHour)
            assertEquals(45, updated.notificationDigestMinute)
            assertEquals(30, updated.notificationBurstWindowMinutes)

            // Out-of-range inputs are clamped safely
            vm.setNotificationDigestTime(27, 90)
            vm.setNotificationBurstWindowMinutes(999)
            advanceUntilIdle()

            val clamped = settings.settings.value
            assertEquals(23, clamped.notificationDigestHour)
            assertEquals(59, clamped.notificationDigestMinute)
            assertEquals(120, clamped.notificationBurstWindowMinutes)
        }

    @Test
    fun `trusted remote image senders can be removed individually or cleared`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.allowRemoteImageSender("digest@github.com")
            settings.allowRemoteImageSender("news@example.org")
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            vm.removeAllowedRemoteImageSender("digest@github.com")
            advanceUntilIdle()
            assertEquals(setOf("news@example.org"), settings.settings.value.allowedRemoteImageSenders)

            vm.clearAllowedRemoteImageSenders()
            advanceUntilIdle()
            assertTrue(
                settings.settings.value.allowedRemoteImageSenders
                    .isEmpty(),
            )
        }
}
