package top.xihale.puremail.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.feature.compose.FormatToggleButton
import top.xihale.puremail.feature.settings.CustomFolderSyncRow
import top.xihale.puremail.feature.settings.EditorSectionCard
import top.xihale.puremail.feature.settings.InboxRuleMissingFolderWarningBanner
import top.xihale.puremail.feature.settings.InboxRuleValidationErrorBanner
import top.xihale.puremail.feature.settings.SignatureFormatButton
import top.xihale.puremail.ui.icons.FormatBold

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AccessibilityPrimitivesSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(resId: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(resId)

    @Test
    fun stationerySheetTitle_exposesHeading_andKeepsTrailingActionNonHeading() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    StationerySheetTitle(title = "Simple sheet")
                    StationerySheetTitle(
                        title = "Sheet with action",
                        trailing = {
                            TextButton(onClick = {}) {
                                Text("Manage")
                            }
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Simple sheet").assert(isHeading())
        composeRule.onNodeWithText("Sheet with action").assert(isHeading())
        composeRule
            .onNodeWithText("Manage")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun politeLiveRegion_setsPoliteMode_andOptionallyMergesDescendants() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    Text(
                        text = "Single status",
                        modifier = Modifier.politeLiveRegion(),
                    )
                    Column(modifier = Modifier.politeLiveRegion(mergeDescendants = true)) {
                        Text(text = "Merged heading")
                        Text(text = "Merged detail")
                    }
                }
            }
        }

        composeRule
            .onNodeWithText("Single status")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNode(hasText("Merged heading", substring = true) and hasText("Merged detail", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun errorState_announcesMessagePolitely_withoutMarkingActionButtonsAsLiveRegions() {
        composeRule.setContent {
            MaterialTheme {
                ErrorState(
                    title = "Couldn't load inbox",
                    message = "Check your connection and try again.",
                    onRetry = {},
                    retryLabel = "Retry",
                    secondaryActionLabel = "Go back",
                    onSecondaryAction = {},
                )
            }
        }

        composeRule
            .onNode(
                hasText("Couldn't load inbox", substring = true) and
                    hasText("Check your connection and try again.", substring = true),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText("Retry")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Go back")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun inlineErrorBanner_announcesMessagePolitely_withoutMarkingActionButtonsAsLiveRegions() {
        composeRule.setContent {
            MaterialTheme {
                InlineErrorBanner(
                    message = "Sync failed",
                    onRetry = {},
                    onDismiss = {},
                    retryLabel = "Retry",
                    dismissContentDescription = "Dismiss error",
                )
            }
        }

        composeRule
            .onNodeWithText("Sync failed")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Retry")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithContentDescription("Dismiss error")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun syncIntervalSlider_batteryWarningBanner_exposesMergedPoliteLiveRegion() {
        var selectedMinutes by mutableIntStateOf(15)

        composeRule.setContent {
            MaterialTheme {
                SyncIntervalSlider(
                    selectedMinutes = selectedMinutes,
                    onMinutesChange = { selectedMinutes = it },
                )
            }
        }

        val moderateWarning = resString(R.string.sync_interval_warning_moderate)
        val highWarning = resString(R.string.sync_interval_warning_high)

        composeRule.onNodeWithText(moderateWarning).assertDoesNotExist()
        composeRule.onNodeWithText(highWarning).assertDoesNotExist()

        selectedMinutes = 10
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(moderateWarning)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        selectedMinutes = 5
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(highWarning)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun semanticToggleRow_switchRole_mergesLabelAndSubtitleIntoSingleFocusStop() {
        var checked by mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                SemanticToggleRow(
                    checked = checked,
                    onCheckedChange = { checked = it },
                    role = Role.Switch,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Include on replies")
                        Text("Attach signature automatically")
                    }
                }
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule
            .onNode(isToggleable())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasText("Include on replies", substring = true))
            .assert(hasText("Attach signature automatically", substring = true))
            .assertIsOff()
            .performClick()

        assertTrue(checked)
        composeRule.onNode(isToggleable()).assertIsOn()
    }

    @Test
    fun semanticToggleRow_checkboxRole_mergesLabelIntoSingleFocusStop_andRespectsDisabled() {
        var checked by mutableStateOf(false)
        var disabledClicks = 0

        composeRule.setContent {
            MaterialTheme {
                Column {
                    SemanticToggleRow(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        role = Role.Checkbox,
                    ) {
                        Text("Archive message")
                    }
                    SemanticToggleRow(
                        checked = false,
                        onCheckedChange = { disabledClicks++ },
                        role = Role.Checkbox,
                        enabled = false,
                    ) {
                        Text("OAuth account")
                    }
                }
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(2)
        composeRule
            .onNodeWithText("Archive message")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .performClick()

        assertTrue(checked)
        composeRule.onNodeWithText("Archive message").assertIsOn()

        composeRule
            .onNodeWithText("OAuth account")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsNotEnabled()
            .assertIsOff()
            .performClick()
        assertEquals(0, disabledClicks)
    }

    @Test
    fun formatAndSignatureToggleButtons_exposeActiveSelectedSemantics() {
        var composeBoldActive by mutableStateOf(false)
        var signatureBoldActive by mutableStateOf(true)

        composeRule.setContent {
            MaterialTheme {
                Column {
                    FormatToggleButton(
                        active = composeBoldActive,
                        onClick = { composeBoldActive = !composeBoldActive },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FormatBold,
                            contentDescription = "Compose Bold",
                        )
                    }
                    SignatureFormatButton(
                        icon = Icons.Rounded.FormatBold,
                        contentDescription = "Signature Bold",
                        active = signatureBoldActive,
                        onClick = { signatureBoldActive = !signatureBoldActive },
                    )
                }
            }
        }

        composeRule
            .onNodeWithContentDescription("Compose Bold")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithContentDescription("Compose Bold").assertIsSelected()

        composeRule
            .onNodeWithContentDescription("Signature Bold")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsSelected()
            .performClick()
        composeRule.onNodeWithContentDescription("Signature Bold").assertIsNotSelected()
    }

    @Test
    fun customFolderSyncRow_exposesAlertToggleSelectedStateAndExplicitSwitchLabel() {
        var alertsOn by mutableStateOf(false)
        val mailbox =
            Mailbox(
                id = "mb-work",
                accountId = "acc-1",
                name = "Work",
                depth = 0,
                syncInBackground = true,
                notifyNewMail = false,
            )

        composeRule.setContent {
            MaterialTheme {
                CustomFolderSyncRow(
                    mailbox = mailbox.copy(notifyNewMail = alertsOn),
                    onToggleSync = {},
                    onToggleAlerts = { alertsOn = it },
                )
            }
        }

        val bellLabel =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.account_sync_folder_toggle_alerts_cd, "Work")
        val syncLabel =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.account_sync_folder_toggle_sync_cd, "Work")

        composeRule
            .onNodeWithContentDescription(bellLabel)
            .assertIsNotSelected()
            .performClick()
        assertTrue(alertsOn)
        composeRule.onNodeWithContentDescription(bellLabel).assertIsSelected()

        composeRule
            .onNodeWithContentDescription(syncLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOn()
    }

    @Test
    fun inboxRuleEditorBannersAndSectionCard_exposePoliteLiveRegionAndHeading() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    InboxRuleValidationErrorBanner(message = "Enter a rule name")
                    InboxRuleMissingFolderWarningBanner(message = "Target folder no longer exists")
                    EditorSectionCard(title = "Actions") {
                        Text("Archive")
                    }
                }
            }
        }

        composeRule
            .onNodeWithText("Enter a rule name")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Target folder no longer exists")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Actions").assert(isHeading())
        composeRule
            .onNodeWithText("Archive")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }
}
