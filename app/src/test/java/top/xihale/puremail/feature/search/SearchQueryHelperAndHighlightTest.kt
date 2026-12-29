package top.xihale.puremail.feature.search

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryHelperAndHighlightTest {
    @Test
    fun parseExposesFreeTermsAlongsideOperatorsAndQuotedPhrases() {
        val parsed = SearchQueryHelper.parse("from:swiss has:attachment flight invoice \"boarding pass\"")
        assertEquals("swiss", parsed.from)
        assertTrue(parsed.hasAttachment)
        assertEquals(listOf("flight", "invoice", "boarding pass"), parsed.freeTerms)
    }

    @Test
    fun parseReturnsEmptyFreeTermsForBlankOrOperatorOnlyQuery() {
        assertTrue(SearchQueryHelper.parse("").freeTerms.isEmpty())
        assertTrue(SearchQueryHelper.parse("   ").freeTerms.isEmpty())
        assertTrue(SearchQueryHelper.parse("is:unread has:attachment").freeTerms.isEmpty())
        assertTrue(SearchQueryHelper.parse("is:starred is:flagged").freeTerms.isEmpty())
    }

    @Test
    fun parseExcludesStarredAndFlaggedOperatorsFromFreeTerms() {
        val parsed = SearchQueryHelper.parse("is:starred is:flagged invoice \"boarding pass\"")
        assertEquals(listOf("invoice", "boarding pass"), parsed.freeTerms)
    }

    @Test
    fun highlightQueryHighlightsNonAdjacentMultiWordTermsCaseInsensitively() {
        val text = "Confirmed Flight to Zurich — hotel Invoice attached"
        val result =
            highlightQuery(
                text = text,
                terms = listOf("flight", "invoice"),
                background = Color.Yellow,
                foreground = Color.Black,
            )

        assertEquals(text, result.text)
        val highlightedSubstrings = result.spanStyles.map { text.substring(it.start, it.end) }
        assertEquals(listOf("Flight", "Invoice"), highlightedSubstrings)
    }

    @Test
    fun highlightQueryMergesOverlappingAndAdjacentSpans() {
        val text = "Reinvoice for flightlight"
        val result =
            highlightQuery(
                text = text,
                terms = listOf("re", "invoice", "flight", "light", "inv"),
                background = Color.Yellow,
                foreground = Color.Black,
            )

        assertEquals(text, result.text)
        val highlightedSubstrings = result.spanStyles.map { text.substring(it.start, it.end) }
        assertEquals(listOf("Reinvoice", "flightlight"), highlightedSubstrings)
    }

    @Test
    fun highlightQueryHandlesEmptyOrNonMatchingTerms() {
        val text = "Quarterly report"
        assertTrue(highlightQuery(text, emptyList(), Color.Yellow, Color.Black).spanStyles.isEmpty())
        assertTrue(highlightQuery(text, listOf(" ", ""), Color.Yellow, Color.Black).spanStyles.isEmpty())
        assertTrue(highlightQuery(text, listOf("invoice"), Color.Yellow, Color.Black).spanStyles.isEmpty())
        assertTrue(highlightQuery("", listOf("invoice"), Color.Yellow, Color.Black).spanStyles.isEmpty())
    }
}
