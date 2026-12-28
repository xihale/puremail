package top.xihale.puremail.feature.compose

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeAttachmentStagingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(
        id: Int,
        vararg args: Any,
    ): String = RuntimeEnvironment.getApplication().getString(id, *args)

    @Test
    fun stagingChip_showsFilenameProgressAnd48dpCancelTouchTarget() {
        var cancelled = 0
        val staging =
            StagingAttachment(
                id = "stage-1",
                filename = "Architecture_Deck.pdf",
                mimeType = "application/pdf",
                bytesCopied = 12L * 1024L * 1024L,
                totalBytes = 18L * 1024L * 1024L,
            )

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeStagingAttachmentChip(
                    staging = staging,
                    onCancel = { cancelled++ },
                )
            }
        }

        composeRule.onNodeWithText("Architecture_Deck.pdf").assertIsDisplayed()
        composeRule.onNodeWithText("12.0 MB / 18.0 MB").assertIsDisplayed()

        val cancelNode =
            composeRule.onNodeWithContentDescription(
                resString(R.string.compose_cancel_staging_attachment, "Architecture_Deck.pdf"),
            )
        cancelNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, cancelled)
    }

    @Test
    fun stagingChip_indeterminateShowsStartingOrCopiedBytes() {
        val staging =
            StagingAttachment(
                id = "stage-2",
                filename = "Notes.txt",
                mimeType = "text/plain",
                bytesCopied = 0L,
                totalBytes = null,
            )

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeStagingAttachmentChip(
                    staging = staging,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithText("Notes.txt").assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.compose_attachment_staging_starting))
            .assertIsDisplayed()
    }

    @Test
    fun composeTopBarActions_disablesSendAndScheduleWhenStagingAttachments() {
        var sendClicks = 0
        var scheduleClicks = 0

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeTopBarActions(
                    discardEnabled = true,
                    sendControlsEnabled = false,
                    isSending = false,
                    onDiscard = {},
                    onScheduleSend = { scheduleClicks++ },
                    onSend = { sendClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.compose_send))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_more_options))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(resString(R.string.compose_schedule_send_options))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(resString(R.string.compose_follow_up_reminder))
            .assertIsNotEnabled()
        assertEquals(0, sendClicks)
        assertEquals(0, scheduleClicks)
    }

    @Test
    fun attachmentSection_updatesDisplayedProgressFromDedicatedFlowWithoutRecomposingParent() {
        val progressFlow = MutableStateFlow<Map<String, Long>>(emptyMap())
        val staging =
            StagingAttachment(
                id = "stage-live",
                filename = "Deck.pdf",
                mimeType = "application/pdf",
                bytesCopied = 0L,
                totalBytes = 10L * 1024L * 1024L,
            )
        var parentRecompositions = 0

        composeRule.setContent {
            parentRecompositions++
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeAttachmentSection(
                    attachments = emptyList(),
                    attachmentSizes = emptyMap(),
                    totalAttachmentBytes = 0L,
                    isAttachmentsOverLimit = false,
                    stagingAttachments = listOf(staging),
                    stagingProgressBytesFlow = progressFlow,
                    onInspectAttachment = { _, _ -> },
                    onRemoveAttachment = {},
                    onCancelStagingAttachment = {},
                )
            }
        }

        composeRule
            .onNodeWithText("0 B / 10.0 MB")
            .assertIsDisplayed()
        assertEquals(1, parentRecompositions)

        progressFlow.value = mapOf("stage-live" to 4L * 1024L * 1024L)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("4.0 MB / 10.0 MB")
            .assertIsDisplayed()
        assertEquals(1, parentRecompositions)
    }
}
