package top.xihale.puremail.feature.thread

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MessageAttachmentsHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleAttachments =
        listOf(
            Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 1024.0),
            Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 2048.0),
            Attachment(index = 2, filename = "c.pdf", mimeType = "application/pdf", size = 512.0),
        )

    @Test
    fun idleStateShowsSaveAllAndInvokesCallback() {
        var saveAllClicks = 0
        composeRule.setContent {
            PureMailTheme {
                MessageAttachmentsHeader(
                    attachments = sampleAttachments,
                    exportProgress = null,
                    onSaveAll = { saveAllClicks++ },
                    onCancelSaveAll = {},
                )
            }
        }

        composeRule.onNodeWithText("Save all").assertIsDisplayed().performClick()
        assertEquals(1, saveAllClicks)
    }

    @Test
    fun activeExportShowsDeterminateProgressAndCancelInvokesCallback() {
        var cancelClicks = 0
        composeRule.setContent {
            PureMailTheme(reduceMotion = true) {
                MessageAttachmentsHeader(
                    attachments = sampleAttachments,
                    exportProgress =
                        BulkAttachmentExportProgress(
                            completedCount = 1,
                            totalCount = 3,
                            isCancelling = false,
                        ),
                    onSaveAll = {},
                    onCancelSaveAll = { cancelClicks++ },
                )
            }
        }

        composeRule.onNodeWithText("Saving 1 / 3").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Saving 1 / 3").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun cancellingStateDisablesCancelButtonAndShowsCancellingLabel() {
        composeRule.setContent {
            PureMailTheme {
                MessageAttachmentsHeader(
                    attachments = sampleAttachments,
                    exportProgress =
                        BulkAttachmentExportProgress(
                            completedCount = 2,
                            totalCount = 3,
                            isCancelling = true,
                        ),
                    onSaveAll = {},
                    onCancelSaveAll = {},
                )
            }
        }

        composeRule.onNodeWithText("Cancelling…").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsNotEnabled()
    }
}
