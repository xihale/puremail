package top.xihale.puremail.feature.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReconnectPasswordDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        appScope.cancel()
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun sampleAccount(smtpUsername: String? = null): Account =
        Account(
            id = "acc-1",
            email = "alex@example.com",
            displayName = "Alex",
            color = 0xFF0058BCL,
            imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
            smtp = ServerEndpoint("smtp.example.com", 587, Security.START_TLS),
            username = "alex@example.com",
            smtpUsername = smtpUsername,
            authentication = Authentication.PASSWORD,
        )

    @Test
    fun singleCredentialAccount_hidesSmtpFieldAndSubmitsOnImeDone() {
        var submittedPassword: String? = null
        var submittedSmtpPassword: String? = "sentinel"
        var confirmCalls = 0

        composeRule.setContent {
            MaterialTheme {
                ReconnectPasswordDialog(
                    account = sampleAccount(smtpUsername = null),
                    isBusy = false,
                    errorText = null,
                    onClearError = {},
                    onConfirm = { password, smtpPassword ->
                        confirmCalls++
                        submittedPassword = password
                        submittedSmtpPassword = smtpPassword
                    },
                    onOpenServers = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val smtpLabel = context.getString(R.string.account_reconnect_smtp_password_label)
        composeRule.onNodeWithText(smtpLabel).assertDoesNotExist()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)

        // Blank submit via IME Done is ignored
        composeRule.onAllNodes(hasSetTextAction())[0].performImeAction()
        composeRule.waitForIdle()
        assertEquals(0, confirmCalls)

        // Entering password and pressing IME Done submits with null smtpPassword
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("imap-secret")
        composeRule.onAllNodes(hasSetTextAction())[0].performImeAction()
        composeRule.waitForIdle()

        assertEquals(1, confirmCalls)
        assertEquals("imap-secret", submittedPassword)
        assertNull(submittedSmtpPassword)
    }

    @Test
    fun separateSmtpAccount_showsOptionalSmtpFieldAndSubmitsOnImeDone() {
        var submittedPassword: String? = null
        var submittedSmtpPassword: String? = null
        var confirmCalls = 0

        composeRule.setContent {
            MaterialTheme {
                ReconnectPasswordDialog(
                    account = sampleAccount(smtpUsername = "smtp-user@example.com"),
                    isBusy = false,
                    errorText = null,
                    onClearError = {},
                    onConfirm = { password, smtpPassword ->
                        confirmCalls++
                        submittedPassword = password
                        submittedSmtpPassword = smtpPassword
                    },
                    onOpenServers = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val smtpLabel = context.getString(R.string.account_reconnect_smtp_password_label)
        composeRule.onNodeWithText(smtpLabel).assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)

        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("new-imap-pass")
        composeRule.onAllNodes(hasSetTextAction())[1].performTextInput("new-smtp-pass")
        composeRule.onAllNodes(hasSetTextAction())[1].performImeAction()
        composeRule.waitForIdle()

        assertEquals(1, confirmCalls)
        assertEquals("new-imap-pass", submittedPassword)
        assertEquals("new-smtp-pass", submittedSmtpPassword)
    }

    @Test
    fun busyState_disablesPasswordVisibilityToggles() {
        composeRule.setContent {
            MaterialTheme {
                ReconnectPasswordDialog(
                    account = sampleAccount(smtpUsername = "smtp-user@example.com"),
                    isBusy = true,
                    errorText = null,
                    onClearError = {},
                    onConfirm = { _, _ -> },
                    onOpenServers = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val showPasswordCd = context.getString(R.string.account_show_password_cd)
        val toggles = composeRule.onAllNodesWithContentDescription(showPasswordCd)
        toggles.assertCountEquals(2)
        toggles[0].assertIsNotEnabled()
        toggles[1].assertIsNotEnabled()
    }

    @Test
    fun errorBanner_exposesPoliteLiveRegionSemantics() {
        val errorMessage = context.getString(R.string.error_auth)

        composeRule.setContent {
            MaterialTheme {
                ReconnectPasswordDialog(
                    account = sampleAccount(smtpUsername = null),
                    isBusy = false,
                    errorText = errorMessage,
                    onClearError = {},
                    onConfirm = { _, _ -> },
                    onOpenServers = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(errorMessage)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun accountDetailScreen_keepsReconnectDialogOpenAcrossStateRestoration() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { repo.boot() }
        val vm = SettingsViewModel(repo, settings)
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MaterialTheme {
                AccountDetailSettingsScreen(
                    accountId = "acc-1",
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    onOpenIdentity = {},
                    onOpenServers = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val reconnectLabel = context.getString(R.string.account_badge_reconnect)
        val dialogTitle = context.getString(R.string.account_reconnect_dialog_title)

        composeRule.onNodeWithText(reconnectLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()
    }
}
