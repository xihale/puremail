package top.xihale.puremail.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.Security
import top.xihale.puremail.feature.accounts.SecuritySelectorRow
import top.xihale.puremail.feature.compose.FormatToggleButton
import top.xihale.puremail.feature.onboarding.BackgroundOptionCard
import top.xihale.puremail.feature.settings.CustomFolderSyncRow
import top.xihale.puremail.feature.settings.EditorSectionCard
import top.xihale.puremail.feature.settings.InboxRuleMissingFolderWarningBanner
import top.xihale.puremail.feature.settings.InboxRuleValidationErrorBanner
import top.xihale.puremail.feature.settings.SignatureFormatButton
import top.xihale.puremail.feature.thread.ReplyToMismatchLevel
import top.xihale.puremail.feature.thread.ReplyToMismatchSummary
import top.xihale.puremail.feature.thread.SenderSecurityWarningStrip
import top.xihale.puremail.feature.thread.ThreadFindBar
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.FormatBold
import top.xihale.puremail.ui.icons.Sync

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

    @Test
    fun semanticRadioRow_mergesLabelAndDescriptionIntoSingleFocusStop_andRespectsDisabled() {
        var selectedOption by mutableStateOf("unified")
        var disabledClicks = 0

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.selectableGroup()) {
                    SemanticRadioRow(
                        selected = selectedOption == "unified",
                        onClick = { selectedOption = "unified" },
                        leadingRadio = true,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("UnifiedPush")
                            Text("Instant push via distributor")
                        }
                    }
                    SemanticRadioRow(
                        selected = selectedOption == "webhook",
                        onClick = { selectedOption = "webhook" },
                        leadingRadio = false,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Webhook poll")
                            Text("Direct relay polling")
                        }
                    }
                    SemanticRadioRow(
                        selected = false,
                        onClick = { disabledClicks++ },
                        enabled = false,
                    ) {
                        Text("Disabled mode")
                    }
                }
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(3)
        composeRule.onAllNodes(isSelectable()).assertCountEquals(3)

        composeRule
            .onNode(hasText("UnifiedPush", substring = true) and hasText("Instant push via distributor", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        composeRule
            .onNode(hasText("Webhook poll", substring = true) and hasText("Direct relay polling", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        assertEquals("webhook", selectedOption)
        composeRule
            .onNode(hasText("Webhook poll", substring = true))
            .assertIsSelected()
        composeRule
            .onNode(hasText("UnifiedPush", substring = true))
            .assertIsNotSelected()

        composeRule
            .onNodeWithText("Disabled mode")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotEnabled()
            .performClick()
        assertEquals(0, disabledClicks)
    }

    @Test
    fun stationerySegmentedRadioGroup_andSecuritySelectorRow_exposeRadioButtonSemantics() {
        var selectedSecurity by mutableStateOf(Security.TLS)

        composeRule.setContent {
            MaterialTheme {
                SecuritySelectorRow(
                    selected = selectedSecurity,
                    onSelect = { selectedSecurity = it },
                )
            }
        }

        val tlsLabel = resString(R.string.account_security_tls)
        val startTlsLabel = resString(R.string.account_security_starttls)

        composeRule.onAllNodes(isSelectable()).assertCountEquals(2)
        composeRule
            .onNodeWithText(tlsLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithText(startTlsLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        assertEquals(Security.START_TLS, selectedSecurity)
        composeRule.onNodeWithText(startTlsLabel).assertIsSelected()
        composeRule.onNodeWithText(tlsLabel).assertIsNotSelected()
    }

    @Test
    fun backgroundOptionCard_exposesSingleRadioStopAndSeparateSecondaryAction() {
        var selected by mutableStateOf("push")
        var configureClicks = 0

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.selectableGroup()) {
                    BackgroundOptionCard(
                        selected = selected == "push",
                        icon = Icons.Rounded.CloudSync,
                        title = "UnifiedPush Relay",
                        badge = "Recommended",
                        description = "Instant push notifications",
                        statusLabel = "Connected",
                        statusPositive = true,
                        actionLabel = "Configure",
                        onActionClick = { configureClicks++ },
                        onClick = { selected = "push" },
                    )
                    BackgroundOptionCard(
                        selected = selected == "poll",
                        icon = Icons.Rounded.Sync,
                        title = "Auto refresh",
                        badge = null,
                        description = "Periodic background sync",
                        statusLabel = "Battery friendly",
                        statusPositive = true,
                        actionLabel = null,
                        onActionClick = null,
                        onClick = { selected = "poll" },
                    )
                }
            }
        }

        // Two radio rows + one secondary button = 3 non-nested click stops
        composeRule.onAllNodes(isSelectable()).assertCountEquals(2)
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(3)

        composeRule
            .onNode(hasText("UnifiedPush Relay", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(hasText("Auto refresh", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        assertEquals("poll", selected)
        composeRule.onNode(hasText("Auto refresh", substring = true)).assertIsSelected()

        composeRule.onNodeWithText("Configure").performClick()
        assertEquals(1, configureClicks)
    }

    @Test
    fun senderSecurityWarningStrip_exposesPoliteLiveRegionAndSingleClickTarget() {
        var toggleClicks = 0
        var expanded by mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                SenderSecurityWarningStrip(
                    from = listOf(Address("Bank", "alerts@bank.example")),
                    replyToMismatch =
                        ReplyToMismatchSummary(
                            level = ReplyToMismatchLevel.CROSS_DOMAIN,
                            primaryAddress = Address("Other", "phish@other.example"),
                            additionalMismatchCount = 0,
                        ),
                    authFailed = true,
                    detailsExpanded = expanded,
                    onToggleDetails = {
                        toggleClicks++
                        expanded = !expanded
                    },
                )
            }
        }

        // Single click target (no duplicate click handler on outer Surface)
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)

        val expectedMessage =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.thread_security_warning_both, "phish@other.example", "alerts@bank.example")
        composeRule
            .onNodeWithText(expectedMessage)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val viewDetailsLabel = resString(R.string.thread_security_view_details)
        composeRule
            .onNodeWithText(viewDetailsLabel)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, toggleClicks)
    }

    @Test
    fun threadFindBar_matchCounter_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MaterialTheme {
                ThreadFindBar(
                    query = "invoice",
                    counterLabel = "2/5",
                    hasMatches = true,
                    isZeroMatches = false,
                    onQueryChange = {},
                    onClearQuery = {},
                    onPrevious = {},
                    onNext = {},
                    onClose = {},
                )
            }
        }

        composeRule
            .onNodeWithText("2/5")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
