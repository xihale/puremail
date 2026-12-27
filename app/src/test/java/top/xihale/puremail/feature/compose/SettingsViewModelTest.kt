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
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailDeliveryMode
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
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
    fun `updateStreamRuleMode to SCHEDULED_DIGEST auto-enables digest and preserves rule when manually disabled`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(notificationsEnabled = false, notificationDigestEnabled = false))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val rule =
                repo.setStreamRule(
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "news@example.com",
                    deliveryMode = DeliveryMode.BURST_COALESCED,
                )

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertFalse(settings.settings.value.notificationDigestEnabled)
            assertFalse(settings.settings.value.notificationsEnabled)

            vm.updateStreamRuleMode(rule, DeliveryMode.SCHEDULED_DIGEST)
            advanceUntilIdle()

            assertTrue(settings.settings.value.notificationDigestEnabled)
            assertFalse(settings.settings.value.notificationsEnabled)
            assertEquals(R.string.cadence_digest_auto_enabled, vm.uiState.value.statusMessageRes)
            assertEquals("08:00", vm.uiState.value.statusMessageArg)

            // Manually turning off digest preserves existing StreamRule records.
            vm.setNotificationDigestEnabled(false)
            advanceUntilIdle()
            assertFalse(settings.settings.value.notificationDigestEnabled)
            assertEquals(
                DeliveryMode.SCHEDULED_DIGEST,
                repo.streamRules.value
                    .single()
                    .deliveryMode,
            )

            collectJob.cancel()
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

    @Test
    fun `removeIdentity and clearAllowedRemoteImageSenders emit localized status feedback`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.allowRemoteImageSender("digest@github.com")
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.addIdentity("acc-1", "Support", "support@openmailbox.dev")
            advanceUntilIdle()
            val aliasId =
                settings.settings.value.identities["acc-1"]!!
                    .first()
                    .id
            vm.clearStatusAndError()
            advanceUntilIdle()

            vm.removeIdentity("acc-1", aliasId)
            advanceUntilIdle()
            assertEquals(R.string.settings_status_alias_removed, vm.uiState.value.statusMessageRes)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.errorRes)
            vm.clearStatusAndError()
            advanceUntilIdle()

            vm.clearAllowedRemoteImageSenders()
            advanceUntilIdle()
            assertEquals(R.string.settings_status_trusted_image_senders_cleared, vm.uiState.value.statusMessageRes)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.errorRes)

            collectJob.cancel()
        }

    @Test
    fun `updateStreamRuleMode, deleteStreamRule, and unblockRule map failures to errorRes without raw message`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            var nextError: Throwable? = null
            val failingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun setStreamRule(
                        accountId: String?,
                        scopeKind: StreamScopeKind,
                        scopeValue: String,
                        deliveryMode: DeliveryMode,
                    ): StreamRule {
                        nextError?.let { throw it }
                        return baseGateway.setStreamRule(accountId, scopeKind, scopeValue, deliveryMode)
                    }

                    override suspend fun deleteStreamRule(ruleId: String): Boolean {
                        nextError?.let { throw it }
                        return baseGateway.deleteStreamRule(ruleId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(failingGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val cadenceRule =
                baseGateway.setStreamRule(
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "news@example.com",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                )
            val blockedRule =
                baseGateway.setStreamRule(
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "spam@example.com",
                    deliveryMode = DeliveryMode.BLOCK,
                )

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Known MailCoreException maps to its dedicated resource and never leaks raw detail
            nextError = MailCoreException.Storage("sqlite disk I/O error at page 42")
            vm.updateStreamRuleMode(cadenceRule, DeliveryMode.SILENT_IN_INBOX)
            advanceUntilIdle()
            assertNull(vm.uiState.value.error)
            assertEquals(R.string.error_storage, vm.uiState.value.errorRes)
            vm.clearStatusAndError()
            advanceUntilIdle()

            // Unknown exception falls back to thread_error_update_cadence without leaking raw message
            nextError = IllegalStateException("internal raw exception")
            vm.deleteStreamRule(cadenceRule.id)
            advanceUntilIdle()
            assertNull(vm.uiState.value.error)
            assertEquals(R.string.thread_error_update_cadence, vm.uiState.value.errorRes)
            vm.clearStatusAndError()
            advanceUntilIdle()

            // Unknown exception in unblockRule falls back to thread_error_unblock_sender without raw message
            nextError = IllegalStateException("raw unblock failure")
            vm.unblockRule(blockedRule)
            advanceUntilIdle()
            assertNull(vm.uiState.value.error)
            assertEquals(R.string.thread_error_unblock_sender, vm.uiState.value.errorRes)
            vm.clearStatusAndError()
            advanceUntilIdle()

            // Known MailCoreException in unblockRule maps to its localized resource
            nextError = MailCoreException.Network("connection reset by peer")
            vm.unblockRule(blockedRule)
            advanceUntilIdle()
            assertNull(vm.uiState.value.error)
            assertEquals(R.string.error_network, vm.uiState.value.errorRes)

            collectJob.cancel()
        }

    @Test
    fun `setMailDeliveryMode switches delivery flags atomically and reconciles background watch`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)

            vm.setMailDeliveryMode(MailDeliveryMode.INSTANT)
            advanceUntilIdle()
            assertTrue(settings.settings.value.pushEnabled)
            assertFalse(settings.settings.value.backgroundSyncEnabled)
            assertTrue(gateway.backgroundWatchEnabled)

            vm.setMailDeliveryMode(MailDeliveryMode.PERIODIC)
            advanceUntilIdle()
            assertFalse(settings.settings.value.pushEnabled)
            assertTrue(settings.settings.value.backgroundSyncEnabled)
            assertFalse(gateway.backgroundWatchEnabled)

            vm.setMailDeliveryMode(MailDeliveryMode.MANUAL)
            advanceUntilIdle()
            assertFalse(settings.settings.value.pushEnabled)
            assertFalse(settings.settings.value.backgroundSyncEnabled)
            assertFalse(gateway.backgroundWatchEnabled)
        }
}
