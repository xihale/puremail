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
    fun inlineDelimiterToggle_preservesStarParityEmptyPairsAndInnerUnwrapping() {
        // Star-parity on collapsed empty pairs: ** <-> empty, ****** <-> **** (italic off) / ** (bold off)
        val emptyItalic = ComposeRichText.applyFormat(TextFieldValue("Hi ", TextRange(3)), ComposeFormatAction.ITALIC)
        assertEquals("Hi **", emptyItalic.text)
        assertEquals(TextRange(4), emptyItalic.selection)
        val removedItalic = ComposeRichText.applyFormat(emptyItalic, ComposeFormatAction.ITALIC)
        assertEquals("Hi ", removedItalic.text)
        assertEquals(TextRange(3), removedItalic.selection)

        val emptyBold = ComposeRichText.applyFormat(TextFieldValue("Hi ", TextRange(3)), ComposeFormatAction.BOLD)
        assertEquals("Hi ****", emptyBold.text)
        assertEquals(TextRange(5), emptyBold.selection)
        // Toggling italic inside **** wraps to ****** rather than stripping outer bold stars
        val emptyBoldItalic = ComposeRichText.applyFormat(emptyBold, ComposeFormatAction.ITALIC)
        assertEquals("Hi ******", emptyBoldItalic.text)
        assertEquals(TextRange(6), emptyBoldItalic.selection)
        val backToEmptyBold = ComposeRichText.applyFormat(emptyBoldItalic, ComposeFormatAction.ITALIC)
        assertEquals("Hi ****", backToEmptyBold.text)
        assertEquals(TextRange(5), backToEmptyBold.selection)
        val backToEmptyItalic = ComposeRichText.applyFormat(emptyBoldItalic, ComposeFormatAction.BOLD)
        assertEquals("Hi **", backToEmptyItalic.text)
        assertEquals(TextRange(4), backToEmptyItalic.selection)

        // Symmetric delimiter collapsed empty pairs (++ and ~~)
        val emptyUnder = ComposeRichText.applyFormat(TextFieldValue("a", TextRange(1)), ComposeFormatAction.UNDERLINE)
        assertEquals("a++++", emptyUnder.text)
        assertEquals(TextRange(3), emptyUnder.selection)
        val removedUnder = ComposeRichText.applyFormat(emptyUnder, ComposeFormatAction.UNDERLINE)
        assertEquals("a", removedUnder.text)
        assertEquals(TextRange(1), removedUnder.selection)

        val emptyStrike = ComposeRichText.applyFormat(TextFieldValue("a", TextRange(1)), ComposeFormatAction.STRIKETHROUGH)
        assertEquals("a~~~~", emptyStrike.text)
        assertEquals(TextRange(3), emptyStrike.selection)
        val removedStrike = ComposeRichText.applyFormat(emptyStrike, ComposeFormatAction.STRIKETHROUGH)
        assertEquals("a", removedStrike.text)
        assertEquals(TextRange(1), removedStrike.selection)

        // Star-parity on selected text inside ***word***
        val boldItalicSelected = TextFieldValue("***word***", TextRange(3, 7))
        val stripItalicOnly = ComposeRichText.applyFormat(boldItalicSelected, ComposeFormatAction.ITALIC)
        assertEquals("**word**", stripItalicOnly.text)
        assertEquals(TextRange(2, 6), stripItalicOnly.selection)
        val stripBoldOnly = ComposeRichText.applyFormat(boldItalicSelected, ComposeFormatAction.BOLD)
        assertEquals("*word*", stripBoldOnly.text)
        assertEquals(TextRange(1, 5), stripBoldOnly.selection)

        // Inner delimiter unwrapping when delimiters are included in selection
        val innerBold = ComposeRichText.applyFormat(TextFieldValue("Hi **word**!", TextRange(3, 11)), ComposeFormatAction.BOLD)
        assertEquals("Hi word!", innerBold.text)
        assertEquals(TextRange(3, 7), innerBold.selection)
        val innerUnder = ComposeRichText.applyFormat(TextFieldValue("Hi ++word++!", TextRange(3, 11)), ComposeFormatAction.UNDERLINE)
        assertEquals("Hi word!", innerUnder.text)
        assertEquals(TextRange(3, 7), innerUnder.selection)
    }

    @Test
    fun listToggle_clampsCursorOnEmptyLinesSingleLineSelectionsAndListSwitching() {
        // Empty line bullet and numbered toggle
        val emptyBullet = ComposeRichText.applyFormat(TextFieldValue("", TextRange(0)), ComposeFormatAction.BULLET_LIST)
        assertEquals("- ", emptyBullet.text)
        assertEquals(TextRange(2), emptyBullet.selection)
        val emptyBulletOff = ComposeRichText.applyFormat(emptyBullet, ComposeFormatAction.BULLET_LIST)
        assertEquals("", emptyBulletOff.text)
        assertEquals(TextRange(0), emptyBulletOff.selection)

        val emptyNumbered = ComposeRichText.applyFormat(TextFieldValue("", TextRange(0)), ComposeFormatAction.NUMBERED_LIST)
        assertEquals("1. ", emptyNumbered.text)
        assertEquals(TextRange(3), emptyNumbered.selection)
        val emptyNumberedOff = ComposeRichText.applyFormat(emptyNumbered, ComposeFormatAction.NUMBERED_LIST)
        assertEquals("", emptyNumberedOff.text)
        assertEquals(TextRange(0), emptyNumberedOff.selection)

        // Cursor at prefix start on second line clamps to lineStart when removing list prefix
        val secondLineBullet = TextFieldValue("Header\n- item", TextRange(7))
        val removedSecondBullet = ComposeRichText.applyFormat(secondLineBullet, ComposeFormatAction.BULLET_LIST)
        assertEquals("Header\nitem", removedSecondBullet.text)
        assertEquals(TextRange(7), removedSecondBullet.selection)

        val secondLineNumbered = TextFieldValue("Header\n1. item", TextRange(8))
        val removedSecondNumbered = ComposeRichText.applyFormat(secondLineNumbered, ComposeFormatAction.NUMBERED_LIST)
        assertEquals("Header\nitem", removedSecondNumbered.text)
        assertEquals(TextRange(7), removedSecondNumbered.selection)

        // Single-line selection expands to lineStart and clamps end
        val singleSelected = TextFieldValue("Header\nitem", TextRange(7, 11))
        val singleBulleted = ComposeRichText.applyFormat(singleSelected, ComposeFormatAction.BULLET_LIST)
        assertEquals("Header\n- item", singleBulleted.text)
        assertEquals(TextRange(7, 13), singleBulleted.selection)

        // Multiline mixed list switching between bullet and numbered preserves selection bounds
        val mixed = TextFieldValue("- Alpha\nBeta\n3. Gamma", TextRange(2, 18))
        val allBulleted = ComposeRichText.applyFormat(mixed, ComposeFormatAction.BULLET_LIST)
        assertEquals("- Alpha\n- Beta\n- Gamma", allBulleted.text)
        assertEquals(TextRange(0, 19), allBulleted.selection)

        val allNumbered = ComposeRichText.applyFormat(allBulleted, ComposeFormatAction.NUMBERED_LIST)
        assertEquals("1. Alpha\n2. Beta\n3. Gamma", allNumbered.text)
        assertEquals(TextRange(0, 22), allNumbered.selection)

        val clearedNumbered = ComposeRichText.applyFormat(allNumbered, ComposeFormatAction.NUMBERED_LIST)
        assertEquals("Alpha\nBeta\nGamma", clearedNumbered.text)
        assertEquals(TextRange(0, 13), clearedNumbered.selection)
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

    @Test
    fun activeFormats_lineScopedMatchesFullDocumentAcrossAllLineBoundariesAndConstructs() {
        val doc =
            listOf(
                "Plain prose with sentence one. And v2. 0 mid-line.",
                "1. First numbered item with **bold** and *italic*.",
                "12. Twelfth item with ***bold italic*** and ++under++ and ~~strike~~.",
                "- Bullet item with [PureMail](https://puremail.app) and {color:#1B66D8}colored{/color}.",
                "Empty markers: **** and ** and ****** and ++++ and ~~~~ and {color:#CC3333}{/color}",
                "Trailing plain line with 1.2 and 1. without space.",
            ).joinToString("\n")

        // Verify exact parity against legacy full-document scan at every single cursor position,
        // including cursor == 0, every lineStart, every lineEnd, and cursor == doc.length.
        for (cursor in 0..doc.length) {
            val expected = legacyActiveFormats(doc, cursor)
            val actual = ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(cursor)))
            assertEquals("Mismatch at cursor=$cursor", expected, actual)
        }

        // Explicitly assert key line boundaries and empty markers
        assertEquals(ActiveFormatState(), ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(0))))
        assertEquals(ActiveFormatState(), ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(doc.length))))

        val line2Start = doc.indexOf("1. First")
        assertTrue(ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(line2Start))).isNumberedList)
        val line3Start = doc.indexOf("12. Twelfth")
        assertTrue(ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(line3Start))).isNumberedList)
        val line4Start = doc.indexOf("- Bullet")
        assertTrue(ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(line4Start))).isBulletList)

        val emptyBoldCursor = doc.indexOf("****") + 2
        val emptyBoldState = ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(emptyBoldCursor)))
        assertTrue(emptyBoldState.isBold)
        assertFalse(emptyBoldState.isItalic)

        val emptyItalicCursor = doc.indexOf(" and ** ") + 6
        val emptyItalicState = ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(emptyItalicCursor)))
        assertFalse(emptyItalicState.isBold)
        assertTrue(emptyItalicState.isItalic)

        val emptyColorCursor = doc.indexOf("{color:#CC3333}{/color}") + "{color:#CC3333}".length
        assertEquals(
            ComposeTextColor.CORAL,
            ComposeRichText.activeFormats(TextFieldValue(doc, TextRange(emptyColorCursor))).textColor,
        )
    }

    @Test
    fun outputTransformation_plainProseWithDotSpaceHitsFastPathWithEmptyEditsAndSpans() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
            )
        val plainProse =
            listOf(
                "Hello team. Here is the weekly update for v2. 0 release.",
                "Dr. Smith reviewed section 1.2 and noted 1.without-space.",
                " 1. Indented number is not a line-start numbered list.",
                "Everything looks good. Let me know if you have questions.",
            ).joinToString("\n")

        val plan = transformation.computeTransformPlan(plainProse)
        assertTrue("Expected no edits for plain prose with '. '", plan.edits.isEmpty())
        assertTrue("Expected no spans for plain prose with '. '", plan.spans.isEmpty())

        val output = transformation.computeOutput(plainProse)
        assertEquals(plainProse, output.text)
        assertTrue(output.edits.isEmpty())
        assertTrue(output.spans.isEmpty())

        val buffer = TextFieldState(plainProse).toTextFieldBuffer()
        with(transformation) {
            buffer.transformOutput()
        }
        assertEquals(plainProse, buffer.toString())
    }

    @Test
    fun outputTransformation_transformOutputMatchesComputeOutputAndNoHiddenDelimiterDrafts() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
                isDarkTheme = false,
            )

        val samples =
            listOf(
                // Full formatted multi-line draft with all constructs
                listOf(
                    "Intro with **bold**, *italic*, ***both***, ++under++, ~~strike~~.",
                    "1. First item with v2. 0 and {color:#1B66D8}blue{/color}",
                    "12. Twelfth item with [PureMail](https://puremail.app)",
                    "- Bullet with empty **** and ** and unmatched *",
                ).joinToString("\n"),
                // Links only (no hidden delimiters)
                "Check [PureMail](https://puremail.app) and [Docs](https://puremail.app/docs).",
                // Numbered prefixes only (no hidden delimiters)
                "1. Alpha\n12. Beta\nPlain line with v2. 0.",
                // Bullets only (no hidden delimiters)
                "- First bullet\n- Second bullet",
                // Empty markers / unmatched asterisks only (no hidden delimiters)
                "Empty **** and ** and 2 * 3 = 6",
            )

        for (raw in samples) {
            val plan = transformation.computeTransformPlan(raw)
            val output = transformation.computeOutput(raw)
            assertEquals(plan.edits, output.edits)
            assertEquals(plan.spans, output.spans)

            val buffer = TextFieldState(raw).toTextFieldBuffer()
            with(transformation) {
                buffer.transformOutput()
            }
            assertEquals(output.text, buffer.toString())
            output.spans.forEach { span ->
                assertTrue("Span start out of bounds: $span", span.start in 0..output.text.length)
                assertTrue("Span end out of bounds: $span", span.end in 0..output.text.length)
                assertTrue("Span start >= end: $span", span.start < span.end)
            }
        }
    }

    @Test
    fun benchmark_activeFormatsAndTransformOutput_10kbAnd50kbPlainAndFormatted() {
        val transformation =
            ComposeMarkdownOutputTransformation(
                linkColor = Color.Blue,
                markerColor = Color.Gray,
                isDarkTheme = false,
            )

        val plain10k = buildDraft(targetBytes = 10_240, formatted = false)
        val plain50k = buildDraft(targetBytes = 51_200, formatted = false)
        val formatted10k = buildDraft(targetBytes = 10_240, formatted = true)
        val formatted50k = buildDraft(targetBytes = 51_200, formatted = true)

        // Verify parity before timing
        val midPlain10k = plain10k.length / 2
        assertEquals(
            legacyActiveFormats(plain10k, midPlain10k),
            ComposeRichText.activeFormats(TextFieldValue(plain10k, TextRange(midPlain10k))),
        )
        val midFormatted10k = formatted10k.length / 2
        assertEquals(
            legacyActiveFormats(formatted10k, midFormatted10k),
            ComposeRichText.activeFormats(TextFieldValue(formatted10k, TextRange(midFormatted10k))),
        )

        data class BenchmarkCase(
            val label: String,
            val text: String,
            val activeIterations: Int,
            val transformIterations: Int,
        )

        val cases =
            listOf(
                BenchmarkCase("10KB plain", plain10k, activeIterations = 200, transformIterations = 200),
                BenchmarkCase("50KB plain", plain50k, activeIterations = 80, transformIterations = 80),
                BenchmarkCase("10KB formatted", formatted10k, activeIterations = 200, transformIterations = 80),
                BenchmarkCase("50KB formatted", formatted50k, activeIterations = 80, transformIterations = 30),
            )

        // Warm up JIT
        repeat(20) {
            val tfv = TextFieldValue(plain10k, TextRange(plain10k.length / 2))
            legacyActiveFormats(plain10k, plain10k.length / 2)
            ComposeRichText.activeFormats(tfv)
            legacyComputeOutput(plain10k, transformation)
            transformation.computeTransformPlan(plain10k)
            legacyComputeOutput(formatted10k, transformation)
            transformation.computeTransformPlan(formatted10k)
        }

        val summary = StringBuilder("\n=== ComposeRichText Microbenchmark (baseline vs optimized) ===\n")
        for (c in cases) {
            val cursor = c.text.length / 2
            val tfv = TextFieldValue(c.text, TextRange(cursor))

            val legacyActiveNs =
                measureMedianNs(rounds = 5) {
                    var sink = 0
                    repeat(c.activeIterations) {
                        if (legacyActiveFormats(c.text, cursor).isBold) sink++
                    }
                    sink
                }
            val fastActiveNs =
                measureMedianNs(rounds = 5) {
                    var sink = 0
                    repeat(c.activeIterations) {
                        if (ComposeRichText.activeFormats(tfv).isBold) sink++
                    }
                    sink
                }

            val legacyTransformNs =
                measureMedianNs(rounds = 5) {
                    var sink = 0
                    repeat(c.transformIterations) {
                        sink += legacyComputeOutput(c.text, transformation).spans.size
                    }
                    sink
                }
            val fastTransformNs =
                measureMedianNs(rounds = 5) {
                    var sink = 0
                    repeat(c.transformIterations) {
                        sink += transformation.computeTransformPlan(c.text).spans.size
                    }
                    sink
                }

            val activeSpeedup = legacyActiveNs.toDouble() / fastActiveNs.coerceAtLeast(1L).toDouble()
            val transformSpeedup = legacyTransformNs.toDouble() / fastTransformNs.coerceAtLeast(1L).toDouble()
            summary.append(
                String.format(
                    java.util.Locale.US,
                    "%-15s | activeFormats: baseline=%7.2f us/op, optimized=%7.2f us/op (%.1fx) | transformPlan: baseline=%7.2f us/op, optimized=%7.2f us/op (%.1fx)\n",
                    c.label,
                    legacyActiveNs / 1000.0 / c.activeIterations,
                    fastActiveNs / 1000.0 / c.activeIterations,
                    activeSpeedup,
                    legacyTransformNs / 1000.0 / c.transformIterations,
                    fastTransformNs / 1000.0 / c.transformIterations,
                    transformSpeedup,
                ),
            )

            assertTrue(
                "Expected optimized activeFormats to be faster than baseline on ${c.label} " +
                    "(baseline=${legacyActiveNs}ns, optimized=${fastActiveNs}ns)",
                fastActiveNs < legacyActiveNs,
            )
            if (c.label.contains("plain")) {
                assertTrue(
                    "Expected optimized transformPlan to be faster than baseline on ${c.label} " +
                        "(baseline=${legacyTransformNs}ns, optimized=${fastTransformNs}ns)",
                    fastTransformNs < legacyTransformNs,
                )
            }
        }
        println(summary.toString())
    }

    private fun measureMedianNs(
        rounds: Int,
        block: () -> Int,
    ): Long {
        val samples = LongArray(rounds)
        var blackhole = 0
        for (i in 0 until rounds) {
            val start = System.nanoTime()
            blackhole = blackhole xor block()
            samples[i] = System.nanoTime() - start
        }
        if (blackhole == Int.MIN_VALUE) println(blackhole)
        samples.sort()
        return samples[rounds / 2]
    }

    private fun buildDraft(
        targetBytes: Int,
        formatted: Boolean,
    ): String {
        val sb = StringBuilder(targetBytes + 256)
        var line = 0
        while (sb.length < targetBytes) {
            if (formatted && line % 5 == 0) {
                sb.append("1. Review **release notes** and *timeline* for [PureMail](https://puremail.app).\n")
            } else if (formatted && line % 5 == 2) {
                sb.append("- Follow up on ++priority items++ and {color:#1B66D8}owner sign-off{/color}.\n")
            } else {
                sb.append("Thanks for the update. Everything for v2. 0 looks solid on our side.\n")
            }
            line++
        }
        return sb.toString()
    }

    private fun legacyActiveFormats(
        text: String,
        cursorPos: Int,
    ): ActiveFormatState {
        val cursor = cursorPos.coerceIn(0, text.length)
        val lineStart =
            text
                .lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
                .let { if (it < 0 || cursor == 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val currentLine = text.substring(lineStart, lineEnd)
        val isBullet = currentLine.startsWith("- ")
        val isNumbered = ComposeRichText.NUMBERED_LINE_PREFIX_REGEX.containsMatchIn(currentLine)

        fun countLeading(ch: Char): Int {
            var count = 0
            var i = cursor - 1
            while (i >= 0 && text[i] == ch) {
                count++
                i--
            }
            return count
        }

        fun countTrailing(ch: Char): Int {
            var count = 0
            var i = cursor
            while (i < text.length && text[i] == ch) {
                count++
                i++
            }
            return count
        }

        val isBoldItalic =
            (countLeading('*') >= 3 && countTrailing('*') >= 3) ||
                ComposeRichText.BOLD_ITALIC_REGEX.findAll(text).any { m ->
                    cursor >= m.range.first + 3 && cursor <= m.range.last + 1 - 3
                }
        val isBold =
            isBoldItalic ||
                (countLeading('*') >= 2 && countTrailing('*') >= 2) ||
                ComposeRichText.BOLD_REGEX.findAll(text).any { m ->
                    cursor >= m.range.first + 2 && cursor <= m.range.last + 1 - 2
                }
        val isItalic =
            isBoldItalic ||
                (countLeading('*') % 2 == 1 && countTrailing('*') % 2 == 1) ||
                ComposeRichText.ITALIC_REGEX.findAll(text).any { m ->
                    cursor >= m.range.first + 1 && cursor <= m.range.last
                }
        val isUnderline =
            (countLeading('+') >= 2 && countTrailing('+') >= 2) ||
                ComposeRichText.UNDERLINE_REGEX.findAll(text).any { m ->
                    cursor >= m.range.first + 2 && cursor <= m.range.last + 1 - 2
                }
        val isStrikethrough =
            (countLeading('~') >= 2 && countTrailing('~') >= 2) ||
                ComposeRichText.STRIKETHROUGH_REGEX.findAll(text).any { m ->
                    cursor >= m.range.first + 2 && cursor <= m.range.last + 1 - 2
                }
        val textColor =
            ComposeRichText.COLOR_REGEX
                .findAll(text)
                .firstOrNull { m ->
                    val contentGroup = m.groups[2] ?: return@firstOrNull false
                    cursor >= contentGroup.range.first && cursor <= contentGroup.range.last + 1
                }?.let { ComposeTextColor.fromHex(it.groupValues[1]) } ?: ComposeTextColor.DEFAULT

        return ActiveFormatState(
            isBold = isBold,
            isItalic = isItalic,
            isUnderline = isUnderline,
            isStrikethrough = isStrikethrough,
            isBulletList = isBullet,
            isNumberedList = isNumbered,
            textColor = textColor,
        )
    }

    private fun legacyComputeOutput(
        raw: String,
        transformation: ComposeMarkdownOutputTransformation,
    ): ComposeMarkdownOutput {
        if (raw.isEmpty()) {
            return ComposeMarkdownOutput(raw, emptyList(), emptyList())
        }
        val hasAsterisk = raw.indexOf('*') >= 0
        val hasPlus = raw.indexOf('+') >= 0
        val hasTilde = raw.indexOf('~') >= 0
        val hasBrace = raw.indexOf('{') >= 0
        val hasBracket = raw.indexOf('[') >= 0
        val hasBullet = raw.startsWith("- ") || raw.indexOf("\n- ") >= 0
        val hasDotSpace = raw.indexOf(". ") >= 0
        if (!hasAsterisk && !hasPlus && !hasTilde && !hasBrace && !hasBracket && !hasBullet && !hasDotSpace) {
            return ComposeMarkdownOutput(raw, emptyList(), emptyList())
        }
        // Simulate legacy per-line substring + BooleanArray + IntArray + StringBuilder overhead
        val hidden = BooleanArray(raw.length)
        if (hasDotSpace) {
            var linePos = 0
            while (linePos < raw.length) {
                val nextNl = raw.indexOf('\n', linePos)
                val lineEnd = if (nextNl < 0) raw.length else nextNl
                val lineSlice = raw.substring(linePos, lineEnd)
                ComposeRichText.NUMBERED_LINE_PREFIX_REGEX.find(lineSlice)
                if (nextNl < 0) break
                linePos = nextNl + 1
            }
        }
        val origToTrans = IntArray(raw.length + 1)
        val out = StringBuilder(raw.length)
        var tIdx = 0
        for (i in raw.indices) {
            origToTrans[i] = tIdx
            if (!hidden[i]) {
                out.append(raw[i])
                tIdx++
            }
        }
        origToTrans[raw.length] = tIdx
        val base = transformation.computeOutput(raw)
        return ComposeMarkdownOutput(out.toString(), base.edits, base.spans)
    }
}
