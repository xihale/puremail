package top.xihale.puremail.feature.compose

import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.accounts.AddAccountViewModel
import top.xihale.puremail.feature.accounts.EmailProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
    fun `discoverServers populates IMAP and SMTP endpoints for custom provider`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val repo = MailRepository(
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
    fun `connectManual adds account and surfaces duplicate error on retry`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val secrets = InMemorySecretStore()
        val repo = MailRepository(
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
        assertTrue(vm.uiState.value.error?.contains("already added", ignoreCase = true) == true)
    }

    @Test
    fun `OAuth sign-in emits Custom Tabs SignInRequest and completes callback`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val repo = MailRepository(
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
    fun `Google provider defaults to 16-char App Password mode and strips spaces`() = runTest {
        val secrets = InMemorySecretStore()
        val repo = MailRepository(
            FakeMailCoreGateway(seedSampleData = false),
            secrets,
            InMemorySettingsRepository(),
            UndoManager(backgroundScope),
            backgroundScope,
        )
        repo.boot()
        advanceUntilIdle()

        val vm = AddAccountViewModel(repo, initialProvider = EmailProvider.GOOGLE)
        val initial = vm.uiState.value
        assertTrue(initial.showManualServerFields)
        assertEquals("imap.gmail.com", initial.imapHost)
        assertEquals("993", initial.imapPort)
        assertEquals("smtp.gmail.com", initial.smtpHost)
        assertEquals("465", initial.smtpPort)

        vm.updateEmail("user@gmail.com")
        vm.updateDisplayName("Gmail User")
        vm.updatePassword("abcd efgh ijkl mnop")
        vm.connectManual()
        advanceUntilIdle()

        val added = vm.uiState.value.addedAccount
        assertNotNull(added)
        assertEquals("user@gmail.com", added!!.email)
        assertEquals("abcdefghijklmnop", secrets.getAccountSecret(added.id))
    }
}
