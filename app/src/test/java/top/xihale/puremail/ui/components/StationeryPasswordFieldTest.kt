package top.xihale.puremail.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StationeryPasswordFieldTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun secretObfuscationMode_mapsVisibilityFlag() {
        assertEquals(TextObfuscationMode.Hidden, secretObfuscationMode(visible = false))
        assertEquals(TextObfuscationMode.Visible, secretObfuscationMode(visible = true))
    }

    @Test
    fun secretKeyboardOptions_enforcesPasswordTypeAndDisablesAutoCorrect() {
        val defaultOptions = secretKeyboardOptions()
        assertEquals(KeyboardType.Password, defaultOptions.keyboardType)
        assertEquals(false, defaultOptions.autoCorrectEnabled)
        assertEquals(ImeAction.Unspecified, defaultOptions.imeAction)

        val doneOptions = secretKeyboardOptions(ImeAction.Done)
        assertEquals(KeyboardType.Password, doneOptions.keyboardType)
        assertEquals(false, doneOptions.autoCorrectEnabled)
        assertEquals(ImeAction.Done, doneOptions.imeAction)

        val nextOptions = secretKeyboardOptions(ImeAction.Next)
        assertEquals(KeyboardType.Password, nextOptions.keyboardType)
        assertEquals(false, nextOptions.autoCorrectEnabled)
        assertEquals(ImeAction.Next, nextOptions.imeAction)
    }

    @Test
    fun secretVisibilityToggleButton_togglesDescriptionsAndRespectsEnabledState() {
        var visible by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        var toggles = 0

        composeRule.setContent {
            MaterialTheme {
                SecretVisibilityToggleButton(
                    visible = visible,
                    onToggle = {
                        toggles++
                        visible = !visible
                    },
                    enabled = enabled,
                )
            }
        }
        composeRule.waitForIdle()

        val showCd = context.getString(R.string.account_show_password_cd)
        val hideCd = context.getString(R.string.account_hide_password_cd)

        composeRule
            .onNodeWithContentDescription(showCd)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggles)
        composeRule.onNodeWithContentDescription(hideCd).assertIsDisplayed().assertIsEnabled()

        enabled = false
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription(hideCd)
            .assertIsNotEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggles)
    }

    @Test
    fun stationeryPasswordField_defaultsHiddenTogglesAndRestoresState() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MaterialTheme {
                var value by remember { mutableStateOf("s3cr3t") }
                StationeryPasswordField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Password") },
                )
            }
        }
        composeRule.waitForIdle()

        val showCd = context.getString(R.string.account_show_password_cd)
        val hideCd = context.getString(R.string.account_hide_password_cd)

        // Hidden by default: password semantics present and toggle offers "Show password"
        composeRule
            .onNode(hasSetTextAction())
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        composeRule
            .onNodeWithContentDescription(showCd)
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        // After toggle: visible and toggle offers "Hide password"
        composeRule.onNodeWithContentDescription(hideCd).assertIsDisplayed()

        // Visibility state survives saved instance state restoration
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(hideCd).assertIsDisplayed()
    }

    @Test
    fun stationeryPasswordField_propagatesDisabledStateToToggleButton() {
        composeRule.setContent {
            MaterialTheme {
                StationeryPasswordField(
                    value = "s3cr3t",
                    onValueChange = {},
                    enabled = false,
                    label = { Text("Password") },
                )
            }
        }
        composeRule.waitForIdle()

        val showCd = context.getString(R.string.account_show_password_cd)
        composeRule.onNodeWithContentDescription(showCd).assertIsNotEnabled()
    }

    @Test
    fun stationeryPasswordField_omitsToggleWhenOnToggleVisibilityIsNull() {
        composeRule.setContent {
            MaterialTheme {
                var visible by remember { mutableStateOf(false) }
                Column {
                    StationeryPasswordField(
                        value = "passphrase",
                        onValueChange = {},
                        visible = visible,
                        onToggleVisibility = { visible = !visible },
                        label = { Text("Passphrase") },
                        showContentDescription = context.getString(R.string.backup_show_passphrase_cd),
                        hideContentDescription = context.getString(R.string.backup_hide_passphrase_cd),
                    )
                    StationeryPasswordField(
                        value = "passphrase",
                        onValueChange = {},
                        visible = visible,
                        onToggleVisibility = null,
                        label = { Text("Confirm passphrase") },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val showPassphraseCd = context.getString(R.string.backup_show_passphrase_cd)
        val hidePassphraseCd = context.getString(R.string.backup_hide_passphrase_cd)
        val showPasswordCd = context.getString(R.string.account_show_password_cd)

        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        composeRule.onNodeWithContentDescription(showPassphraseCd).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(showPasswordCd).assertDoesNotExist()

        composeRule.onNodeWithContentDescription(showPassphraseCd).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(hidePassphraseCd).assertIsDisplayed()
    }
}
