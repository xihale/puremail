package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlPlainTextTest {
    @Test
    fun stripToPlainText_removesNonVisibleBlocks() {
        val html =
            """
            <!DOCTYPE html>
            <html>
            <head><title>Hidden Title</title><style>body { color: #123456; }</style></head>
            <body>
                <!-- secret comment -->
                <script>alert('xss')</script>
                <p>Visible content</p>
            </body>
            </html>
            """.trimIndent()

        val result = HtmlPlainText.stripToPlainText(html)

        assertEquals("Visible content", result)
        assertFalse(result.contains("Hidden Title"))
        assertFalse(result.contains("#123456"))
        assertFalse(result.contains("secret comment"))
        assertFalse(result.contains("alert"))
    }

    @Test
    fun decodeHtmlEntities_decodesNamedEntitiesCaseInsensitively() {
        val input = "A&NBSP;B &AMP; C &Lt;D&gT; &Quot;E&quot; &APOS;F&apos;"

        val result = HtmlPlainText.decodeHtmlEntities(input)

        assertEquals("A B & C <D> \"E\" 'F'", result)
    }

    @Test
    fun decodeHtmlEntities_decodesDecimalAndLowerUpperHexNumericEntities() {
        val input = "&#65;&#x42;&#X43; &#8212; &#x2019; &#X201C;"

        val result = HtmlPlainText.decodeHtmlEntities(input)

        assertEquals("ABC \u2014 \u2019 \u201C", result)
    }

    @Test
    fun decodeHtmlEntities_replacesOutOfBoundsNumericEntitiesWithSpace() {
        val input = "a&#10;b&#x10FFFF;c&#999999999999;d"

        val result = HtmlPlainText.decodeHtmlEntities(input)

        assertEquals("a b c d", result)
    }

    @Test
    fun stripToPlainText_respectsRawAndOutputTruncationCaps() {
        val html = "<p>1234567890</p><p>abcdefghij</p>"

        val rawCapped = HtmlPlainText.stripToPlainText(html, maxRawChars = 13)
        assertEquals("1234567890", rawCapped)

        val outputCapped = HtmlPlainText.stripToPlainText(html, maxOutputChars = 5)
        assertEquals("12345", outputCapped)

        assertEquals("", HtmlPlainText.stripToPlainText(html, maxRawChars = 0))
        assertEquals("", HtmlPlainText.stripToPlainText(html, maxOutputChars = 0))
    }

    @Test
    fun stripToPlainText_preservesComposeInlineTagPunctuationSpacingAndParagraphs() {
        val html = "<p>Hello <b>team</b>,</p><p>Line 1<br/>Line 2 &amp; more</p>"

        val result =
            HtmlPlainText.stripToPlainText(
                rawHtml = html,
                inlineTagReplacement = "",
                blockTagMode = HtmlPlainText.BlockTagMode.OPEN_AND_CLOSE,
            )

        assertEquals("Hello team,\n\nLine 1\nLine 2 & more", result)
    }

    @Test
    fun stripToPlainText_closingAndTableModeSeparatesTableCells() {
        val html = "<table><tr><td>Your code</td><td><strong>482910</strong></td></tr></table>"

        val result =
            HtmlPlainText.stripToPlainText(
                rawHtml = html,
                inlineTagReplacement = " ",
                blockTagMode = HtmlPlainText.BlockTagMode.CLOSING_AND_TABLE,
            )

        assertTrue(result.contains("Your code\n482910"))
    }
}
