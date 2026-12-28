package top.xihale.puremail.feature.remind

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.WbSunny

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RemindSheetSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(resId: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(resId)

    @Test
    fun remindOptionRow_exposesSelectedSemanticsMatchingParameter() {
        composeRule.setContent {
            MaterialTheme {
                Column {
                    RemindOptionRow(
                        icon = Icons.Outlined.Schedule,
                        title = "Later today",
                        subtitle = "18:00",
                        selected = true,
                        onClick = {},
                    )
                    RemindOptionRow(
                        icon = Icons.Outlined.WbSunny,
                        title = "Tomorrow",
                        subtitle = "09:00",
                        selected = false,
                        onClick = {},
                    )
                }
            }
        }

        composeRule
            .onNode(hasText("Later today", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assertIsSelected()

        composeRule
            .onNode(hasText("Tomorrow", substring = true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
            .assertIsNotSelected()
    }

    @Test
    fun remindSheet_exposesHeadingOnTitle_andSelectedStateOnMatchingPreset() {
        val presets =
            buildRemindPresets(
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        val firstPreset = presets.first()

        composeRule.setContent {
            MaterialTheme {
                RemindSheet(
                    hasExistingReminder = false,
                    timeFormat = TimeFormatPreference.H24,
                    is24HourSystem = true,
                    onSelectRemindAt = {},
                    onClearReminder = {},
                    onDismiss = {},
                    selectedRemindAtMillis = firstPreset.targetEpochMillis.toLong(),
                )
            }
        }

        composeRule.onNodeWithText(resString(R.string.remind_title)).assert(isHeading())
        composeRule
            .onNode(hasText(resString(firstPreset.titleRes), substring = true))
            .assertIsSelected()
        composeRule
            .onNode(hasText(resString(R.string.remind_pick_date_time), substring = true))
            .assertIsNotSelected()
    }
}
