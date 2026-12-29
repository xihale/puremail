package top.xihale.puremail.ui.components

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.feature.settings.DiagnosticLogExportRow
import top.xihale.puremail.feature.settings.SYNC_PERIOD_PRESETS
import top.xihale.puremail.feature.settings.SyncPeriodBottomSheet

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsPrimitivesSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sectionSwitchItem_singleFocusStop_withSwitchRoleAndLiveToggleState() {
        var checked by mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                SectionSwitchItem(
                    title = "Pure Dark",
                    subtitle = "True black background for OLED displays",
                    checked = checked,
                    onCheckedChange = { checked = it },
                )
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule
            .onNode(isToggleable())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()
            .assert(hasText("Pure Dark", substring = true))
            .assert(hasText("True black background for OLED displays", substring = true))
            .performClick()

        assertTrue(checked)
        composeRule.onNode(isToggleable()).assertIsOn()
    }

    @Test
    fun sectionSwitchItem_disabled_exposesDisabledSemanticsAndIgnoresClicks() {
        var toggled = 0

        composeRule.setContent {
            MaterialTheme {
                SectionSwitchItem(
                    title = "Dynamic color",
                    checked = false,
                    enabled = false,
                    onCheckedChange = { toggled++ },
                )
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule
            .onNode(isToggleable())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsNotEnabled()
            .assertIsOff()
            .performClick()

        assertEquals(0, toggled)
    }

    @Test
    fun sectionRadioItem_singleFocusStop_withRadioRoleAndSelectableGroup() {
        val options = listOf("System", "Light", "Dark")
        var selectedIndex by mutableIntStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                SectionCard(
                    itemCount = options.size,
                    modifier = Modifier.selectableGroup(),
                ) { index ->
                    SectionRadioItem(
                        title = options[index],
                        selected = selectedIndex == index,
                        onClick = { selectedIndex = index },
                    )
                }
            }
        }

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assertCountEquals(1)
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(3)
        composeRule.onAllNodes(isSelectable()).assertCountEquals(3)

        composeRule
            .onNodeWithText("System")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        val darkNode = composeRule.onNodeWithText("Dark")
        darkNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(2, selectedIndex)
        composeRule.onNodeWithText("System").assertIsNotSelected()
        composeRule.onNodeWithText("Dark").assertIsSelected()
    }

    @Test
    fun sectionRadioItem_pointerClick_updatesSelection() {
        var selected by mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                SectionRadioItem(
                    title = "Dark",
                    selected = selected,
                    onClick = { selected = true },
                )
            }
        }

        composeRule.onNodeWithText("Dark").performClick()
        assertTrue(selected)
        composeRule.onNodeWithText("Dark").assertIsSelected()
    }

    @Test
    fun sectionItem_plainOnClick_preservesSingleStopNavigationRow() {
        var clicks = 0

        composeRule.setContent {
            MaterialTheme {
                SectionItem(
                    title = "Storage & cache",
                    subtitle = "12 MB used",
                    onClick = { clicks++ },
                )
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule
            .onNodeWithText("Storage & cache")
            .assertHasClickAction()
            .assertIsEnabled()
            .performClick()

        assertEquals(1, clicks)
    }

    @Test
    fun singleChoicePickerDialog_wrapsSelectableGroupAndSingleStopRadioRows() {
        val options = listOf("Immediately", "1 minute", "5 minutes")
        var selected by mutableStateOf("1 minute")
        var dismissed = false

        composeRule.setContent {
            MaterialTheme {
                SingleChoicePickerDialog(
                    title = "Auto-lock timeout",
                    options = options,
                    selected = selected,
                    optionLabel = { it },
                    onSelect = { selected = it },
                    onDismiss = { dismissed = true },
                    dismissLabel = "Close",
                )
            }
        }

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assertCountEquals(1)
        composeRule.onAllNodes(isSelectable()).assertCountEquals(3)
        // 3 option rows + 1 Close button = 4 clickable nodes total (no duplicate child RadioButton stops).
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(4)

        composeRule
            .onNodeWithText("1 minute")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithText("5 minutes")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        assertEquals("5 minutes", selected)
        composeRule.onNodeWithText("1 minute").assertIsNotSelected()
        composeRule.onNodeWithText("5 minutes").assertIsSelected()

        composeRule.onNodeWithText("Close").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun diagnosticLogExportRow_singleFocusStop_andAnnouncesExportProgress() {
        var isExporting by mutableStateOf(false)
        var exportCalls = 0

        composeRule.setContent {
            MaterialTheme {
                DiagnosticLogExportRow(
                    isExporting = isExporting,
                    onExport = {
                        exportCalls++
                        isExporting = true
                    },
                )
            }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule
            .onNodeWithText("Export logs")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsEnabled()
            .performClick()

        assertEquals(1, exportCalls)
        assertTrue(isExporting)

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        val exportingNode = composeRule.onNodeWithText("Export logs")
        assertEquals(0, exportingNode.fetchSemanticsNode().children.size)
        exportingNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsNotEnabled()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo.Indeterminate,
                ),
            ).assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite,
                ),
            ).assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Exporting diagnostic logs…",
                ),
            )
    }

    @Test
    fun syncPeriodBottomSheet_exposesSelectableGroupAndEightRadioButtons() {
        var selectedDays by mutableIntStateOf(30)

        composeRule.setContent {
            MaterialTheme {
                SyncPeriodBottomSheet(
                    selectedDays = selectedDays,
                    onSelect = { selectedDays = it },
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assertCountEquals(1)
        composeRule
            .onAllNodes(isSelectable())
            .assertCountEquals(SYNC_PERIOD_PRESETS.size)

        composeRule
            .onNodeWithText("30 days")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithText("7 days")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(7, selectedDays)
        composeRule.onNodeWithText("30 days").assertIsNotSelected()
        composeRule.onNodeWithText("7 days").assertIsSelected()
    }
}
