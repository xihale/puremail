package top.xihale.puremail.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R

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
}
