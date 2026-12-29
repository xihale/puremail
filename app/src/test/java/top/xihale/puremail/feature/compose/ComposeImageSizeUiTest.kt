package top.xihale.puremail.feature.compose

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeImageSizeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun attachmentSection_showsImageSizePillWhenCompressiblePhotosExist() {
        val photo =
            OutgoingAttachment(
                path = "/tmp/IMG_4821.jpg",
                filename = "IMG_4821.jpg",
                mimeType = "image/jpeg",
            )
        var openedPicker = 0

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeAttachmentSection(
                    attachments = listOf(photo),
                    attachmentSizes = mapOf(photo.path to 2_202_009L),
                    totalAttachmentBytes = 2_202_009L,
                    isAttachmentsOverLimit = false,
                    stagingAttachments = emptyList(),
                    stagingProgressBytesFlow = MutableStateFlow(emptyMap()),
                    onInspectAttachment = { _, _ -> },
                    onRemoveAttachment = {},
                    onCancelStagingAttachment = {},
                    imageSizePreset = ComposeImageSizePreset.LARGE,
                    showImageSizePill = true,
                    onOpenImageSizePicker = { openedPicker++ },
                )
            }
        }

        composeRule
            .onNodeWithText("Image size: Large")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, openedPicker)
    }

    @Test
    fun attachmentSection_hidesImageSizePillWhenNoCompressiblePhotos() {
        val pdf =
            OutgoingAttachment(
                path = "/tmp/spec.pdf",
                filename = "spec.pdf",
                mimeType = "application/pdf",
            )

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeAttachmentSection(
                    attachments = listOf(pdf),
                    attachmentSizes = mapOf(pdf.path to 1_048_576L),
                    totalAttachmentBytes = 1_048_576L,
                    isAttachmentsOverLimit = false,
                    stagingAttachments = emptyList(),
                    stagingProgressBytesFlow = MutableStateFlow(emptyMap()),
                    onInspectAttachment = { _, _ -> },
                    onRemoveAttachment = {},
                    onCancelStagingAttachment = {},
                    showImageSizePill = false,
                )
            }
        }

        composeRule.onNodeWithText("Image size: Actual").assertDoesNotExist()
    }

    @Test
    fun imageSizeSheetContent_displaysOptionsOverLimitStateAndInvokesSelection() {
        val sheetState =
            ComposeImageSizeSheetState(
                photoCount = 3,
                selectedPreset = ComposeImageSizePreset.LARGE,
                recommendedPreset = ComposeImageSizePreset.LARGE,
                options =
                    listOf(
                        ComposeImageSizeOption(
                            preset = ComposeImageSizePreset.ACTUAL,
                            totalAttachmentBytes = 29_779_558L,
                            isOverLimit = true,
                        ),
                        ComposeImageSizeOption(
                            preset = ComposeImageSizePreset.LARGE,
                            totalAttachmentBytes = 6_501_171L,
                            isOverLimit = false,
                        ),
                        ComposeImageSizeOption(
                            preset = ComposeImageSizePreset.MEDIUM,
                            totalAttachmentBytes = 2_936_012L,
                            isOverLimit = false,
                        ),
                        ComposeImageSizeOption(
                            preset = ComposeImageSizePreset.SMALL,
                            totalAttachmentBytes = 1_153_433L,
                            isOverLimit = false,
                        ),
                    ),
                isOverLimitRecovery = true,
            )
        var selected: ComposeImageSizePreset? = null

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeImageSizeSheetContent(
                    sheetState = sheetState,
                    onSelectPreset = { selected = it },
                )
            }
        }

        composeRule.onNodeWithText("Image size").assertIsDisplayed()
        composeRule.onNodeWithText("Applies to 3 photos in this draft").assertIsDisplayed()
        composeRule.onNodeWithText("Actual").assertIsDisplayed()
        composeRule.onNodeWithText("Over 25 MB limit").assertIsDisplayed()
        composeRule.onNodeWithText("Large").assertIsDisplayed()
        composeRule.onNodeWithText("Up to 2048 px · Recommended").assertIsDisplayed()
        composeRule.onNodeWithText("Medium").assertIsDisplayed()
        composeRule.onNodeWithText("Small").assertIsDisplayed()

        // Actual is over limit and disabled
        composeRule.onNodeWithText("Actual").assertIsNotEnabled()

        // Clicking Medium selects Medium
        composeRule.onNodeWithText("Medium").performClick()
        assertEquals(ComposeImageSizePreset.MEDIUM, selected)
    }

    @Test
    fun attachmentDetailSheetContent_showsImageSizeRowForPhotoAndInvokesCallback() {
        val photo =
            OutgoingAttachment(
                path = "/tmp/IMG_4821.jpg",
                filename = "IMG_4821.jpg",
                mimeType = "image/jpeg",
            )
        var imageSizeClicked = false
        var previewClicked = false
        var removeClicked = false

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                AttachmentDetailSheetContent(
                    inspected = InspectedAttachment(attachment = photo, sizeBytes = 2_202_009L),
                    imageSizePreset = ComposeImageSizePreset.LARGE,
                    onOpenImageSize = { imageSizeClicked = true },
                    onPreview = { previewClicked = true },
                    onRemove = { removeClicked = true },
                )
            }
        }

        composeRule.onNodeWithText("Image size · Large").assertIsDisplayed().performClick()
        assertTrue(imageSizeClicked)

        composeRule.onNodeWithText("Preview").assertIsDisplayed().performClick()
        assertTrue(previewClicked)

        composeRule.onNodeWithText("Remove attachment").assertIsDisplayed().performClick()
        assertTrue(removeClicked)
    }
}
