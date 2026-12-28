package top.xihale.puremail.feature.compose

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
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

        composeRule.onNodeWithText("Templates").assertIsDisplayed().assert(isHeading())
        composeRule
            .onNodeWithText("Manage")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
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

    @Test
    fun templatePlaceholderFillSheet_exposesHeadingOnTitle() {
        val template =
            EmailTemplate(
                id = "2",
                title = "Intro",
                subject = "Hello {{name}}",
                body = "Nice to meet you, {{name}}.",
            )

        composeRule.setContent {
            MaterialTheme {
                TemplatePlaceholderFillSheet(
                    template = template,
                    onInsert = {},
                    onDismiss = {},
                )
            }
        }

        val title =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.templates_fill_placeholders_title)
        composeRule.onNodeWithText(title).assertIsDisplayed().assert(isHeading())
    }

    @Test
    fun unresolvedPlaceholdersSheet_rendersUnicodeAndAsciiFieldsAndTriggersSendAnyway() {
        var sentAnyway = false

        composeRule.setContent {
            MaterialTheme {
                UnresolvedPlaceholdersSheet(
                    pendingDispatch =
                        PendingPlaceholderDispatch.Send(
                            placeholders = listOf("first_name", "会议主题"),
                        ),
                    onFillAndContinue = {},
                    onSendAnyway = { sentAnyway = true },
                    onDismiss = {},
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule
            .onNodeWithText(context.getString(R.string.templates_unresolved_title))
            .assertIsDisplayed()
            .assert(isHeading())
        composeRule.onNodeWithText("First name").assertIsDisplayed()
        composeRule.onNodeWithText("会议主题").assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.templates_fill_and_send_action))
            .assertIsDisplayed()

        composeRule
            .onNodeWithText(context.getString(R.string.templates_send_anyway_action))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(sentAnyway)
    }

    @Test
    fun unresolvedPlaceholdersSheet_scheduleModeRendersScheduleLabels() {
        var fillCalledWith: Map<String, String>? = null

        composeRule.setContent {
            MaterialTheme {
                UnresolvedPlaceholdersSheet(
                    pendingDispatch =
                        PendingPlaceholderDispatch.Schedule(
                            placeholders = listOf("占位符"),
                            scheduledAtMillis = 1_800_000_000_000L,
                        ),
                    onFillAndContinue = { fillCalledWith = it },
                    onSendAnyway = {},
                    onDismiss = {},
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule
            .onNodeWithText(context.getString(R.string.templates_unresolved_schedule_subtitle))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.templates_schedule_anyway_action))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.templates_fill_and_schedule_action))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(emptyMap<String, String>(), fillCalledWith)
    }
}
