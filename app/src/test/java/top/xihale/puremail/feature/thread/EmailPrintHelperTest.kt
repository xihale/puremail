package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address

class EmailPrintHelperTest {
    @Test
    fun escapeHtml_escapesAllReservedCharacters() {
        val raw = """<script>alert("xss" & 'test')</script>"""
        val escaped = EmailPrintHelper.escapeHtml(raw)
        assertEquals(
            "&lt;script&gt;alert(&quot;xss&quot; &amp; &#39;test&#39;)&lt;/script&gt;",
            escaped,
        )
    }

    @Test
    fun buildPrintHtml_escapesHeadersAndForcesLightModePaper() {
        val message =
            PrintableMessage(
                subject = """Receipt <Order #42> & "Details"""",
                from = listOf(Address(name = "Alice <Admin>", email = "alice@example.com")),
                to = listOf(Address(name = "Bob & Co", email = "bob@example.com")),
                cc = listOf(Address(name = null, email = "cc@example.com")),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<p>Thank you for your order.</p>",
                textBody = "Thank you for your order.",
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = message.subject,
                messages = listOf(message),
                allowRemoteImages = false,
            )

        assertTrue(html.contains("<meta name=\"color-scheme\" content=\"light\">"))
        assertTrue(html.contains("background: #ffffff !important;"))
        assertTrue(html.contains("Receipt &lt;Order #42&gt; &amp; &quot;Details&quot;"))
        assertTrue(html.contains("Alice &lt;Admin&gt; &lt;alice@example.com&gt;"))
        assertTrue(html.contains("Bob &amp; Co &lt;bob@example.com&gt;"))
        assertTrue(html.contains("cc@example.com"))
        assertTrue(html.contains("<p>Thank you for your order.</p>"))
        assertFalse(html.contains("Alice <Admin>"))
    }

    @Test
    fun buildPrintHtml_escapesPlainTextFallbackWhenHtmlMissingOrBlank() {
        val message =
            PrintableMessage(
                subject = "Plain text note",
                from = listOf(Address(name = "Sender", email = "sender@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "   ",
                textBody = "Line 1 <tag>\nLine 2 & \"quote\" 'single'",
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = message.subject,
                messages = listOf(message),
                allowRemoteImages = false,
            )

        assertTrue(html.contains("<pre class=\"plain-text\">"))
        assertTrue(
            html.contains("Line 1 &lt;tag&gt;\nLine 2 &amp; &quot;quote&quot; &#39;single&#39;"),
        )
        assertFalse(html.contains("Line 1 <tag>"))
    }

    @Test
    fun buildPrintHtml_assemblesMultiMessageThreadInOrder() {
        val first =
            PrintableMessage(
                subject = "Project kickoff",
                from = listOf(Address(name = "Alice", email = "alice@example.com")),
                to = listOf(Address(name = "Bob", email = "bob@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<p>First message body</p>",
                textBody = "First message body",
            )
        val second =
            PrintableMessage(
                subject = "Re: Project kickoff",
                from = listOf(Address(name = "Bob", email = "bob@example.com")),
                to = listOf(Address(name = "Alice", email = "alice@example.com")),
                cc = listOf(Address(name = "Carol", email = "carol@example.com")),
                receivedAt = 1_765_853_600_000.0,
                htmlBody = null,
                textBody = "Second message reply",
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Project kickoff",
                messages = listOf(first, second),
                allowRemoteImages = true,
            )

        val firstIdx = html.indexOf("First message body")
        val secondIdx = html.indexOf("Second message reply")
        assertTrue("Expected first message in print HTML", firstIdx >= 0)
        assertTrue("Expected second message in print HTML", secondIdx > firstIdx)
        assertTrue(html.contains("Carol &lt;carol@example.com&gt;"))
        assertEquals(2, "<article class=\"print-message\">".toRegex().findAll(html).count())
    }

    @Test
    fun buildPrintHtml_selectsMatchingCspHeaderAndRemoteImageCss() {
        val message =
            PrintableMessage(
                subject = "Newsletter",
                from = listOf(Address(email = "news@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<img src=\"https://example.com/banner.png\" /><p>Hello</p>",
                textBody = "Hello",
            )

        val blockedHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = message.subject,
                messages = listOf(message),
                allowRemoteImages = false,
            )
        val allowedHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = message.subject,
                messages = listOf(message),
                allowRemoteImages = true,
            )

        assertTrue(
            blockedHtml.contains(
                "content=\"${HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = false)}\"",
            ),
        )
        assertTrue(blockedHtml.contains("img[src^=\"https://\" i]"))

        assertTrue(
            allowedHtml.contains(
                "content=\"${HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = true)}\"",
            ),
        )
        assertFalse(allowedHtml.contains("img[src^=\"https://\" i]"))
    }

    @Test
    fun sanitizeJobName_cleansControlCharsSlashesWhitespaceAndBoundsLength() {
        assertEquals("PureMail", EmailPrintHelper.sanitizeJobName("   \n\t  "))
        assertEquals(
            "Order Receipt 4821 Horizon Air",
            EmailPrintHelper.sanitizeJobName("Order/Receipt:4821\n\t\"Horizon*Air\""),
        )

        val longTitle = "A".repeat(120)
        val sanitized = EmailPrintHelper.sanitizeJobName(longTitle)
        assertEquals(80, sanitized.length)
        assertEquals("A".repeat(80), sanitized)
    }

    @Test
    fun buildPrintHtml_stripsDarkColorSchemeMetaFromEmbeddedHtml() {
        val message =
            PrintableMessage(
                subject = "Dark email",
                from = listOf(Address(email = "sender@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody =
                    "<!DOCTYPE html><html><head><meta name=\"color-scheme\" content=\"dark\"></head>" +
                        "<body bgcolor=\"#000000\"><p>Content</p></body></html>",
                textBody = "Content",
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = message.subject,
                messages = listOf(message),
                allowRemoteImages = false,
            )

        assertFalse(html.contains("content=\"dark\""))
        assertFalse(html.contains("bgcolor=\"#000000\""))
        assertTrue(html.contains("<p>Content</p>"))
    }
}
