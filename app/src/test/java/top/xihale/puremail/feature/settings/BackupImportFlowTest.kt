package top.xihale.puremail.feature.settings

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.backup.BackupImportResult
import top.xihale.puremail.data.backup.BackupManager
import top.xihale.puremail.data.backup.OAuthAccountHint
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.navigation.RouteLaunchState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupImportFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetStateBefore() {
        RouteLaunchState.pendingOAuthProviderName = null
        RouteLaunchState.pendingOAuthReturnToCaller = false
        RouteLaunchState.pendingOAuthCallback.value = null
    }

    @After
    fun resetStateAfter() {
        RouteLaunchState.pendingOAuthProviderName = null
        RouteLaunchState.pendingOAuthReturnToCaller = false
        RouteLaunchState.pendingOAuthCallback.value = null
    }

    private fun createController(
        launchedMimes: MutableList<Array<String>> = mutableListOf(),
    ): BackupImportController {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settingsRepo = InMemorySettingsRepository()
        val secretStore = InMemorySecretStore()
        val mailRepo =
            MailRepository(
                gateway = FakeMailCoreGateway(),
                secretStore = secretStore,
                settingsRepository = settingsRepo,
                undoManager = UndoManager(scope),
                scope = scope,
            )
        val backupManager = BackupManager(mailRepo, settingsRepo, secretStore)
        return BackupImportController(
            context = context,
            resources = context.resources,
            scope = scope,
            mailRepository = mailRepo,
            backupManager = backupManager,
            snackbarHostState = SnackbarHostState(),
            onRestoreCompletedWithAccounts = null,
            launchOpenDocument = { mimes -> launchedMimes += mimes },
        )
    }

    @Test
    fun launchPicker_broadensSafMimeFilterToWildcard() {
        val launched = mutableListOf<Array<String>>()
        val controller = createController(launched)

        controller.launchPicker()

        assertEquals(1, launched.size)
        assertArrayEquals(arrayOf("*/*"), launched.first())
    }

    @Test
    fun startOAuthSignIn_serverAndPasswordHintsRouteToCustomProvider() {
        val controller = createController()
        val openedProviders = mutableListOf<EmailProvider>()

        controller.startOAuthSignIn(
            hint = OAuthAccountHint(email = "custom@example.com", displayName = "Custom", authentication = Authentication.SERVER),
            onOpenAddAccount = { openedProviders += it },
        )
        controller.startOAuthSignIn(
            hint = OAuthAccountHint(email = "pass@example.com", displayName = "Pass", authentication = Authentication.PASSWORD),
            onOpenAddAccount = { openedProviders += it },
        )

        assertEquals(listOf(EmailProvider.CUSTOM, EmailProvider.CUSTOM), openedProviders)
    }

    @Test
    fun importResultSummaryContent_marksSignedInAccountsAndKeepsRemainingActionable() {
        val clickedHints = mutableListOf<String>()
        val result =
            BackupImportResult(
                importedCount = 0,
                updatedCount = 0,
                skippedCount = 0,
                settingsRestored = true,
                oauthHints =
                    listOf(
                        OAuthAccountHint(email = "Alice@Example.com", displayName = "Alice", authentication = Authentication.GOOGLE),
                        OAuthAccountHint(email = "bob@example.com", displayName = "Bob", authentication = Authentication.MICROSOFT),
                    ),
                errors = emptyList(),
            )

        composeRule.setContent {
            MaterialTheme {
                ImportResultSummaryContent(
                    result = result,
                    onSignInOAuth = { clickedHints += it.email },
                    onDismiss = {},
                    signedInEmails = setOf("alice@example.com"),
                )
            }
        }

        composeRule.onNodeWithText("Signed in").assertIsDisplayed()
        composeRule.onAllNodesWithText("Sign in").assertCountEquals(1)
        composeRule.onNodeWithText("Sign in").performClick()

        assertEquals(listOf("bob@example.com"), clickedHints)
    }

    @Test
    fun backupImportDialogs_onboardingSummaryExposesDialogActionButtons() {
        val controller = createController()
        var continued = false
        controller.importResult =
            BackupImportResult(
                importedCount = 1,
                updatedCount = 0,
                skippedCount = 0,
                settingsRestored = true,
                oauthHints =
                    listOf(
                        OAuthAccountHint(email = "one@example.com", displayName = "One", authentication = Authentication.GOOGLE),
                        OAuthAccountHint(email = "two@example.com", displayName = "Two", authentication = Authentication.MICROSOFT),
                    ),
                errors = emptyList(),
            )

        composeRule.setContent {
            MaterialTheme {
                BackupImportDialogs(
                    controller = controller,
                    hasExistingAccounts = true,
                    showResultInDialog = true,
                    onContinueToInbox = { continued = true },
                )
            }
        }

        composeRule.onNodeWithText("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Continue to Inbox").assertIsDisplayed().performClick()

        assertTrue(continued)
    }

    @Test
    fun backupSettingsScreen_includePasswordsRowIsFullRowToggleable() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settingsRepo = InMemorySettingsRepository()
        val secretStore = InMemorySecretStore()
        val mailRepo =
            MailRepository(
                gateway = FakeMailCoreGateway(),
                secretStore = secretStore,
                settingsRepository = settingsRepo,
                undoManager = UndoManager(scope),
                scope = scope,
            )

        composeRule.setContent {
            MaterialTheme {
                BackupSettingsScreen(
                    mailRepository = mailRepo,
                    settingsRepository = settingsRepo,
                    secretStore = secretStore,
                    onNavigateBack = {},
                )
            }
        }

        composeRule
            .onNode(isToggleable())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasText("Include account passwords", substring = true))
            .assertIsOn()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun backupImportDialogs_decryptingStateDisablesPassphraseVisibilityToggle() {
        val controller = createController()
        controller.pendingImportUri = Uri.parse("content://example/backup.ombak")
        controller.showImportPassphraseDialog = true
        controller.isDecrypting = true

        composeRule.setContent {
            MaterialTheme {
                BackupImportDialogs(
                    controller = controller,
                    hasExistingAccounts = false,
                )
            }
        }
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val showPassphraseCd = context.getString(R.string.backup_show_passphrase_cd)
        composeRule.onNodeWithContentDescription(showPassphraseCd).assertIsNotEnabled()
    }
}
