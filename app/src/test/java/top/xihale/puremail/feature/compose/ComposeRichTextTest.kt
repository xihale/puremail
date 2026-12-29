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

    @Test
    fun underlineAndStrikethrough_wrapToggleAndExportHtmlAndPlainText() {
        val initial = TextFieldValue("Hello world", TextRange(6, 11))
        val underlined = ComposeRichText.applyFormat(initial, ComposeFormatAction.UNDERLINE)
        assertEquals("Hello ++world++", underlined.text)
        assertTrue(ComposeRichText.activeFormats(underlined).isUnderline)
        val unUnderlined = ComposeRichText.applyFormat(underlined, ComposeFormatAction.UNDERLINE)
        assertEquals("Hello world", unUnderlined.text)
        assertFalse(ComposeRichText.activeFormats(unUnderlined).isUnderline)

        val struck = ComposeRichText.applyFormat(initial, ComposeFormatAction.STRIKETHROUGH)
        assertEquals("Hello ~~world~~", struck.text)
        assertTrue(ComposeRichText.activeFormats(struck).isStrikethrough)
        val unStruck = ComposeRichText.applyFormat(struck, ComposeFormatAction.STRIKETHROUGH)
        assertEquals("Hello world", unStruck.text)
        assertFalse(ComposeRichText.activeFormats(unStruck).isStrikethrough)

        val md = "Keep ++important++ and ~~removed~~ items."
        assertTrue(ComposeRichText.hasRichFormatting(md))
        val html = ComposeRichText.toHtml(md)
        assertTrue(html.contains("<u>important</u>"))
        assertTrue(html.contains("<s>removed</s>"))
        val plain = ComposeRichText.toPlainText(md)
        assertEquals("Keep important and removed items.", plain)
        assertEquals(md, ComposeRichText.fromHtml(html))
    }

    @Test
    fun numberedList_togglesAutoContinuesExitsAndSwitchesWithBullets() {
        val single = TextFieldValue("First\nSecond", TextRange(0, 12))
        val numbered = ComposeRichText.applyFormat(single, ComposeFormatAction.NUMBERED_LIST)
        assertEquals("1. First\n2. Second", numbered.text)
        assertTrue(ComposeRichText.activeFormats(TextFieldValue(numbered.text, TextRange(5))).isNumberedList)
        assertFalse(ComposeRichText.activeFormats(TextFieldValue(numbered.text, TextRange(5))).isBulletList)

        // Switching to bullet list replaces numbered prefix
        val asBullet = ComposeRichText.applyFormat(numbered, ComposeFormatAction.BULLET_LIST)
        assertEquals("- First\n- Second", asBullet.text)

        // Enter on numbered item auto-continues with next number
        val prev = TextFieldValue("1. Buy milk", TextRange(11))
        val afterEnter = TextFieldValue("1. Buy milk\n", TextRange(12))
        val continued = ComposeRichText.handleBodyEdit(prev, afterEnter)
        assertEquals("1. Buy milk\n2. ", continued.text)
        assertEquals(TextRange(continued.text.length), continued.selection)

        // Enter on empty numbered item exits the list
        val prevEmpty = TextFieldValue("1. Buy milk\n2. ", TextRange(15))
        val enterEmpty = TextFieldValue("1. Buy milk\n2. \n", TextRange(16))
        val exited = ComposeRichText.handleBodyEdit(prevEmpty, enterEmpty)
        assertEquals("1. Buy milk\n", exited.text)

        val html = ComposeRichText.toHtml("1. Buy milk\n2. Ship app")
        assertTrue(html.contains("<ol"))
        assertTrue(html.contains("<li>Buy milk</li>"))
        assertTrue(html.contains("<li>Ship app</li>"))
        assertEquals("1. Buy milk\n2. Ship app", ComposeRichText.fromHtml(html))
    }

    @Test
    fun textColor_appliesReplacesClearsAndRoundTripsThroughHtml() {
        val initial = TextFieldValue("Ship on Friday", TextRange(8, 14))
        val blue = ComposeRichText.applyTextColor(initial, ComposeTextColor.BLUE)
        assertEquals("Ship on {color:#1B66D8}Friday{/color}", blue.text)
        assertEquals(ComposeTextColor.BLUE, ComposeRichText.activeFormats(blue).textColor)

        val coral = ComposeRichText.applyTextColor(blue, ComposeTextColor.CORAL)
        assertEquals("Ship on {color:#CC3333}Friday{/color}", coral.text)
        assertEquals(ComposeTextColor.CORAL, ComposeRichText.activeFormats(coral).textColor)

        val cleared = ComposeRichText.applyTextColor(coral, ComposeTextColor.DEFAULT)
        assertEquals("Ship on Friday", cleared.text)
        assertEquals(ComposeTextColor.DEFAULT, ComposeRichText.activeFormats(cleared).textColor)

        val html = ComposeRichText.toHtml(blue.text)
        assertTrue(html.contains("""<span style="color:#1B66D8;">Friday</span>"""))
        assertEquals("Ship on Friday", ComposeRichText.toPlainText(blue.text))
        assertEquals(blue.text, ComposeRichText.fromHtml(html))
    }

    @Test
    fun outputTransformation_stylesUnderlineStrikethroughColorAndNumberedLists() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
                isDarkTheme = false,
            )
        val raw = "++under++ ~~strike~~ {color:#1B66D8}blue{/color}\n1. item"
        val result = transformation.computeOutput(raw)
        assertEquals("under strike blue\n1. item", result.text)
        assertTrue(result.spans.any { it.start == 0 && it.end == 5 })
        assertTrue(result.spans.any { it.start == 6 && it.end == 12 })
        assertTrue(result.spans.any { it.start == 13 && it.end == 17 && it.style.color == ComposeTextColor.BLUE.swatchColor(false) })
    }

    @Test
    fun blocksToHtmlAndPlainText_roundTripInlineImagesAndFormatting() {
        val blocks =
            listOf(
                ComposeBlock.Text(id = "t1", value = TextFieldValue("See ++receipt++ below:")),
                ComposeBlock.InlineImage(
                    id = "img1",
                    contentId = "inline-1@puremail.local",
                    path = "/tmp/receipt.jpg",
                    filename = "receipt.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 4096L,
                    displaySize = InlineImageDisplaySize.SMALL,
                ),
                ComposeBlock.Text(id = "t2", value = TextFieldValue("1. Verify total\n2. {color:#0F766E}Approve{/color}")),
            )

        assertTrue(ComposeRichText.hasRichFormatting(blocks))
        val plain = ComposeRichText.toPlainText(blocks)
        assertTrue(plain.contains("See receipt below:"))
        assertTrue(plain.contains("[Image: receipt.jpg]"))
        assertTrue(plain.contains("1. Verify total"))
        assertTrue(plain.contains("2. Approve"))

        val html = ComposeRichText.toHtml(blocks)
        assertTrue(html.contains("<u>receipt</u>"))
        assertTrue(html.contains("""src="cid:inline-1@puremail.local""""))
        assertTrue(html.contains("width:50%"))
        assertTrue(html.contains("""alt="receipt.jpg""""))
        assertTrue(html.contains("<ol"))
        assertTrue(html.contains("""<span style="color:#0F766E;">Approve</span>"""))

        val parsed = ComposeRichText.parseDraftHtml(html)
        val imageBlocks = parsed.blocks.filterIsInstance<ParsedDraftBlock.InlineImage>()
        assertEquals(1, imageBlocks.size)
        assertEquals("cid:inline-1@puremail.local", imageBlocks.first().src)
        assertEquals("receipt.jpg", imageBlocks.first().filename)
        assertEquals(InlineImageDisplaySize.SMALL, imageBlocks.first().displaySize)
    }

    @Test
    fun prefillLinkDraft_handlesEmptyLabelUrlReversedAndOutOfBoundsSelections() {
        assertEquals(
            LinkDraft(label = "", url = "https://"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("Hello world", TextRange(5))),
        )

        assertEquals(
            LinkDraft(label = "PureMail", url = "https://"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("Visit PureMail today", TextRange(6, 14))),
        )

        assertEquals(
            LinkDraft(label = "", url = "http://example.com"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("See http://example.com now", TextRange(4, 22))),
        )

        assertEquals(
            LinkDraft(label = "", url = "HTTPS://puremail.app/docs"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("HTTPS://puremail.app/docs", TextRange(0, 25))),
        )

        assertEquals(
            LinkDraft(label = "PureMail", url = "https://"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("Visit PureMail today", TextRange(14, 6))),
        )

        assertEquals(
            LinkDraft(label = "", url = "https://puremail.app"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("https://puremail.app", TextRange(20, 0))),
        )

        assertEquals(
            LinkDraft(label = "hello", url = "https://"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("hello", TextRange(0, 50))),
        )

        assertEquals(
            LinkDraft(label = "", url = "https://"),
            ComposeRichText.prefillLinkDraft(TextFieldValue("hello", TextRange(20, 40))),
        )
    }

    @Test
    fun isValidLinkDraftUrl_matchesConfirmEnabledGuard() {
        assertFalse(ComposeRichText.isValidLinkDraftUrl(""))
        assertFalse(ComposeRichText.isValidLinkDraftUrl("   "))
        assertFalse(ComposeRichText.isValidLinkDraftUrl("https://"))
        assertFalse(ComposeRichText.isValidLinkDraftUrl("  https://  "))
        assertFalse(ComposeRichText.isValidLinkDraftUrl("HTTPS://"))
        assertFalse(ComposeRichText.isValidLinkDraftUrl("  HtTpS://  "))

        assertTrue(ComposeRichText.isValidLinkDraftUrl("puremail.app"))
        assertTrue(ComposeRichText.isValidLinkDraftUrl("a.io"))
        assertTrue(ComposeRichText.isValidLinkDraftUrl("http://example.com"))
        assertTrue(ComposeRichText.isValidLinkDraftUrl("https://puremail.app"))
        assertTrue(ComposeRichText.isValidLinkDraftUrl("  https://puremail.app/docs  "))
    }

    @Test
    fun parseDraftPlainText_extractsChineseReplyQuotesAboveAndBelowSignature() {
        val datedQuote = "在 2026年12月23日 14:15，Maya Chen <maya@studio.co> 写道：\n> 请查收附件。\n> 第二行"
        val plainAbove = "收到，谢谢！\n\n-- \nAlex Rivera\n\nSent from PureMail\n\n$datedQuote"
        val parsedAbove = ComposeRichText.parseDraftPlainText(plainAbove)
        assertEquals("收到，谢谢！", parsedAbove.bodyMarkdown)
        assertEquals("Alex Rivera", parsedAbove.signature)
        assertEquals(SignaturePlacement.ABOVE_QUOTE, parsedAbove.signaturePlacement)
        assertTrue(parsedAbove.includeSentFromFooter)
        assertEquals(datedQuote, parsedAbove.quotedText)

        val earlierQuote = "在较早的邮件中，Maya 写道：\n> 明天见"
        val plainBelow = "好的\n\n$earlierQuote\n\n-- \nAlex Rivera\n\nSent from PureMail"
        val parsedBelow = ComposeRichText.parseDraftPlainText(plainBelow)
        assertEquals("好的", parsedBelow.bodyMarkdown)
        assertEquals("Alex Rivera", parsedBelow.signature)
        assertEquals(SignaturePlacement.BELOW_QUOTE, parsedBelow.signaturePlacement)
        assertTrue(parsedBelow.includeSentFromFooter)
        assertEquals(earlierQuote, parsedBelow.quotedText)
    }

    @Test
    fun enterInsideColorSpan_handlesStartMiddleEndEmptyAndListPrefixes() {
        val open = "{color:#1B66D8}"
        val close = "{/color}"

        // End of colored span -> new uncolored line
        val coloredText = "${open}hello$close"
        val endPos = open.length + "hello".length
        val prevEnd = TextFieldValue(coloredText, TextRange(endPos))
        val enterEnd = TextFieldValue(coloredText.substring(0, endPos) + "\n" + coloredText.substring(endPos), TextRange(endPos + 1))
        val handledEnd = ComposeRichText.handleBodyEdit(prevEnd, enterEnd)
        assertEquals("$coloredText\n", handledEnd.text)
        assertEquals(TextRange(coloredText.length + 1), handledEnd.selection)

        // Start of colored span -> moves colored span to next line, cursor inside content start
        val startPos = open.length
        val prevStart = TextFieldValue(coloredText, TextRange(startPos))
        val enterStart = TextFieldValue(coloredText.substring(0, startPos) + "\n" + coloredText.substring(startPos), TextRange(startPos + 1))
        val handledStart = ComposeRichText.handleBodyEdit(prevStart, enterStart)
        assertEquals("\n$coloredText", handledStart.text)
        assertEquals(TextRange(1 + open.length), handledStart.selection)

        // Middle of colored span -> closes on first line and reopens on next line
        val midPos = open.length + 3
        val prevMid = TextFieldValue(coloredText, TextRange(midPos))
        val enterMid = TextFieldValue(coloredText.substring(0, midPos) + "\n" + coloredText.substring(midPos), TextRange(midPos + 1))
        val handledMid = ComposeRichText.handleBodyEdit(prevMid, enterMid)
        assertEquals("${open}hel$close\n${open}lo$close", handledMid.text)
        assertEquals(TextRange("${open}hel$close\n$open".length), handledMid.selection)

        // Empty colored span -> removes empty color tags
        val emptyText = "Hi $open$close"
        val emptyPos = 3 + open.length
        val prevEmpty = TextFieldValue(emptyText, TextRange(emptyPos))
        val enterEmpty = TextFieldValue(emptyText.substring(0, emptyPos) + "\n" + emptyText.substring(emptyPos), TextRange(emptyPos + 1))
        val handledEmpty = ComposeRichText.handleBodyEdit(prevEmpty, enterEmpty)
        assertEquals("Hi \n", handledEmpty.text)
        assertEquals(TextRange(4), handledEmpty.selection)

        // Bullet list with colored span (middle split) -> keeps `- ` outside reopened tag
        val bulletColored = "- ${open}hello$close"
        val bulletMidPos = 2 + open.length + 3
        val prevBulletMid = TextFieldValue(bulletColored, TextRange(bulletMidPos))
        val enterBulletMid =
            TextFieldValue(
                bulletColored.substring(0, bulletMidPos) + "\n" + bulletColored.substring(bulletMidPos),
                TextRange(bulletMidPos + 1),
            )
        val handledBulletMid = ComposeRichText.handleBodyEdit(prevBulletMid, enterBulletMid)
        assertEquals("- ${open}hel$close\n- ${open}lo$close", handledBulletMid.text)
        assertEquals(TextRange("- ${open}hel$close\n- $open".length), handledBulletMid.selection)

        // Numbered list with colored span (end) -> advances to `2. ` on uncolored line
        val numColored = "1. ${open}item$close"
        val numEndPos = 3 + open.length + "item".length
        val prevNumEnd = TextFieldValue(numColored, TextRange(numEndPos))
        val enterNumEnd =
            TextFieldValue(
                numColored.substring(0, numEndPos) + "\n" + numColored.substring(numEndPos),
                TextRange(numEndPos + 1),
            )
        val handledNumEnd = ComposeRichText.handleBodyEdit(prevNumEnd, enterNumEnd)
        assertEquals("1. ${open}item$close\n2. ", handledNumEnd.text)
        assertEquals(TextRange(handledNumEnd.text.length), handledNumEnd.selection)
    }

    @Test
    fun applyTextColor_multilineWrapsPerNonBlankLinePreservesListPrefixesAndToggles() {
        val plain = TextFieldValue("Line 1\n\nLine 2", TextRange(0, 14))
        val blue = ComposeRichText.applyTextColor(plain, ComposeTextColor.BLUE)
        assertEquals("{color:#1B66D8}Line 1{/color}\n\n{color:#1B66D8}Line 2{/color}", blue.text)

        // Replacing with a different color updates each non-blank line
        val coral = ComposeRichText.applyTextColor(blue, ComposeTextColor.CORAL)
        assertEquals("{color:#CC3333}Line 1{/color}\n\n{color:#CC3333}Line 2{/color}", coral.text)

        // Tapping the same color toggles off cleanly across all selected lines
        val toggledOff = ComposeRichText.applyTextColor(coral, ComposeTextColor.CORAL)
        assertEquals("Line 1\n\nLine 2", toggledOff.text)

        // Clearing via DEFAULT removes color tags across lines
        val cleared = ComposeRichText.applyTextColor(blue, ComposeTextColor.DEFAULT)
        assertEquals("Line 1\n\nLine 2", cleared.text)

        // List prefixes stay outside color tags
        val list = TextFieldValue("- First\n2. Second\n- ", TextRange(0, 20))
        val coloredList = ComposeRichText.applyTextColor(list, ComposeTextColor.TEAL)
        assertEquals("- {color:#0F766E}First{/color}\n2. {color:#0F766E}Second{/color}\n- ", coloredList.text)

        val uncoloredList = ComposeRichText.applyTextColor(coloredList, ComposeTextColor.TEAL)
        assertEquals("- First\n2. Second\n- ", uncoloredList.text)
    }

    @Test
    fun applyFormat_multilineInlineStylesWrapPerLinePreserveListPrefixesAndToggleOff() {
        val base = TextFieldValue("Line 1\n\nLine 2", TextRange(0, 14))

        val bold = ComposeRichText.applyFormat(base, ComposeFormatAction.BOLD)
        assertEquals("**Line 1**\n\n**Line 2**", bold.text)
        assertEquals("Line 1\n\nLine 2", ComposeRichText.applyFormat(bold, ComposeFormatAction.BOLD).text)

        // Combining BOLD + ITALIC on multi-line selection and toggling each independently
        val boldItalic = ComposeRichText.applyFormat(bold, ComposeFormatAction.ITALIC)
        assertEquals("***Line 1***\n\n***Line 2***", boldItalic.text)
        val backToBold = ComposeRichText.applyFormat(boldItalic, ComposeFormatAction.ITALIC)
        assertEquals("**Line 1**\n\n**Line 2**", backToBold.text)

        val italic = ComposeRichText.applyFormat(base, ComposeFormatAction.ITALIC)
        assertEquals("*Line 1*\n\n*Line 2*", italic.text)
        assertEquals("Line 1\n\nLine 2", ComposeRichText.applyFormat(italic, ComposeFormatAction.ITALIC).text)

        val underline = ComposeRichText.applyFormat(base, ComposeFormatAction.UNDERLINE)
        assertEquals("++Line 1++\n\n++Line 2++", underline.text)
        assertEquals("Line 1\n\nLine 2", ComposeRichText.applyFormat(underline, ComposeFormatAction.UNDERLINE).text)

        val strike = ComposeRichText.applyFormat(base, ComposeFormatAction.STRIKETHROUGH)
        assertEquals("~~Line 1~~\n\n~~Line 2~~", strike.text)
        assertEquals("Line 1\n\nLine 2", ComposeRichText.applyFormat(strike, ComposeFormatAction.STRIKETHROUGH).text)

        // List prefixes stay outside inline delimiters
        val list = TextFieldValue("- Item 1\n1. Item 2", TextRange(0, 18))
        val boldList = ComposeRichText.applyFormat(list, ComposeFormatAction.BOLD)
        assertEquals("- **Item 1**\n1. **Item 2**", boldList.text)
        assertEquals("- Item 1\n1. Item 2", ComposeRichText.applyFormat(boldList, ComposeFormatAction.BOLD).text)
    }

    @Test
    fun legacyMultilineMarkup_isRecognizedAndNormalizedInPlainTextAndHtml() {
        val multilineColor = "{color:#1B66D8}Line 1\nLine 2{/color}"
        assertTrue(ComposeRichText.hasRichFormatting(multilineColor))
        assertEquals("Line 1\nLine 2", ComposeRichText.toPlainText(multilineColor))
        val colorHtml = ComposeRichText.toHtml(multilineColor)
        assertTrue(colorHtml.contains("""<span style="color:#1B66D8;">Line 1</span><br/><span style="color:#1B66D8;">Line 2</span>"""))
        assertFalse(colorHtml.contains("{color:"))
        assertFalse(colorHtml.contains("{/color}"))

        val multilineBold = "**Line 1\nLine 2**"
        assertTrue(ComposeRichText.hasRichFormatting(multilineBold))
        assertEquals("Line 1\nLine 2", ComposeRichText.toPlainText(multilineBold))
        val boldHtml = ComposeRichText.toHtml(multilineBold)
        assertTrue(boldHtml.contains("<strong>Line 1</strong><br/><strong>Line 2</strong>"))
        assertFalse(boldHtml.contains("**"))

        val multilineMixed =
            "*Italic 1\nItalic 2*\n\n++Under 1\nUnder 2++\n\n~~Strike 1\nStrike 2~~"
        assertTrue(ComposeRichText.hasRichFormatting(multilineMixed))
        assertEquals("Italic 1\nItalic 2\n\nUnder 1\nUnder 2\n\nStrike 1\nStrike 2", ComposeRichText.toPlainText(multilineMixed))
        val mixedHtml = ComposeRichText.toHtml(multilineMixed)
        assertTrue(mixedHtml.contains("<em>Italic 1</em><br/><em>Italic 2</em>"))
        assertTrue(mixedHtml.contains("<u>Under 1</u><br/><u>Under 2</u>"))
        assertTrue(mixedHtml.contains("<s>Strike 1</s><br/><s>Strike 2</s>"))

        // Plain math prose with isolated `*` across lines is not falsely treated as rich formatting
        val mathProse = "2 * 3 = 6\n4 * 5 = 20"
        assertFalse(ComposeRichText.hasRichFormatting(mathProse))
        assertEquals(mathProse, ComposeRichText.toPlainText(mathProse))
    }
}
