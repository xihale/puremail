package top.xihale.puremail.feature.compose

import org.junit.Assert.assertEquals
import org.junit.Test

class TemplatePlaceholdersTest {
    @Test
    fun extract_returnsUniqueTokensInFirstAppearanceOrderAcrossSubjectAndBody() {
        val tokens =
            TemplatePlaceholders.extract(
                "Notes & next steps from {{meeting_name}}",
                "Hi {{first_name}}, thanks for {{meeting_name}}. Follow up with {{owner}}.",
            )
        assertEquals(listOf("meeting_name", "first_name", "owner"), tokens)
    }

    @Test
    fun extract_ignoresUnmatchedAndEmptyBraces() {
        val tokens =
            TemplatePlaceholders.extract(
                "Broken {{unclosed and stray }} and {single} and {{}} and {{   }}",
                "Valid {{invoice_id}} here",
            )
        assertEquals(listOf("invoice_id"), tokens)
    }

    @Test
    fun substitute_replacesProvidedValuesAndPreservesSkippedOrBlankTokens() {
        val template = "Hi {{first_name}}, regarding {{meeting_name}} with {{owner}}."
        val result =
            TemplatePlaceholders.substitute(
                template,
                mapOf(
                    "first_name" to "Jordan",
                    "meeting_name" to "   ",
                ),
            )
        assertEquals("Hi Jordan, regarding {{meeting_name}} with {{owner}}.", result)
    }

    @Test
    fun substitute_leavesUnmatchedBracesIntactWithoutCrashing() {
        val raw = "JSON snippet: { \"id\": 1 }, unmatched {{open and close}} and {{valid}}!"
        val result = TemplatePlaceholders.substitute(raw, mapOf("valid" to "OK"))
        assertEquals("JSON snippet: { \"id\": 1 }, unmatched {{open and close}} and OK!", result)
    }

    @Test
    fun humanize_formatsSnakeAndKebabCaseTokens() {
        assertEquals("First name", TemplatePlaceholders.humanize("first_name"))
        assertEquals("Invoice id", TemplatePlaceholders.humanize("invoice-id"))
    }
}
