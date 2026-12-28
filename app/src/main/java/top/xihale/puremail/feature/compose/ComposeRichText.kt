package top.xihale.puremail.feature.compose

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextGeometricTransform
import top.xihale.puremail.data.SignaturePlacement

enum class ComposeFormatAction {
    BOLD,
    ITALIC,
    BULLET_LIST,
}

data class ActiveFormatState(
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isBulletList: Boolean = false,
)

data class ParsedDraftHtml(
    val bodyMarkdown: String,
    val signature: String = "",
    val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    val includeSentFromFooter: Boolean = false,
    val quotedText: String? = null,
)

/**
 * Pure Kotlin rich-text formatter, WYSIWYG [OutputTransformation] (with CJK-compatible synthetic
 * italic slant via [TextGeometricTransform]), and HTML/plain-text serializer for Compose.
 */
object ComposeRichText {
    internal const val CJK_ITALIC_SKEW_X = -0.22f

    internal val BOLD_ITALIC_REGEX = Regex("""\*\*\*([^\n*]+?)\*\*\*""")
    internal val BOLD_REGEX = Regex("""(?<!\*)\*\*([^\n*]+?)\*\*(?!\*)""")
    internal val ITALIC_REGEX = Regex("""(?<!\*)\*([^\n*]+?)\*(?!\*)""")
    internal val LINK_REGEX = Regex("""\[([^\]]+)\]\((https?://[^\s)]+)\)""")

    fun activeFormats(value: TextFieldValue): ActiveFormatState {
        val text = value.text
        val cursor = value.selection.min.coerceIn(0, text.length)
        val lineStart =
            text
                .lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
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

    fun applyFormat(
        value: TextFieldValue,
        action: ComposeFormatAction,
    ): TextFieldValue =
        when (action) {
            ComposeFormatAction.BOLD -> toggleInlineDelimiter(value, "**")
            ComposeFormatAction.ITALIC -> toggleInlineDelimiter(value, "*")
            ComposeFormatAction.BULLET_LIST -> toggleBulletList(value)
        }

    /**
     * Intercepts single-newline (`Enter`) edits so pressing Enter inside `**bold**` / `*italic*` /
     * `***bold+italic***` never carries a stray closing `*` onto the next line, and handles
     * `- ` bullet list auto-continue / empty-bullet exit cleanly.
     */
    fun handleBodyEdit(
        previous: TextFieldValue,
        incoming: TextFieldValue,
    ): TextFieldValue {
        if (!incoming.selection.collapsed) return incoming
        if (incoming.text.length != previous.text.length + 1) return incoming
        val insertPos = incoming.selection.min - 1
        if (insertPos < 0 || insertPos >= incoming.text.length) return incoming
        if (incoming.text[insertPos] != '\n') return incoming
        if (incoming.text.removeRange(insertPos, insertPos + 1) != previous.text) return incoming

        val prevText = previous.text
        val lineStart =
            prevText
                .lastIndexOf('\n', (insertPos - 1).coerceAtLeast(0))
                .let { if (it < 0 || insertPos == 0) 0 else it + 1 }
        val lineEnd = prevText.indexOf('\n', insertPos).let { if (it < 0) prevText.length else it }
        val isBulletLine = prevText.startsWith("- ", startIndex = lineStart)

        // Empty bullet line (`- |` + Enter) -> exit list cleanly by removing `- `
        if (isBulletLine && prevText.substring(lineStart, lineEnd) == "- " && insertPos == lineEnd) {
            val updated = prevText.removeRange(lineStart, lineEnd)
            return TextFieldValue(updated, TextRange(lineStart))
        }

        // Check if cursor sits inside an empty inline delimiter pair (`**|**`, `*|**`, `***|***`)
        val leadingStars = countLeadingStars(prevText, insertPos)
        val trailingStars = countTrailingStars(prevText, insertPos)
        if (leadingStars > 0 && trailingStars > 0) {
            val d = minOf(leadingStars, trailingStars).coerceAtMost(3)
            val withoutEmpty = prevText.removeRange(insertPos - d, insertPos + d)
            val newPos = insertPos - d
            val nextPrefix = if (isBulletLine) "- " else ""
            val updated =
                buildString(withoutEmpty.length + 1 + nextPrefix.length) {
                    append(withoutEmpty, 0, newPos)
                    append('\n')
                    append(nextPrefix)
                    append(withoutEmpty, newPos, withoutEmpty.length)
                }
            return TextFieldValue(updated, TextRange(newPos + 1 + nextPrefix.length))
        }

        // Check if cursor sits inside a matched inline span (`***...***`, `**...**`, `*...*`)
        val spanMatch = findEnclosingInlineSpan(prevText, insertPos)
        if (spanMatch != null) {
            val (range, d) = spanMatch
            val delim = "*".repeat(d)
            val contentStart = range.first + d
            val contentEnd = range.last + 1 - d
            val nextPrefix = if (isBulletLine) "- " else ""
            return when {
                insertPos >= contentEnd -> {
                    // End of span (`**hello|**` + Enter) -> keep closing `**` on line 1
                    val afterClose = range.last + 1
                    val updated =
                        buildString(prevText.length + 1 + nextPrefix.length) {
                            append(prevText, 0, afterClose)
                            append('\n')
                            append(nextPrefix)
                            append(prevText, afterClose, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(afterClose + 1 + nextPrefix.length))
                }

                insertPos <= contentStart -> {
                    // Start of span (`**|hello**` + Enter) -> newline before opening `**`
                    val beforeOpen = range.first
                    val updated =
                        buildString(prevText.length + 1 + nextPrefix.length) {
                            append(prevText, 0, beforeOpen)
                            append('\n')
                            append(nextPrefix)
                            append(prevText, beforeOpen, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(beforeOpen + 1 + nextPrefix.length + d))
                }

                else -> {
                    // Middle of span (`**hel|lo**` + Enter) -> split cleanly into `**hel**\n**lo**`
                    val updated =
                        buildString(prevText.length + 1 + d * 2 + nextPrefix.length) {
                            append(prevText, 0, insertPos)
                            append(delim)
                            append('\n')
                            append(nextPrefix)
                            append(delim)
                            append(prevText, insertPos, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(insertPos + d + 1 + nextPrefix.length + d))
                }
            }
        }

        // Non-empty bullet line (`- item|` + Enter) -> auto-continue with `- `
        if (isBulletLine) {
            val updated =
                buildString(incoming.text.length + 2) {
                    append(incoming.text, 0, insertPos + 1)
                    append("- ")
                    append(incoming.text, insertPos + 1, incoming.text.length)
                }
            return TextFieldValue(updated, TextRange(insertPos + 3))
        }

        return incoming
    }

    private fun findEnclosingInlineSpan(
        text: String,
        cursor: Int,
    ): Pair<IntRange, Int>? {
        for (m in BOLD_ITALIC_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 3)..(m.range.last + 1 - 3)) return m.range to 3
        }
        for (m in BOLD_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 2)..(m.range.last + 1 - 2)) return m.range to 2
        }
        for (m in ITALIC_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 1)..(m.range.last)) return m.range to 1
        }
        return null
    }

    fun insertLinkWithDetails(
        value: TextFieldValue,
        label: String,
        url: String,
    ): TextFieldValue {
        val cleanUrl =
            url.trim().let { raw ->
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
        var out =
            LINK_REGEX.replace(markdown) { m ->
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
     * Renders markdown subset (bold, italic, links, bullet lists) into a styled [AnnotatedString]
     * suitable for read-only previews (such as the inline signature preview in Compose), hiding
     * raw markdown syntax including link URLs.
     */
    fun toPreviewAnnotatedString(
        markdown: String,
        linkColor: Color,
    ): AnnotatedString {
        if (markdown.isEmpty()) return AnnotatedString("")
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
        val boldStyle = SpanStyle(fontWeight = FontWeight.Bold)
        val italicStyle =
            SpanStyle(
                fontStyle = FontStyle.Italic,
                textGeometricTransform = TextGeometricTransform(skewX = CJK_ITALIC_SKEW_X),
            )
        val boldItalicStyle =
            SpanStyle(
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Italic,
                textGeometricTransform = TextGeometricTransform(skewX = CJK_ITALIC_SKEW_X),
            )
        val linkStyle =
            SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            )

        val tokenRegex =
            Regex(
                """\*\*\*([^\n*]+?)\*\*\*|(?<!\*)\*\*([^\n*]+?)\*\*(?!\*)|(?<!\*)\*([^\n*]+?)\*(?!\*)|\[([^\]]+)\]\((https?://[^\s)]+)\)""",
            )
        return buildAnnotatedString {
            val lines = normalized.split('\n')
            lines.forEachIndexed { idx, rawLine ->
                if (idx > 0) append('\n')
                val line =
                    if (rawLine.startsWith("- ")) {
                        append("• ")
                        rawLine.removePrefix("- ")
                    } else {
                        rawLine
                    }
                var cursor = 0
                for (match in tokenRegex.findAll(line)) {
                    if (match.range.first > cursor) {
                        append(line.substring(cursor, match.range.first))
                    }
                    val start = length
                    when {
                        match.groups[1] != null -> {
                            append(match.groupValues[1])
                            addStyle(boldItalicStyle, start, length)
                        }

                        match.groups[2] != null -> {
                            append(match.groupValues[2])
                            addStyle(boldStyle, start, length)
                        }

                        match.groups[3] != null -> {
                            append(match.groupValues[3])
                            addStyle(italicStyle, start, length)
                        }

                        match.groups[4] != null -> {
                            append(match.groupValues[4])
                            addStyle(linkStyle, start, length)
                        }
                    }
                    cursor = match.range.last + 1
                }
                if (cursor < line.length) {
                    append(line.substring(cursor))
                }
            }
        }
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
        signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    ): String {
        val sb = StringBuilder()
        sb.append("<div style=\"font-family:-apple-system,Roboto,sans-serif;font-size:15px;line-height:1.6;\">")

        appendMarkdownBlocks(sb, bodyMarkdown.trimEnd(), paragraphStyle = "margin:0 0 10px 0;")

        fun appendSignatureAndFooter() {
            if (signature.isNotBlank()) {
                sb.append("<div data-puremail-signature=\"true\" style=\"margin:14px 0 0 0;color:#667085;\">")
                sb.append("<p style=\"margin:0 0 4px 0;\">-- </p>")
                appendMarkdownBlocks(sb, signature.trim(), paragraphStyle = "margin:0 0 4px 0;")
                sb.append("</div>")
            }
            if (includeSentFromFooter) {
                sb.append("<p style=\"margin:10px 0 0 0;color:#667085;font-size:13px;\">Sent from PureMail</p>")
            }
        }

        fun appendQuotedBlock() {
            if (!quotedText.isNullOrBlank()) {
                sb.append("<blockquote style=\"margin:14px 0 0 0;padding-left:12px;border-left:2px solid #cbd5e1;color:#667085;\">")
                sb.append(escapeHtml(quotedText).replace("\n", "<br/>"))
                sb.append("</blockquote>")
            }
        }

        if (signaturePlacement == SignaturePlacement.BELOW_QUOTE && !quotedText.isNullOrBlank()) {
            appendQuotedBlock()
            appendSignatureAndFooter()
        } else {
            appendSignatureAndFooter()
            appendQuotedBlock()
        }

        sb.append("</div>")
        return sb.toString()
    }

    private fun appendMarkdownBlocks(
        sb: StringBuilder,
        markdown: String,
        paragraphStyle: String,
    ) {
        if (markdown.isEmpty()) return
        val lines = markdown.split('\n')
        var inList = false
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                sb.append("<p style=\"")
                sb.append(paragraphStyle)
                sb.append("\">")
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
    }

    /**
     * Parses saved draft HTML into editable markdown body plus any trailing PureMail signature,
     * footer, and `<blockquote>` so reopening a draft restores rich formatting without duplicating
     * metadata blocks.
     */
    fun parseDraftHtml(html: String): ParsedDraftHtml {
        var working =
            stripNonContentBlocks(html)
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .trim()

        // Unwrap a single outer <div>...</div> wrapper (such as the one emitted by toHtml).
        working = unwrapSingleOuterDiv(working)

        var includeSentFromFooter = false
        var signature = ""
        var signaturePlacement = SignaturePlacement.ABOVE_QUOTE
        var foundBelowQuoteSignature = false

        // 1. Check for footer and marked signature placed below <blockquote> (BELOW_QUOTE).
        val belowFooterMatch = TRAILING_SENT_FROM_FOOTER_REGEX.find(working)
        if (belowFooterMatch != null) {
            includeSentFromFooter = true
            working = working.substring(0, belowFooterMatch.range.first).trimEnd()
        }

        val belowSigMatch = TRAILING_MARKED_SIGNATURE_REGEX.find(working)
        if (belowSigMatch != null) {
            signature = extractMarkedSignatureMarkdown(belowSigMatch.groupValues[1])
            foundBelowQuoteSignature = true
            working = working.substring(0, belowSigMatch.range.first).trimEnd()
        }

        // 2. Extract trailing <blockquote>.
        var quotedText: String? = null
        val blockquoteMatch = TRAILING_BLOCKQUOTE_REGEX.find(working)
        if (blockquoteMatch != null) {
            val extractedQuote = htmlFragmentToPlainText(blockquoteMatch.groupValues[1])
            if (extractedQuote.isNotBlank()) {
                quotedText = extractedQuote
            }
            working = working.substring(0, blockquoteMatch.range.first).trimEnd()
            if (foundBelowQuoteSignature) {
                signaturePlacement = SignaturePlacement.BELOW_QUOTE
            }
        }

        // 3. Extract above-quote footer & signature (marked or legacy <p>-- <br/>...</p>).
        if (!includeSentFromFooter) {
            val footerMatch = TRAILING_SENT_FROM_FOOTER_REGEX.find(working)
            if (footerMatch != null) {
                includeSentFromFooter = true
                working = working.substring(0, footerMatch.range.first).trimEnd()
            }
        }

        if (signature.isEmpty()) {
            val markedMatch = TRAILING_MARKED_SIGNATURE_REGEX.find(working)
            if (markedMatch != null) {
                signature = extractMarkedSignatureMarkdown(markedMatch.groupValues[1])
                signaturePlacement = SignaturePlacement.ABOVE_QUOTE
                working = working.substring(0, markedMatch.range.first).trimEnd()
            } else {
                val signatureMatch = TRAILING_SIGNATURE_REGEX.find(working)
                if (signatureMatch != null) {
                    signature = fromHtml(signatureMatch.groupValues[1])
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE
                    working = working.substring(0, signatureMatch.range.first).trimEnd()
                }
            }
        }

        val bodyMarkdown = fromHtml(working)
        return ParsedDraftHtml(
            bodyMarkdown = bodyMarkdown,
            signature = signature,
            signaturePlacement = signaturePlacement,
            includeSentFromFooter = includeSentFromFooter,
            quotedText = quotedText,
        )
    }

    private fun extractMarkedSignatureMarkdown(innerHtml: String): String {
        val cleaned = innerHtml.replace(LEADING_SIGNATURE_DASH_P_REGEX, "").trim()
        val markdown = fromHtml(cleaned)
        return markdown
            .removePrefix("-- \n\n")
            .removePrefix("-- \n")
            .removePrefix("--\n\n")
            .removePrefix("--\n")
            .trim()
    }

    /**
     * Parses a plain-text draft/outbox body into editable body text plus any trailing PureMail
     * signature, `Sent from PureMail` footer, and quoted/forwarded block so reopening a plain-text
     * message does not duplicate account defaults.
     */
    fun parseDraftPlainText(text: String): ParsedDraftHtml {
        var working =
            text
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .trimEnd()
        if (working.isEmpty()) {
            return ParsedDraftHtml(bodyMarkdown = "")
        }

        var includeSentFromFooter = false
        var signature = ""
        var signaturePlacement = SignaturePlacement.ABOVE_QUOTE

        // Check for footer & signature placed below quoted text (BELOW_QUOTE).
        val trailingFooterMatch = PLAIN_TRAILING_SENT_FROM_FOOTER_REGEX.find(working)
        if (trailingFooterMatch != null) {
            includeSentFromFooter = true
            working = working.substring(0, trailingFooterMatch.range.first).trimEnd()
        }

        val belowSigIdxWithSpace = working.lastIndexOf("\n\n-- \n")
        val belowSigIdxNoSpace = working.lastIndexOf("\n\n--\n")
        val belowSigIdx = maxOf(belowSigIdxWithSpace, belowSigIdxNoSpace)
        if (belowSigIdx >= 0) {
            val beforeSig = working.substring(0, belowSigIdx).trimEnd()
            val precedesQuote =
                PLAIN_TRAILING_FORWARDED_REGEX.containsMatchIn(beforeSig) ||
                    PLAIN_TRAILING_REPLY_QUOTE_REGEX.containsMatchIn(beforeSig)
            if (precedesQuote) {
                val sepLen = if (belowSigIdx == belowSigIdxWithSpace) 6 else 5
                val candidate = working.substring(belowSigIdx + sepLen).trim()
                if (candidate.isNotEmpty()) {
                    signature = candidate
                    signaturePlacement = SignaturePlacement.BELOW_QUOTE
                    working = beforeSig
                }
            }
        }

        var quotedText: String? = null
        val forwardedMatch = PLAIN_TRAILING_FORWARDED_REGEX.find(working)
        if (forwardedMatch != null) {
            val extracted = forwardedMatch.groupValues[1].trimEnd()
            if (extracted.isNotBlank()) {
                quotedText = extracted
            }
            working = working.substring(0, forwardedMatch.range.first).trimEnd()
        } else {
            val replyQuoteMatch = PLAIN_TRAILING_REPLY_QUOTE_REGEX.find(working)
            if (replyQuoteMatch != null) {
                val extracted = replyQuoteMatch.groupValues[1].trimEnd()
                if (extracted.isNotBlank()) {
                    quotedText = extracted
                }
                working = working.substring(0, replyQuoteMatch.range.first).trimEnd()
            }
        }

        if (!includeSentFromFooter) {
            val footerMatch = PLAIN_TRAILING_SENT_FROM_FOOTER_REGEX.find(working)
            if (footerMatch != null) {
                includeSentFromFooter = true
                working = working.substring(0, footerMatch.range.first).trimEnd()
            }
        }

        if (signature.isEmpty()) {
            val sigIdxWithSpace = working.lastIndexOf("\n\n-- \n")
            val sigIdxNoSpace = working.lastIndexOf("\n\n--\n")
            val sigIdx = maxOf(sigIdxWithSpace, sigIdxNoSpace)
            if (sigIdx >= 0) {
                val sepLen = if (sigIdx == sigIdxWithSpace) 6 else 5
                val candidate = working.substring(sigIdx + sepLen).trim()
                if (candidate.isNotEmpty()) {
                    signature = candidate
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE
                    working = working.substring(0, sigIdx).trimEnd()
                }
            } else if (working.startsWith("-- \n") || working.startsWith("--\n")) {
                val sepLen = if (working.startsWith("-- \n")) 4 else 3
                val candidate = working.substring(sepLen).trim()
                if (candidate.isNotEmpty()) {
                    signature = candidate
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE
                    working = ""
                }
            }
        }

        return ParsedDraftHtml(
            bodyMarkdown = working.trimEnd(),
            signature = signature,
            signaturePlacement = signaturePlacement,
            includeSentFromFooter = includeSentFromFooter,
            quotedText = quotedText,
        )
    }

    /**
     * Converts email HTML (`<p>`, `<br/>`, `<strong>`/`<b>`, `<em>`/`<i>`, `<ul><li>`,
     * `<a href>`) back into compose markdown, falling back cleanly to plain text for unsupported
     * tags from external clients.
     */
    fun fromHtml(html: String): String {
        if (html.isBlank()) return ""
        var out =
            stripNonContentBlocks(html)
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .trim()

        // Convert inline formatting before stripping tags.
        out =
            STRONG_EM_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "***$inner***"
            }
        out =
            EM_STRONG_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "***$inner***"
            }
        out =
            BOLD_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "**$inner**"
            }
        out =
            ITALIC_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "*$inner*"
            }
        out =
            LINK_HTML_REGEX.replace(out) { m ->
                val rawUrl = decodeHtmlEntities(m.groupValues[1]).trim()
                val label = m.groupValues[2].replace(HTML_TAG_REGEX, "").trim()
                val isHttp =
                    rawUrl.startsWith("http://", ignoreCase = true) ||
                        rawUrl.startsWith("https://", ignoreCase = true)
                if (isHttp && !rawUrl.any { it.isWhitespace() || it == ')' }) {
                    val cleanLabel = label.ifBlank { rawUrl }
                    "[$cleanLabel]($rawUrl)"
                } else {
                    label.ifBlank { rawUrl }
                }
            }

        // Convert block and list structure into markdown lines/paragraphs.
        out = out.replace(P_BOUNDARY_REGEX, "\n\n")
        out = out.replace(DIV_BOUNDARY_REGEX, "\n")
        out = out.replace(BLOCK_CLOSE_REGEX, "\n")
        out =
            UL_BLOCK_REGEX.replace(out) { m ->
                val items =
                    LI_ITEM_REGEX
                        .findAll(m.groupValues[1])
                        .map { itemMatch ->
                            val itemText =
                                itemMatch.groupValues[1]
                                    .replace(BR_HTML_REGEX, "\n")
                                    .replace(HTML_TAG_REGEX, "")
                                    .trim()
                            "- $itemText"
                        }.toList()
                if (items.isEmpty()) {
                    ""
                } else {
                    val needsLeadingNewline = m.range.first > 0 && out[m.range.first - 1] != '\n'
                    val prefix = if (needsLeadingNewline) "\n" else ""
                    "$prefix${items.joinToString("\n")}\n\n"
                }
            }
        out = out.replace(BR_HTML_REGEX, "\n")
        out = out.replace(HTML_TAG_REGEX, "")
        out = decodeHtmlEntities(out)
        out = out.replace(EXCESS_NEWLINES_REGEX, "\n\n")
        return out.trim()
    }

    private fun htmlFragmentToPlainText(html: String): String =
        decodeHtmlEntities(
            stripNonContentBlocks(html)
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .replace(BR_HTML_REGEX, "\n")
                .replace(P_BOUNDARY_REGEX, "\n\n")
                .replace(HTML_TAG_REGEX, ""),
        ).trim()

    private fun stripNonContentBlocks(html: String): String =
        html
            .replace(STYLE_BLOCK_REGEX, "")
            .replace(SCRIPT_BLOCK_REGEX, "")

    private fun unwrapSingleOuterDiv(html: String): String {
        val openMatch = LEADING_DIV_OPEN_REGEX.find(html) ?: return html
        if (!html.endsWith("</div>", ignoreCase = true)) return html
        val inner = html.substring(openMatch.range.last + 1, html.length - 6)
        // Only unwrap if there are no unbalanced closing </div> tags before the end.
        var depth = 1
        var idx = 0
        while (idx < inner.length) {
            val nextOpen = DIV_OPEN_TAG_REGEX.find(inner, idx)
            val nextClose = DIV_CLOSE_TAG_REGEX.find(inner, idx)
            if (nextClose == null) break
            if (nextOpen != null && nextOpen.range.first < nextClose.range.first) {
                depth++
                idx = nextOpen.range.last + 1
            } else {
                depth--
                if (depth == 0) return html
                idx = nextClose.range.last + 1
            }
        }
        return inner.trim()
    }

    private fun decodeHtmlEntities(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        var out =
            raw
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
        out =
            NUMERIC_ENTITY_REGEX.replace(out) { m ->
                val hex = m.groupValues[1]
                val dec = m.groupValues[2]
                val codePoint =
                    if (hex.isNotEmpty()) {
                        hex.toIntOrNull(16)
                    } else {
                        dec.toIntOrNull(10)
                    }
                if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                    String(Character.toChars(codePoint))
                } else {
                    m.value
                }
            }
        return out.replace("&amp;", "&")
    }

    private val STYLE_BLOCK_REGEX = Regex("(?is)<style\\b[^>]*>.*?</style>")
    private val SCRIPT_BLOCK_REGEX = Regex("(?is)<script\\b[^>]*>.*?</script>")
    private val LEADING_DIV_OPEN_REGEX = Regex("(?is)^<div\\b[^>]*>")
    private val DIV_OPEN_TAG_REGEX = Regex("(?is)<div\\b[^>]*>")
    private val DIV_CLOSE_TAG_REGEX = Regex("(?is)</div>")
    private val TRAILING_BLOCKQUOTE_REGEX = Regex("(?is)<blockquote\\b[^>]*>(.*?)</blockquote>\\s*$")
    private val TRAILING_SENT_FROM_FOOTER_REGEX = Regex("(?is)<p\\b[^>]*>\\s*Sent from PureMail\\s*</p>\\s*$")
    private val TRAILING_MARKED_SIGNATURE_REGEX =
        Regex("(?is)<div\\b[^>]*\\bdata-puremail-signature\\s*=\\s*[\"']true[\"'][^>]*>(.*?)</div>\\s*$")
    private val LEADING_SIGNATURE_DASH_P_REGEX = Regex("(?is)^\\s*<p\\b[^>]*>\\s*--\\s*</p>\\s*")
    private val TRAILING_SIGNATURE_REGEX = Regex("(?is)<p\\b[^>]*>--\\s*<br\\s*/?>(.*?)</p>\\s*$")
    private val PLAIN_TRAILING_FORWARDED_REGEX = Regex("(?s)(?:^|\n\n)(---------- Forwarded message ---------[\n\\s\\S]*)$")
    private val PLAIN_TRAILING_REPLY_QUOTE_REGEX = Regex("(?:^|\n\n)(On [^\n]+ wrote:\n(?:>.*(?:\n|$))+)$")
    private val PLAIN_TRAILING_SENT_FROM_FOOTER_REGEX = Regex("(?i)(?:^|\n\n)Sent from PureMail$")
    private val STRONG_EM_HTML_REGEX = Regex("(?is)<(?:strong|b)\\b[^>]*>\\s*<(?:em|i)\\b[^>]*>(.*?)</(?:em|i)>\\s*</(?:strong|b)>")
    private val EM_STRONG_HTML_REGEX = Regex("(?is)<(?:em|i)\\b[^>]*>\\s*<(?:strong|b)\\b[^>]*>(.*?)</(?:strong|b)>\\s*</(?:em|i)>")
    private val BOLD_HTML_REGEX = Regex("(?is)<(?:strong|b)\\b[^>]*>(.*?)</(?:strong|b)>")
    private val ITALIC_HTML_REGEX = Regex("(?is)<(?:em|i)\\b[^>]*>(.*?)</(?:em|i)>")
    private val LINK_HTML_REGEX = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
    private val UL_BLOCK_REGEX = Regex("(?is)<ul\\b[^>]*>(.*?)</ul>")
    private val LI_ITEM_REGEX = Regex("(?is)<li\\b[^>]*>(.*?)</li>")
    private val BR_HTML_REGEX = Regex("(?i)<br\\s*/?>")
    private val P_BOUNDARY_REGEX = Regex("(?i)</p>\\s*<p\\b[^>]*>")
    private val DIV_BOUNDARY_REGEX = Regex("(?i)</div>\\s*<div\\b[^>]*>")
    private val BLOCK_CLOSE_REGEX = Regex("(?i)</(?:p|div|h[1-6]|tr)>")
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(?:x([0-9a-fA-F]+)|([0-9]+));")
    private val EXCESS_NEWLINES_REGEX = Regex("\n{3,}")

    private fun formatInlineHtml(line: String): String {
        val escaped = escapeHtml(line)
        var out =
            LINK_REGEX.replace(escaped) { m ->
                val label = m.groupValues[1]
                val url = m.groupValues[2]
                """<a href="$url">$label</a>"""
            }
        out = BOLD_ITALIC_REGEX.replace(out) { m -> "<strong><em>${m.groupValues[1]}</em></strong>" }
        out = BOLD_REGEX.replace(out) { m -> "<strong>${m.groupValues[1]}</strong>" }
        out = ITALIC_REGEX.replace(out) { m -> "<em>${m.groupValues[1]}</em>" }
        return out
    }

    private fun escapeHtml(raw: String): String =
        buildString(raw.length + 16) {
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

    private fun toggleInlineDelimiter(
        value: TextFieldValue,
        delim: String,
    ): TextFieldValue {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)
        val dLen = delim.length

        if (start == end) {
            val beforeOk = start >= dLen && text.substring(start - dLen, start) == delim
            val afterOk = start + dLen <= text.length && text.substring(start, start + dLen) == delim
            val isExactEmptyPair =
                if (delim == "*") {
                    // Distinguish empty *|* (or ***|***) from empty **|**
                    beforeOk && afterOk && countLeadingStars(text, start) % 2 == 1 && countTrailingStars(text, start) % 2 == 1
                } else {
                    beforeOk && afterOk && countLeadingStars(text, start) >= 2 && countTrailingStars(text, start) >= 2
                }
            if (isExactEmptyPair) {
                val updated = text.removeRange(start - dLen, start + dLen)
                return TextFieldValue(updated, TextRange(start - dLen))
            }
            val updated =
                buildString(text.length + dLen * 2) {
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
        val hasOuter =
            if (delim == "*") {
                leadingStars % 2 == 1 && trailingStars % 2 == 1
            } else {
                leadingStars >= 2 && trailingStars >= 2
            }
        if (hasOuter) {
            val updated =
                buildString(text.length - dLen * 2) {
                    append(text, 0, start - dLen)
                    append(selected)
                    append(text, end + dLen, text.length)
                }
            return TextFieldValue(updated, TextRange(start - dLen, end - dLen))
        }

        if (selected.length >= dLen * 2 && selected.startsWith(delim) && selected.endsWith(delim)) {
            val inner = selected.substring(dLen, selected.length - dLen)
            val updated =
                buildString(text.length - dLen * 2) {
                    append(text, 0, start)
                    append(inner)
                    append(text, end, text.length)
                }
            return TextFieldValue(updated, TextRange(start, start + inner.length))
        }

        val updated =
            buildString(text.length + dLen * 2) {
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

        val lineStart =
            text
                .lastIndexOf('\n', (start - 1).coerceAtLeast(0))
                .let { if (it < 0 || start == 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }

        val block = text.substring(lineStart, lineEnd)
        val lines = block.split('\n')
        val allBulleted = lines.all { it.startsWith("- ") }

        val newLines =
            if (allBulleted) {
                lines.map { it.removePrefix("- ") }
            } else {
                lines.map { if (it.startsWith("- ")) it else "- $it" }
            }
        val replacedBlock = newLines.joinToString("\n")
        val updated =
            buildString(text.length - block.length + replacedBlock.length) {
                append(text, 0, lineStart)
                append(replacedBlock)
                append(text, lineEnd, text.length)
            }
        val delta = replacedBlock.length - block.length
        val newCursor =
            if (start == end) {
                (start + delta).coerceIn(lineStart, updated.length)
            } else {
                (end + delta).coerceIn(lineStart, updated.length)
            }
        val newStart = if (start == end) newCursor else lineStart
        return TextFieldValue(updated, TextRange(newStart, newCursor))
    }

    private fun countLeadingStars(
        text: String,
        pos: Int,
    ): Int {
        var count = 0
        var i = pos - 1
        while (i >= 0 && text[i] == '*') {
            count++
            i--
        }
        return count
    }

    private fun countTrailingStars(
        text: String,
        pos: Int,
    ): Int {
        var count = 0
        var i = pos
        while (i < text.length && text[i] == '*') {
            count++
            i++
        }
        return count
    }

    private fun isInsideBoldItalic(
        text: String,
        cursor: Int,
    ): Boolean {
        if (countLeadingStars(text, cursor) >= 3 && countTrailingStars(text, cursor) >= 3) {
            return true
        }
        return BOLD_ITALIC_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 3 && cursor <= match.range.last + 1 - 3
        }
    }

    private fun isInsideBold(
        text: String,
        cursor: Int,
    ): Boolean {
        if (countLeadingStars(text, cursor) >= 2 && countTrailingStars(text, cursor) >= 2) {
            return true
        }
        return BOLD_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 2 && cursor <= match.range.last + 1 - 2
        }
    }

    private fun isInsideSingleAsterisk(
        text: String,
        cursor: Int,
    ): Boolean {
        if (countLeadingStars(text, cursor) % 2 == 1 && countTrailingStars(text, cursor) % 2 == 1) {
            return true
        }
        return ITALIC_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 1 && cursor <= match.range.last
        }
    }
}

internal data class ComposeMarkdownEdit(
    val start: Int,
    val end: Int,
    val replacement: String,
)

internal data class ComposeMarkdownSpan(
    val start: Int,
    val end: Int,
    val style: SpanStyle,
)

internal data class ComposeMarkdownOutput(
    val text: String,
    val edits: List<ComposeMarkdownEdit>,
    val spans: List<ComposeMarkdownSpan>,
)

/**
 * WYSIWYG [OutputTransformation] that:
 * - Hides matched `***bold+italic***`, `**bold**`, and `*italic*` delimiters
 * - Applies **bold** (`FontWeight.Bold`) and CJK-compatible *italic*
 *   (`FontStyle.Italic` + `TextGeometricTransform(skewX = -0.22f)`) so both Chinese and Latin slant visibly
 * - Renders `- ` at line start as a clean colored bullet `• `
 * - Highlights `[label](url)` with primary underlined label and muted URL syntax
 */
class ComposeMarkdownOutputTransformation(
    private val linkColor: Color,
    private val markerColor: Color,
) : OutputTransformation {
    private val italicStyle =
        SpanStyle(
            fontStyle = FontStyle.Italic,
            textGeometricTransform = TextGeometricTransform(skewX = ComposeRichText.CJK_ITALIC_SKEW_X),
        )

    private val boldItalicStyle =
        SpanStyle(
            fontWeight = FontWeight.Bold,
            fontStyle = FontStyle.Italic,
            textGeometricTransform = TextGeometricTransform(skewX = ComposeRichText.CJK_ITALIC_SKEW_X),
        )

    private val boldStyle = SpanStyle(fontWeight = FontWeight.Bold)
    private val markerStyle = SpanStyle(color = markerColor)
    private val linkStyle =
        SpanStyle(
            color = linkColor,
            textDecoration = TextDecoration.Underline,
        )
    private val bulletStyle = SpanStyle(color = linkColor, fontWeight = FontWeight.Bold)

    override fun TextFieldBuffer.transformOutput() {
        val output = computeOutput(originalText.toString())
        for (edit in output.edits) {
            replace(edit.start, edit.end, edit.replacement)
        }
        for (span in output.spans) {
            if (span.start < span.end) {
                addStyle(span.style, span.start, span.end)
            }
        }
    }

    internal fun computeOutput(raw: String): ComposeMarkdownOutput {
        if (raw.isEmpty()) {
            return ComposeMarkdownOutput(raw, emptyList(), emptyList())
        }

        val hasAsterisk = raw.indexOf('*') >= 0
        val hasBracket = raw.indexOf('[') >= 0
        val hasBullet = raw.startsWith("- ") || raw.indexOf("\n- ") >= 0
        if (!hasAsterisk && !hasBracket && !hasBullet) {
            return ComposeMarkdownOutput(raw, emptyList(), emptyList())
        }

        val boldItalicMatches = if (hasAsterisk) ComposeRichText.BOLD_ITALIC_REGEX.findAll(raw).toList() else emptyList()
        val boldMatches = if (hasAsterisk) ComposeRichText.BOLD_REGEX.findAll(raw).toList() else emptyList()
        val italicMatches = if (hasAsterisk) ComposeRichText.ITALIC_REGEX.findAll(raw).toList() else emptyList()
        val linkMatches = if (hasBracket) ComposeRichText.LINK_REGEX.findAll(raw).toList() else emptyList()

        val hidden = BooleanArray(raw.length)
        val spans = mutableListOf<Triple<Int, Int, SpanStyle>>()

        for (m in boldItalicMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            hidden[s] = true
            hidden[s + 1] = true
            hidden[s + 2] = true
            hidden[e - 3] = true
            hidden[e - 2] = true
            hidden[e - 1] = true
            spans.add(Triple(s + 3, e - 3, boldItalicStyle))
        }
        for (m in boldMatches) {
            val s = m.range.first
            val e = m.range.last + 1
            if (!hidden[s] && !hidden[e - 1]) {
                hidden[s] = true
                hidden[s + 1] = true
                hidden[e - 2] = true
                hidden[e - 1] = true
                spans.add(Triple(s + 2, e - 2, boldStyle))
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
                spans.add(Triple(s, ls, markerStyle))
                spans.add(Triple(ls, le, linkStyle))
                spans.add(Triple(le, e, markerStyle))
            }
        }

        // Detect `- ` bullets at line starts (1:1 replacement with `• `)
        val bulletIndices = if (hasBullet) mutableSetOf<Int>() else null
        if (bulletIndices != null) {
            var linePos = 0
            while (linePos < raw.length) {
                if (raw.startsWith("- ", startIndex = linePos)) {
                    bulletIndices.add(linePos)
                    spans.add(Triple(linePos, linePos + 1, bulletStyle))
                }
                val nextNl = raw.indexOf('\n', linePos)
                if (nextNl < 0) break
                linePos = nextNl + 1
            }
        }

        // Build transformed string + offset map for span styles
        val origToTrans = IntArray(raw.length + 1)
        val out = StringBuilder(raw.length)
        var tIdx = 0
        for (i in raw.indices) {
            origToTrans[i] = tIdx
            if (!hidden[i]) {
                out.append(if (bulletIndices != null && i in bulletIndices) '•' else raw[i])
                tIdx++
            }
        }
        origToTrans[raw.length] = tIdx

        val edits = ArrayList<ComposeMarkdownEdit>()
        var runStart = -1
        for (i in raw.indices) {
            if (hidden[i]) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                edits.add(ComposeMarkdownEdit(runStart, i, ""))
                runStart = -1
            }
        }
        if (runStart >= 0) {
            edits.add(ComposeMarkdownEdit(runStart, raw.length, ""))
        }
        if (bulletIndices != null) {
            for (pos in bulletIndices) {
                edits.add(ComposeMarkdownEdit(pos, pos + 1, "•"))
            }
        }
        edits.sortByDescending { it.start }

        val transformedSpans = ArrayList<ComposeMarkdownSpan>()
        for ((origStart, origEnd, style) in spans) {
            val ts = origToTrans[origStart.coerceIn(0, raw.length)]
            val te = origToTrans[origEnd.coerceIn(0, raw.length)]
            if (ts < te) {
                transformedSpans.add(ComposeMarkdownSpan(ts, te, style))
            }
        }

        // Dim any remaining unmatched `*` markers so empty `**` / `*` pairs stay unobtrusive
        if (hasAsterisk) {
            var idx = 0
            while (idx < raw.length) {
                if (!hidden[idx] && raw[idx] == '*') {
                    val ts = origToTrans[idx]
                    if (ts < tIdx) {
                        transformedSpans.add(ComposeMarkdownSpan(ts, ts + 1, markerStyle))
                    }
                }
                idx++
            }
        }

        return ComposeMarkdownOutput(
            text = out.toString(),
            edits = edits,
            spans = transformedSpans,
        )
    }
}
