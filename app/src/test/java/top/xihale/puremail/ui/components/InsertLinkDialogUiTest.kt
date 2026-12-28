package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.feature.compose.LinkDraft
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w600dp-h891dp-xxhdpi")
class InsertLinkDialogUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun rendersPrefilledDraft_updatesConfirmEnablement_andDispatchesConfirmCallback() {
        val confirmed = mutableListOf<Pair<String, String>>()
        var dismissClicks = 0

        composeRule.setContent {
            PureMailTheme(
                themePreference = ThemePreference.LIGHT,
                pureDark = false,
                reduceMotion = true,
            ) {
                Box {
                    InsertLinkDialog(
                        initialDraft = LinkDraft(label = "PureMail", url = "https://"),
                        dismissLabel = resString(R.string.compose_close),
                        onConfirm = { label, url -> confirmed += label to url },
                        onDismiss = { dismissClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(resString(R.string.compose_link_dialog_title)).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction() and hasText("PureMail")).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction() and hasText("https://")).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.compose_close)).assertIsDisplayed()

        composeRule
            .onNodeWithText(resString(R.string.compose_link_insert))
            .assertIsDisplayed()
            .assertIsNotEnabled()

        composeRule
            .onNode(hasSetTextAction() and hasText("PureMail"))
            .performTextReplacement("PureMail Docs")
        composeRule
            .onNode(hasSetTextAction() and hasText("https://"))
            .performTextReplacement("https://puremail.app/docs")

        composeRule
            .onNodeWithText(resString(R.string.compose_link_insert))
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf("PureMail Docs" to "https://puremail.app/docs"), confirmed)
        assertEquals(0, dismissClicks)
    }

    @Test
    fun rendersCustomDismissLabel_andDispatchesDismissCallback() {
        var confirmClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            PureMailTheme(
                themePreference = ThemePreference.DARK,
                pureDark = false,
                reduceMotion = true,
            ) {
                Box {
                    InsertLinkDialog(
                        initialDraft = LinkDraft(label = "", url = "https://puremail.app"),
                        dismissLabel = resString(R.string.settings_cancel),
                        onConfirm = { _, _ -> confirmClicks++ },
                        onDismiss = { dismissClicks++ },
                    )
                }
            }
        }

        composeRule.onNode(hasSetTextAction() and hasText("https://puremail.app")).assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.compose_link_insert))
            .assertIsDisplayed()
            .assertIsEnabled()

        composeRule
            .onNodeWithText(resString(R.string.settings_cancel))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(0, confirmClicks)
        assertEquals(1, dismissClicks)
    }
}
