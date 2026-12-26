package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment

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
    fun buildPrintHtml_omitsDuplicateMessageSubjectOnFirstMessageAndRendersOnlyWhenDifferent() {
        val first =
            PrintableMessage(
                subject = "Order Confirmation",
                from = listOf(Address(name = "Store", email = "orders@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<p>First</p>",
                textBody = "First",
            )
        val secondSameSubject =
            PrintableMessage(
                subject = "Order Confirmation",
                from = listOf(Address(name = "Support", email = "support@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_851_000_000.0,
                htmlBody = "<p>Second</p>",
                textBody = "Second",
            )
        val thirdDifferentSubject =
            PrintableMessage(
                subject = "Re: Order Confirmation (Updated)",
                from = listOf(Address(name = "Shipping", email = "shipping@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_852_000_000.0,
                htmlBody = "<p>Third</p>",
                textBody = "Third",
            )

        val singleHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Order Confirmation",
                messages = listOf(first),
            )
        assertTrue(singleHtml.contains("<h1 class=\"thread-title\">Order Confirmation</h1>"))
        assertFalse(singleHtml.contains("<h2 class=\"message-subject\">"))

        val multiHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Order Confirmation",
                messages = listOf(first, secondSameSubject, thirdDifferentSubject),
            )
        assertEquals(
            1,
            "<h2 class=\"message-subject\">".toRegex().findAll(multiHtml).count(),
        )
        assertTrue(
            multiHtml.contains("<h2 class=\"message-subject\">Re: Order Confirmation (Updated)</h2>"),
        )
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
        assertEquals(2, "<article class=\"print-message\"".toRegex().findAll(html).count())
    }

    @Test
    fun buildPrintHtml_selectsMatchingCspHeaderAndRemoteImageCss() {
        val blockedMessage =
            PrintableMessage(
                subject = "Newsletter",
                from = listOf(Address(email = "news@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<img src=\"https://example.com/banner.png\" /><p>Hello</p>",
                textBody = "Hello",
                allowRemoteImages = false,
            )
        val allowedMessage = blockedMessage.copy(allowRemoteImages = true)

        val blockedHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = blockedMessage.subject,
                messages = listOf(blockedMessage),
                allowRemoteImages = false,
            )
        val allowedHtml =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = allowedMessage.subject,
                messages = listOf(allowedMessage),
                allowRemoteImages = true,
            )

        assertTrue(
            blockedHtml.contains(
                "content=\"${HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = false)}\"",
            ),
        )
        assertTrue(blockedHtml.contains("img[src^=\"https://\" i]"))
        assertFalse(blockedHtml.contains("https://example.com/banner.png"))

        assertTrue(
            allowedHtml.contains(
                "content=\"${HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = true)}\"",
            ),
        )
        assertFalse(allowedHtml.contains("img[src^=\"https://\" i]"))
        assertTrue(allowedHtml.contains("https://example.com/banner.png"))
    }

    @Test
    fun buildPrintHtml_handlesMixedRemoteImagePolicyPerMessage() {
        val trustedMessage =
            PrintableMessage(
                subject = "Order thread",
                from = listOf(Address(name = "Trusted Store", email = "trusted@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<img src=\"https://trusted.example.com/logo.png\" /><p>Trusted</p>",
                textBody = "Trusted",
                allowRemoteImages = true,
            )
        val untrustedMessage =
            PrintableMessage(
                subject = "Order thread",
                from = listOf(Address(name = "External", email = "unknown@other.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_853_600_000.0,
                htmlBody =
                    "<img src=\"https://tracker.other.com/pixel.png\" />" +
                        "<img src=\"data:image/png;base64,AAAA\" />" +
                        "<div style=\"background-image: url('https://tracker.other.com/bg.png'); color: #222;\">Untrusted</div>",
                textBody = "Untrusted",
                allowRemoteImages = false,
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Order thread",
                messages = listOf(trustedMessage, untrustedMessage),
            )

        assertTrue(
            html.contains(
                "content=\"${HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = true)}\"",
            ),
        )
        assertTrue(html.contains("data-remote-images=\"allowed\""))
        assertTrue(html.contains("data-remote-images=\"blocked\""))
        assertTrue(html.contains("https://trusted.example.com/logo.png"))
        assertFalse(html.contains("https://tracker.other.com/pixel.png"))
        assertFalse(html.contains("https://tracker.other.com/bg.png"))
        assertTrue(html.contains("data:image/png;base64,AAAA"))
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

    @Test
    fun buildPrintHtml_stripsDarkModeMediaQueriesDangerousTagsAndScopesCssPerMessage() {
        val receiptHtml =
            """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Leaky Title</title>
              <link rel="stylesheet" href="https://evil.example/dark.css">
              <base href="https://evil.example/">
              <script>alert('xss')</script>
              <style>
                @import url("https://evil.example/import.css");
                @page { margin: 0; }
                :root { color-scheme: dark; }
                html, body { background: #000 !important; color: #fff !important; }
                .message-header { display: none !important; }
                .receipt-total { font-weight: bold; color: #111; }
                body p { margin-bottom: 8px; }
                @media (prefers-color-scheme: dark) {
                  .receipt-total { background: #000; color: #fff; }
                  .card { border-color: #333; }
                }
                @media screen and (max-width: 600px) {
                  .receipt-total { font-size: 16px; }
                }
              </style>
            </head>
            <body>
              <iframe src="https://evil.example/frame"></iframe>
              <p class="receipt-total">$42.00</p>
            </body>
            </html>
            """.trimIndent()

        val secondMessageHtml =
            """
            <style>
              .reply-note { color: #222; }
            </style>
            <p class="reply-note">Thanks!</p>
            """.trimIndent()

        val first =
            PrintableMessage(
                subject = "Receipt",
                from = listOf(Address(email = "billing@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = receiptHtml,
                textBody = "$42.00",
            )
        val second =
            PrintableMessage(
                subject = "Receipt",
                from = listOf(Address(email = "me@example.com")),
                to = listOf(Address(email = "billing@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_853_600_000.0,
                htmlBody = secondMessageHtml,
                textBody = "Thanks!",
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Receipt",
                messages = listOf(first, second),
            )

        assertFalse(html.contains("prefers-color-scheme: dark"))
        assertFalse(html.contains("Leaky Title"))
        assertFalse(html.contains("evil.example"))
        assertFalse(html.contains("<script"))
        assertFalse(html.contains("<iframe"))
        assertFalse(html.contains("@import"))
        assertFalse(html.contains("background: #000 !important;"))

        assertTrue(html.contains("#print-msg-0 .message-header { display: none !important; }"))
        assertTrue(html.contains("#print-msg-0 .receipt-total { font-weight: bold; color: #111; }"))
        assertTrue(html.contains("#print-msg-0 p { margin-bottom: 8px; }"))
        assertTrue(html.contains("@media screen and (max-width: 600px) { #print-msg-0 .receipt-total { font-size: 16px; } }"))
        assertTrue(html.contains("#print-msg-1 .reply-note { color: #222; }"))
    }

    @Test
    fun buildPrintHtml_rendersEscapedAttachmentSummariesWhenPresent() {
        val messageWithAttachments =
            PrintableMessage(
                subject = "Invoice",
                from = listOf(Address(email = "billing@example.com")),
                to = listOf(Address(email = "me@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_850_000_000.0,
                htmlBody = "<p>See attached invoice.</p>",
                textBody = "See attached invoice.",
                attachments =
                    listOf(
                        Attachment(
                            index = 0,
                            filename = "invoice <Q4> & final.pdf",
                            mimeType = "application/pdf",
                            size = 2048.0,
                        ),
                        Attachment(
                            index = 1,
                            filename = "receipt.txt",
                            mimeType = "text/plain",
                            size = 512.0,
                        ),
                    ),
            )
        val messageWithoutAttachments =
            PrintableMessage(
                subject = "Invoice",
                from = listOf(Address(email = "me@example.com")),
                to = listOf(Address(email = "billing@example.com")),
                cc = emptyList(),
                receivedAt = 1_765_853_600_000.0,
                htmlBody = "<p>Received.</p>",
                textBody = "Received.",
                attachments = emptyList(),
            )

        val html =
            EmailPrintHelper.buildPrintHtml(
                threadSubject = "Invoice",
                messages = listOf(messageWithAttachments, messageWithoutAttachments),
                attachmentsLabel = "Attachments",
            )

        assertEquals(
            1,
            "<section class=\"message-attachments\">".toRegex().findAll(html).count(),
        )
        assertTrue(html.contains("Attachments (2)"))
        assertTrue(html.contains("invoice &lt;Q4&gt; &amp; final.pdf"))
        assertTrue(html.contains("2 KB"))
        assertTrue(html.contains("receipt.txt"))
        assertTrue(html.contains("512 B"))
        assertFalse(html.contains("invoice <Q4>"))
    }
}
