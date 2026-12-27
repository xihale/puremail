package top.xihale.puremail.feature.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.EmailTemplate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeTemplatesUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun templatesPickerSheet_rendersSearchChipsSaveDraftAndManage() {
        val followUp =
            EmailTemplate(
                id = "1",
                title = "Meeting Follow-Up",
                subject = "Notes & next steps from {{meeting_name}}",
                body = "Hi {{first_name}}, thanks for making time today.",
            )
        var selected: EmailTemplate? = null
        var manageTapped = false

        composeRule.setContent {
            MaterialTheme {
                TemplatesPickerSheet(
                    templates = listOf(followUp),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    onSelectTemplate = { selected = it },
                    onSaveDraftAsTemplate = {},
                    onManageTemplates = { manageTapped = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Templates").assertIsDisplayed()
        composeRule.onNodeWithText("Manage").assertIsDisplayed()
        composeRule.onNodeWithText("Save draft as template").assertIsDisplayed()
        composeRule.onNodeWithText("Meeting Follow-Up").assertIsDisplayed()
        composeRule.onNodeWithText("{{first_name}}").assertIsDisplayed()
        composeRule.onNodeWithText("{{meeting_name}}").assertIsDisplayed()

        composeRule.onNodeWithText("Meeting Follow-Up").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(followUp, selected)
    }

    @Test
    fun templatesPickerSheet_manageActionInvokesCallback() {
        var manageTapped = false

        composeRule.setContent {
            MaterialTheme {
                TemplatesPickerSheet(
                    templates = emptyList(),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    onSelectTemplate = {},
                    onSaveDraftAsTemplate = {},
                    onManageTemplates = { manageTapped = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Manage").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(manageTapped)
    }
}
