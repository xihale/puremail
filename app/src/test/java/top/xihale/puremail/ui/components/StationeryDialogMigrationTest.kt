package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.feature.settings.AccountNotificationChannelsDialog
import top.xihale.puremail.feature.thread.SuspiciousLinkDialog
import top.xihale.puremail.security.AppLockOverlay
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class StationeryDialogMigrationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun suspiciousLinkDialog_rendersWarningAndDispatchesCallbacks() {
        var openClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            PureMailTheme(
                themePreference = ThemePreference.DARK,
                pureDark = true,
                reduceMotion = true,
            ) {
                Box {
                    SuspiciousLinkDialog(
                        displayText = "https://trusted.example",
                        targetUrl = "https://evil.example/login",
                        onConfirm = { openClicks++ },
                        onDismiss = { dismissClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(resString(R.string.thread_suspicious_link_title)).assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.thread_suspicious_link_open))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(resString(R.string.thread_suspicious_link_cancel))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, openClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun accountNotificationChannelsDialog_rendersTwoLineTitleAndDispatchesCallbacks() {
        val sampleAccount =
            Account(
                id = "acc-1",
                email = "alex@puremail.app",
                displayName = "Alex Rivera",
                username = "alex@puremail.app",
                imap = ServerEndpoint("imap.puremail.app", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.puremail.app", 465, Security.TLS),
                authentication = Authentication.PASSWORD,
                color = 0xFF1A73E8L,
            )
        val selectedCategories = mutableListOf<Category>()
        var dismissClicks = 0

        composeRule.setContent {
            PureMailTheme(
                themePreference = ThemePreference.LIGHT,
                pureDark = false,
                reduceMotion = true,
            ) {
                Box {
                    AccountNotificationChannelsDialog(
                        account = sampleAccount,
                        isSilenced = false,
                        enabledCategories = setOf(Category.PRIMARY),
                        silentCategories = emptySet(),
                        onSelectCategory = { selectedCategories += it },
                        onDismiss = { dismissClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(resString(R.string.account_notifications_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText("Alex Rivera").assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.category_primary))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(resString(R.string.settings_close))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf(Category.PRIMARY), selectedCategories)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun appLockOverlay_disableConfirmDialog_rendersAndDispatchesCallbacks() {
        val activityController = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        var disableClicks = 0

        try {
            composeRule.setContent {
                PureMailTheme(
                    themePreference = ThemePreference.DARK,
                    pureDark = false,
                    reduceMotion = true,
                ) {
                    AppLockOverlay(
                        activity = activityController.get(),
                        canAuthenticateCheck = { false },
                        onUnlocked = {},
                        onDisableAppLock = { disableClicks++ },
                    )
                }
            }

            composeRule
                .onNodeWithText(resString(R.string.security_turn_off_app_lock_button))
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            composeRule.onNodeWithText(resString(R.string.security_turn_off_app_lock_dialog_title)).assertIsDisplayed()
            composeRule.onNodeWithText(resString(R.string.security_turn_off_app_lock_dialog_message)).assertIsDisplayed()

            composeRule
                .onNodeWithText(resString(R.string.common_cancel))
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            composeRule.onNodeWithText(resString(R.string.security_turn_off_app_lock_dialog_title)).assertDoesNotExist()
            assertEquals(0, disableClicks)

            composeRule
                .onNodeWithText(resString(R.string.security_turn_off_app_lock_button))
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            composeRule
                .onNodeWithText(resString(R.string.security_turn_off_app_lock_confirm))
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertEquals(1, disableClicks)
            composeRule.onNodeWithText(resString(R.string.security_turn_off_app_lock_dialog_title)).assertDoesNotExist()
        } finally {
            activityController.pause().stop().destroy()
        }
    }
}
