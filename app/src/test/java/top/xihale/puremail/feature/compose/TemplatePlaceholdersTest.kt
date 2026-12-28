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

    @Test
    fun extract_andSubstitute_supportChineseAndAccentedLatinTokens() {
        val subject = "Notes from {{会议主题}}"
        val body = "Hi {{prénom}} ({{收件人}}), {{占位符}} and {{first_name}} — ignore {{}} and {foo}."
        val tokens = TemplatePlaceholders.extract(subject, body)
        assertEquals(listOf("会议主题", "prénom", "收件人", "占位符", "first_name"), tokens)

        val substitutedSubject =
            TemplatePlaceholders.substitute(
                subject,
                mapOf("会议主题" to "Q3 产品评审"),
            )
        val substitutedBody =
            TemplatePlaceholders.substitute(
                body,
                mapOf(
                    "prénom" to "Chloé",
                    "收件人" to "林伟",
                    "占位符" to "已确认",
                    "first_name" to "Alex",
                ),
            )
        assertEquals("Notes from Q3 产品评审", substitutedSubject)
        assertEquals("Hi Chloé (林伟), 已确认 and Alex — ignore {{}} and {foo}.", substitutedBody)
    }

    @Test
    fun extract_andSubstitute_supportUnicodeCombiningMarks() {
        val decomposed = "e\u0301quipe"
        val text = "Bonjour {{$decomposed}}!"
        assertEquals(listOf(decomposed), TemplatePlaceholders.extract(text))
        assertEquals("Bonjour PureMail!", TemplatePlaceholders.substitute(text, mapOf(decomposed to "PureMail")))
    }

    @Test
    fun humanize_preservesCaselessScriptsAndCapitalizesAccentedLatin() {
        assertEquals("占位符", TemplatePlaceholders.humanize("占位符"))
        assertEquals("会议主题", TemplatePlaceholders.humanize("会议主题"))
        assertEquals("Prénom", TemplatePlaceholders.humanize("prénom"))
        assertEquals("École name", TemplatePlaceholders.humanize("école_name"))
    }
}
