package top.xihale.puremail.feature.thread

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        composeRule.onNodeWithText("Receipt #1: receipt for RECEIPT items.").assertIsDisplayed()
        assertEquals(listOf(3), reportedCounts)

        query = "missing"
        composeRule.waitForIdle()
        assertEquals(listOf(3, 0), reportedCounts)

        query = ""
        composeRule.waitForIdle()
        assertEquals(listOf(3, 0, 0), reportedCounts)

        // Switching to a new callback and changing query reports to the latest callback
        val updatedCounts = mutableListOf<Int>()
        callback = { count -> updatedCounts.add(count) }
        query = "items"
        composeRule.waitForIdle()
        assertEquals(listOf(1), updatedCounts)
        assertEquals(listOf(3, 0, 0), reportedCounts)

        // Nullable callback remains safe on subsequent query changes
        callback = null
        query = "receipt"
        composeRule.waitForIdle()
        assertEquals(listOf(1), updatedCounts)
    }

    @Test
    fun reportsActiveMatchVerticalOffsetAsActiveMatchStepsDown() {
        var activeIndex by mutableIntStateOf(0)
        val reportedOffsets = mutableListOf<Int>()
        val bodyText =
            buildString {
                append("First receipt on line one\n")
                repeat(12) { append("Filler line for vertical spacing\n") }
                append("Second receipt far below")
            }

        composeRule.setContent {
            PureMailTheme {
                PlainTextFindBody(
                    text = bodyText,
                    findQuery = "receipt",
                    activeMatchIndex = activeIndex,
                    onFindMatchCountChanged = null,
                    onActiveMatchOffsetChanged = { offset -> reportedOffsets.add(offset) },
                    contentPadding = PaddingValues(top = 12.dp),
                )
            }
        }

        composeRule.waitForIdle()
        assertTrue("Expected initial active match offset to be reported", reportedOffsets.isNotEmpty())
        val firstOffset = reportedOffsets.last()

        activeIndex = 1
        composeRule.waitForIdle()
        val secondOffset = reportedOffsets.last()
        assertTrue(
            "Expected second match offset ($secondOffset) to be greater than first ($firstOffset)",
            secondOffset > firstOffset,
        )
    }

    @Test
    fun threadFindBar_exposesPoliteLiveRegionAndScopeAwarePlaceholder() {
        val findState = MessageFindState(initialMessageOrder = listOf("m1", "m2"))
        findState.open()
        findState.updateQuery("invoice")
        findState.updateModelMatchCounts(mapOf("m1" to 2, "m2" to 3))
        findState.nextMatch()

        composeRule.setContent {
            PureMailTheme {
                ThreadFindBar(
                    query = findState.query,
                    counterLabel = findState.counterLabel,
                    hasMatches = findState.hasMatches,
                    isZeroMatches = findState.isZeroMatches,
                    onQueryChange = findState::updateQuery,
                    onClearQuery = { findState.updateQuery("") },
                    onPrevious = findState::previousMatch,
                    onNext = findState::nextMatch,
                    onClose = {},
                    placeholderText = "Find in thread",
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("2/5").assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription("Match 2 of 5")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Clear query to verify placeholder renders the scope-aware text
        findState.updateQuery("")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Find in thread").assertIsDisplayed()
    }
}
