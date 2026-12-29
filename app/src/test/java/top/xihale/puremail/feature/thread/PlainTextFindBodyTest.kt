package top.xihale.puremail.feature.thread

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlainTextFindBodyTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reportsMatchCountsAndHandlesQueryChangesAndNullCallback() {
        var query by mutableStateOf("receipt")
        var reportedCounts = mutableListOf<Int>()
        var callback: ((Int) -> Unit)? by mutableStateOf({ count -> reportedCounts.add(count) })

        composeRule.setContent {
            PureMailTheme {
                PlainTextFindBody(
                    text = "Receipt #1: receipt for RECEIPT items.",
                    findQuery = query,
                    activeMatchIndex = 0,
                    onFindMatchCountChanged = callback,
                    contentPadding = PaddingValues(0.dp),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) { reportedCounts == listOf(3) }
        composeRule.onNodeWithText("Receipt #1: receipt for RECEIPT items.").assertIsDisplayed()
        assertEquals(listOf(3), reportedCounts)

        query = "missing"
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) { reportedCounts == listOf(3, 0) }
        assertEquals(listOf(3, 0), reportedCounts)

        query = ""
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) { reportedCounts == listOf(3, 0, 0) }
        assertEquals(listOf(3, 0, 0), reportedCounts)

        // Switching to a new callback and changing query reports to the latest callback
        val updatedCounts = mutableListOf<Int>()
        callback = { count -> updatedCounts.add(count) }
        query = "items"
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) { updatedCounts == listOf(1) }
        assertEquals(listOf(1), updatedCounts)
        assertEquals(listOf(3, 0, 0), reportedCounts)

        // Nullable callback remains safe on subsequent query changes
        callback = null
        query = "receipt"
        composeRule.waitForIdle()
        assertEquals(listOf(1), updatedCounts)
    }
}
