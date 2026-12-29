package top.xihale.puremail.feature.compose

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeBlockEditorUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(resId: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(resId)

    @Test
    fun composeAccessoryBar_exposesInsertPhotoExtendedFormattingAndColorSwatchShelf() {
        var photoClicked = false
        var underlineClicked = false
        var strikeClicked = false
        var numberedClicked = false
        var selectedColor: ComposeTextColor? = null

        composeRule.setContent {
            MaterialTheme {
                ComposeAccessoryBar(
                    activeFormats = ActiveFormatState(),
                    canUndo = true,
                    enabled = true,
                    templatesActive = false,
                    isDarkTheme = false,
                    onAttach = {},
                    onInsertPhoto = { photoClicked = true },
                    onTemplates = {},
                    onBold = {},
                    onItalic = {},
                    onUnderline = { underlineClicked = true },
                    onStrikethrough = { strikeClicked = true },
                    onBulletList = {},
                    onNumberedList = { numberedClicked = true },
                    onSelectTextColor = { selectedColor = it },
                    onLink = {},
                    onUndo = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(resString(R.string.compose_insert_photo)).performClick()
        assertTrue(photoClicked)

        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_underline)).performScrollTo().performClick()
        assertTrue(underlineClicked)

        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_strikethrough)).performScrollTo().performClick()
        assertTrue(strikeClicked)

        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_numbered_list)).performScrollTo().performClick()
        assertTrue(numberedClicked)

        // Expand color swatch shelf and pick Inbox Blue
        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_text_color)).performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(resString(R.string.compose_text_color_blue)).assertIsDisplayed().performClick()
        assertEquals(ComposeTextColor.BLUE, selectedColor)
    }

    @Test
    fun inlineImageBlockCard_supportsResizeMenuAndRemoveAction() {
        var removed = false
        var selectedSize: InlineImageDisplaySize? = null
        val block =
            ComposeBlock.InlineImage(
                id = "img-1",
                contentId = "inline-1@puremail.local",
                path = "/tmp/does-not-need-to-exist.png",
                filename = "demo.png",
                mimeType = "image/png",
                sizeBytes = 2048L,
                displaySize = InlineImageDisplaySize.MEDIUM,
            )

        composeRule.setContent {
            MaterialTheme {
                InlineImageBlockCard(
                    block = block,
                    onCycleSize = {},
                    onSelectSize = { selectedSize = it },
                    onRemove = { removed = true },
                )
            }
        }

        composeRule.onNodeWithText(resString(R.string.compose_inline_image_size_medium)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(resString(R.string.compose_inline_image_size_full)).assertIsDisplayed().performClick()
        assertEquals(InlineImageDisplaySize.FULL, selectedSize)

        composeRule.onNodeWithContentDescription(resString(R.string.compose_remove_inline_photo)).performClick()
        assertTrue(removed)
    }

    @Test
    fun pendingInlineImageBlockCard_displaysLoadingIndicatorLabelAndCancelControl() {
        var cancelled = false
        val block =
            ComposeBlock.PendingInlineImage(
                id = "pending-1",
                filename = "portrait.jpg",
                displaySize = InlineImageDisplaySize.MEDIUM,
            )

        composeRule.setContent {
            MaterialTheme {
                PendingInlineImageBlockCard(
                    block = block,
                    onCancel = { cancelled = true },
                )
            }
        }

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.compose_inline_photo_processing)).assertIsDisplayed()
        composeRule.onNodeWithText("portrait.jpg").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resString(R.string.compose_cancel_inline_photo)).assertIsDisplayed().performClick()
        assertTrue(cancelled)
    }
}
