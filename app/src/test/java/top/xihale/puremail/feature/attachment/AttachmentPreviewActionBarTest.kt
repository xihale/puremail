package top.xihale.puremail.feature.attachment

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AttachmentPreviewActionBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(
        id: Int,
        vararg args: Any,
    ): String = RuntimeEnvironment.getApplication().getString(id, *args)

    @Test
    fun bottomActions_rendersButtonsAndInvokesCallbacksWithoutSnackbarOnSuccess() {
        var shareClicks = 0
        var openClicks = 0
        val snackbarHostState = SnackbarHostState()

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { innerPadding ->
                    AttachmentPreviewBottomActions(
                        pageIndex = 0,
                        totalCount = 1,
                        onShare = {
                            shareClicks++
                            true
                        },
                        onOpenWith = {
                            openClicks++
                            true
                        },
                        snackbarHostState = snackbarHostState,
                        dotsSpacing = OpenMailboxSpacing.sm,
                        actionRowPadding = PaddingValues(horizontal = OpenMailboxSpacing.lg),
                        modifier = Modifier.padding(innerPadding),
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.attach_share))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(resString(R.string.attach_open_with))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, shareClicks)
        assertEquals(1, openClicks)
        assertNull(snackbarHostState.currentSnackbarData)
    }

    @Test
    fun bottomActions_showsShareErrorSnackbarWhenOnShareReturnsFalse() {
        val snackbarHostState = SnackbarHostState()

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { innerPadding ->
                    AttachmentPreviewBottomActions(
                        pageIndex = 0,
                        totalCount = 1,
                        onShare = { false },
                        onOpenWith = { true },
                        snackbarHostState = snackbarHostState,
                        dotsSpacing = OpenMailboxSpacing.sm,
                        actionRowPadding = PaddingValues(0.dp),
                        modifier = Modifier.padding(innerPadding),
                    )
                }
            }
        }

        composeRule.onNodeWithText(resString(R.string.attach_share)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(resString(R.string.attach_error_share_failed))
            .assertIsDisplayed()
    }

    @Test
    fun bottomActions_showsNoAppSnackbarWhenOnOpenWithReturnsFalse() {
        val snackbarHostState = SnackbarHostState()

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { innerPadding ->
                    AttachmentPreviewBottomActions(
                        pageIndex = 0,
                        totalCount = 1,
                        onShare = { true },
                        onOpenWith = { false },
                        snackbarHostState = snackbarHostState,
                        dotsSpacing = OpenMailboxSpacing.sm,
                        actionRowPadding = PaddingValues(0.dp),
                        modifier = Modifier.padding(innerPadding),
                    )
                }
            }
        }

        composeRule.onNodeWithText(resString(R.string.attach_open_with)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(resString(R.string.attach_error_no_app))
            .assertIsDisplayed()
    }

    @Test
    fun bottomActions_hidesGalleryDotsForSingleAttachment() {
        val snackbarHostState = SnackbarHostState()

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                AttachmentPreviewBottomActions(
                    pageIndex = 0,
                    totalCount = 1,
                    onShare = { true },
                    onOpenWith = { true },
                    snackbarHostState = snackbarHostState,
                    dotsSpacing = OpenMailboxSpacing.sm,
                    actionRowPadding = PaddingValues(0.dp),
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.attach_gallery_pages_cd, 1, 1))
            .assertDoesNotExist()
    }

    @Test
    fun bottomActions_showsGalleryDotsForTwoAttachments() {
        val snackbarHostState = SnackbarHostState()

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                AttachmentPreviewBottomActions(
                    pageIndex = 1,
                    totalCount = 2,
                    onShare = { true },
                    onOpenWith = { true },
                    snackbarHostState = snackbarHostState,
                    dotsSpacing = OpenMailboxSpacing.sm,
                    actionRowPadding = PaddingValues(0.dp),
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.attach_gallery_pages_cd, 2, 2))
            .assertIsDisplayed()
    }

    @Test
    fun bottomActions_hidesGalleryDotsWhenTotalCountExceedsMax() {
        val snackbarHostState = SnackbarHostState()
        val overMaxCount = MAX_GALLERY_DOTS + 1

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                AttachmentPreviewBottomActions(
                    pageIndex = 0,
                    totalCount = overMaxCount,
                    onShare = { true },
                    onOpenWith = { true },
                    snackbarHostState = snackbarHostState,
                    dotsSpacing = OpenMailboxSpacing.sm,
                    actionRowPadding = PaddingValues(0.dp),
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.attach_gallery_pages_cd, 1, overMaxCount))
            .assertDoesNotExist()
    }
}
