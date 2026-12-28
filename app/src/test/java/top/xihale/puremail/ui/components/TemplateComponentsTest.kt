package top.xihale.puremail.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.EmailTemplate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TemplateComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val sampleTemplates =
        listOf(
            EmailTemplate(
                id = "1",
                title = "Meeting Follow-Up",
                subject = "Notes & Next Steps",
                body = "Thanks for joining today.",
            ),
            EmailTemplate(
                id = "2",
                title = "Out of Office",
                subject = null,
                body = "I will return on Monday with limited access.",
            ),
            EmailTemplate(
                id = "3",
                title = "Invoice Reminder",
                subject = "Invoice #42 Due",
                body = "Please review the attached billing statement.",
            ),
        )

    @Test
    fun filterEmailTemplates_blankQueryReturnsAllTemplates() {
        assertEquals(sampleTemplates, filterEmailTemplates(sampleTemplates, ""))
        assertEquals(sampleTemplates, filterEmailTemplates(sampleTemplates, "   \t\n  "))
    }

    @Test
    fun filterEmailTemplates_matchesTitleSubjectAndBodyCaseInsensitively() {
        assertEquals(
            listOf(sampleTemplates[0]),
            filterEmailTemplates(sampleTemplates, "  MEETING  "),
        )
        assertEquals(
            listOf(sampleTemplates[2]),
            filterEmailTemplates(sampleTemplates, "invoice #42"),
        )
        assertEquals(
            listOf(sampleTemplates[1]),
            filterEmailTemplates(sampleTemplates, "MONDAY"),
        )
        assertEquals(
            emptyList<EmailTemplate>(),
            filterEmailTemplates(sampleTemplates, "nonexistent"),
        )
    }

    @Test
    fun filterEmailTemplates_handlesNullSubjectSafely() {
        assertEquals(
            listOf(sampleTemplates[1]),
            filterEmailTemplates(sampleTemplates, "out of office"),
        )
        assertEquals(
            listOf(sampleTemplates[1]),
            filterEmailTemplates(sampleTemplates, "limited access"),
        )
    }

    @Test
    fun templateSearchBar_showsClearButtonOnlyWhenNonEmptyAndClearsQuery() {
        var query by mutableStateOf("")

        composeRule.setContent {
            MaterialTheme {
                TemplateSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                )
            }
        }

        val clearCd = context.getString(R.string.templates_search_clear)
        composeRule.onNodeWithContentDescription(clearCd).assertDoesNotExist()

        query = "follow"
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(clearCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("", query)
        composeRule.onNodeWithContentDescription(clearCd).assertDoesNotExist()
    }

    @Test
    fun templateFormDialog_disablesSaveWhenTitleIsBlankAndEnablesWhenNonBlank() {
        composeRule.setContent {
            MaterialTheme {
                Box {
                    TemplateFormDialog(
                        dialogTitle = "New template",
                        initialTitle = "   ",
                        initialSubject = "",
                        initialBody = "Body text",
                        onConfirm = { _, _, _ -> },
                        onDismiss = {},
                        modifier = Modifier.width(320.dp),
                    )
                }
            }
        }

        val saveLabel = context.getString(R.string.templates_save_action)
        val titleLabel = context.getString(R.string.templates_field_title)

        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()

        composeRule.onNodeWithText(titleLabel).performTextReplacement("Follow-up")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).assertIsEnabled()

        composeRule.onNodeWithText(titleLabel).performTextReplacement("   ")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).assertIsNotEnabled()
    }

    @Test
    fun templateFormDialog_trimsTitleAndSubjectConvertsBlankSubjectToNullAndPreservesBody() {
        var savedTitle: String? = null
        var savedSubject: String? = "sentinel"
        var savedBody: String? = null

        composeRule.setContent {
            MaterialTheme {
                Box {
                    TemplateFormDialog(
                        dialogTitle = "Save template",
                        initialTitle = "  Follow-up  ",
                        initialSubject = "   ",
                        initialBody = "  Hello {{name}}\n\nBest regards  ",
                        onConfirm = { title, subject, body ->
                            savedTitle = title
                            savedSubject = subject
                            savedBody = body
                        },
                        onDismiss = {},
                        modifier = Modifier.width(320.dp),
                    )
                }
            }
        }

        val saveLabel = context.getString(R.string.templates_save_action)
        val subjectLabel = context.getString(R.string.templates_field_subject)

        composeRule.onNodeWithText(saveLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("Follow-up", savedTitle)
        assertNull(savedSubject)
        assertEquals("  Hello {{name}}\n\nBest regards  ", savedBody)

        composeRule.onNodeWithText(subjectLabel).performTextReplacement("  Quick check-in  ")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("Follow-up", savedTitle)
        assertEquals("Quick check-in", savedSubject)
        assertEquals("  Hello {{name}}\n\nBest regards  ", savedBody)
    }

    @Test
    fun templateFormDialog_resetsFieldsWhenStateKeyChanges() {
        var stateKey by mutableStateOf<String?>("tpl-1")
        var initialTitle by mutableStateOf("First title")
        var initialSubject by mutableStateOf("First subject")
        var initialBody by mutableStateOf("First body")

        composeRule.setContent {
            MaterialTheme {
                Box {
                    TemplateFormDialog(
                        dialogTitle = "Edit template",
                        initialTitle = initialTitle,
                        initialSubject = initialSubject,
                        initialBody = initialBody,
                        stateKey = stateKey,
                        onConfirm = { _, _, _ -> },
                        onDismiss = {},
                        modifier = Modifier.width(320.dp),
                    )
                }
            }
        }

        composeRule.onNodeWithText("First title").assertIsDisplayed()
        composeRule.onNodeWithText("First subject").assertIsDisplayed()
        composeRule.onNodeWithText("First body").assertIsDisplayed()

        stateKey = "tpl-2"
        initialTitle = "Second title"
        initialSubject = "Second subject"
        initialBody = "Second body"
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Second title").assertIsDisplayed()
        composeRule.onNodeWithText("Second subject").assertIsDisplayed()
        composeRule.onNodeWithText("Second body").assertIsDisplayed()
    }
}
