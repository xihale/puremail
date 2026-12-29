package top.xihale.puremail.feature.compose

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Immutable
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
import java.util.Locale
import java.util.UUID

enum class ComposeFormatAction {
    BOLD,
    ITALIC,
    UNDERLINE,
    STRIKETHROUGH,
    BULLET_LIST,
    NUMBERED_LIST,
}

enum class ComposeTextColor(
    val key: String,
    val emailHex: String,
    val lightArgb: Long,
    val darkArgb: Long,
) {
    DEFAULT(key = "default", emailHex = "", lightArgb = 0xFF1C2129, darkArgb = 0xFFF2F4F8),
    BLUE(key = "blue", emailHex = "#1B66D8", lightArgb = 0xFF1B66D8, darkArgb = 0xFF4C96FF),
    TEAL(key = "teal", emailHex = "#0F766E", lightArgb = 0xFF0F766E, darkArgb = 0xFF3CC2B5),
    AMBER(key = "amber", emailHex = "#B57D00", lightArgb = 0xFFB57D00, darkArgb = 0xFFFFC933),
    CORAL(key = "coral", emailHex = "#CC3333", lightArgb = 0xFFCC3333, darkArgb = 0xFFFF6B6B),
    ;

    fun swatchColor(isDarkTheme: Boolean): Color = Color(if (isDarkTheme) darkArgb else lightArgb)

    companion object {
        fun fromHex(raw: String?): ComposeTextColor {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return when (normalized) {
                "#1B66D8", "#4C96FF", "#2563EB", "#004AC6" -> BLUE
                "#0F766E", "#3CC2B5" -> TEAL
                "#B57D00", "#FFC933", "#BC4800", "#943700" -> AMBER
                "#CC3333", "#FF6B6B", "#BA1A1A" -> CORAL
                else -> DEFAULT
            }
        }
    }
}

enum class InlineImageDisplaySize(
    val widthCss: String,
    val widthFraction: Float,
) {
    SMALL(widthCss = "50%", widthFraction = 0.55f),
    MEDIUM(widthCss = "75%", widthFraction = 0.80f),
    FULL(widthCss = "100%", widthFraction = 1.0f),
    ;

    fun next(): InlineImageDisplaySize =
        when (this) {
            SMALL -> MEDIUM
            MEDIUM -> FULL
            FULL -> SMALL
        }

    companion object {
        fun fromWidthCss(raw: String?): InlineImageDisplaySize {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when {
                normalized.startsWith("50%") || normalized.startsWith("320px") -> SMALL
                normalized.startsWith("100%") -> FULL
                else -> MEDIUM
            }
        }
    }
}

@Immutable
sealed interface ComposeBlock {
    val id: String

    @Immutable
    data class Text(
        override val id: String = newComposeBlockId(),
        val value: TextFieldValue = TextFieldValue(""),
    ) : ComposeBlock

    @Immutable
    data class InlineImage(
        override val id: String = newComposeBlockId(),
        val contentId: String,
        val path: String,
        val filename: String,
        val mimeType: String,
        val sizeBytes: Long = 0L,
        val displaySize: InlineImageDisplaySize = InlineImageDisplaySize.MEDIUM,
    ) : ComposeBlock

    @Immutable
    data class PendingInlineImage(
        override val id: String = newComposeBlockId(),
        val filename: String = "",
        val displaySize: InlineImageDisplaySize = InlineImageDisplaySize.MEDIUM,
    ) : ComposeBlock
}

fun newComposeBlockId(): String = UUID.randomUUID().toString()

/**
 * Ensures [blocks] always obeys the native block editor invariants:
 * - At least one [ComposeBlock.Text] exists.
 * - Adjacent [ComposeBlock.Text] blocks are merged cleanly.
 * - Every [ComposeBlock.InlineImage] and [ComposeBlock.PendingInlineImage] is bracketed by
 *   [ComposeBlock.Text] blocks so the user can always tap above or below to continue typing.
 */
fun normalizeComposeBlocks(blocks: List<ComposeBlock>): List<ComposeBlock> {
    if (blocks.isEmpty()) {
        return listOf(ComposeBlock.Text())
    }
    val merged = ArrayList<ComposeBlock>(blocks.size + 1)
    for (block in blocks) {
        val last = merged.lastOrNull()
        if (block is ComposeBlock.Text && last is ComposeBlock.Text) {
            val combinedText =
                when {
                    last.value.text.isEmpty() -> block.value.text
                    block.value.text.isEmpty() -> last.value.text
                    else -> "${last.value.text}\n${block.value.text}"
                }
            merged[merged.lastIndex] =
                last.copy(
                    value = TextFieldValue(combinedText, TextRange(combinedText.length)),
                )
        } else {
            merged.add(block)
        }
    }
    if (merged.firstOrNull() !is ComposeBlock.Text) {
        merged.add(0, ComposeBlock.Text())
    }
    if (merged.lastOrNull() !is ComposeBlock.Text) {
        merged.add(ComposeBlock.Text())
    }
    return merged
}

sealed interface ParsedDraftBlock {
    data class Text(
        val markdown: String,
    ) : ParsedDraftBlock

    data class InlineImage(
        val src: String,
        val filename: String,
        val displaySize: InlineImageDisplaySize = InlineImageDisplaySize.MEDIUM,
    ) : ParsedDraftBlock
}

data class ActiveFormatState(
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val isBulletList: Boolean = false,
    val isNumberedList: Boolean = false,
    val textColor: ComposeTextColor = ComposeTextColor.DEFAULT,
)

@Immutable
data class LinkDraft(
    val label: String,
    val url: String,
)

data class ParsedDraftHtml(
    val bodyMarkdown: String,
    val signature: String = "",
    val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    val includeSentFromFooter: Boolean = false,
    val quotedText: String? = null,
    val blocks: List<ParsedDraftBlock> = emptyList(),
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
    internal val UNDERLINE_REGEX = Regex("""(?<!\+)\+\+([^\n+]+?)\+\+(?!\+)""")
    internal val STRIKETHROUGH_REGEX = Regex("""(?<!~)~~([^\n~]+?)~~(?!~)""")
    internal val COLOR_REGEX = Regex("""\{color:(#[0-9A-Fa-f]{6})\}([^\n{}]*?)\{/color\}""")
    internal val LINK_REGEX = Regex("""\[([^\]]+)\]\((https?://[^\s)]+)\)""")
    internal val NUMBERED_LINE_PREFIX_REGEX = Regex("""^(\d+)\. """)

    internal fun numberedListPrefixLength(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
    ): Int {
        var i = lineStart
        while (i < lineEnd && text[i] in '0'..'9') {
            i++
        }
        if (i == lineStart || i + 1 >= lineEnd) return 0
        return if (text[i] == '.' && text[i + 1] == ' ') (i + 2) - lineStart else 0
    }

    fun activeFormats(value: TextFieldValue): ActiveFormatState {
        val text = value.text
        val cursor = value.selection.min.coerceIn(0, text.length)
        val lineStart =
            text
                .lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
                .let { if (it < 0 || cursor == 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val currentLine = text.substring(lineStart, lineEnd)
        val lineCursor = cursor - lineStart
        val isBullet = currentLine.startsWith("- ")
        val isNumbered =
            currentLine.isNotEmpty() &&
                currentLine[0] in '0'..'9' &&
                numberedListPrefixLength(currentLine, 0, currentLine.length) > 0

        val hasAsterisk = currentLine.indexOf('*') >= 0
        val isBoldItalic = hasAsterisk && isInsideBoldItalic(currentLine, lineCursor)
        val isBold = isBoldItalic || (hasAsterisk && isInsideBold(currentLine, lineCursor))
        val isItalic = isBoldItalic || (hasAsterisk && isInsideSingleAsterisk(currentLine, lineCursor))
        val isUnderline =
            currentLine.indexOf('+') >= 0 &&
                isInsideDoubleCharDelimiter(currentLine, lineCursor, '+', UNDERLINE_REGEX)
        val isStrikethrough =
            currentLine.indexOf('~') >= 0 &&
                isInsideDoubleCharDelimiter(currentLine, lineCursor, '~', STRIKETHROUGH_REGEX)
        val textColor =
            if (currentLine.indexOf('{') >= 0) {
                activeTextColor(currentLine, lineCursor)
            } else {
                ComposeTextColor.DEFAULT
            }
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

    fun applyFormat(
        value: TextFieldValue,
        action: ComposeFormatAction,
    ): TextFieldValue =
        when (action) {
            ComposeFormatAction.BOLD -> toggleStarDelimiter(value, "**")
            ComposeFormatAction.ITALIC -> toggleStarDelimiter(value, "*")
            ComposeFormatAction.UNDERLINE -> toggleSymmetricDelimiter(value, "++")
            ComposeFormatAction.STRIKETHROUGH -> toggleSymmetricDelimiter(value, "~~")
            ComposeFormatAction.BULLET_LIST -> toggleBulletList(value)
            ComposeFormatAction.NUMBERED_LIST -> toggleNumberedList(value)
        }

    fun applyTextColor(
        value: TextFieldValue,
        color: ComposeTextColor,
    ): TextFieldValue {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(0, text.length)

        // If cursor/selection is inside an existing {color:#HEX}...{/color} span, replace or unwrap it.
        val enclosing =
            COLOR_REGEX.findAll(text).firstOrNull { match ->
                val contentGroup = match.groups[2] ?: return@firstOrNull false
                val contentStart = contentGroup.range.first
                val contentEnd = contentGroup.range.last + 1
                start >= contentStart && end <= contentEnd
            }
        if (enclosing != null) {
            val content = enclosing.groupValues[2]
            val matchStart = enclosing.range.first
            val matchEnd = enclosing.range.last + 1
            val currentColor = ComposeTextColor.fromHex(enclosing.groupValues[1])
            if (color == ComposeTextColor.DEFAULT || color == currentColor) {
                val updated = text.replaceRange(matchStart, matchEnd, content)
                val openLen = enclosing.groups[2]!!.range.first - matchStart
                val newStart = (start - openLen).coerceIn(matchStart, matchStart + content.length)
                val newEnd = (end - openLen).coerceIn(newStart, matchStart + content.length)
                return TextFieldValue(updated, TextRange(newStart, newEnd))
            }
            val openTag = "{color:${color.emailHex}}"
            val replacement = "$openTag$content{/color}"
            val updated = text.replaceRange(matchStart, matchEnd, replacement)
            val oldOpenLen = enclosing.groups[2]!!.range.first - matchStart
            val delta = openTag.length - oldOpenLen
            return TextFieldValue(
                updated,
                TextRange(
                    (start + delta).coerceIn(matchStart + openTag.length, matchStart + openTag.length + content.length),
                    (end + delta).coerceIn(matchStart + openTag.length, matchStart + openTag.length + content.length),
                ),
            )
        }

        val selected = text.substring(start, end)
        if (selected.contains('\n')) {
            return applyTextColorMultiline(text, start, end, selected, color)
        }

        if (color == ComposeTextColor.DEFAULT) {
            // Strip any color wrappers inside the selection if present.
            if (start == end) return value
            val stripped = COLOR_REGEX.replace(selected) { it.groupValues[2] }
            if (stripped == selected) return value
            val updated = text.replaceRange(start, end, stripped)
            return TextFieldValue(updated, TextRange(start, start + stripped.length))
        }

        val openTag = "{color:${color.emailHex}}"
        val closeTag = "{/color}"
        if (start == end) {
            val updated =
                buildString(text.length + openTag.length + closeTag.length) {
                    append(text, 0, start)
                    append(openTag)
                    append(closeTag)
                    append(text, start, text.length)
                }
            return TextFieldValue(updated, TextRange(start + openTag.length))
        }

        val strippedSelected = COLOR_REGEX.replace(selected) { it.groupValues[2] }
        val updated =
            buildString(text.length - (end - start) + openTag.length + strippedSelected.length + closeTag.length) {
                append(text, 0, start)
                append(openTag)
                append(strippedSelected)
                append(closeTag)
                append(text, end, text.length)
            }
        return TextFieldValue(updated, TextRange(start + openTag.length, start + openTag.length + strippedSelected.length))
    }

    private fun applyTextColorMultiline(
        text: String,
        start: Int,
        end: Int,
        selected: String,
        color: ComposeTextColor,
    ): TextFieldValue {
        val startsAtLineBoundary = start == 0 || text[start - 1] == '\n'
        val lines = selected.split('\n')

        if (color == ComposeTextColor.DEFAULT) {
            val stripped = MULTILINE_COLOR_REGEX.replace(selected) { it.groupValues[2] }
            if (stripped == selected) return TextFieldValue(text, TextRange(start, end))
            val updated = text.replaceRange(start, end, stripped)
            return TextFieldValue(updated, TextRange(start, start + stripped.length))
        }

        val splitLines =
            lines.mapIndexed { idx, line ->
                splitLineListPrefix(line, isAtLineStart = idx > 0 || startsAtLineBoundary)
            }
        val nonBlankBodies = splitLines.map { it.second }.filter { it.isNotBlank() }
        if (nonBlankBodies.isEmpty()) {
            return TextFieldValue(text, TextRange(start, end))
        }

        val allHaveSameColor =
            nonBlankBodies.all { body ->
                val match = COLOR_REGEX.matchEntire(body)
                match != null && ComposeTextColor.fromHex(match.groupValues[1]) == color
            }

        val openTag = "{color:${color.emailHex}}"
        val closeTag = "{/color}"
        val replaced =
            splitLines
                .map { (prefix, body) ->
                    if (body.isBlank()) {
                        prefix + body
                    } else if (allHaveSameColor) {
                        val unwrapped = COLOR_REGEX.matchEntire(body)?.groupValues?.get(2) ?: body
                        prefix + unwrapped
                    } else {
                        val cleanBody = COLOR_REGEX.replace(body) { it.groupValues[2] }
                        "$prefix$openTag$cleanBody$closeTag"
                    }
                }.joinToString("\n")

        val updated = text.replaceRange(start, end, replaced)
        return TextFieldValue(updated, TextRange(start, start + replaced.length))
    }

    /**
     * Intercepts single-newline (`Enter`) edits so pressing Enter inside inline markers
     * (`**bold**`, `*italic*`, `***bold+italic***`, `++underline++`, `~~strike~~`, `{color}`)
     * never carries a stray closing marker onto the next line, and handles `- ` bullet list and
     * `1. ` numbered list auto-continue / empty-item exit cleanly.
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
        val currentLine = prevText.substring(lineStart, lineEnd)
        val isBulletLine = currentLine.startsWith("- ")
        val numberedMatch = NUMBERED_LINE_PREFIX_REGEX.find(currentLine)
        val numberedPrefix = numberedMatch?.value
        val nextNumberedPrefix =
            numberedMatch
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
                ?.let { "${it + 1}. " }

        // Empty bullet line (`- |` + Enter) -> exit list cleanly by removing `- `
        if (isBulletLine && currentLine == "- " && insertPos == lineEnd) {
            val updated = prevText.removeRange(lineStart, lineEnd)
            return TextFieldValue(updated, TextRange(lineStart))
        }

        // Empty numbered line (`1. |` + Enter) -> exit list cleanly by removing `1. `
        if (numberedPrefix != null && currentLine == numberedPrefix && insertPos == lineEnd) {
            val updated = prevText.removeRange(lineStart, lineEnd)
            return TextFieldValue(updated, TextRange(lineStart))
        }

        val nextListPrefix =
            when {
                isBulletLine -> "- "
                nextNumberedPrefix != null -> nextNumberedPrefix
                else -> ""
            }

        // Check if cursor sits inside an empty inline delimiter pair (`**|**`, `*|**`, `***|***`)
        val leadingStars = countLeadingChar(prevText, insertPos, '*')
        val trailingStars = countTrailingChar(prevText, insertPos, '*')
        if (leadingStars > 0 && trailingStars > 0) {
            val d = minOf(leadingStars, trailingStars).coerceAtMost(3)
            val withoutEmpty = prevText.removeRange(insertPos - d, insertPos + d)
            val newPos = insertPos - d
            val updated =
                buildString(withoutEmpty.length + 1 + nextListPrefix.length) {
                    append(withoutEmpty, 0, newPos)
                    append('\n')
                    append(nextListPrefix)
                    append(withoutEmpty, newPos, withoutEmpty.length)
                }
            return TextFieldValue(updated, TextRange(newPos + 1 + nextListPrefix.length))
        }

        // Check empty `++|++` or `~~|~~` pair
        for (delim in listOf("++", "~~")) {
            if (insertPos >= 2 &&
                insertPos + 2 <= prevText.length &&
                prevText.substring(insertPos - 2, insertPos) == delim &&
                prevText.substring(insertPos, insertPos + 2) == delim
            ) {
                val withoutEmpty = prevText.removeRange(insertPos - 2, insertPos + 2)
                val newPos = insertPos - 2
                val updated =
                    buildString(withoutEmpty.length + 1 + nextListPrefix.length) {
                        append(withoutEmpty, 0, newPos)
                        append('\n')
                        append(nextListPrefix)
                        append(withoutEmpty, newPos, withoutEmpty.length)
                    }
                return TextFieldValue(updated, TextRange(newPos + 1 + nextListPrefix.length))
            }
        }

        // Check empty `{color:#HEX}|{/color}` pair
        val emptyColorMatch =
            COLOR_REGEX.findAll(prevText).firstOrNull { m ->
                val openLen = "{color:${m.groupValues[1]}}".length
                val contentStart = m.range.first + openLen
                val contentEnd = m.range.last + 1 - "{/color}".length
                contentStart == contentEnd && insertPos == contentStart
            }
        if (emptyColorMatch != null) {
            val withoutEmpty = prevText.removeRange(emptyColorMatch.range.first, emptyColorMatch.range.last + 1)
            val newPos = emptyColorMatch.range.first
            val updated =
                buildString(withoutEmpty.length + 1 + nextListPrefix.length) {
                    append(withoutEmpty, 0, newPos)
                    append('\n')
                    append(nextListPrefix)
                    append(withoutEmpty, newPos, withoutEmpty.length)
                }
            return TextFieldValue(updated, TextRange(newPos + 1 + nextListPrefix.length))
        }

        // Check if cursor sits inside a matched inline span (`***...***`, `**...**`, `*...*`, `++...++`, `~~...~~`, `{color:#HEX}...{/color}`)
        val spanMatch = findEnclosingInlineSpan(prevText, insertPos)
        if (spanMatch != null) {
            val openLen = spanMatch.openDelimiter.length
            val closeLen = spanMatch.closeDelimiter.length
            val contentStart = spanMatch.range.first + openLen
            val contentEnd = spanMatch.range.last + 1 - closeLen
            return when {
                insertPos >= contentEnd -> {
                    val afterClose = spanMatch.range.last + 1
                    val updated =
                        buildString(prevText.length + 1 + nextListPrefix.length) {
                            append(prevText, 0, afterClose)
                            append('\n')
                            append(nextListPrefix)
                            append(prevText, afterClose, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(afterClose + 1 + nextListPrefix.length))
                }

                insertPos <= contentStart -> {
                    val beforeOpen = spanMatch.range.first
                    val updated =
                        buildString(prevText.length + 1 + nextListPrefix.length) {
                            append(prevText, 0, beforeOpen)
                            append('\n')
                            append(nextListPrefix)
                            append(prevText, beforeOpen, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(beforeOpen + 1 + nextListPrefix.length + openLen))
                }

                else -> {
                    val updated =
                        buildString(prevText.length + 1 + closeLen + openLen + nextListPrefix.length) {
                            append(prevText, 0, insertPos)
                            append(spanMatch.closeDelimiter)
                            append('\n')
                            append(nextListPrefix)
                            append(spanMatch.openDelimiter)
                            append(prevText, insertPos, prevText.length)
                        }
                    TextFieldValue(updated, TextRange(insertPos + closeLen + 1 + nextListPrefix.length + openLen))
                }
            }
        }

        // Non-empty bullet or numbered line -> auto-continue with next list prefix
        if (nextListPrefix.isNotEmpty()) {
            val updated =
                buildString(incoming.text.length + nextListPrefix.length) {
                    append(incoming.text, 0, insertPos + 1)
                    append(nextListPrefix)
                    append(incoming.text, insertPos + 1, incoming.text.length)
                }
            return TextFieldValue(updated, TextRange(insertPos + 1 + nextListPrefix.length))
        }

        return incoming
    }

    private data class EnclosingInlineSpan(
        val range: IntRange,
        val openDelimiter: String,
        val closeDelimiter: String,
    )

    private fun findEnclosingInlineSpan(
        text: String,
        cursor: Int,
    ): EnclosingInlineSpan? {
        for (m in BOLD_ITALIC_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 3)..(m.range.last + 1 - 3)) {
                return EnclosingInlineSpan(m.range, "***", "***")
            }
        }
        for (m in BOLD_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 2)..(m.range.last + 1 - 2)) {
                return EnclosingInlineSpan(m.range, "**", "**")
            }
        }
        for (m in ITALIC_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 1)..(m.range.last)) {
                return EnclosingInlineSpan(m.range, "*", "*")
            }
        }
        for (m in UNDERLINE_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 2)..(m.range.last + 1 - 2)) {
                return EnclosingInlineSpan(m.range, "++", "++")
            }
        }
        for (m in STRIKETHROUGH_REGEX.findAll(text)) {
            if (cursor in (m.range.first + 2)..(m.range.last + 1 - 2)) {
                return EnclosingInlineSpan(m.range, "~~", "~~")
            }
        }
        for (m in COLOR_REGEX.findAll(text)) {
            val openDelim = "{color:${m.groupValues[1]}}"
            val closeDelim = "{/color}"
            val contentStart = m.range.first + openDelim.length
            val contentEnd = m.range.last + 1 - closeDelim.length
            if (cursor in contentStart..contentEnd) {
                return EnclosingInlineSpan(m.range, openDelim, closeDelim)
            }
        }
        return null
    }

    fun prefillLinkDraft(value: TextFieldValue): LinkDraft {
        val text = value.text
        val selected =
            text.substring(
                value.selection.min.coerceIn(0, text.length),
                value.selection.max.coerceIn(0, text.length),
            )
        return if (
            selected.startsWith("http://", ignoreCase = true) ||
            selected.startsWith("https://", ignoreCase = true)
        ) {
            LinkDraft(label = "", url = selected)
        } else {
            LinkDraft(label = selected, url = "https://")
        }
    }

    fun isValidLinkDraftUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.length > "https://".length ||
            (url.isNotBlank() && !trimmed.equals("https://", ignoreCase = true))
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
        val normalized = normalizeMultilineInlineSpans(text)
        if (normalized != text) return true
        if (BOLD_ITALIC_REGEX.containsMatchIn(normalized)) return true
        if (BOLD_REGEX.containsMatchIn(normalized)) return true
        if (ITALIC_REGEX.containsMatchIn(normalized)) return true
        if (UNDERLINE_REGEX.containsMatchIn(normalized)) return true
        if (STRIKETHROUGH_REGEX.containsMatchIn(normalized)) return true
        if (COLOR_REGEX.containsMatchIn(normalized)) return true
        if (LINK_REGEX.containsMatchIn(normalized)) return true
        return normalized.lineSequence().any { it.startsWith("- ") || NUMBERED_LINE_PREFIX_REGEX.containsMatchIn(it) }
    }

    fun hasRichFormatting(blocks: List<ComposeBlock>): Boolean =
        blocks.any { block ->
            when (block) {
                is ComposeBlock.InlineImage -> true
                is ComposeBlock.PendingInlineImage -> false
                is ComposeBlock.Text -> hasRichFormatting(block.value.text)
            }
        }

    /**
     * Converts the markdown-backed compose body into clean plain text (stripping inline markers
     * and expanding `[label](url)` to `label (url)`).
     */
    fun toPlainText(markdown: String): String {
        var out = normalizeMultilineInlineSpans(markdown)
        out =
            LINK_REGEX.replace(out) { m ->
                val label = m.groupValues[1]
                val url = m.groupValues[2]
                if (label == url) url else "$label ($url)"
            }
        out = COLOR_REGEX.replace(out) { it.groupValues[2] }
        out = BOLD_ITALIC_REGEX.replace(out) { it.groupValues[1] }
        out = BOLD_REGEX.replace(out) { it.groupValues[1] }
        out = ITALIC_REGEX.replace(out) { it.groupValues[1] }
        out = UNDERLINE_REGEX.replace(out) { it.groupValues[1] }
        out = STRIKETHROUGH_REGEX.replace(out) { it.groupValues[1] }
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
     * Converts ordered [ComposeBlock] items into clean plain text, replacing inline image blocks
     * with `[Image: filename]` placeholders so plain-text email clients remain readable.
     */
    fun toPlainText(blocks: List<ComposeBlock>): String {
        val parts = mutableListOf<String>()
        for (block in blocks) {
            when (block) {
                is ComposeBlock.Text -> {
                    val plain = toPlainText(block.value.text).trimEnd()
                    if (plain.isNotBlank()) {
                        parts.add(plain)
                    }
                }

                is ComposeBlock.InlineImage -> {
                    val name = block.filename.ifBlank { "image" }
                    parts.add("[Image: $name]")
                }

                is ComposeBlock.PendingInlineImage -> {
                    Unit
                }
            }
        }
        return parts.joinToString("\n\n")
    }

    /**
     * Converts the markdown-backed compose body into clean, HTML-escaped email HTML
     * (`<p>`, `<strong>`, `<em>`, `<u>`, `<s>`, `<span style="color:...">`, `<ul><li>`, `<ol><li>`,
     * `<a href>`).
     */
    fun toHtml(
        bodyMarkdown: String,
        signature: String = "",
        includeSentFromFooter: Boolean = false,
        quotedText: String? = null,
        signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    ): String =
        toHtml(
            blocks = listOf(ComposeBlock.Text(value = TextFieldValue(bodyMarkdown))),
            signature = signature,
            includeSentFromFooter = includeSentFromFooter,
            quotedText = quotedText,
            signaturePlacement = signaturePlacement,
        )

    /**
     * Converts ordered [ComposeBlock] items into clean, HTML-escaped email HTML including
     * `cid:` `<img>` tags for [ComposeBlock.InlineImage] blocks.
     */
    fun toHtml(
        blocks: List<ComposeBlock>,
        signature: String = "",
        includeSentFromFooter: Boolean = false,
        quotedText: String? = null,
        signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    ): String {
        val sb = StringBuilder()
        sb.append("<div style=\"font-family:-apple-system,Roboto,sans-serif;font-size:15px;line-height:1.6;\">")

        for (block in blocks) {
            when (block) {
                is ComposeBlock.Text -> {
                    appendMarkdownBlockHtml(sb, block.value.text)
                }

                is ComposeBlock.InlineImage -> {
                    val cid =
                        escapeHtml(
                            block.contentId
                                .trim()
                                .trimStart('<')
                                .trimEnd('>'),
                        )
                    val alt = escapeHtml(block.filename.ifBlank { "image" })
                    sb.append("<p style=\"margin:12px 0;\">")
                    sb.append(
                        "<img src=\"cid:$cid\" alt=\"$alt\" " +
                            "style=\"display:block;width:${block.displaySize.widthCss};max-width:100%;height:auto;border-radius:12px;\" />",
                    )
                    sb.append("</p>")
                }

                is ComposeBlock.PendingInlineImage -> {
                    Unit
                }
            }
        }

        fun appendSignatureAndFooter() {
            if (signature.isNotBlank()) {
                sb.append("<div data-puremail-signature=\"true\" style=\"margin:14px 0 0 0;color:#667085;\">")
                sb.append("<p style=\"margin:0 0 4px 0;\">-- </p>")
                appendMarkdownBlockHtml(sb, signature.trim(), paragraphStyle = "margin:0 0 4px 0;")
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

    private enum class HtmlListKind {
        NONE,
        UNORDERED,
        ORDERED,
    }

    private fun appendMarkdownBlockHtml(
        sb: StringBuilder,
        bodyMarkdown: String,
        paragraphStyle: String = "margin:0 0 10px 0;",
    ) {
        val trimmed = normalizeMultilineInlineSpans(bodyMarkdown).trimEnd()
        if (trimmed.isEmpty()) return
        val lines = trimmed.split('\n')
        var openList = HtmlListKind.NONE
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
            when (openList) {
                HtmlListKind.UNORDERED -> sb.append("</ul>")
                HtmlListKind.ORDERED -> sb.append("</ol>")
                HtmlListKind.NONE -> return
            }
            openList = HtmlListKind.NONE
        }

        for (line in lines) {
            val numberedMatch = NUMBERED_LINE_PREFIX_REGEX.find(line)
            when {
                line.startsWith("- ") -> {
                    flushParagraph()
                    if (openList != HtmlListKind.UNORDERED) {
                        closeListIfOpen()
                        sb.append("<ul style=\"margin:0 0 10px 0;padding-left:20px;\">")
                        openList = HtmlListKind.UNORDERED
                    }
                    sb.append("<li>")
                    sb.append(formatInlineHtml(line.removePrefix("- ")))
                    sb.append("</li>")
                }

                numberedMatch != null -> {
                    flushParagraph()
                    if (openList != HtmlListKind.ORDERED) {
                        closeListIfOpen()
                        sb.append("<ol style=\"margin:0 0 10px 0;padding-left:22px;\">")
                        openList = HtmlListKind.ORDERED
                    }
                    sb.append("<li>")
                    sb.append(formatInlineHtml(line.removePrefix(numberedMatch.value)))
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
     * Parses saved draft HTML into editable markdown body, ordered [ParsedDraftBlock] items
     * (including `cid:` and `data:image/...` inline images), plus any trailing PureMail signature,
     * footer, and `<blockquote>` so reopening a draft restores rich formatting and inline images
     * without duplicating metadata blocks.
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

        val parsedBlocks = parseDraftBlocks(working)
        val bodyMarkdown =
            parsedBlocks
                .filterIsInstance<ParsedDraftBlock.Text>()
                .map { it.markdown }
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
                .ifBlank { fromHtml(working) }

        return ParsedDraftHtml(
            bodyMarkdown = bodyMarkdown,
            signature = signature,
            signaturePlacement = signaturePlacement,
            includeSentFromFooter = includeSentFromFooter,
            quotedText = quotedText,
            blocks = parsedBlocks,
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

    private fun parseDraftBlocks(html: String): List<ParsedDraftBlock> {
        val imgMatches = IMG_TAG_REGEX.findAll(html).toList()
        if (imgMatches.isEmpty()) {
            val md = fromHtml(html)
            return if (md.isBlank()) emptyList() else listOf(ParsedDraftBlock.Text(md))
        }

        val blocks = mutableListOf<ParsedDraftBlock>()
        var cursor = 0
        for (match in imgMatches) {
            val attrs = match.groupValues[1]
            val src = extractHtmlAttr(attrs, "src")?.let(::decodeHtmlEntities)?.trim().orEmpty()
            val isInlineSrc =
                src.startsWith("cid:", ignoreCase = true) ||
                    src.startsWith("data:image/", ignoreCase = true)
            if (!isInlineSrc) continue

            val before = html.substring(cursor, match.range.first)
            val beforeMd = fromHtml(before)
            if (beforeMd.isNotBlank()) {
                blocks.add(ParsedDraftBlock.Text(beforeMd))
            }

            val alt = extractHtmlAttr(attrs, "alt")?.let(::decodeHtmlEntities)?.trim().orEmpty()
            val style = extractHtmlAttr(attrs, "style").orEmpty()
            val widthMatch = STYLE_WIDTH_REGEX.find(style)?.groupValues?.get(1)
            val displaySize = InlineImageDisplaySize.fromWidthCss(widthMatch)
            val filename =
                alt.ifBlank {
                    if (src.startsWith("cid:", ignoreCase = true)) {
                        src.substring(4).substringBefore('@').ifBlank { "inline-image.jpg" }
                    } else {
                        "inline-image.jpg"
                    }
                }
            blocks.add(
                ParsedDraftBlock.InlineImage(
                    src = src,
                    filename = filename,
                    displaySize = displaySize,
                ),
            )
            cursor = match.range.last + 1
        }

        if (cursor < html.length) {
            val afterMd = fromHtml(html.substring(cursor))
            if (afterMd.isNotBlank()) {
                blocks.add(ParsedDraftBlock.Text(afterMd))
            }
        }
        return blocks
    }

    private fun extractHtmlAttr(
        attrs: String,
        attrName: String,
    ): String? {
        val regex = Regex("""(?is)\b$attrName\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        val match = regex.find(attrs) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }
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
     * Converts email HTML (`<p>`, `<br/>`, `<strong>`/`<b>`, `<em>`/`<i>`, `<u>`,
     * `<s>`/`<del>`/`<strike>`, `<span style="color:...">`, `<ul><li>`, `<ol><li>`, `<a href>`)
     * back into compose markdown, falling back cleanly to plain text for unsupported tags from
     * external clients.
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
            COLOR_SPAN_HTML_REGEX.replace(out) { m ->
                val rawColor = m.groupValues[1]
                val inner = m.groupValues[2]
                val resolved = ComposeTextColor.fromHex(rawColor)
                if (inner.isBlank() || resolved == ComposeTextColor.DEFAULT) {
                    inner
                } else {
                    "{color:${resolved.emailHex}}$inner{/color}"
                }
            }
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
            UNDERLINE_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "++$inner++"
            }
        out =
            STRIKETHROUGH_HTML_REGEX.replace(out) { m ->
                val inner = m.groupValues[1]
                if (inner.isBlank()) inner else "~~$inner~~"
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
        out =
            OL_BLOCK_REGEX.replace(out) { m ->
                val items =
                    LI_ITEM_REGEX
                        .findAll(m.groupValues[1])
                        .mapIndexed { idx, itemMatch ->
                            val itemText =
                                itemMatch.groupValues[1]
                                    .replace(BR_HTML_REGEX, "\n")
                                    .replace(HTML_TAG_REGEX, "")
                                    .trim()
                            "${idx + 1}. $itemText"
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
    private val PLAIN_TRAILING_REPLY_QUOTE_REGEX =
        Regex("(?:^|\n\n)((?:On [^\n]+ wrote:|在[^\n]+写道[：:])\n(?:>.*(?:\n|$))+)$")
    private val PLAIN_TRAILING_SENT_FROM_FOOTER_REGEX = Regex("(?i)(?:^|\n\n)Sent from PureMail$")
    private val COLOR_SPAN_HTML_REGEX =
        Regex("(?is)<span\\b[^>]*style\\s*=\\s*[\"'][^\"']*color\\s*:\\s*(#[0-9a-f]{6})[^\"']*[\"'][^>]*>(.*?)</span>")
    private val STRONG_EM_HTML_REGEX = Regex("(?is)<(?:strong|b)\\b[^>]*>\\s*<(?:em|i)\\b[^>]*>(.*?)</(?:em|i)>\\s*</(?:strong|b)>")
    private val EM_STRONG_HTML_REGEX = Regex("(?is)<(?:em|i)\\b[^>]*>\\s*<(?:strong|b)\\b[^>]*>(.*?)</(?:strong|b)>\\s*</(?:em|i)>")
    private val BOLD_HTML_REGEX = Regex("(?is)<(?:strong|b)\\b[^>]*>(.*?)</(?:strong|b)>")
    private val ITALIC_HTML_REGEX = Regex("(?is)<(?:em|i)\\b[^>]*>(.*?)</(?:em|i)>")
    private val UNDERLINE_HTML_REGEX = Regex("(?is)<u\\b[^>]*>(.*?)</u>")
    private val STRIKETHROUGH_HTML_REGEX = Regex("(?is)<(?:s|del|strike)\\b[^>]*>(.*?)</(?:s|del|strike)>")
    private val LINK_HTML_REGEX = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
    private val UL_BLOCK_REGEX = Regex("(?is)<ul\\b[^>]*>(.*?)</ul>")
    private val OL_BLOCK_REGEX = Regex("(?is)<ol\\b[^>]*>(.*?)</ol>")
    private val LI_ITEM_REGEX = Regex("(?is)<li\\b[^>]*>(.*?)</li>")
    private val IMG_TAG_REGEX = Regex("(?is)<img\\b([^>]*)/?>")
    private val STYLE_WIDTH_REGEX = Regex("(?i)\\bwidth\\s*:\\s*([^;\"']+)")
    private val BR_HTML_REGEX = Regex("(?i)<br\\s*/?>")
    private val P_BOUNDARY_REGEX = Regex("(?i)</p>\\s*<p\\b[^>]*>")
    private val DIV_BOUNDARY_REGEX = Regex("(?i)</div>\\s*<div\\b[^>]*>")
    private val BLOCK_CLOSE_REGEX = Regex("(?i)</(?:p|div|h[1-6]|tr)>")
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(?:x([0-9a-fA-F]+)|([0-9]+));")
    private val EXCESS_NEWLINES_REGEX = Regex("\n{3,}")
    private val MULTILINE_COLOR_REGEX = Regex("""\{color:(#[0-9A-Fa-f]{6})\}([^{}]*?)\{/color\}""")
    private val MULTILINE_BOLD_ITALIC_REGEX = Regex("""\*\*\*([^*]+?)\*\*\*""")
    private val MULTILINE_BOLD_REGEX = Regex("""(?<!\*)\*\*([^*]+?)\*\*(?!\*)""")
    private val MULTILINE_ITALIC_REGEX = Regex("""(?<!\*)\*([^*]+?)\*(?!\*)""")
    private val MULTILINE_UNDERLINE_REGEX = Regex("""(?<!\+)\+\+([^+]+?)\+\+(?!\+)""")
    private val MULTILINE_STRIKETHROUGH_REGEX = Regex("""(?<!~)~~([^~]+?)~~(?!~)""")

    private fun normalizeMultilineInlineSpans(markdown: String): String {
        if (markdown.indexOf('\n') < 0) return markdown
        val hasCandidate =
            markdown.indexOf('{') >= 0 ||
                markdown.indexOf('*') >= 0 ||
                markdown.indexOf('+') >= 0 ||
                markdown.indexOf('~') >= 0
        if (!hasCandidate) return markdown

        var out = markdown
        if (out.indexOf('{') >= 0) {
            out =
                MULTILINE_COLOR_REGEX.replace(out) { m ->
                    val inner = m.groupValues[2]
                    if (inner.indexOf('\n') < 0) {
                        m.value
                    } else {
                        val hex = m.groupValues[1]
                        val startsAtLineBoundary = m.range.first == 0 || out[m.range.first - 1] == '\n'
                        splitMultilineSpanPerLine(
                            inner = inner,
                            openDelim = "{color:$hex}",
                            closeDelim = "{/color}",
                            startsAtLineBoundary = startsAtLineBoundary,
                        )
                    }
                }
        }
        if (out.indexOf('*') >= 0) {
            out = normalizeMultilineSymmetricSpan(out, MULTILINE_BOLD_ITALIC_REGEX, "***")
            out = normalizeMultilineSymmetricSpan(out, MULTILINE_BOLD_REGEX, "**")
            out = normalizeMultilineSymmetricSpan(out, MULTILINE_ITALIC_REGEX, "*")
        }
        if (out.indexOf('+') >= 0) {
            out = normalizeMultilineSymmetricSpan(out, MULTILINE_UNDERLINE_REGEX, "++")
        }
        if (out.indexOf('~') >= 0) {
            out = normalizeMultilineSymmetricSpan(out, MULTILINE_STRIKETHROUGH_REGEX, "~~")
        }
        return out
    }

    private fun normalizeMultilineSymmetricSpan(
        text: String,
        regex: Regex,
        delim: String,
    ): String =
        regex.replace(text) { m ->
            val inner = m.groupValues[1]
            if (inner.indexOf('\n') < 0 || inner.first().isWhitespace() || inner.last().isWhitespace()) {
                m.value
            } else {
                val startsAtLineBoundary = m.range.first == 0 || text[m.range.first - 1] == '\n'
                splitMultilineSpanPerLine(
                    inner = inner,
                    openDelim = delim,
                    closeDelim = delim,
                    startsAtLineBoundary = startsAtLineBoundary,
                )
            }
        }

    private fun splitMultilineSpanPerLine(
        inner: String,
        openDelim: String,
        closeDelim: String,
        startsAtLineBoundary: Boolean,
    ): String =
        inner
            .split('\n')
            .mapIndexed { idx, line ->
                val (prefix, body) = splitLineListPrefix(line, isAtLineStart = idx > 0 || startsAtLineBoundary)
                if (body.isBlank()) {
                    prefix + body
                } else {
                    "$prefix$openDelim$body$closeDelim"
                }
            }.joinToString("\n")

    private fun splitLineListPrefix(
        line: String,
        isAtLineStart: Boolean,
    ): Pair<String, String> {
        if (!isAtLineStart) return "" to line
        if (line.startsWith("- ")) return "- " to line.substring(2)
        val numbered = NUMBERED_LINE_PREFIX_REGEX.find(line)
        if (numbered != null) return numbered.value to line.substring(numbered.value.length)
        return "" to line
    }

    private fun formatInlineHtml(line: String): String {
        val escaped = escapeHtml(line)
        var out =
            LINK_REGEX.replace(escaped) { m ->
                val label = m.groupValues[1]
                val url = m.groupValues[2]
                """<a href="$url">$label</a>"""
            }
        out =
            COLOR_REGEX.replace(out) { m ->
                val hex = m.groupValues[1]
                val inner = m.groupValues[2]
                """<span style="color:$hex;">$inner</span>"""
            }
        out = BOLD_ITALIC_REGEX.replace(out) { m -> "<strong><em>${m.groupValues[1]}</em></strong>" }
        out = BOLD_REGEX.replace(out) { m -> "<strong>${m.groupValues[1]}</strong>" }
        out = ITALIC_REGEX.replace(out) { m -> "<em>${m.groupValues[1]}</em>" }
        out = UNDERLINE_REGEX.replace(out) { m -> "<u>${m.groupValues[1]}</u>" }
        out = STRIKETHROUGH_REGEX.replace(out) { m -> "<s>${m.groupValues[1]}</s>" }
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

    private fun toggleStarDelimiter(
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
                    beforeOk && afterOk && countLeadingChar(text, start, '*') % 2 == 1 && countTrailingChar(text, start, '*') % 2 == 1
                } else {
                    beforeOk && afterOk && countLeadingChar(text, start, '*') >= 2 && countTrailingChar(text, start, '*') >= 2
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
        if (selected.contains('\n')) {
            return toggleDelimiterMultiline(text, start, end, selected, delim)
        }
        val leadingStars = countLeadingChar(text, start, '*')
        val trailingStars = countTrailingChar(text, end, '*')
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

    private fun toggleSymmetricDelimiter(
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
            if (beforeOk && afterOk) {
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
        if (selected.contains('\n')) {
            return toggleDelimiterMultiline(text, start, end, selected, delim)
        }
        val hasOuter =
            start >= dLen &&
                end + dLen <= text.length &&
                text.substring(start - dLen, start) == delim &&
                text.substring(end, end + dLen) == delim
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

    private fun toggleDelimiterMultiline(
        text: String,
        start: Int,
        end: Int,
        selected: String,
        delim: String,
    ): TextFieldValue {
        val startsAtLineBoundary = start == 0 || text[start - 1] == '\n'
        val splitLines =
            selected.split('\n').mapIndexed { idx, line ->
                splitLineListPrefix(line, isAtLineStart = idx > 0 || startsAtLineBoundary)
            }
        val nonBlankBodies = splitLines.map { it.second }.filter { it.isNotBlank() }
        if (nonBlankBodies.isEmpty()) {
            return TextFieldValue(text, TextRange(start, end))
        }

        val allWrapped = nonBlankBodies.all { isBodyWrappedInDelimiter(it, delim) }
        val dLen = delim.length
        val replaced =
            splitLines
                .map { (prefix, body) ->
                    if (body.isBlank()) {
                        prefix + body
                    } else if (allWrapped) {
                        prefix + body.substring(dLen, body.length - dLen)
                    } else if (isBodyWrappedInDelimiter(body, delim)) {
                        prefix + body
                    } else {
                        "$prefix$delim$body$delim"
                    }
                }.joinToString("\n")

        val updated = text.replaceRange(start, end, replaced)
        return TextFieldValue(updated, TextRange(start, start + replaced.length))
    }

    private fun isBodyWrappedInDelimiter(
        body: String,
        delim: String,
    ): Boolean =
        when (delim) {
            "**" -> BOLD_ITALIC_REGEX.matchEntire(body) != null || BOLD_REGEX.matchEntire(body) != null
            "*" -> BOLD_ITALIC_REGEX.matchEntire(body) != null || ITALIC_REGEX.matchEntire(body) != null
            "++" -> UNDERLINE_REGEX.matchEntire(body) != null
            "~~" -> STRIKETHROUGH_REGEX.matchEntire(body) != null
            else -> body.length > delim.length * 2 && body.startsWith(delim) && body.endsWith(delim)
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
                lines.map { line ->
                    val withoutNumber = NUMBERED_LINE_PREFIX_REGEX.replaceFirst(line, "")
                    if (withoutNumber.startsWith("- ")) withoutNumber else "- $withoutNumber"
                }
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

    private fun toggleNumberedList(value: TextFieldValue): TextFieldValue {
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
        val allNumbered = lines.all { NUMBERED_LINE_PREFIX_REGEX.containsMatchIn(it) }

        val newLines =
            if (allNumbered) {
                lines.map { NUMBERED_LINE_PREFIX_REGEX.replaceFirst(it, "") }
            } else {
                lines.mapIndexed { idx, line ->
                    val stripped = NUMBERED_LINE_PREFIX_REGEX.replaceFirst(line.removePrefix("- "), "")
                    "${idx + 1}. $stripped"
                }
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

    private fun countLeadingChar(
        text: String,
        pos: Int,
        ch: Char,
    ): Int {
        var count = 0
        var i = pos - 1
        while (i >= 0 && text[i] == ch) {
            count++
            i--
        }
        return count
    }

    private fun countTrailingChar(
        text: String,
        pos: Int,
        ch: Char,
    ): Int {
        var count = 0
        var i = pos
        while (i < text.length && text[i] == ch) {
            count++
            i++
        }
        return count
    }

    private fun isInsideBoldItalic(
        text: String,
        cursor: Int,
    ): Boolean {
        if (countLeadingChar(text, cursor, '*') >= 3 && countTrailingChar(text, cursor, '*') >= 3) {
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
        if (countLeadingChar(text, cursor, '*') >= 2 && countTrailingChar(text, cursor, '*') >= 2) {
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
        if (countLeadingChar(text, cursor, '*') % 2 == 1 && countTrailingChar(text, cursor, '*') % 2 == 1) {
            return true
        }
        return ITALIC_REGEX.findAll(text).any { match ->
            cursor >= match.range.first + 1 && cursor <= match.range.last
        }
    }

    private fun isInsideDoubleCharDelimiter(
        text: String,
        cursor: Int,
        ch: Char,
        regex: Regex,
    ): Boolean {
        if (countLeadingChar(text, cursor, ch) >= 2 && countTrailingChar(text, cursor, ch) >= 2) {
            return true
        }
        return regex.findAll(text).any { match ->
            cursor >= match.range.first + 2 && cursor <= match.range.last + 1 - 2
        }
    }

    private fun activeTextColor(
        text: String,
        cursor: Int,
    ): ComposeTextColor {
        val match =
            COLOR_REGEX.findAll(text).firstOrNull { m ->
                val contentGroup = m.groups[2] ?: return@firstOrNull false
                cursor >= contentGroup.range.first && cursor <= contentGroup.range.last + 1
            } ?: return ComposeTextColor.DEFAULT
        return ComposeTextColor.fromHex(match.groupValues[1])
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

internal data class ComposeMarkdownTransformPlan(
    val edits: List<ComposeMarkdownEdit>,
    val spans: List<ComposeMarkdownSpan>,
)

internal data class ComposeMarkdownOutput(
    val text: String,
    val edits: List<ComposeMarkdownEdit>,
    val spans: List<ComposeMarkdownSpan>,
)

/**
 * WYSIWYG [OutputTransformation] that:
 * - Hides matched `***bold+italic***`, `**bold**`, `*italic*`, `++underline++`,
 *   `~~strikethrough~~`, and `{color:#HEX}...{/color}` delimiters
 * - Applies **bold** (`FontWeight.Bold`), CJK-compatible *italic*
 *   (`FontStyle.Italic` + `TextGeometricTransform(skewX = -0.22f)`), underline, strikethrough,
 *   and preset text colors
 * - Renders `- ` at line start as a clean colored bullet `• ` and styles `1. ` numbered prefixes
 * - Highlights `[label](url)` with primary underlined label and muted URL syntax
 */
class ComposeMarkdownOutputTransformation(
    private val linkColor: Color,
    private val markerColor: Color,
    private val isDarkTheme: Boolean = false,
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
    private val underlineStyle = SpanStyle(textDecoration = TextDecoration.Underline)
    private val strikethroughStyle = SpanStyle(textDecoration = TextDecoration.LineThrough)
    private val markerStyle = SpanStyle(color = markerColor)
    private val linkStyle =
        SpanStyle(
            color = linkColor,
            textDecoration = TextDecoration.Underline,
        )
    private val bulletStyle = SpanStyle(color = linkColor, fontWeight = FontWeight.Bold)

    override fun TextFieldBuffer.transformOutput() {
        val plan = computeTransformPlan(originalText.toString())
        for (edit in plan.edits) {
            replace(edit.start, edit.end, edit.replacement)
        }
        for (span in plan.spans) {
            if (span.start < span.end) {
                addStyle(span.style, span.start, span.end)
            }
        }
    }

    internal fun computeOutput(raw: String): ComposeMarkdownOutput {
        val plan = computeTransformPlan(raw)
        if (plan.edits.isEmpty()) {
            return ComposeMarkdownOutput(raw, plan.edits, plan.spans)
        }
        val out = StringBuilder(raw)
        for (edit in plan.edits) {
            out.replace(edit.start, edit.end, edit.replacement)
        }
        return ComposeMarkdownOutput(
            text = out.toString(),
            edits = plan.edits,
            spans = plan.spans,
        )
    }

    internal fun computeTransformPlan(raw: String): ComposeMarkdownTransformPlan {
        if (raw.isEmpty()) {
            return EMPTY_PLAN
        }

        val hasAsterisk = raw.indexOf('*') >= 0
        val hasPlus = raw.indexOf('+') >= 0
        val hasTilde = raw.indexOf('~') >= 0
        val hasBrace = raw.indexOf('{') >= 0
        val hasBracket = raw.indexOf('[') >= 0
        val hasBullet = raw.startsWith("- ") || raw.indexOf("\n- ") >= 0
        val hasNumbered = hasNumberedListLine(raw)
        if (!hasAsterisk && !hasPlus && !hasTilde && !hasBrace && !hasBracket && !hasBullet && !hasNumbered) {
            return EMPTY_PLAN
        }

        val boldItalicMatches = if (hasAsterisk) ComposeRichText.BOLD_ITALIC_REGEX.findAll(raw).toList() else emptyList()
        val boldMatches = if (hasAsterisk) ComposeRichText.BOLD_REGEX.findAll(raw).toList() else emptyList()
        val italicMatches = if (hasAsterisk) ComposeRichText.ITALIC_REGEX.findAll(raw).toList() else emptyList()
        val underlineMatches = if (hasPlus) ComposeRichText.UNDERLINE_REGEX.findAll(raw).toList() else emptyList()
        val strikeMatches = if (hasTilde) ComposeRichText.STRIKETHROUGH_REGEX.findAll(raw).toList() else emptyList()
        val colorMatches = if (hasBrace) ComposeRichText.COLOR_REGEX.findAll(raw).toList() else emptyList()
        val linkMatches = if (hasBracket) ComposeRichText.LINK_REGEX.findAll(raw).toList() else emptyList()

        val hasHiddenDelimiters =
            boldItalicMatches.isNotEmpty() ||
                boldMatches.isNotEmpty() ||
                italicMatches.isNotEmpty() ||
                underlineMatches.isNotEmpty() ||
                strikeMatches.isNotEmpty() ||
                colorMatches.isNotEmpty()

        val hidden = if (hasHiddenDelimiters) BooleanArray(raw.length) else null
        val spans = mutableListOf<Triple<Int, Int, SpanStyle>>()

        if (hidden != null) {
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
            for (m in underlineMatches) {
                val s = m.range.first
                val e = m.range.last + 1
                if (!hidden[s] && !hidden[e - 1]) {
                    hidden[s] = true
                    hidden[s + 1] = true
                    hidden[e - 2] = true
                    hidden[e - 1] = true
                    spans.add(Triple(s + 2, e - 2, underlineStyle))
                }
            }
            for (m in strikeMatches) {
                val s = m.range.first
                val e = m.range.last + 1
                if (!hidden[s] && !hidden[e - 1]) {
                    hidden[s] = true
                    hidden[s + 1] = true
                    hidden[e - 2] = true
                    hidden[e - 1] = true
                    spans.add(Triple(s + 2, e - 2, strikethroughStyle))
                }
            }
            for (m in colorMatches) {
                val s = m.range.first
                val e = m.range.last + 1
                val contentGroup = m.groups[2] ?: continue
                val cs = contentGroup.range.first
                val ce = contentGroup.range.last + 1
                for (i in s until cs) hidden[i] = true
                for (i in ce until e) hidden[i] = true
                val resolvedColor = ComposeTextColor.fromHex(m.groupValues[1])
                if (resolvedColor != ComposeTextColor.DEFAULT && cs < ce) {
                    spans.add(Triple(cs, ce, SpanStyle(color = resolvedColor.swatchColor(isDarkTheme))))
                }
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

        // Detect `- ` bullets and `1. ` numbered prefixes at line starts without per-line substrings
        val bulletIndices = if (hasBullet) ArrayList<Int>() else null
        if (bulletIndices != null || hasNumbered) {
            var linePos = 0
            while (linePos < raw.length) {
                val nextNl = raw.indexOf('\n', linePos)
                val lineEnd = if (nextNl < 0) raw.length else nextNl
                if (bulletIndices != null && raw.startsWith("- ", startIndex = linePos)) {
                    bulletIndices.add(linePos)
                    spans.add(Triple(linePos, linePos + 1, bulletStyle))
                } else if (hasNumbered) {
                    val prefixLen = ComposeRichText.numberedListPrefixLength(raw, linePos, lineEnd)
                    if (prefixLen > 0) {
                        spans.add(Triple(linePos, linePos + prefixLen - 1, bulletStyle))
                    }
                }
                if (nextNl < 0) break
                linePos = nextNl + 1
            }
        }

        val origToTrans: IntArray?
        val transformedLength: Int
        if (hidden != null) {
            val map = IntArray(raw.length + 1)
            var tIdx = 0
            for (i in raw.indices) {
                map[i] = tIdx
                if (!hidden[i]) {
                    tIdx++
                }
            }
            map[raw.length] = tIdx
            origToTrans = map
            transformedLength = tIdx
        } else {
            origToTrans = null
            transformedLength = raw.length
        }

        val edits: List<ComposeMarkdownEdit> =
            if (hidden == null && (bulletIndices == null || bulletIndices.isEmpty())) {
                emptyList()
            } else {
                val editList = ArrayList<ComposeMarkdownEdit>()
                if (hidden != null) {
                    var runStart = -1
                    for (i in raw.indices) {
                        if (hidden[i]) {
                            if (runStart < 0) runStart = i
                        } else if (runStart >= 0) {
                            editList.add(ComposeMarkdownEdit(runStart, i, ""))
                            runStart = -1
                        }
                    }
                    if (runStart >= 0) {
                        editList.add(ComposeMarkdownEdit(runStart, raw.length, ""))
                    }
                }
                if (bulletIndices != null) {
                    for (pos in bulletIndices) {
                        editList.add(ComposeMarkdownEdit(pos, pos + 1, "•"))
                    }
                }
                editList.sortByDescending { it.start }
                editList
            }

        val transformedSpans = ArrayList<ComposeMarkdownSpan>(spans.size)
        for ((origStart, origEnd, style) in spans) {
            val clampedStart = origStart.coerceIn(0, raw.length)
            val clampedEnd = origEnd.coerceIn(0, raw.length)
            val ts = origToTrans?.get(clampedStart) ?: clampedStart
            val te = origToTrans?.get(clampedEnd) ?: clampedEnd
            if (ts < te) {
                transformedSpans.add(ComposeMarkdownSpan(ts, te, style))
            }
        }

        // Dim any remaining unmatched `*` markers so empty `**` / `*` pairs stay unobtrusive
        if (hasAsterisk) {
            var idx = raw.indexOf('*')
            while (idx >= 0) {
                if (hidden == null || !hidden[idx]) {
                    val ts = origToTrans?.get(idx) ?: idx
                    if (ts < transformedLength) {
                        transformedSpans.add(ComposeMarkdownSpan(ts, ts + 1, markerStyle))
                    }
                }
                idx = raw.indexOf('*', idx + 1)
            }
        }

        return ComposeMarkdownTransformPlan(
            edits = edits,
            spans = transformedSpans,
        )
    }

    private fun hasNumberedListLine(raw: String): Boolean {
        var linePos = 0
        val len = raw.length
        while (linePos < len) {
            if (raw[linePos] in '0'..'9') {
                var i = linePos + 1
                while (i < len && raw[i] in '0'..'9') {
                    i++
                }
                if (i + 1 < len && raw[i] == '.' && raw[i + 1] == ' ') {
                    return true
                }
            }
            val nextNl = raw.indexOf('\n', linePos)
            if (nextNl < 0) break
            linePos = nextNl + 1
        }
        return false
    }

    private companion object {
        val EMPTY_PLAN = ComposeMarkdownTransformPlan(emptyList(), emptyList())
    }
}
