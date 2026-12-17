package top.xihale.puremail.feature.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextGeometricTransform

enum class ComposeFormatAction {
    BOLD,
    ITALIC,
    BULLET_LIST,
    LINK,
}

data class ActiveFormatState(
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isBulletList: Boolean = false,
)

/**
 * Pure Kotlin rich-text formatter, WYSIWYG [VisualTransformation] (with CJK-compatible synthetic
 * italic slant via [TextGeometricTransform]), and HTML/plain-text serializer for Compose.
 */
object ComposeRichText {

    internal const val CJK_ITALIC_SKEW_X = -0.22f

    private val BOLD_ITALIC_REGEX = Regex("""\*\*\*([^\n*]+?)\*\*\*""")
    private val BOLD_REGEX = Regex("""(?<!\*)\*\*([^\n*]+?)\*\*(?!\*)""")
    private val ITALIC_REGEX = Regex("""(?<!\*)\*([^\n*]+?)\*(?!\*)""")
    private val LINK_REGEX = Regex("""\[([^\]]+)\]\((https?://[^\s)]+)\)""")

    fun activeFormats(value: TextFieldValue): ActiveFormatState {
        val text = value.text
        val cursor = value.selection.min.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
            .let { if (it < 0 || cursor == 0) 0 else it + 1 }
        val isBullet = text.startsWith("- ", startIndex = lineStart)

        val isBoldItalic = isInsideBoldItalic(text, cursor)
        val isBold = isBoldItalic || isInsideBold(text, cursor)
        val isItalic = isBoldItalic || isInsideSingleAsterisk(text, cursor)
        return ActiveFormatState(
            isBold = isBold,
            isItalic = isItalic,
            isBulletList = isBullet,
        )
    }

    fun applyFormat(value: TextFieldValue, action: ComposeFormatAction): TextFieldValue = when (action) {
        ComposeFormatAction.BOLD -> toggleInlineDelimiter(value, "**")
        ComposeFormatAction.ITALIC -> toggleInlineDelimiter(value, "*")
        ComposeFormatAction.BULLET_LIST -> toggleBulletList(value)
        ComposeFormatAction.LINK -> insertLink(value)
    }

    fun insertLinkWithDetails(
        value: TextFieldValue,
        label: String,
        url: String,
    ): TextFieldValue {
        val cleanUrl = url.trim().let { raw ->
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                raw
            } else {
                "https://$raw"
            }
        }
        val cleanLabel = label.trim().ifBlank { cleanUrl }
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)
        val inserted = "[$cleanLabel]($cleanUrl)"
        val updated = text.replaceRange(start, end, inserted)
        return TextFieldValue(updated, TextRange(start + inserted.length))
    }

    fun hasRichFormatting(text: String): Boolean {
        if (BOLD_ITALIC_REGEX.containsMatchIn(text)) return true
        if (BOLD_REGEX.containsMatchIn(text)) return true
        if (ITALIC_REGEX.containsMatchIn(text)) return true
        if (LINK_REGEX.containsMatchIn(text)) return true
        return text.lineSequence().any { it.startsWith("- ") }
    }

    /**
     * Converts the markdown-backed compose body into clean plain text (stripping `*`/`**`/`***`
     * markers and expanding `[label](url)` to `label (url)`).
     */
    fun toPlainText(markdown: String): String {
        var out = LINK_REGEX.replace(markdown) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            if (label == url) url else "$label ($url)"
        }
        out = BOLD_ITALIC_REGEX.replace(out) { it.groupValues[1] }
        out = BOLD_REGEX.replace(out) { it.groupValues[1] }
        out = ITALIC_REGEX.replace(out) { it.groupValues[1] }
        return out
    }

    /**
     * Converts the markdown-backed compose body into clean, HTML-escaped email HTML
     * (`<p>`, `<strong>`, `<em>`, `<ul><li>`, `<a href>`).
     */
    fun toHtml(
        bodyMarkdown: String,
        signature: String = "",
        includeSentFromFooter: Boolean = false,
        quotedText: String? = null,
    ): String {
        val sb = StringBuilder()
        sb.append("<div style=\"font-family:-apple-system,Roboto,sans-serif;font-size:15px;line-height:1.6;\">")

        val lines = bodyMarkdown.trimEnd().split('\n')
        var inList = false
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                sb.append("<p style=\"margin:0 0 10px 0;\">")
                sb.append(paragraphLines.joinToString("<br/>") { formatInlineHtml(it) })
                sb.append("</p>")
                paragraphLines.clear()
            }
        }

        fun closeListIfOpen() {
            if (inList) {
                sb.append("</ul>")
                inList = false
            }
        }

        for (line in lines) {
            when {
                line.startsWith("- ") -> {
                    flushParagraph()
                    if (!inList) {
                        sb.append("<ul style=\"margin:0 0 10px 0;padding-left:20px;\">")
                        inList = true
                    }
                    sb.append("<li>")
                    sb.append(formatInlineHtml(line.removePrefix("- ")))
                    sb.append("</li>")
                }
                line.isBlank() -> {
                    closeListIfOpen()
                    flushParagraph()
                }
                else -> {
                    closeListIfOpen()
                    paragraphLines.add(line)
                }
            }
        }
        closeListIfOpen()
        flushParagraph()

        if (signature.isNotBlank()) {
            sb.append("<p style=\"margin:14px 0 0 0;color:#667085;\">-- <br/>")
            sb.append(escapeHtml(signature.trim()).replace("\n", "<br/>"))
            sb.append("</p>")
        }
        if (includeSentFromFooter) {
            sb.append("<p style=\"margin:10px 0 0 0;color:#667085;font-size:13px;\">Sent from PureMail</p>")
        }
        if (!quotedText.isNullOrBlank()) {
            sb.append("<blockquote style=\"margin:14px 0 0 0;padding-left:12px;border-left:2px solid #cbd5e1;color:#667085;\">")
            sb.append(escapeHtml(quotedText).replace("\n", "<br/>"))
            sb.append("</blockquote>")
        }

        sb.append("</div>")
        return sb.toString()
    }

    private fun formatInlineHtml(line: String): String {
        val escaped = escapeHtml(line)
        var out = LINK_REGEX.replace(escaped) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            """<a href="$url">$label</a>"""
        }
        out = BOLD_ITALIC_REGEX.replace(out) { m -> "<strong><em>${m.groupValues[1]}</em></strong>" }
        out = BOLD_REGEX.replace(out) { m -> "<strong>${m.groupValues[1]}</strong>" }
        out = ITALIC_REGEX.replace(out) { m -> "<em>${m.groupValues[1]}</em>" }
        return out
    }

    private fun escapeHtml(raw: String): String = buildString(raw.length + 16) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun toggleInlineDelimiter(value: TextFieldValue, delim: String): TextFieldValue {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)
        val dLen = delim.length

        if (start == end) {
            val beforeOk = start >= dLen && text.substring(start - dLen, start) == delim
            val afterOk = start + dLen <= text.length && text.substring(start, start + dLen) == delim
            val isExactEmptyPair = if (delim == "*") {
                // Distinguish empty *|* (or ***|***) from empty **|**
                beforeOk && afterOk && countLeadingStars(text, start) % 2 == 1 && countTrailingStars(text, start) % 2 == 1
            } else {
                beforeOk && afterOk && countLeadingStars(text, start) >= 2 && countTrailingStars(text, start) >= 2
            }
            if (isExactEmptyPair) {
                val updated = text.removeRange(start - dLen, start + dLen)
                return TextFieldValue(updated, TextRange(start - dLen))
            }
            val updated = buildString(text.length + dLen * 2) {
                append(text, 0, start)
                append(delim)
                append(delim)
                append(text, start, text.length)
            }
            return TextFieldValue(updated, TextRange(start + dLen))
        }

        val selected = text.substring(start, end)
        val leadingStars = countLeadingStars(text, start)
        val trailingStars = countTrailingStars(text, end)
        val hasOuter = if (delim == "*") {
            leadingStars % 2 == 1 && trailingStars % 2 == 1
        } else {
            leadingStars >= 2 && trailingStars >= 2
        }
        if (hasOuter) {
            val updated = buildString(text.length - dLen * 2) {
                append(text, 0, start - dLen)
                append(selected)
                append(text, end + dLen, text.length)
            }
            return TextFieldValue(updated, TextRange(start - dLen, end - dLen))
        }

        if (selected.length >= dLen * 2 && selected.startsWith(delim) && selected.endsWith(delim)) {
            val inner = selected.substring(dLen, selected.length - dLen)
            val updated = buildString(text.length - dLen * 2) {
                append(text, 0, start)
                append(inner)
                append(text, end, text.length)
            }
            return TextFieldValue(updated, TextRange(start, start + inner.length))
        }

        val updated = buildString(text.length + dLen * 2) {
            append(text, 0, start)
            append(delim)
            append(selected)
            append(delim)
            append(text, end, text.length)
        }
        return TextFieldValue(updated, TextRange(start + dLen, end + dLen))
    }

    private fun toggleBulletList(value: TextFieldValue): TextFieldValue {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)

        val lineStart = text.lastIndexOf('\n', (start - 1).coerceAtLeast(0))
            .let { if (it < 0 || start == 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }

        val block = text.substring(lineStart, lineEnd)
        val lines = block.split('\n')
        val allBulleted = lines.all { it.startsWith("- ") }

        val newLines = if (allBulleted) {
            lines.map { it.removePrefix("- ") }
        } else {
            lines.map { if (it.startsWith("- ")) it else "- $it" }
        }
        val replacedBlock = newLines.joinToString("\n")
        val updated = buildString(text.length - block.length + replacedBlock.length) {
            append(text, 0, lineStart)
            append(replacedBlock)
            append(text, lineEnd, text.length)
        }
        val delta = replacedBlock.length - block.length
        val newCursor = if (start == end) {
            (start + delta).coerceIn(lineStart, updated.length)
        } else {
            (end + delta).coerceIn(lineStart, updated.length)
        }
        val newStart = if (start == end) newCursor else lineStart
        return TextFieldValue(updated, TextRange(newStart, newCursor))
    }

    private fun insertLink(value: TextFieldValue): TextFieldValue {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)
        val selected = text.substring(start, end)

        return if (selected.startsWith("http://") || selected.startsWith("https://")) {
            val inserted = "[]($selected)"
            val updated = text.replaceRange(start, end, inserted)
            TextFieldValue(updated, TextRange(start + 1))
        } else if (selected.isNotEmpty()) {
            val urlPlaceholder = "https://"
            val inserted = "[$selected]($urlPlaceholder)"
            val updated = text.replaceRange(start, end, inserted)
            val urlStart = start + selected.length + 3
            TextFieldValue(updated, TextRange(urlStart, urlStart + urlPlaceholder.length))
        } else {
            val labelPlaceholder = "link"
            val urlPlaceholder = "https://"
            val inserted = "[$labelPlaceholder]($urlPlaceholder)"
            val updated = text.replaceRange(start, end, inserted)
            TextFieldValue(updated, TextRange(start + 1, start + 1 + labelPlaceholder.length))
        }
    }

    private fun countLeadingStars(text: String, pos: Int): Int {
        var count = 0
        var i = pos - 1
        while (i >= 0 && text[i] == '*') {
            count++
            i--
        }
        return count
    }

    private fun countTrailingStars(text: String, pos: Int): Int {
        var count = 0
        var i = pos
        while (i < text.length && text[i] == '*') {
            count++
            i++
        }
        return count
    }

    private fun isInsideBoldItalic(text: String, cursor: Int): Boolean {
        if (countLeadingStars(text, cursor) >= 3 && countTrailingStars(text, cursor) >= 3) {
            return true
        }
        return BOLD_ITALIC_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 3 && cursor <= match.range.last + 1 - 3
        }
    }

    private fun isInsideBold(text: String, cursor: Int): Boolean {
        if (countLeadingStars(text, cursor) >= 2 && countTrailingStars(text, cursor) >= 2) {
            return true
        }
        return BOLD_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 2 && cursor <= match.range.last + 1 - 2
        }
    }

    private fun isInsideSingleAsterisk(text: String, cursor: Int): Boolean {
        if (countLeadingStars(text, cursor) % 2 == 1 && countTrailingStars(text, cursor) % 2 == 1) {
            return true
        }
        return ITALIC_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 1 && cursor <= match.range.last
        }
    }
}

/**
 * WYSIWYG [VisualTransformation] that:
 * - Hides matched `***bold+italic***`, `**bold**`, and `*italic*` delimiters
 * - Applies **bold** (`FontWeight.Bold`) and CJK-compatible *italic*
 *   (`FontStyle.Italic` + `TextGeometricTransform(skewX = -0.22f)`) so both Chinese and Latin slant visibly
 * - Renders `- ` at line start as a clean colored bullet `• ` (1:1 offset mapping)
 * - Highlights `[label](url)` with primary underlined label and muted URL syntax
 */
class ComposeMarkdownVisualTransformation(
    private val linkColor: Color,
    private val markerColor: Color,
) : VisualTransformation {

    private val italicStyle = SpanStyle(
        fontStyle = FontStyle.Italic,
        textGeometricTransform = TextGeometricTransform(skewX = ComposeRichText.CJK_ITALIC_SKEW_X),
    )

    private val boldItalicStyle = SpanStyle(
        fontWeight = FontWeight.Bold,
        fontStyle = FontStyle.Italic,
        textGeometricTransform = TextGeometricTransform(skewX = ComposeRichText.CJK_ITALIC_SKEW_X),
    )

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val boldItalicMatches = Regex("""\*\*\*([^\n*]+?)\*\*\*""").findAll(raw).toList()
        val boldMatches = Regex("""(?<!\*)\*\*([^\n*]+?)\*\*(?!\*)""").findAll(raw).toList()
        val italicMatches = Regex("""(?<!\*)\*([^\n*]+?)\*(?!\*)""").findAll(raw).toList()
        val linkMatches = Regex("""\[([^\]]+)\]\((https?://[^\s)]+)\)""").findAll(raw).toList()

        val hidden = BooleanArray(raw.length)
        val spans = mutableListOf<Triple<Int, Int, SpanStyle>>()

        for (m in boldItalicMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            hidden[s] = true; hidden[s + 1] = true; hidden[s + 2] = true
            hidden[e - 3] = true; hidden[e - 2] = true; hidden[e - 1] = true
            spans.add(Triple(s + 3, e - 3, boldItalicStyle))
        }
        for (m in boldMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            if (!hidden[s] && !hidden[e - 1]) {
                hidden[s] = true; hidden[s + 1] = true
                hidden[e - 2] = true; hidden[e - 1] = true
                spans.add(Triple(s + 2, e - 2, SpanStyle(fontWeight = FontWeight.Bold)))
            }
        }
        for (m in italicMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            if (!hidden[s] && !hidden[e - 1]) {
                hidden[s] = true
                hidden[e - 1] = true
                spans.add(Triple(s + 1, e - 1, italicStyle))
            }
        }
        for (m in linkMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            val labelGroup = m.groups[1]
            if (labelGroup != null) {
                val ls = labelGroup.range.first
                val le = labelGroup.range.last + 1
                spans.add(Triple(s, ls, SpanStyle(color = markerColor)))
                spans.add(
                    Triple(
                        ls,
                        le,
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ),
                )
                spans.add(Triple(le, e, SpanStyle(color = markerColor)))
            }
        }

        // Detect `- ` bullets at line starts (1:1 replacement with `• `)
        val bulletIndices = mutableSetOf<Int>()
        var linePos = 0
        while (linePos < raw.length) {
            if (raw.startsWith("- ", startIndex = linePos)) {
                bulletIndices.add(linePos)
                spans.add(Triple(linePos, linePos + 1, SpanStyle(color = linkColor, fontWeight = FontWeight.Bold)))
            }
            val nextNl = raw.indexOf('\n', linePos)
            if (nextNl < 0) break
            linePos = nextNl + 1
        }

        // Build transformed string + exact bidirectional offset maps
        val origToTrans = IntArray(raw.length + 1)
        val transToOrigList = ArrayList<Int>(raw.length + 1)
        val out = StringBuilder(raw.length)
        var tIdx = 0
        for (i in raw.indices) {
            origToTrans[i] = tIdx
            if (!hidden[i]) {
                transToOrigList.add(i)
                out.append(if (i in bulletIndices) '•' else raw[i])
                tIdx++
            }
        }
        origToTrans[raw.length] = tIdx
        transToOrigList.add(raw.length)

        val builder = AnnotatedString.Builder(out.toString())
        for ((origStart, origEnd, style) in spans) {
            val ts = origToTrans[origStart.coerceIn(0, raw.length)]
            val te = origToTrans[origEnd.coerceIn(0, raw.length)]
            if (ts < te) {
                builder.addStyle(style, ts, te)
            }
        }

        // Dim any remaining unmatched `*` markers so empty `**` / `*` pairs stay unobtrusive
        var idx = 0
        while (idx < raw.length) {
            if (!hidden[idx] && raw[idx] == '*') {
                val ts = origToTrans[idx]
                if (ts < tIdx) {
                    builder.addStyle(SpanStyle(color = markerColor), ts, ts + 1)
                }
            }
            idx++
        }

        val transToOrig = transToOrigList.toIntArray()
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                origToTrans[offset.coerceIn(0, raw.length)]

            override fun transformedToOriginal(offset: Int): Int =
                transToOrig[offset.coerceIn(0, transToOrig.lastIndex)]
        }

        return TransformedText(builder.toAnnotatedString(), mapping)
    }
}
