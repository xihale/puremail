package top.xihale.puremail.feature.compose

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.toTextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.SignaturePlacement

class ComposeRichTextTest {
    @Test
    fun bold_wrapsSelectionAndTogglesOffCleanly() {
        val initial = TextFieldValue("Hello world", TextRange(6, 11))
        val bolded = ComposeRichText.applyFormat(initial, ComposeFormatAction.BOLD)
        assertEquals("Hello **world**", bolded.text)
        assertEquals(TextRange(8, 13), bolded.selection)
        assertTrue(ComposeRichText.activeFormats(bolded).isBold)

        val unbolded = ComposeRichText.applyFormat(bolded, ComposeFormatAction.BOLD)
        assertEquals("Hello world", unbolded.text)
        assertEquals(TextRange(6, 11), unbolded.selection)
        assertFalse(ComposeRichText.activeFormats(unbolded).isBold)
    }

    @Test
    fun bold_collapsedCursorInsertsAtCursorAndTogglesEmpty() {
        val initial = TextFieldValue("Hi there", TextRange(3))
        val inserted = ComposeRichText.applyFormat(initial, ComposeFormatAction.BOLD)
        assertEquals("Hi ****there", inserted.text)
        assertEquals(TextRange(5), inserted.selection)
        assertTrue(ComposeRichText.activeFormats(inserted).isBold)

        val toggledOff = ComposeRichText.applyFormat(inserted, ComposeFormatAction.BOLD)
        assertEquals("Hi there", toggledOff.text)
        assertEquals(TextRange(3), toggledOff.selection)
    }

    @Test
    fun italic_wrapsAndInsertsAtCursorWithoutCollidingWithBold() {
        val initial = TextFieldValue("Hello world", TextRange(0, 5))
        val italicized = ComposeRichText.applyFormat(initial, ComposeFormatAction.ITALIC)
        assertEquals("*Hello* world", italicized.text)
        assertEquals(TextRange(1, 6), italicized.selection)
        assertTrue(ComposeRichText.activeFormats(italicized).isItalic)

        val unitalicized = ComposeRichText.applyFormat(italicized, ComposeFormatAction.ITALIC)
        assertEquals("Hello world", unitalicized.text)
        assertEquals(TextRange(0, 5), unitalicized.selection)
    }

    @Test
    fun bulletList_togglesPrefixOnCurrentLineAndMultiLineSelection() {
        val single = TextFieldValue("Line 1\nLine 2", TextRange(10))
        val bulleted = ComposeRichText.applyFormat(single, ComposeFormatAction.BULLET_LIST)
        assertEquals("Line 1\n- Line 2", bulleted.text)
        assertTrue(ComposeRichText.activeFormats(bulleted).isBulletList)

        val unbulleted = ComposeRichText.applyFormat(bulleted, ComposeFormatAction.BULLET_LIST)
        assertEquals("Line 1\nLine 2", unbulleted.text)
        assertFalse(ComposeRichText.activeFormats(unbulleted).isBulletList)
    }

    @Test
    fun outputTransformation_hidesDelimitersAndStylesBoldItalic() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
            )
        val raw = "Hi **bold** and *italic*!"
        val result = transformation.computeOutput(raw)

        assertEquals("Hi bold and italic!", result.text)
        assertTrue(result.spans.any { it.style.fontWeight == FontWeight.Bold && it.start == 3 && it.end == 7 })
        assertTrue(result.spans.any { it.style.fontStyle == FontStyle.Italic && it.start == 12 && it.end == 18 })
        result.spans.forEach { span ->
            assertTrue("span range out of bounds: ${span.start}..${span.end}", span.start in 0..result.text.length)
            assertTrue("span range out of bounds: ${span.start}..${span.end}", span.end in 0..result.text.length)
        }
    }

    @Test
    fun outputTransformation_appliesToTextFieldBuffer() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
            )
        val raw = "Hi **bold** and *italic*!\n- item"
        val buffer = TextFieldState(raw).toTextFieldBuffer()

        with(transformation) {
            buffer.transformOutput()
        }

        assertEquals("Hi bold and italic!\n• item", buffer.toString())
    }

    @Test
    fun toHtmlAndPlainText_exportsCleanEmailHtmlAndStripsMarkdownInPlainText() {
        val md = "Hello **team** and *friends*!\n- Item 1\n- [Docs](https://example.com)\n<script>alert(1)</script>"
        assertTrue(ComposeRichText.hasRichFormatting(md))

        val html = ComposeRichText.toHtml(md)
        assertTrue(html.contains("<strong>team</strong>"))
        assertTrue(html.contains("<em>friends</em>"))
        assertTrue(html.contains("<ul"))
        assertTrue(html.contains("<li>Item 1</li>"))
        assertTrue(html.contains("""<a href="https://example.com">Docs</a>"""))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))

        val plain = ComposeRichText.toPlainText(md)
        assertTrue(plain.contains("Hello team and friends!"))
        assertTrue(plain.contains("Docs (https://example.com)"))
        assertFalse(plain.contains("**team**"))
    }

    @Test
    fun cjkItalicAndBoldItalic_applySyntheticSkewTransformAndVisualBullets() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
            )
        val raw = "*中文斜体* 和 ***粗斜体***\n- 第一条"
        val result = transformation.computeOutput(raw)

        assertEquals("中文斜体 和 粗斜体\n• 第一条", result.text)
        assertTrue(
            result.spans.any {
                it.style.fontStyle == FontStyle.Italic &&
                    it.style.textGeometricTransform?.skewX == ComposeRichText.CJK_ITALIC_SKEW_X &&
                    it.start == 0 && it.end == 4
            },
        )
        assertTrue(
            result.spans.any {
                it.style.fontWeight == FontWeight.Bold &&
                    it.style.fontStyle == FontStyle.Italic &&
                    it.style.textGeometricTransform?.skewX == ComposeRichText.CJK_ITALIC_SKEW_X &&
                    it.start == 7 && it.end == 10
            },
        )
        result.spans.forEach { span ->
            assertTrue("span range out of bounds: ${span.start}..${span.end}", span.start in 0..result.text.length)
            assertTrue("span range out of bounds: ${span.start}..${span.end}", span.end in 0..result.text.length)
        }

        val html = ComposeRichText.toHtml(raw)
        assertTrue(html.contains("<em>中文斜体</em>"))
        assertTrue(html.contains("<strong><em>粗斜体</em></strong>"))
        assertTrue(html.contains("<li>第一条</li>"))
    }

    @Test
    fun sequentialTypingAfterItalicAndBoldToggle_andInsertLinkWithDetails() {
        val empty = TextFieldValue("", TextRange(0))
        val afterItalic = ComposeRichText.applyFormat(empty, ComposeFormatAction.ITALIC)
        assertEquals("**", afterItalic.text)
        assertEquals(TextRange(1), afterItalic.selection)
        assertTrue(ComposeRichText.activeFormats(afterItalic).isItalic)
        assertFalse(ComposeRichText.activeFormats(afterItalic).isBold)

        val afterBoldToo = ComposeRichText.applyFormat(afterItalic, ComposeFormatAction.BOLD)
        assertEquals("******", afterBoldToo.text)
        assertEquals(TextRange(3), afterBoldToo.selection)
        assertTrue(ComposeRichText.activeFormats(afterBoldToo).isBold)
        assertTrue(ComposeRichText.activeFormats(afterBoldToo).isItalic)

        val linked =
            ComposeRichText.insertLinkWithDetails(
                value = TextFieldValue("Check out ", TextRange(10)),
                label = "PureMail",
                url = "puremail.app",
            )
        assertEquals("Check out [PureMail](https://puremail.app)", linked.text)
        assertEquals(TextRange(linked.text.length), linked.selection)
    }

    @Test
    fun enterAtEndOfBoldOrItalic_keepsClosingMarkerOnPreviousLine() {
        val prevBold = TextFieldValue("**hello**", TextRange(7))
        val enterBold = TextFieldValue("**hello\n**", TextRange(8))
        val handledBold = ComposeRichText.handleBodyEdit(prevBold, enterBold)
        assertEquals("**hello**\n", handledBold.text)
        assertEquals(TextRange(10), handledBold.selection)

        val prevItalic = TextFieldValue("*中文*", TextRange(3))
        val enterItalic = TextFieldValue("*中文\n*", TextRange(4))
        val handledItalic = ComposeRichText.handleBodyEdit(prevItalic, enterItalic)
        assertEquals("*中文*\n", handledItalic.text)
        assertEquals(TextRange(5), handledItalic.selection)
    }

    @Test
    fun enterInsideEmptyBoldOrItalic_removesEmptyMarkers() {
        val prevEmptyBold = TextFieldValue("Hi ****", TextRange(5))
        val enterEmptyBold = TextFieldValue("Hi **\n**", TextRange(6))
        val handled = ComposeRichText.handleBodyEdit(prevEmptyBold, enterEmptyBold)
        assertEquals("Hi \n", handled.text)
        assertEquals(TextRange(4), handled.selection)
    }

    @Test
    fun enterInMiddleOfBold_splitsCleanlyAcrossBothLines() {
        val prev = TextFieldValue("**hello**", TextRange(5))
        val enter = TextFieldValue("**hel\nlo**", TextRange(6))
        val handled = ComposeRichText.handleBodyEdit(prev, enter)
        assertEquals("**hel**\n**lo**", handled.text)
        assertEquals(TextRange(10), handled.selection)
    }

    @Test
    fun enterOnBulletList_continuesListAndExitsOnEmptyBullet() {
        val prevItem = TextFieldValue("- **item**", TextRange(8))
        val enterItem = TextFieldValue("- **item\n**", TextRange(9))
        val continued = ComposeRichText.handleBodyEdit(prevItem, enterItem)
        assertEquals("- **item**\n- ", continued.text)
        assertEquals(TextRange(continued.text.length), continued.selection)

        val prevEmptyBullet = TextFieldValue("- item\n- ", TextRange(9))
        val enterEmptyBullet = TextFieldValue("- item\n- \n", TextRange(10))
        val exited = ComposeRichText.handleBodyEdit(prevEmptyBullet, enterEmptyBullet)
        assertEquals("- item\n", exited.text)
        assertEquals(TextRange(7), exited.selection)
    }

    @Test
    fun composeUiState_shouldConfirmDiscardTracksUnsavedEditsAndPendingRecipientInput() {
        assertFalse(ComposeUiState().shouldConfirmDiscard)
        assertTrue(ComposeUiState(hasUnsavedChanges = true).shouldConfirmDiscard)
        assertTrue(ComposeUiState(toInput = "alice@example.com").shouldConfirmDiscard)
        assertTrue(ComposeUiState(ccInput = "bob").shouldConfirmDiscard)
        assertTrue(ComposeUiState(bccInput = "carol").shouldConfirmDiscard)
    }

    @Test
    fun fromHtml_roundTripsParagraphsInlineStylesListsLinksAndEntities() {
        val original =
            "Thanks Maya — I reviewed the **updated slides** and added *two* notes:\n" +
                "- Ship the mobile prototype on Friday\n" +
                "- Share the [design specs](https://puremail.app/specs) with engineering\n\n" +
                "Second paragraph with ***bold italic*** & <script>literal</script> & it's ready."
        val html = ComposeRichText.toHtml(original)
        val restored = ComposeRichText.fromHtml(html)

        assertEquals(original, restored)
    }

    @Test
    fun parseDraftHtml_extractsTrailingSignatureFooterAndBlockquoteWithoutDuplication() {
        val originalBody = "Hi **team**,\nLine 2 with *emphasis*.\n- Item 1\n- [Docs](https://example.com)"
        val originalSignature = "Alex Rivera\nDesign Lead"
        val originalQuote = "On Dec 23, 2026, 2:15 PM, Maya Chen <maya@studio.co> wrote:\n> Hello & welcome!"

        val html =
            ComposeRichText.toHtml(
                bodyMarkdown = originalBody,
                signature = originalSignature,
                includeSentFromFooter = true,
                quotedText = originalQuote,
            )

        val parsed = ComposeRichText.parseDraftHtml(html)
        assertEquals(originalBody, parsed.bodyMarkdown)
        assertEquals(originalSignature, parsed.signature)
        assertTrue(parsed.includeSentFromFooter)
        assertEquals(originalQuote, parsed.quotedText)

        // Re-serializing produces identical HTML without duplicating signature/footer/quote.
        val reserialized =
            ComposeRichText.toHtml(
                bodyMarkdown = parsed.bodyMarkdown,
                signature = parsed.signature,
                includeSentFromFooter = parsed.includeSentFromFooter,
                quotedText = parsed.quotedText,
            )
        assertEquals(html, reserialized)
    }

    @Test
    fun fromHtml_handlesExternalClientComplexHtmlAndStripsStyleAndScriptBlocks() {
        val externalHtml =
            """
            <html>
            <head><style>.body { color: red; }</style><script>alert('xss')</script></head>
            <body>
            <table><tr><td><span style="color:#111">It&#39;s <b>bold</b> and <i>italic</i> &apos;quoted&apos;</span></td></tr></table>
            <p>Visit <a href="https://puremail.app">PureMail</a> or <a href="mailto:hi@puremail.app">email us</a>.</p>
            </body>
            </html>
            """.trimIndent()

        val markdown = ComposeRichText.fromHtml(externalHtml)
        assertFalse(markdown.contains("color: red"))
        assertFalse(markdown.contains("alert"))
        assertTrue(markdown.contains("It's **bold** and *italic* 'quoted'"))
        assertTrue(markdown.contains("Visit [PureMail](https://puremail.app) or email us."))
    }

    @Test
    fun parseDraftPlainText_extractsSignatureFooterAndReplyQuoteWithoutDuplication() {
        val originalBody = "Hi team,\nHere is the plain text update."
        val originalSignature = "Alex Rivera\nDesign Lead"
        val originalQuote = "On Dec 23, 2026, 2:15 PM, Maya Chen <maya@studio.co> wrote:\n> Hello & welcome!\n> Second line"
        val plain =
            "$originalBody\n\n-- \n$originalSignature\n\nSent from PureMail\n\n$originalQuote"

        val parsed = ComposeRichText.parseDraftPlainText(plain)
        assertEquals(originalBody, parsed.bodyMarkdown)
        assertEquals(originalSignature, parsed.signature)
        assertTrue(parsed.includeSentFromFooter)
        assertEquals(originalQuote, parsed.quotedText)
    }

    @Test
    fun parseDraftPlainText_extractsForwardedBlockAndHandlesPlainBodyWithoutMetadata() {
        val forwarded =
            "---------- Forwarded message ---------\nFrom: Maya <maya@studio.co>\nSubject: Specs\n\nBody of forwarded mail"
        val withForward = "FYI below\n\n-- \nAlex\n\n$forwarded"
        val parsedForward = ComposeRichText.parseDraftPlainText(withForward)
        assertEquals("FYI below", parsedForward.bodyMarkdown)
        assertEquals("Alex", parsedForward.signature)
        assertFalse(parsedForward.includeSentFromFooter)
        assertEquals(forwarded, parsedForward.quotedText)

        val plainOnly = ComposeRichText.parseDraftPlainText("Just a quick note.")
        assertEquals("Just a quick note.", plainOnly.bodyMarkdown)
        assertEquals("", plainOnly.signature)
        assertFalse(plainOnly.includeSentFromFooter)
        assertEquals(null, plainOnly.quotedText)
    }

    @Test
    fun toHtml_rendersFormattedSignatureSafelyAndRespectsPlacement() {
        val signature =
            "**Alex Rivera**\n*Design Lead*\n- [studio.io](https://studio.io)\n<script>alert(1)</script>"
        val quoted = "On Dec 23, 2026, Maya wrote:\n> Hello"

        val aboveHtml =
            ComposeRichText.toHtml(
                bodyMarkdown = "Quick update.",
                signature = signature,
                signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                includeSentFromFooter = false,
                quotedText = quoted,
            )
        assertTrue(aboveHtml.contains("data-puremail-signature=\"true\""))
        assertTrue(aboveHtml.contains("<strong>Alex Rivera</strong>"))
        assertTrue(aboveHtml.contains("<em>Design Lead</em>"))
        assertTrue(aboveHtml.contains("<ul"))
        assertTrue(aboveHtml.contains("<li>"))
        assertTrue(aboveHtml.contains("<a href=\"https://studio.io\""))
        assertTrue(aboveHtml.contains(">studio.io</a>"))
        assertFalse(aboveHtml.contains("<script>"))
        assertTrue(aboveHtml.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(aboveHtml.indexOf("data-puremail-signature=\"true\"") < aboveHtml.indexOf("<blockquote"))

        val belowHtml =
            ComposeRichText.toHtml(
                bodyMarkdown = "Quick update.",
                signature = signature,
                signaturePlacement = SignaturePlacement.BELOW_QUOTE,
                includeSentFromFooter = true,
                quotedText = quoted,
            )
        assertTrue(belowHtml.indexOf("<blockquote") < belowHtml.indexOf("data-puremail-signature=\"true\""))

        val parsedAbove = ComposeRichText.parseDraftHtml(aboveHtml)
        assertEquals("Quick update.", parsedAbove.bodyMarkdown)
        assertEquals(SignaturePlacement.ABOVE_QUOTE, parsedAbove.signaturePlacement)
        assertTrue(parsedAbove.signature.contains("**Alex Rivera**"))
        assertTrue(parsedAbove.signature.contains("[studio.io](https://studio.io)"))
        assertEquals(quoted, parsedAbove.quotedText)

        val parsedBelow = ComposeRichText.parseDraftHtml(belowHtml)
        assertEquals("Quick update.", parsedBelow.bodyMarkdown)
        assertEquals(SignaturePlacement.BELOW_QUOTE, parsedBelow.signaturePlacement)
        assertTrue(parsedBelow.includeSentFromFooter)
        assertTrue(parsedBelow.signature.contains("**Alex Rivera**"))
        assertEquals(quoted, parsedBelow.quotedText)
    }

    @Test
    fun parseDraftPlainText_handlesSignatureBelowQuotedTextWithoutDuplication() {
        val body = "Sounds good!"
        val quote = "On Dec 23, 2026, Maya wrote:\n> See you at 3pm"
        val signature = "Alex Rivera\nStudio"
        val plainBelow = "$body\n\n$quote\n\n-- \n$signature\n\nSent from PureMail"

        val parsed = ComposeRichText.parseDraftPlainText(plainBelow)
        assertEquals(body, parsed.bodyMarkdown)
        assertEquals(quote, parsed.quotedText)
        assertEquals(signature, parsed.signature)
        assertEquals(SignaturePlacement.BELOW_QUOTE, parsed.signaturePlacement)
        assertTrue(parsed.includeSentFromFooter)
    }

    @Test
    fun toPreviewAnnotatedString_appliesBoldItalicAndLinkStyles() {
        val preview =
            ComposeRichText.toPreviewAnnotatedString(
                markdown = "**Alex** *Lead* [site](https://studio.io)",
                linkColor = Color.Blue,
            )
        assertEquals("Alex Lead site", preview.text)
        assertTrue(preview.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(preview.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        assertTrue(preview.spanStyles.any { it.item.color == Color.Blue })
    }
}
