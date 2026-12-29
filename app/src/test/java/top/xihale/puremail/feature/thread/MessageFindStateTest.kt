package top.xihale.puremail.feature.thread

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageFindStateTest {
    @Test
    fun findMatchRanges_isCaseInsensitiveAndNonOverlapping() {
        val text = "Receipt #1: receipt for RECEIPT items. aaaa"

        val receiptRanges = findMatchRanges(text, "receipt")
        assertEquals(listOf(0 until 7, 12 until 19, 24 until 31), receiptRanges)

        val overlapRanges = findMatchRanges("aaaa", "aa")
        assertEquals(listOf(0 until 2, 2 until 4), overlapRanges)

        assertTrue(findMatchRanges(text, "").isEmpty())
        assertTrue(findMatchRanges(text, "   ").isEmpty())
        assertTrue(findMatchRanges("", "receipt").isEmpty())
    }

    @Test
    fun multiMessageNavigation_wrapsForwardAndBackwardAcrossMessages() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2", "msg-3"))
        state.open()
        state.updateQuery("invoice")

        // msg-1 has 2 matches, msg-2 has 0, msg-3 has 2 -> 4 total matches
        state.updateMatchCount("msg-1", 2)
        state.updateMatchCount("msg-2", 0)
        state.updateMatchCount("msg-3", 2)

        assertEquals(4, state.totalMatches)
        assertTrue(state.hasMatches)
        assertFalse(state.isZeroMatches)
        assertEquals("1/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)
        assertEquals(0, state.activeMatchIndexFor("msg-1"))
        assertEquals(-1, state.activeMatchIndexFor("msg-3"))

        // Step forward through all 4 matches
        state.nextMatch()
        assertEquals("2/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 1), state.activeLocation)
        assertEquals(1, state.activeMatchIndexFor("msg-1"))

        state.nextMatch()
        assertEquals("3/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 0), state.activeLocation)
        assertEquals(-1, state.activeMatchIndexFor("msg-1"))
        assertEquals(0, state.activeMatchIndexFor("msg-3"))

        state.nextMatch()
        assertEquals("4/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 1), state.activeLocation)

        // Wrap around forward to first match
        state.nextMatch()
        assertEquals("1/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)

        // Wrap around backward to last match
        state.previousMatch()
        assertEquals("4/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 1), state.activeLocation)
    }

    @Test
    fun zeroMatchesAndQueryClearing_formatCounterAndResetState() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1"))
        state.open()
        assertEquals("", state.counterLabel)
        assertFalse(state.isZeroMatches)
        assertNull(state.activeLocation)

        state.updateQuery("missing")
        state.updateMatchCount("msg-1", 0)
        assertEquals("0/0", state.counterLabel)
        assertTrue(state.isZeroMatches)
        assertFalse(state.hasMatches)
        assertNull(state.activeLocation)

        // Stepping with zero matches stays safe
        state.nextMatch()
        state.previousMatch()
        assertEquals("0/0", state.counterLabel)

        // Clearing query hides counter
        state.updateQuery("")
        assertEquals("", state.counterLabel)
        assertFalse(state.isZeroMatches)

        // Closing resets everything
        state.updateQuery("found")
        state.updateMatchCount("msg-1", 3)
        assertEquals("1/3", state.counterLabel)
        state.close()
        assertFalse(state.isOpen)
        assertEquals("", state.query)
        assertEquals(0, state.totalMatches)
        assertEquals("", state.counterLabel)
        assertNull(state.activeLocation)
    }

    @Test
    fun updateMessageOrder_prunesRemovedMessagesAndClampsActiveIndex() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2"))
        state.open()
        state.updateQuery("order")
        state.updateMatchCount("msg-1", 1)
        state.updateMatchCount("msg-2", 2)
        state.nextMatch()
        state.nextMatch()
        assertEquals("3/3", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-2", 1), state.activeLocation)

        // Removing msg-2 prunes its matches and clamps active index to msg-1's only match
        state.updateMessageOrder(listOf("msg-1"))
        assertEquals(1, state.totalMatches)
        assertEquals("1/1", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)
    }

    @Test
    fun highlightMatches_preservesLinkAnnotationAndAppliesActiveInactiveStyles() {
        val url = "https://example.com/receipt"
        val source =
            buildAnnotatedString {
                append("View ")
                withLink(LinkAnnotation.Url(url)) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append("Receipt")
                    }
                }
                append(" or download receipt PDF")
            }

        val inactiveBg = Color(0x88FFE082)
        val activeBg = Color(0xFFFFB300)
        val activeFg = Color(0xFF1C1B1F)

        val highlighted =
            highlightMatches(
                source = source,
                query = "receipt",
                activeMatchIndex = 1,
                inactiveHighlightColor = inactiveBg,
                activeHighlightColor = activeBg,
                activeTextColor = activeFg,
            )

        assertEquals(source.text, highlighted.text)

        // LinkAnnotation must remain completely intact
        val links = highlighted.getLinkAnnotations(0, highlighted.length)
        assertEquals(1, links.size)
        assertEquals(url, (links.first().item as LinkAnnotation.Url).url)
        assertEquals(5, links.first().start)
        assertEquals(12, links.first().end)

        // Existing bold span preserved alongside the two highlight spans
        val highlightSpans =
            highlighted.spanStyles.filter {
                it.item.background == inactiveBg || it.item.background == activeBg
            }
        assertEquals(2, highlightSpans.size)

        // First match (index 0) uses inactive highlight
        assertEquals(5, highlightSpans[0].start)
        assertEquals(12, highlightSpans[0].end)
        assertEquals(inactiveBg, highlightSpans[0].item.background)

        // Second match (index 1) uses active highlight + active text color
        assertEquals(25, highlightSpans[1].start)
        assertEquals(32, highlightSpans[1].end)
        assertEquals(activeBg, highlightSpans[1].item.background)
        assertEquals(activeFg, highlightSpans[1].item.color)
    }
}
