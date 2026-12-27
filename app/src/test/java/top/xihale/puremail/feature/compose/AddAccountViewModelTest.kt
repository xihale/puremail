package top.xihale.puremail.feature.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.ConnectionErrorKind
import top.xihale.puremail.core.ConnectionStageResult
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.core.ConnectionTestResult
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SignInRequest
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.accounts.AddAccountUiState
import top.xihale.puremail.feature.accounts.AddAccountViewModel
import top.xihale.puremail.feature.accounts.CredentialsDockActions
import top.xihale.puremail.feature.accounts.CredentialsDockPrimaryAction
import top.xihale.puremail.feature.accounts.CredentialsDockSecondaryAction
import top.xihale.puremail.feature.accounts.DiagnosticStageStatus
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.accounts.resolveCredentialsDockActions
import top.xihale.puremail.navigation.RouteLaunchState

@OptIn(ExperimentalCoroutinesApi::class)
class AddAccountViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        RouteLaunchState.pendingOAuthProviderName = null
    }

    @After
    fun tearDown() {
        RouteLaunchState.pendingOAuthProviderName = null
        Dispatchers.resetMain()
    }

    @Test
    fun `discoverServers populates IMAP and SMTP endpoints for custom provider`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("user@acme.org")
            vm.discoverServers()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("imap.acme.org", state.imapHost)
            assertEquals("993", state.imapPort)
            assertEquals(Security.TLS, state.imapSecurity)
            assertEquals("smtp.acme.org", state.smtpHost)
            assertEquals("465", state.smtpPort)
            assertNull(state.error)
        }

    @Test
    fun `connectManual adds account and surfaces duplicate error on retry`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val secrets = InMemorySecretStore()
            val repo =
                MailRepository(
                    gateway,
                    secrets,
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.FASTMAIL)
            vm.updateDisplayName("Jane Doe")
            vm.updateEmail("jane@fastmail.com")
            vm.updatePassword("app-secret-123")
            vm.connectManual()
            advanceUntilIdle()

            val added = vm.uiState.value.addedAccount
            assertNotNull(added)
            assertEquals("jane@fastmail.com", added!!.email)
            assertEquals("app-secret-123", secrets.getAccountSecret(added.id))

            // Re-adding same email should surface friendly duplicate error
            vm.connectManual()
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.error
                    ?.contains("already added", ignoreCase = true) == true,
            )
        }

    @Test
    fun `OAuth sign-in emits Custom Tabs SignInRequest and completes callback`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            vm.updateEmail("alex@gmail.com")
            vm.updateDisplayName("Alex")
            vm.startOAuthSignIn()
            advanceUntilIdle()

            val request = vm.uiState.value.pendingSignInRequest
            assertNotNull(request)
            assertTrue(request!!.url.contains("google"))
            vm.consumeSignInRequest()
            assertNull(vm.uiState.value.pendingSignInRequest)

            vm.completeOAuthCallback("puremail://oauth/callback?code=xyz")
            advanceUntilIdle()

            assertNotNull(vm.uiState.value.addedAccount)
            assertEquals(1, repo.accounts.value.size)
        }

    @Test
    fun `Google provider defaults to OAuth-first mode with separate OAuth hint and Gmail presets`() =
        runTest(testDispatcher) {
            val repo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            val initial = vm.uiState.value
            assertFalse(EmailProvider.GOOGLE.defaultToAppPassword)
            assertFalse(initial.showManualServerFields)
            assertFalse(initial.isOAuthError)
            assertEquals(R.string.account_provider_google_oauth_hint, EmailProvider.GOOGLE.oauthHintRes)
            assertEquals(R.string.account_provider_google_hint, EmailProvider.GOOGLE.credentialHintRes)
            assertNotEquals(EmailProvider.GOOGLE.oauthHintRes, EmailProvider.GOOGLE.credentialHintRes)
            assertEquals("imap.gmail.com", initial.imapHost)
            assertEquals("993", initial.imapPort)
            assertEquals("smtp.gmail.com", initial.smtpHost)
            assertEquals("465", initial.smtpPort)
        }

    @Test
    fun `Google manual App Password fallback toggles cleanly preserves email and strips spaces`() =
        runTest(testDispatcher) {
            val secrets = InMemorySecretStore()
            val repo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    secrets,
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            vm.updateEmail("user@gmail.com")
            vm.updateDisplayName("Gmail User")

            // Switch to App Password fallback
            vm.setShowManualServerFields(true)
            assertTrue(vm.uiState.value.showManualServerFields)
            assertEquals("user@gmail.com", vm.uiState.value.email)
            assertEquals("Gmail User", vm.uiState.value.displayName)

            // Back to Google OAuth
            vm.setShowManualServerFields(false)
            assertFalse(vm.uiState.value.showManualServerFields)
            assertEquals("user@gmail.com", vm.uiState.value.email)

            // Switch back to App Password and connect with spaced 16-char password
            vm.setShowManualServerFields(true)
            vm.updatePassword("abcd efgh ijkl mnop")
            vm.connectManual()
            advanceUntilIdle()

            val added = vm.uiState.value.addedAccount
            assertNotNull(added)
            assertEquals("user@gmail.com", added!!.email)
            assertEquals("abcdefghijklmnop", secrets.getAccountSecret(added.id))
        }

    @Test
    fun `Google OAuth start error offers App Password recovery without clearing email or name`() =
        runTest(testDispatcher) {
            val gateway =
                FailingOAuthGateway(
                    beginSignInError = MailCoreException.Server("OAuth verification restricted"),
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            vm.updateEmail("workspace@company.com")
            vm.updateDisplayName("Workspace User")
            vm.startOAuthSignIn()
            advanceUntilIdle()

            val errored = vm.uiState.value
            assertNotNull(errored.error)
            assertTrue(errored.isOAuthError)
            assertFalse(errored.showManualServerFields)

            vm.switchToAppPasswordFallback()

            val recovered = vm.uiState.value
            assertNull(recovered.error)
            assertNull(recovered.errorText)
            assertFalse(recovered.isOAuthError)
            assertTrue(recovered.showManualServerFields)
            assertEquals("workspace@company.com", recovered.email)
            assertEquals("Workspace User", recovered.displayName)
        }

    @Test
    fun `Google OAuth callback error offers App Password recovery without clearing email or name`() =
        runTest(testDispatcher) {
            val gateway =
                FailingOAuthGateway(
                    callbackError = MailCoreException.Cancelled(),
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            vm.updateEmail("alex@gmail.com")
            vm.updateDisplayName("Alex")
            vm.completeOAuthCallback("top.xihale.puremail:/oauth2redirect?error=access_denied")
            advanceUntilIdle()

            val errored = vm.uiState.value
            assertNotNull(errored.error)
            assertTrue(errored.isOAuthError)
            assertFalse(errored.showManualServerFields)

            vm.switchToAppPasswordFallback()

            val recovered = vm.uiState.value
            assertNull(recovered.error)
            assertNull(recovered.errorText)
            assertFalse(recovered.isOAuthError)
            assertTrue(recovered.showManualServerFields)
            assertEquals("alex@gmail.com", recovered.email)
            assertEquals("Alex", recovered.displayName)
        }

    @Test
    fun `custom server OAuth discovery surfaces server OAuth and starts beginServerSignIn`() =
        runTest(testDispatcher) {
            val gateway =
                ServerOAuthGateway(
                    probeHandler = { _, imap ->
                        if (imap.host == "imap.acme.org") "https://auth.acme.org" else null
                    },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("user@acme.org")
            vm.discoverServers()
            advanceUntilIdle()

            val discovered = vm.uiState.value
            assertTrue(discovered.showManualServerFields)
            assertEquals("https://auth.acme.org", discovered.discoveredOAuthIssuer)
            assertEquals(
                CredentialsDockActions(
                    primary = CredentialsDockPrimaryAction.SERVER_OAUTH,
                    secondary = CredentialsDockSecondaryAction.MANUAL_CONNECT,
                ),
                resolveCredentialsDockActions(discovered),
            )

            vm.startOAuthSignIn()
            advanceUntilIdle()

            val request = vm.uiState.value.pendingSignInRequest
            assertNotNull(request)
            assertTrue(request!!.url.contains("imap.acme.org/oauth/authorize"))
            assertTrue(request.url.contains("login_hint=user@acme.org"))
        }

    @Test
    fun `editing email or IMAP host or probing non-OAuth server clears discoveredOAuthIssuer`() =
        runTest(testDispatcher) {
            var nextIssuer: String? = "https://auth.acme.org"
            val gateway =
                ServerOAuthGateway(
                    probeHandler = { _, _ -> nextIssuer },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("user@acme.org")
            vm.discoverServers()
            advanceUntilIdle()
            assertEquals("https://auth.acme.org", vm.uiState.value.discoveredOAuthIssuer)

            // Editing IMAP host clears stale issuer
            vm.updateImapHost("imap.other.org")
            assertNull(vm.uiState.value.discoveredOAuthIssuer)

            // Re-probe via testConnection sets issuer, then editing email clears it
            vm.testConnection()
            advanceUntilIdle()
            assertEquals("https://auth.acme.org", vm.uiState.value.discoveredOAuthIssuer)

            vm.updateEmail("other@other.org")
            assertNull(vm.uiState.value.discoveredOAuthIssuer)

            // Probing an OAuth server then a non-OAuth server clears prior issuer
            vm.testConnection()
            advanceUntilIdle()
            assertEquals("https://auth.acme.org", vm.uiState.value.discoveredOAuthIssuer)

            nextIssuer = null
            vm.testConnection()
            advanceUntilIdle()
            assertNull(vm.uiState.value.discoveredOAuthIssuer)
        }

    @Test
    fun `resolveCredentialsDockActions handles preset OAuth, app-password, and custom providers`() {
        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.PROVIDER_OAUTH,
                secondary = CredentialsDockSecondaryAction.SHOW_APP_PASSWORD_FALLBACK,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.GOOGLE,
                    showManualServerFields = false,
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.MANUAL_CONNECT,
                secondary = CredentialsDockSecondaryAction.BACK_TO_GOOGLE_OAUTH,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.GOOGLE,
                    showManualServerFields = true,
                    discoveredOAuthIssuer = "https://accounts.google.com",
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.PROVIDER_OAUTH,
                secondary = CredentialsDockSecondaryAction.SHOW_MANUAL_SETUP,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.MICROSOFT,
                    showManualServerFields = false,
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.MANUAL_CONNECT,
                secondary = CredentialsDockSecondaryAction.HIDE_MANUAL_SETUP,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.MICROSOFT,
                    showManualServerFields = true,
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.MANUAL_CONNECT,
                secondary = null,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.FASTMAIL,
                    showManualServerFields = true,
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.MANUAL_CONNECT,
                secondary = null,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.CUSTOM,
                    showManualServerFields = true,
                    discoveredOAuthIssuer = null,
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.SERVER_OAUTH,
                secondary = CredentialsDockSecondaryAction.MANUAL_CONNECT,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.CUSTOM,
                    showManualServerFields = true,
                    discoveredOAuthIssuer = "https://auth.example.com",
                ),
            ),
        )

        assertEquals(
            CredentialsDockActions(
                primary = CredentialsDockPrimaryAction.SERVER_OAUTH,
                secondary = null,
            ),
            resolveCredentialsDockActions(
                AddAccountUiState(
                    provider = EmailProvider.CUSTOM,
                    showManualServerFields = false,
                    discoveredOAuthIssuer = "https://auth.example.com",
                ),
            ),
        )
    }

    @Test
    fun `Microsoft OAuth tracks pendingOAuthProviderName, preserves displayName on callback, and clears on ViewModel clear`() =
        runTest(testDispatcher) {
            var capturedDisplayName: String? = null
            val gateway =
                RecordingOAuthGateway(
                    onAddOAuthAccount = { _, displayName -> capturedDisplayName = displayName },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val store = ViewModelStore()
            val vm =
                ViewModelProvider(
                    store,
                    AddAccountViewModel.factory(repo, initialProvider = EmailProvider.MICROSOFT),
                )[AddAccountViewModel::class.java]

            vm.updateEmail("user@outlook.com")
            vm.updateDisplayName("Work Outlook")
            vm.startOAuthSignIn()
            advanceUntilIdle()

            assertEquals(EmailProvider.MICROSOFT.name, RouteLaunchState.pendingOAuthProviderName)
            assertNotNull(vm.uiState.value.pendingSignInRequest)

            vm.completeOAuthCallback("top.xihale.puremail:/oauth2redirect?code=ms-code")
            advanceUntilIdle()

            assertEquals("Work Outlook", capturedDisplayName)
            assertEquals(EmailProvider.MICROSOFT, vm.uiState.value.provider)
            assertNotNull(vm.uiState.value.addedAccount)

            store.clear()
            assertNull(RouteLaunchState.pendingOAuthProviderName)
        }

    @Test
    fun `Microsoft OAuth callback failure keeps Microsoft provider and displayName`() =
        runTest(testDispatcher) {
            val gateway =
                FailingOAuthGateway(
                    callbackError = MailCoreException.Cancelled(),
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.MICROSOFT)
            vm.updateDisplayName("My Outlook")
            vm.completeOAuthCallback("top.xihale.puremail:/oauth2redirect?error=access_denied")
            advanceUntilIdle()

            val errored = vm.uiState.value
            assertEquals(EmailProvider.MICROSOFT, errored.provider)
            assertEquals("My Outlook", errored.displayName)
            assertTrue(errored.isOAuthError)
            assertNotNull(errored.error)
        }

    @Test
    fun `Custom server OAuth records pendingOAuthProviderName, preserves displayName, and clears on start failure`() =
        runTest(testDispatcher) {
            var failBeginServerSignIn = false
            var capturedDisplayName: String? = null
            val gateway =
                ServerOAuthGateway(
                    probeHandler = { _, _ -> "https://auth.acme.org" },
                    beginServerSignInError = { if (failBeginServerSignIn) MailCoreException.Server("OAuth unavailable") else null },
                    onAddOAuthAccount = { _, displayName -> capturedDisplayName = displayName },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("user@acme.org")
            vm.updateDisplayName("Acme Custom")
            vm.discoverServers()
            advanceUntilIdle()

            vm.startOAuthSignIn()
            advanceUntilIdle()
            assertEquals(EmailProvider.CUSTOM.name, RouteLaunchState.pendingOAuthProviderName)
            assertNotNull(vm.uiState.value.pendingSignInRequest)

            vm.completeOAuthCallback("top.xihale.puremail:/oauth2redirect?code=custom-code")
            advanceUntilIdle()
            assertEquals("Acme Custom", capturedDisplayName)

            // Failure clears pendingOAuthProviderName
            failBeginServerSignIn = true
            RouteLaunchState.pendingOAuthProviderName = null
            vm.startOAuthSignIn()
            advanceUntilIdle()
            assertNull(RouteLaunchState.pendingOAuthProviderName)
            assertTrue(vm.uiState.value.isOAuthError)
        }

    @Test
    fun `testConnection full pass verifies both IMAP and SMTP with normalized credentials without persisting account`() =
        runTest(testDispatcher) {
            var capturedSecret: String? = null
            var capturedSmtpSecret: String? = null
            var capturedServers: ServerConfig? = null
            val gateway =
                ConnectionTestGateway(
                    onTestConnection = { _, servers, secret, smtpSecret ->
                        capturedServers = servers
                        capturedSecret = secret
                        capturedSmtpSecret = smtpSecret
                        ConnectionTestResult(
                            imap = ConnectionStageResult(ConnectionStageStatus.AUTHENTICATED),
                            smtp = ConnectionStageResult(ConnectionStageStatus.AUTHENTICATED),
                            oauthIssuer = null,
                        )
                    },
                )
            val secrets = InMemorySecretStore()
            val repo =
                MailRepository(
                    gateway,
                    secrets,
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
            vm.setShowManualServerFields(true)
            vm.updateEmail("alex@gmail.com")
            vm.updatePassword("abcd efgh ijkl mnop")
            vm.setUseSeparateSmtpCredentials(true)
            vm.updateSmtpUsername("smtp-user@gmail.com")
            vm.updateSmtpPassword("qrst uvwx yzab cdef")

            vm.testConnection()
            advanceUntilIdle()

            assertEquals("abcdefghijklmnop", capturedSecret)
            assertEquals("qrstuvwxyzabcdef", capturedSmtpSecret)
            assertEquals("imap.gmail.com", capturedServers?.imap?.host)
            assertEquals(993, capturedServers?.imap?.port)
            assertEquals("smtp.gmail.com", capturedServers?.smtp?.host)
            assertEquals(465, capturedServers?.smtp?.port)
            assertEquals("smtp-user@gmail.com", capturedServers?.smtpUsername)

            val state = vm.uiState.value
            val diagnostic = state.connectionDiagnostic
            assertNotNull(diagnostic)
            assertEquals(DiagnosticStageStatus.VERIFIED, diagnostic!!.imap.status)
            assertEquals(R.string.account_diag_imap_verified, diagnostic.imap.headlineText.resId)
            assertEquals(R.string.account_diag_stage_login_ok, diagnostic.imap.detailText.resId)
            assertEquals(listOf<Any>("imap.gmail.com", 993), diagnostic.imap.detailText.args)
            assertEquals(DiagnosticStageStatus.VERIFIED, diagnostic.smtp.status)
            assertEquals(R.string.account_diag_smtp_verified, diagnostic.smtp.headlineText.resId)
            assertEquals(R.string.account_diag_stage_login_ok, diagnostic.smtp.detailText.resId)
            assertEquals(listOf<Any>("smtp.gmail.com", 465), diagnostic.smtp.detailText.args)
            assertNull(state.addedAccount)
            assertTrue(repo.accounts.value.isEmpty())
            assertTrue(gateway.listAccounts().isEmpty())
        }

    @Test
    fun `testConnection partial pass marks IMAP verified and SMTP failed with fix hint while keeping inputs intact`() =
        runTest(testDispatcher) {
            val gateway =
                ConnectionTestGateway(
                    onTestConnection = { _, _, _, _ ->
                        ConnectionTestResult(
                            imap = ConnectionStageResult(ConnectionStageStatus.AUTHENTICATED),
                            smtp =
                                ConnectionStageResult(
                                    status = ConnectionStageStatus.FAILED,
                                    errorKind = ConnectionErrorKind.NETWORK,
                                    detail = "connection refused",
                                ),
                            oauthIssuer = null,
                        )
                    },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("alex@example.com")
            vm.updatePassword("my-secret")
            vm.updateImapHost("imap.example.com")
            vm.updateImapPort("993")
            vm.updateSmtpHost("smtp.example.com")
            vm.updateSmtpPort("465")

            vm.testConnection()
            advanceUntilIdle()

            val state = vm.uiState.value
            val diagnostic = state.connectionDiagnostic
            assertNotNull(diagnostic)
            assertEquals(DiagnosticStageStatus.VERIFIED, diagnostic!!.imap.status)
            assertEquals(R.string.account_diag_imap_verified, diagnostic.imap.headlineText.resId)
            assertEquals(DiagnosticStageStatus.FAILED, diagnostic.smtp.status)
            assertEquals(R.string.account_diag_smtp_failed, diagnostic.smtp.headlineText.resId)
            assertEquals(R.string.account_diag_hint_network, diagnostic.smtp.detailText.resId)
            assertEquals(listOf<Any>("smtp.example.com", 465), diagnostic.smtp.detailText.args)

            // Form inputs remain intact for immediate editing
            assertEquals("alex@example.com", state.email)
            assertEquals("my-secret", state.password)
            assertEquals("imap.example.com", state.imapHost)
            assertEquals("smtp.example.com", state.smtpHost)
            assertEquals("465", state.smtpPort)

            // Editing SMTP port clears stale diagnostic
            vm.updateSmtpPort("587")
            assertNull(vm.uiState.value.connectionDiagnostic)
        }

    @Test
    fun `testConnection with SMTP auth failure maps to actionable auth fix hint`() =
        runTest(testDispatcher) {
            val gateway =
                ConnectionTestGateway(
                    onTestConnection = { _, _, _, _ ->
                        ConnectionTestResult(
                            imap = ConnectionStageResult(ConnectionStageStatus.AUTHENTICATED),
                            smtp =
                                ConnectionStageResult(
                                    status = ConnectionStageStatus.FAILED,
                                    errorKind = ConnectionErrorKind.AUTH,
                                ),
                            oauthIssuer = null,
                        )
                    },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("alex@example.com")
            vm.updatePassword("wrong-smtp-password")
            vm.updateImapHost("imap.example.com")
            vm.updateSmtpHost("smtp.example.com")

            vm.testConnection()
            advanceUntilIdle()

            val diagnostic = vm.uiState.value.connectionDiagnostic
            assertNotNull(diagnostic)
            assertEquals(DiagnosticStageStatus.VERIFIED, diagnostic!!.imap.status)
            assertEquals(DiagnosticStageStatus.FAILED, diagnostic.smtp.status)
            assertEquals(R.string.account_diag_hint_auth, diagnostic.smtp.detailText.resId)
        }

    @Test
    fun `testConnection with blank password probes reachability and OAuth without claiming auth succeeded`() =
        runTest(testDispatcher) {
            var capturedSecret: String? = "non-null-sentinel"
            val gateway =
                ConnectionTestGateway(
                    onTestConnection = { _, _, secret, _ ->
                        capturedSecret = secret
                        ConnectionTestResult(
                            imap = ConnectionStageResult(ConnectionStageStatus.REACHABLE),
                            smtp = ConnectionStageResult(ConnectionStageStatus.REACHABLE),
                            oauthIssuer = "https://auth.example.com",
                        )
                    },
                )
            val repo =
                MailRepository(
                    gateway,
                    InMemorySecretStore(),
                    InMemorySettingsRepository(),
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()

            val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.CUSTOM)
            vm.updateEmail("alex@example.com")
            vm.updateImapHost("imap.example.com")
            vm.updateSmtpHost("smtp.example.com")

            vm.testConnection()
            advanceUntilIdle()

            assertNull(capturedSecret)
            val state = vm.uiState.value
            assertEquals("https://auth.example.com", state.discoveredOAuthIssuer)
            val diagnostic = state.connectionDiagnostic
            assertNotNull(diagnostic)
            assertEquals(DiagnosticStageStatus.REACHABLE, diagnostic!!.imap.status)
            assertEquals(R.string.account_diag_imap_reachable, diagnostic.imap.headlineText.resId)
            assertEquals(R.string.account_diag_stage_reachable_oauth, diagnostic.imap.detailText.resId)
            assertEquals(DiagnosticStageStatus.REACHABLE, diagnostic.smtp.status)
            assertEquals(R.string.account_diag_smtp_reachable, diagnostic.smtp.headlineText.resId)
            assertEquals(R.string.account_diag_stage_reachable_unverified, diagnostic.smtp.detailText.resId)
            assertTrue(repo.accounts.value.isEmpty())
        }

    private class RecordingOAuthGateway(
        private val delegate: FakeMailCoreGateway = FakeMailCoreGateway(seedSampleData = false),
        private val onAddOAuthAccount: (String, String) -> Unit = { _, _ -> },
    ) : MailCoreGateway by delegate {
        override suspend fun addOAuthAccount(
            callbackUrl: String,
            displayName: String,
        ): Account {
            onAddOAuthAccount(callbackUrl, displayName)
            return delegate.addOAuthAccount(callbackUrl, displayName)
        }
    }

    private class ServerOAuthGateway(
        private val delegate: FakeMailCoreGateway = FakeMailCoreGateway(seedSampleData = false),
        private val probeHandler: (String, ServerEndpoint) -> String?,
        private val beginServerSignInError: () -> Throwable? = { null },
        private val onAddOAuthAccount: (String, String) -> Unit = { _, _ -> },
    ) : MailCoreGateway by delegate {
        override suspend fun probeOAuth(
            email: String,
            imap: ServerEndpoint,
        ): String? = probeHandler(email, imap)

        override suspend fun testConnection(
            email: String,
            servers: ServerConfig,
            secret: String?,
            smtpSecret: String?,
        ): ConnectionTestResult {
            val hasSecret = !secret.isNullOrEmpty()
            val issuer = if (!hasSecret) probeHandler(email, servers.imap) else null
            return ConnectionTestResult(
                imap =
                    ConnectionStageResult(
                        status =
                            if (hasSecret) {
                                ConnectionStageStatus.AUTHENTICATED
                            } else {
                                ConnectionStageStatus.REACHABLE
                            },
                    ),
                smtp =
                    ConnectionStageResult(
                        status =
                            if (!smtpSecret.isNullOrEmpty() || hasSecret) {
                                ConnectionStageStatus.AUTHENTICATED
                            } else {
                                ConnectionStageStatus.REACHABLE
                            },
                    ),
                oauthIssuer = issuer,
            )
        }

        override suspend fun beginServerSignIn(
            email: String,
            servers: top.xihale.puremail.core.ServerConfig,
        ): SignInRequest {
            beginServerSignInError()?.let { throw it }
            return delegate.beginServerSignIn(email, servers)
        }

        override suspend fun addOAuthAccount(
            callbackUrl: String,
            displayName: String,
        ): Account {
            onAddOAuthAccount(callbackUrl, displayName)
            return delegate.addOAuthAccount(callbackUrl, displayName)
        }
    }

    private class ConnectionTestGateway(
        private val delegate: FakeMailCoreGateway = FakeMailCoreGateway(seedSampleData = false),
        private val onTestConnection: (String, ServerConfig, String?, String?) -> ConnectionTestResult,
    ) : MailCoreGateway by delegate {
        override suspend fun testConnection(
            email: String,
            servers: ServerConfig,
            secret: String?,
            smtpSecret: String?,
        ): ConnectionTestResult = onTestConnection(email, servers, secret, smtpSecret)
    }

    private class FailingOAuthGateway(
        private val delegate: FakeMailCoreGateway = FakeMailCoreGateway(seedSampleData = false),
        private val beginSignInError: Throwable? = null,
        private val callbackError: Throwable? = null,
    ) : MailCoreGateway by delegate {
        override fun beginSignIn(
            provider: Authentication,
            loginHint: String?,
        ): SignInRequest {
            beginSignInError?.let { throw it }
            return delegate.beginSignIn(provider, loginHint)
        }

        override suspend fun addOAuthAccount(
            callbackUrl: String,
            displayName: String,
        ): Account {
            callbackError?.let { throw it }
            return delegate.addOAuthAccount(callbackUrl, displayName)
        }
    }
}
