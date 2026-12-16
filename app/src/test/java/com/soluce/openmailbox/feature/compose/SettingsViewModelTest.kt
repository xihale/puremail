package com.soluce.openmailbox.feature.compose

import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.core.ServerConfig
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.data.InMemorySecretStore
import com.soluce.openmailbox.data.InMemorySettingsRepository
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SwipeAction
import com.soluce.openmailbox.data.ThemePreference
import com.soluce.openmailbox.data.TimeFormatPreference
import com.soluce.openmailbox.data.UndoManager
import com.soluce.openmailbox.feature.settings.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
    fun `appearance, reading, notifications, and accessibility preferences persist`() = runTest(testDispatcher) {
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
    }

    @Test
    fun `account rename, signature, aliases, server update, and removal work`() = runTest(testDispatcher) {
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
            servers = ServerConfig(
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
        assertEquals(1, settings.settings.value.identities["acc-1"]?.size)

        val aliasId = settings.settings.value.identities["acc-1"]!!.first().id
        vm.removeIdentity("acc-1", aliasId)
        advanceUntilIdle()
        assertTrue(settings.settings.value.identities["acc-1"].isNullOrEmpty())

        var removedCallbackInvoked = false
        vm.removeAccount("acc-2") { removedCallbackInvoked = true }
        advanceUntilIdle()
        assertTrue(removedCallbackInvoked)
        assertEquals(1, repo.accounts.value.size)
    }
}
