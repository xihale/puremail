package top.xihale.puremail.feature.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun link_wrapsSelectedLabelOrUrlCleanly() {
        val labelSelected = TextFieldValue("Visit PureMail now", TextRange(6, 14))
        val linked = ComposeRichText.applyFormat(labelSelected, ComposeFormatAction.LINK)
        assertEquals("Visit [PureMail](https://) now", linked.text)
        assertEquals("https://", linked.text.substring(linked.selection.min, linked.selection.max))

        val urlSelected = TextFieldValue("https://puremail.app", TextRange(0, 20))
        val urlLinked = ComposeRichText.applyFormat(urlSelected, ComposeFormatAction.LINK)
        assertEquals("[](https://puremail.app)", urlLinked.text)
        assertEquals(TextRange(1), urlLinked.selection)
    }

    @Test
    fun visualTransformation_hidesDelimitersStylesBoldItalicAndMapsAllOffsetsSafely() {
        val transformation = ComposeMarkdownVisualTransformation(
            linkColor = Color.Blue,
            markerColor = Color.Gray,
        )
        val raw = "Hi **bold** and *italic*!"
        val result = transformation.filter(AnnotatedString(raw))

        assertEquals("Hi bold and italic!", result.text.text)
        assertTrue(result.text.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 3 && it.end == 7 })
        assertTrue(result.text.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 12 && it.end == 18 })

        for (i in 0..raw.length) {
            val t = result.offsetMapping.originalToTransformed(i)
            assertTrue("origToTrans($i)=$t out of bounds", t in 0..result.text.length)
        }
        for (j in 0..result.text.length) {
            val o = result.offsetMapping.transformedToOriginal(j)
            assertTrue("transToOrig($j)=$o out of bounds", o in 0..raw.length)
        }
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
        val transformation = ComposeMarkdownVisualTransformation(
            linkColor = Color.Blue,
            markerColor = Color.Gray,
        )
        val raw = "*中文斜体* 和 ***粗斜体***\n- 第一条"
        val result = transformation.filter(AnnotatedString(raw))

        assertEquals("中文斜体 和 粗斜体\n• 第一条", result.text.text)
        assertTrue(
            result.text.spanStyles.any {
                it.item.fontStyle == FontStyle.Italic &&
                    it.item.textGeometricTransform?.skewX == ComposeRichText.CJK_ITALIC_SKEW_X &&
                    it.start == 0 && it.end == 4
            },
        )
        assertTrue(
            result.text.spanStyles.any {
                it.item.fontWeight == FontWeight.Bold &&
                    it.item.fontStyle == FontStyle.Italic &&
                    it.item.textGeometricTransform?.skewX == ComposeRichText.CJK_ITALIC_SKEW_X &&
                    it.start == 7 && it.end == 10
            },
        )
        for (i in 0..raw.length) {
            val t = result.offsetMapping.originalToTransformed(i)
            assertTrue("origToTrans($i)=$t out of bounds", t in 0..result.text.length)
        }
        for (j in 0..result.text.length) {
            val o = result.offsetMapping.transformedToOriginal(j)
            assertTrue("transToOrig($j)=$o out of bounds", o in 0..raw.length)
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

        val linked = ComposeRichText.insertLinkWithDetails(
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
}
