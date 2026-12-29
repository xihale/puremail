package top.xihale.puremail.feature.compose

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import top.xihale.puremail.core.ConnectionStageErrorKind
import top.xihale.puremail.core.ConnectionStageOutcome
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.core.ConnectionTestResult
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.DefaultReplyAction
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailDeliveryMode
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.accounts.DiagnosticRowTone
import top.xihale.puremail.feature.settings.SettingsViewModel
import top.xihale.puremail.feature.settings.parseValidServerPort
import top.xihale.puremail.feature.settings.syncDefaultImapPort
import top.xihale.puremail.feature.settings.syncDefaultSmtpPort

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
            vm.setDefaultReplyAction(DefaultReplyAction.REPLY_ALL)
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
            assertEquals(DefaultReplyAction.REPLY_ALL, updated.defaultReplyAction)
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

    @Test
    fun `updateServers forwards smtpSecret independently from imap secret`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore()
            secrets.putAccountSecret("acc-1", "existing-imap-secret")
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.updateServers(
                accountId = "acc-1",
                servers =
                    ServerConfig(
                        imap = ServerEndpoint("imap.fastmail.com", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.fastmail.com", 587, Security.START_TLS),
                        username = "alex@fastmail.com",
                        smtpUsername = "relay@fastmail.com",
                    ),
                secret = null,
                smtpSecret = "rotated-smtp-secret",
            )
            advanceUntilIdle()

            assertEquals("existing-imap-secret", secrets.getAccountSecret("acc-1"))
            assertEquals("rotated-smtp-secret", secrets.getSmtpSecret("acc-1"))
            assertEquals(
                "relay@fastmail.com",
                repo.accounts.value
                    .first { it.id == "acc-1" }
                    .smtpUsername,
            )
            assertEquals(R.string.settings_status_servers_saved, vm.uiState.value.statusMessageRes)
            assertNull(vm.uiState.value.errorRes)

            collectJob.cancel()
        }

    @Test
    fun `server port validation enforces 1 to 65535 bounds and rejects invalid updates`() =
        runTest(testDispatcher) {
            assertNull(parseValidServerPort(""))
            assertNull(parseValidServerPort("   "))
            assertNull(parseValidServerPort("0"))
            assertNull(parseValidServerPort("65536"))
            assertNull(parseValidServerPort("70000"))
            assertNull(parseValidServerPort("abc"))
            assertEquals(1, parseValidServerPort("1"))
            assertEquals(993, parseValidServerPort("993"))
            assertEquals(65535, parseValidServerPort("65535"))

            val gateway = FakeMailCoreGateway(seedSampleData = true)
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
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.updateServers(
                accountId = "acc-1",
                servers =
                    ServerConfig(
                        imap = ServerEndpoint("imap.fastmail.com", 0, Security.TLS),
                        smtp = ServerEndpoint("smtp.fastmail.com", 465, Security.TLS),
                        username = "alex@fastmail.com",
                    ),
            )
            advanceUntilIdle()
            assertEquals(R.string.account_error_valid_imap_port, vm.uiState.value.errorRes)

            vm.updateServers(
                accountId = "acc-1",
                servers =
                    ServerConfig(
                        imap = ServerEndpoint("imap.fastmail.com", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.fastmail.com", 65536, Security.TLS),
                        username = "alex@fastmail.com",
                    ),
            )
            advanceUntilIdle()
            assertEquals(R.string.account_error_valid_smtp_port, vm.uiState.value.errorRes)

            collectJob.cancel()
        }

    @Test
    fun `default port sync swaps standard ports on security toggle and preserves custom ports`() {
        assertEquals("143", syncDefaultImapPort("993", Security.START_TLS))
        assertEquals("993", syncDefaultImapPort("143", Security.TLS))
        assertEquals("1993", syncDefaultImapPort("1993", Security.START_TLS))
        assertEquals("1993", syncDefaultImapPort("1993", Security.TLS))

        assertEquals("587", syncDefaultSmtpPort("465", Security.START_TLS))
        assertEquals("465", syncDefaultSmtpPort("587", Security.TLS))
        assertEquals("2525", syncDefaultSmtpPort("2525", Security.START_TLS))
        assertEquals("2525", syncDefaultSmtpPort("2525", Security.TLS))
    }

    @Test
    fun `testExistingAccountConnection falls back to SecretStore and populates per-stage diagnostics`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            var capturedSecret: String? = null
            var capturedSmtpSecret: String? = null
            gateway.testConnectionHandler = { _, _, secret, smtpSecret ->
                capturedSecret = secret
                capturedSmtpSecret = smtpSecret
                ConnectionTestResult(
                    imap = ConnectionStageOutcome(status = ConnectionStageStatus.AUTHENTICATED),
                    smtp =
                        ConnectionStageOutcome(
                            status = ConnectionStageStatus.FAILED,
                            errorKind = ConnectionStageErrorKind.AUTH,
                        ),
                    oauthIssuer = null,
                )
            }
            val secrets = InMemorySecretStore()
            secrets.putAccountSecret("acc-1", "stored-imap-pass")
            secrets.putSmtpSecret("acc-1", "stored-smtp-pass")
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val servers =
                ServerConfig(
                    imap = ServerEndpoint("imap.fastmail.com", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.fastmail.com", 587, Security.START_TLS),
                    username = "alex@fastmail.com",
                    smtpUsername = "relay@fastmail.com",
                )

            // Blank password inputs fall back to SecretStore
            vm.testExistingAccountConnection(
                accountId = "acc-1",
                email = "alex@fastmail.com",
                servers = servers,
                secret = "",
                smtpSecret = "",
                useSeparateSmtpCredentials = true,
            )
            advanceUntilIdle()

            assertEquals("stored-imap-pass", capturedSecret)
            assertEquals("stored-smtp-pass", capturedSmtpSecret)
            assertFalse(vm.uiState.value.isTestingConnection)
            val diagnostics = vm.uiState.value.connectionDiagnostics!!
            assertEquals(DiagnosticRowTone.VERIFIED, diagnostics.imap.tone)
            assertEquals(DiagnosticRowTone.FAILED, diagnostics.smtp.tone)
            assertEquals(R.string.account_diag_hint_auth, diagnostics.smtp.hintText?.resId)

            // Entered SMTP password overrides stored SMTP secret while IMAP keeps stored secret
            vm.testExistingAccountConnection(
                accountId = "acc-1",
                email = "alex@fastmail.com",
                servers = servers,
                secret = null,
                smtpSecret = "override-smtp-pass",
                useSeparateSmtpCredentials = true,
            )
            advanceUntilIdle()

            assertEquals("stored-imap-pass", capturedSecret)
            assertEquals("override-smtp-pass", capturedSmtpSecret)

            // Disabling separate SMTP credentials passes null smtpSecret
            vm.testExistingAccountConnection(
                accountId = "acc-1",
                email = "alex@fastmail.com",
                servers = servers.copy(smtpUsername = null),
                secret = null,
                smtpSecret = null,
                useSeparateSmtpCredentials = false,
            )
            advanceUntilIdle()

            assertEquals("stored-imap-pass", capturedSecret)
            assertNull(capturedSmtpSecret)

            vm.clearConnectionDiagnostics()
            advanceUntilIdle()
            assertNull(vm.uiState.value.connectionDiagnostics)

            collectJob.cancel()
        }

    @Test
    fun `action confirmation toggles persist through SettingsViewModel`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = SettingsViewModel(repo, settings)
            assertFalse(settings.settings.value.confirmBeforeDeleting)
            assertFalse(settings.settings.value.confirmBeforeArchiving)
            assertFalse(settings.settings.value.confirmBeforeSending)

            vm.setConfirmBeforeDeleting(true)
            vm.setConfirmBeforeArchiving(true)
            vm.setConfirmBeforeSending(true)
            advanceUntilIdle()

            assertTrue(settings.settings.value.confirmBeforeDeleting)
            assertTrue(settings.settings.value.confirmBeforeArchiving)
            assertTrue(settings.settings.value.confirmBeforeSending)

            vm.setConfirmBeforeDeleting(false)
            vm.setConfirmBeforeArchiving(false)
            vm.setConfirmBeforeSending(false)
            advanceUntilIdle()

            assertFalse(settings.settings.value.confirmBeforeDeleting)
            assertFalse(settings.settings.value.confirmBeforeArchiving)
            assertFalse(settings.settings.value.confirmBeforeSending)
        }

    @Test
    fun `reconnectWithPassword updates credentials, clears authRequiredAccountIds, and invokes onSuccess`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            runCurrent()

            val passwordAccount = repo.accounts.value.first { it.id == "acc-1" }
            assertTrue(passwordAccount.id in repo.authRequiredAccountIds.value)

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(passwordAccount.id in vm.uiState.value.authRequiredAccountIds)

            // Blank password is a no-op
            var onSuccessCount = 0
            vm.reconnectWithPassword(passwordAccount, "   ") { onSuccessCount++ }
            advanceUntilIdle()
            assertEquals(0, onSuccessCount)
            assertTrue(passwordAccount.id in repo.authRequiredAccountIds.value)
            assertNull(secrets.getAccountSecret(passwordAccount.id))

            // Valid password verifies, saves secret, clears authRequiredAccountIds, and invokes onSuccess
            vm.reconnectWithPassword(passwordAccount, "updated-app-password") { onSuccessCount++ }
            advanceUntilIdle()

            assertEquals(1, onSuccessCount)
            assertFalse(vm.uiState.value.isBusy)
            assertFalse(passwordAccount.id in repo.authRequiredAccountIds.value)
            assertFalse(passwordAccount.id in vm.uiState.value.authRequiredAccountIds)
            assertEquals("updated-app-password", secrets.getAccountSecret(passwordAccount.id))
            assertEquals(R.string.settings_status_account_reconnected, vm.uiState.value.statusMessageRes)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.errorRes)
            val refreshed = repo.accounts.value.first { it.id == passwordAccount.id }
            assertEquals(passwordAccount.imap, refreshed.imap)
            assertEquals(passwordAccount.smtp, refreshed.smtp)
            assertEquals(passwordAccount.username, refreshed.username)
            assertEquals(passwordAccount.smtpUsername, refreshed.smtpUsername)

            collectJob.cancel()
        }

    @Test
    fun `reconnectWithPassword preserves authRequiredAccountIds and maps error on failed verification`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun updateServers(
                        accountId: String,
                        servers: ServerConfig,
                        secret: String?,
                        smtpSecret: String?,
                    ): Unit = throw MailCoreException.Auth()
                }
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            runCurrent()

            val passwordAccount = repo.accounts.value.first { it.id == "acc-1" }
            assertTrue(passwordAccount.id in repo.authRequiredAccountIds.value)

            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            var onSuccessCalled = false
            vm.reconnectWithPassword(passwordAccount, "wrong-password") { onSuccessCalled = true }
            advanceUntilIdle()

            assertFalse(onSuccessCalled)
            assertFalse(vm.uiState.value.isBusy)
            assertTrue(passwordAccount.id in repo.authRequiredAccountIds.value)
            assertTrue(passwordAccount.id in vm.uiState.value.authRequiredAccountIds)
            assertNull(secrets.getAccountSecret(passwordAccount.id))
            assertEquals(R.string.error_auth, vm.uiState.value.errorRes)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.statusMessageRes)

            collectJob.cancel()
        }

    @Test
    fun `reconnectWithPassword forwards non-blank smtpSecret and passes null when blank`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val recordedSmtpSecrets = mutableListOf<String?>()
            val recordingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun updateServers(
                        accountId: String,
                        servers: ServerConfig,
                        secret: String?,
                        smtpSecret: String?,
                    ) {
                        recordedSmtpSecrets += smtpSecret
                        baseGateway.updateServers(accountId, servers, secret, smtpSecret)
                    }
                }
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            runCurrent()

            val passwordAccount =
                repo.accounts.value
                    .first { it.id == "acc-1" }
                    .copy(smtpUsername = "smtp-user@openmailbox.dev")
            val vm = SettingsViewModel(repo, settings)
            val collectJob = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Blank SMTP password passes null smtpSecret
            var successCount = 0
            vm.reconnectWithPassword(
                account = passwordAccount,
                password = "imap-password-1",
                smtpPassword = "   ",
            ) { successCount++ }
            advanceUntilIdle()

            assertEquals(1, successCount)
            assertEquals(listOf<String?>(null), recordedSmtpSecrets)
            assertEquals("imap-password-1", secrets.getAccountSecret(passwordAccount.id))
            assertNull(secrets.getSmtpSecret(passwordAccount.id))

            // Non-blank SMTP password forwards smtpSecret and persists it
            vm.reconnectWithPassword(
                account = passwordAccount,
                password = "imap-password-2",
                smtpPassword = "smtp-password-2",
            ) { successCount++ }
            advanceUntilIdle()

            assertEquals(2, successCount)
            assertEquals(listOf(null, "smtp-password-2"), recordedSmtpSecrets)
            assertEquals("imap-password-2", secrets.getAccountSecret(passwordAccount.id))
            assertEquals("smtp-password-2", secrets.getSmtpSecret(passwordAccount.id))

            collectJob.cancel()
        }
}
