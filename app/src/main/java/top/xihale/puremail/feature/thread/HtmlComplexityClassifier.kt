package top.xihale.puremail.feature.thread

/**
 * Fast, zero-dependency classifier that decides whether an HTML email body can be
 * rendered natively with Compose [androidx.compose.ui.text.AnnotatedString.fromHtml]
 * instead of instantiating a WebView.
 */
object HtmlComplexityClassifier {
    private val COMPLEX_TAG_REGEX =
        Regex(
            pattern = "<(?:table|img|style|svg|canvas|video|audio|iframe|object|embed|form|script|center|pre|code|hr)(?=[\\s/>]|$)",
            option = RegexOption.IGNORE_CASE,
        )

    private val COMPLEX_ATTR_REGEX =
        Regex(
            pattern = "\\b(?:style|bgcolor|background|align)\\s*=",
            option = RegexOption.IGNORE_CASE,
        )

    private val FONT_COLOR_REGEX =
        Regex(
            pattern = "<font\\b[^>]*\\bcolor\\s*=",
            option = RegexOption.IGNORE_CASE,
        )

    private val EMBEDDED_IMAGE_REGEX =
        Regex(
            pattern = "(?:data:image/|cid:)",
            option = RegexOption.IGNORE_CASE,
        )

    /**
     * Returns `true` when [html] contains only simple rich-text markup (paragraphs,
     * line breaks, bold/italic/underline/strike, links, blockquotes, lists, headings,
     * basic div/span) and none of the complex layout, media, code/pre, or inline
     * styling constructs that require WebView rendering.
     */
    fun canRenderNatively(html: String): Boolean {
        if (html.isBlank()) return true
        if (COMPLEX_TAG_REGEX.containsMatchIn(html)) return false
        if (COMPLEX_ATTR_REGEX.containsMatchIn(html)) return false
        if (FONT_COLOR_REGEX.containsMatchIn(html)) return false
        if (EMBEDDED_IMAGE_REGEX.containsMatchIn(html)) return false
        return true
    }
}
