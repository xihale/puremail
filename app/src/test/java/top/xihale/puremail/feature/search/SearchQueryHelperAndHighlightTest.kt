package top.xihale.puremail.feature.search

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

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

    @Test
    fun toggleStarredAddsAndRemovesStarredOrFlaggedOperators() {
        val added = SearchQueryHelper.toggleStarred("quarterly report")
        assertEquals("quarterly report is:starred", added)
        assertTrue(SearchQueryHelper.parse(added).isStarred)

        val removed = SearchQueryHelper.toggleStarred(added)
        assertEquals("quarterly report", removed)
        assertFalse(SearchQueryHelper.parse(removed).isStarred)

        val removedFlagged = SearchQueryHelper.toggleStarred("quarterly is:flagged report")
        assertEquals("quarterly report", removedFlagged)
        assertFalse(SearchQueryHelper.parse(removedFlagged).isStarred)
    }

    @Test
    fun setToQuotesMultiWordRecipientsReplacesPriorAndClears() {
        val withSimple = SearchQueryHelper.setTo("budget", "bob@acme.com")
        assertEquals("budget to:bob@acme.com", withSimple)
        assertEquals("bob@acme.com", SearchQueryHelper.parse(withSimple).to)

        val withSpaces = SearchQueryHelper.setTo(withSimple, "Bob Lin")
        assertEquals("budget to:\"Bob Lin\"", withSpaces)
        assertEquals("Bob Lin", SearchQueryHelper.parse(withSpaces).to)

        val cleared = SearchQueryHelper.setTo(withSpaces, "   ")
        assertEquals("budget", cleared)
        assertNull(SearchQueryHelper.parse(cleared).to)
    }

    @Test
    fun setDateRangeSerializesNormalizesSwappedBoundsAndClears() {
        val start = LocalDate.of(2026, 3, 1)
        val end = LocalDate.of(2026, 3, 14)

        val ranged = SearchQueryHelper.setDateRange("invoice", afterDate = start, beforeDate = end)
        assertEquals("invoice after:2026-03-01 before:2026-03-14", ranged)
        val parsed = SearchQueryHelper.parse(ranged)
        assertEquals("2026-03-01", parsed.afterDate)
        assertEquals("2026-03-14", parsed.beforeDate)

        // Swapped bounds are normalized to after <= before.
        val normalized = SearchQueryHelper.setDateRange("invoice", afterDate = end, beforeDate = start)
        assertEquals("invoice after:2026-03-01 before:2026-03-14", normalized)

        val cleared = SearchQueryHelper.setDateRange(ranged, afterDate = null, beforeDate = null)
        assertEquals("invoice", cleared)
        assertFalse(SearchQueryHelper.parse(cleared).hasDateFilter)
    }

    @Test
    fun applyFiltersRebuildsStructuredOperatorsAtomicallyWhilePreservingFreeTerms() {
        val initial = "quarterly \"final draft\" from:old@acme.com is:flagged after:2025-01-01"
        val updated =
            SearchQueryHelper.applyFilters(
                raw = initial,
                from = "Alice Chen",
                to = "bob@acme.com",
                hasAttachment = true,
                isUnread = true,
                isStarred = true,
                afterDate = LocalDate.of(2026, 3, 1),
                beforeDate = LocalDate.of(2026, 3, 14),
            )
        assertEquals(
            "quarterly \"final draft\" from:\"Alice Chen\" to:bob@acme.com has:attachment is:unread is:starred after:2026-03-01 before:2026-03-14",
            updated,
        )
        val parsed = SearchQueryHelper.parse(updated)
        assertEquals(listOf("quarterly", "final draft"), parsed.freeTerms)
        assertEquals("Alice Chen", parsed.from)
        assertEquals("bob@acme.com", parsed.to)
        assertTrue(parsed.hasAttachment)
        assertTrue(parsed.isUnread)
        assertTrue(parsed.isStarred)
        assertEquals("2026-03-01", parsed.afterDate)
        assertEquals("2026-03-14", parsed.beforeDate)

        val cleared = SearchQueryHelper.applyFilters(raw = updated)
        assertEquals("quarterly \"final draft\"", cleared)
    }

    @Test
    fun matchDatePresetRecognizesAllPresetsAndReturnsNullForCustomRange() {
        val today = LocalDate.of(2026, 4, 15)
        assertEquals(
            SearchDatePreset.LAST_7_DAYS,
            SearchQueryHelper.matchDatePreset("2026-04-08", null, today),
        )
        assertEquals(
            SearchDatePreset.LAST_30_DAYS,
            SearchQueryHelper.matchDatePreset("2026-03-16", null, today),
        )
        assertEquals(
            SearchDatePreset.LAST_6_MONTHS,
            SearchQueryHelper.matchDatePreset("2025-10-15", null, today),
        )
        assertEquals(
            SearchDatePreset.OLDER_THAN_30_DAYS,
            SearchQueryHelper.matchDatePreset(null, "2026-03-16", today),
        )
        assertNull(SearchQueryHelper.matchDatePreset("2026-03-01", "2026-03-14", today))
        assertNull(SearchQueryHelper.matchDatePreset(null, null, today))
    }
}
