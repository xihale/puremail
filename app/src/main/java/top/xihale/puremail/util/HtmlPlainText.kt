package top.xihale.puremail.util

internal object HtmlPlainText {
    enum class BlockTagMode {
        /** Replaces opening and closing block tags (including `<hr>` and `<br>`) with newlines. */
        OPEN_AND_CLOSE,

        /** Replaces `<br>` and closing block/table tags (`</td>`, `</th>`, `</table>`, etc.) with newlines. */
        CLOSING_AND_TABLE,
    }

    private val NON_VISIBLE_BLOCK_REGEX =
        Regex(
            """(?is)<!--.*?-->|<head\b[^>]*>.*?</head>|<style\b[^>]*>.*?</style>|<script\b[^>]*>.*?</script>""",
        )
    private val OPEN_AND_CLOSE_BLOCK_TAG_REGEX =
        Regex(
            """(?i)</?(?:p|div|br|li|tr|h[1-6]|blockquote|section|article|header|footer|hr)\b[^>]*>""",
        )
    private val CLOSING_AND_TABLE_BLOCK_TAG_REGEX =
        Regex(
            """(?i)<br\s*/?>|</(?:p|div|tr|td|th|li|h[1-6]|section|article|header|footer|table|blockquote)>""",
        )
    private val INLINE_TAG_REGEX = Regex("""<[^>]+>""")
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(?:[xX]([0-9a-fA-F]+)|([0-9]+));""")
    private val HORIZONTAL_WHITESPACE_REGEX = Regex("""[ \t\r\u200B\u200C\u200D\uFEFF]+""")
    private val LEADING_LINE_SPACE_REGEX = Regex("""\n[ \t]+""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    fun stripToPlainText(
        rawHtml: String,
        maxRawChars: Int? = null,
        maxOutputChars: Int? = null,
        inlineTagReplacement: String = " ",
        blockTagMode: BlockTagMode = BlockTagMode.OPEN_AND_CLOSE,
    ): String {
        if (rawHtml.isEmpty()) return ""
        if (maxRawChars != null && maxRawChars <= 0) return ""
        if (maxOutputChars != null && maxOutputChars <= 0) return ""

        val bounded =
            if (maxRawChars != null && rawHtml.length > maxRawChars) {
                rawHtml.substring(0, maxRawChars)
            } else {
                rawHtml
            }
        val blockTagRegex =
            when (blockTagMode) {
                BlockTagMode.OPEN_AND_CLOSE -> OPEN_AND_CLOSE_BLOCK_TAG_REGEX
                BlockTagMode.CLOSING_AND_TABLE -> CLOSING_AND_TABLE_BLOCK_TAG_REGEX
            }
        var cleaned = NON_VISIBLE_BLOCK_REGEX.replace(bounded, " ")
        cleaned = blockTagRegex.replace(cleaned, "\n")
        cleaned = INLINE_TAG_REGEX.replace(cleaned, inlineTagReplacement)
        cleaned = decodeHtmlEntities(cleaned)
        val normalized =
            cleaned
                .replace('\u00A0', ' ')
                .replace(HORIZONTAL_WHITESPACE_REGEX, " ")
                .replace(LEADING_LINE_SPACE_REGEX, "\n")
                .replace(EXCESS_NEWLINES_REGEX, "\n\n")
                .trim()
        return if (maxOutputChars != null && normalized.length > maxOutputChars) {
            normalized.substring(0, maxOutputChars)
        } else {
            normalized
        }
    }

    fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        val named =
            input
                .replace("&nbsp;", " ", ignoreCase = true)
                .replace("&amp;", "&", ignoreCase = true)
                .replace("&lt;", "<", ignoreCase = true)
                .replace("&gt;", ">", ignoreCase = true)
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true)
        return NUMERIC_ENTITY_REGEX.replace(named) { match ->
            val hex = match.groupValues[1]
            val dec = match.groupValues[2]
            val codePoint = if (hex.isNotEmpty()) hex.toIntOrNull(16) else dec.toIntOrNull(10)
            if (codePoint != null && codePoint in 32..0xFFFF) {
                codePoint.toChar().toString()
            } else {
                " "
            }
        }
    }
}
