package top.xihale.puremail.feature.compose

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
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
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
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.accounts.resolveCredentialsDockActions

@OptIn(ExperimentalCoroutinesApi::class)
class AddAccountViewModelTest {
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

    private class ServerOAuthGateway(
        private val delegate: FakeMailCoreGateway = FakeMailCoreGateway(seedSampleData = false),
        private val probeHandler: (String, ServerEndpoint) -> String?,
    ) : MailCoreGateway by delegate {
        override suspend fun probeOAuth(
            email: String,
            imap: ServerEndpoint,
        ): String? = probeHandler(email, imap)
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
