package top.xihale.puremail.feature.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.theme.PureMailTheme
import top.xihale.puremail.ui.components.StationeryIconButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ComposeTopBarOverflowMenuUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(
        id: Int,
        vararg args: Any,
    ): String = RuntimeEnvironment.getApplication().getString(id, *args)

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun topAppBar_on360dpViewport_keepsTitleAndStatusReadableBesideOverflowAndSend() {
        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                Box(modifier = Modifier.width(360.dp)) {
                    TopAppBar(
                        navigationIcon = {
                            StationeryIconButton(
                                onClick = {},
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.compose_close),
                                iconSize = 24.dp,
                            )
                        },
                        title = {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    text = stringResource(R.string.compose_title_new),
                                    style =
                                        MaterialTheme.typography.titleLarge.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.compose_status_saved_locally),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        actions = {
                            ComposeTopBarActions(
                                discardEnabled = true,
                                sendControlsEnabled = true,
                                isSending = false,
                                onDiscard = {},
                                onScheduleSend = {},
                                onSend = {},
                                onSaveAsTemplate = {},
                                onFollowUpReminder = {},
                            )
                        },
                    )
                }
            }
        }

        val closeNode =
            composeRule
                .onNodeWithContentDescription(resString(R.string.compose_close))
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.compose_title_new))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.compose_status_saved_locally))
            .assertIsDisplayed()
        val moreOptionsNode =
            composeRule
                .onNodeWithContentDescription(resString(R.string.compose_more_options))
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.compose_send))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        val titleSlotWidth =
            moreOptionsNode.getUnclippedBoundsInRoot().left - closeNode.getUnclippedBoundsInRoot().right
        assertTrue(
            "Expected >= 140.dp for title/status on 360.dp viewport, got $titleSlotWidth",
            titleSlotWidth >= 140.dp,
        )

        // Secondary actions live inside the overflow menu rather than crowding the top bar.
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_discard_draft))
            .assertDoesNotExist()
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_schedule_send_options))
            .assertDoesNotExist()
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_save_as_template))
            .assertDoesNotExist()
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_follow_up_reminder))
            .assertDoesNotExist()
    }

    @Test
    fun overflowMenu_displaysAndInvokesAllSecondaryActions() {
        var scheduleClicks = 0
        var followUpClicks = 0
        var templateClicks = 0
        var discardClicks = 0

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                ComposeTopBarActions(
                    discardEnabled = true,
                    sendControlsEnabled = true,
                    isSending = false,
                    onDiscard = { discardClicks++ },
                    onScheduleSend = { scheduleClicks++ },
                    onSend = {},
                    saveAsTemplateEnabled = true,
                    onSaveAsTemplate = { templateClicks++ },
                    hasFollowUpReminder = false,
                    onFollowUpReminder = { followUpClicks++ },
                )
            }
        }

        val moreOptions = composeRule.onNodeWithContentDescription(resString(R.string.compose_more_options))

        moreOptions.performClick()
        composeRule.onNodeWithText(resString(R.string.compose_schedule_send_options)).assertIsDisplayed().performClick()
        assertEquals(1, scheduleClicks)

        moreOptions.performClick()
        composeRule
            .onNodeWithText(resString(R.string.compose_follow_up_reminder))
            .assertIsDisplayed()
            .assertIsNotSelected()
            .performClick()
        assertEquals(1, followUpClicks)

        moreOptions.performClick()
        composeRule.onNodeWithText(resString(R.string.compose_save_as_template)).assertIsDisplayed().performClick()
        assertEquals(1, templateClicks)

        moreOptions.performClick()
        composeRule.onNodeWithText(resString(R.string.compose_discard_draft)).assertIsDisplayed().performClick()
        assertEquals(1, discardClicks)
    }

    @Test
    fun overflowMenu_omitsSaveAsTemplateWhenCallbackIsNullAndReflectsActiveFollowUp() {
        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.DARK, reduceMotion = true) {
                ComposeTopBarActions(
                    discardEnabled = true,
                    sendControlsEnabled = true,
                    isSending = false,
                    onDiscard = {},
                    onScheduleSend = {},
                    onSend = {},
                    onSaveAsTemplate = null,
                    hasFollowUpReminder = true,
                    onFollowUpReminder = {},
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_more_options))
            .performClick()

        composeRule
            .onNodeWithText(resString(R.string.compose_follow_up_reminder))
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule
            .onNodeWithText(resString(R.string.compose_save_as_template))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(resString(R.string.compose_discard_draft))
            .assertIsDisplayed()
            .assertIsEnabled()
    }

    @Test
    fun overflowMenu_respectsDisabledStatesIndependently() {
        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.DARK, pureDark = true, reduceMotion = true) {
                ComposeTopBarActions(
                    discardEnabled = false,
                    sendControlsEnabled = false,
                    isSending = false,
                    onDiscard = {},
                    onScheduleSend = {},
                    onSend = {},
                    saveAsTemplateEnabled = false,
                    onSaveAsTemplate = {},
                    hasFollowUpReminder = false,
                    onFollowUpReminder = {},
                )
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.compose_send))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_more_options))
            .performClick()

        composeRule
            .onNodeWithText(resString(R.string.compose_schedule_send_options))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(resString(R.string.compose_follow_up_reminder))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(resString(R.string.compose_save_as_template))
            .assertIsNotEnabled()
        composeRule
            .onNodeWithText(resString(R.string.compose_discard_draft))
            .assertIsNotEnabled()
    }
}
