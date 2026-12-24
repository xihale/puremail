package top.xihale.puremail.feature.thread

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent

internal object MessageTranslationHelper {
    internal const val MAX_TRANSLATION_CHARS = 12_000
    private const val MAX_RAW_HTML_CHARS = 120_000

    private val HTML_HEAD_STYLE_SCRIPT_COMMENT_REGEX =
        Regex(
            """(?is)<!--.*?-->|<head\b[^>]*>.*?</head>|<style\b[^>]*>.*?</style>|<script\b[^>]*>.*?</script>""",
        )
    private val HTML_BLOCK_TAG_REGEX =
        Regex(
            """(?i)</?(?:p|div|br|li|tr|h[1-6]|blockquote|section|article|header|footer|hr)\b[^>]*>""",
        )
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val HTML_NUMERIC_ENTITY_REGEX = Regex("""&#(?:[xX]([0-9a-fA-F]+)|([0-9]+));""")
    private val HORIZONTAL_WHITESPACE_REGEX = Regex("""[ \t\r\u200B\u200C\u200D\uFEFF]+""")
    private val LEADING_LINE_SPACE_REGEX = Regex("""\n[ \t]+""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    /**
     * Builds a bounded plain-text payload suitable for external translation intents.
     * Avoids Binder `TransactionTooLargeException` by capping length at [MAX_TRANSLATION_CHARS].
     */
    fun extractTranslationText(
        subject: String?,
        bodyText: String?,
        bodyHtml: String?,
    ): String {
        val rawBody =
            when {
                !bodyText.isNullOrBlank() -> bodyText.trim()
                !bodyHtml.isNullOrBlank() -> stripHtmlForTranslation(bodyHtml)
                else -> ""
            }
        if (rawBody.isBlank()) return ""

        val cleanSubject = subject?.trim().orEmpty()
        val combined =
            if (cleanSubject.isNotEmpty() && !rawBody.startsWith(cleanSubject)) {
                "$cleanSubject\n\n$rawBody"
            } else {
                rawBody
            }
        return if (combined.length > MAX_TRANSLATION_CHARS) {
            combined.substring(0, MAX_TRANSLATION_CHARS)
        } else {
            combined
        }
    }

    /**
     * Delegates translation to an installed system or third-party app with zero SDK dependencies.
     * Merges `ACTION_PROCESS_TEXT` (`text/plain`, supported by most translation/dictionary apps)
     * with any additional `ACTION_TRANSLATE` apps not already present; falls back to
     * `ACTION_SEND` (`text/plain`) only when neither returns any candidates.
     */
    fun launchExternalTranslation(
        context: Context,
        text: String,
        chooserTitle: String,
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false

        val pm = context.packageManager

        val processTextIntent =
            Intent(Intent.ACTION_PROCESS_TEXT).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_PROCESS_TEXT, trimmed)
                putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
            }
        val translateIntent =
            Intent(Intent.ACTION_TRANSLATE).apply {
                putExtra(Intent.EXTRA_TEXT, trimmed)
            }

        val processTextActivities = pm.queryIntentActivities(processTextIntent, 0)
        val translateActivities = pm.queryIntentActivities(translateIntent, 0)

        if (processTextActivities.isNotEmpty()) {
            val processTextPackages =
                processTextActivities
                    .mapTo(HashSet()) { it.activityInfo.packageName }
            val extraTranslateIntents =
                selectUniqueTranslateActivities(
                    translatePackagesAndNames =
                        translateActivities.map {
                            it.activityInfo.packageName to it.activityInfo.name
                        },
                    existingPackages = processTextPackages,
                ).map { (pkg, cls) ->
                    Intent(translateIntent).setClassName(pkg, cls)
                }
            return startChooserSafely(
                context = context,
                target = processTextIntent,
                chooserTitle = chooserTitle,
                extraInitialIntents = extraTranslateIntents,
            )
        }

        if (translateActivities.isNotEmpty()) {
            return startChooserSafely(context, translateIntent, chooserTitle)
        }

        val sendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, trimmed)
            }
        return startChooserSafely(context, sendIntent, chooserTitle)
    }

    internal fun selectUniqueTranslateActivities(
        translatePackagesAndNames: List<Pair<String, String>>,
        existingPackages: Set<String>,
    ): List<Pair<String, String>> {
        val seenPackages = existingPackages.toMutableSet()
        return translatePackagesAndNames.filter { (pkg, _) -> seenPackages.add(pkg) }
    }

    private fun startChooserSafely(
        context: Context,
        target: Intent,
        chooserTitle: String,
        extraInitialIntents: List<Intent> = emptyList(),
    ): Boolean =
        try {
            val chooser =
                Intent.createChooser(target, chooserTitle).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (extraInitialIntents.isNotEmpty()) {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, extraInitialIntents.toTypedArray())
                    }
                }
            context.startActivity(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }

    internal fun stripHtmlForTranslation(rawHtml: String): String {
        val bounded =
            if (rawHtml.length > MAX_RAW_HTML_CHARS) {
                rawHtml.substring(0, MAX_RAW_HTML_CHARS)
            } else {
                rawHtml
            }
        var cleaned = HTML_HEAD_STYLE_SCRIPT_COMMENT_REGEX.replace(bounded, " ")
        cleaned = HTML_BLOCK_TAG_REGEX.replace(cleaned, "\n")
        cleaned = HTML_TAG_REGEX.replace(cleaned, " ")
        cleaned = decodeHtmlEntities(cleaned)
        return cleaned
            .replace('\u00A0', ' ')
            .replace(HORIZONTAL_WHITESPACE_REGEX, " ")
            .replace(LEADING_LINE_SPACE_REGEX, "\n")
            .replace(EXCESS_NEWLINES_REGEX, "\n\n")
            .trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        val named =
            input
                .replace("&nbsp;", " ", ignoreCase = true)
                .replace("&amp;", "&", ignoreCase = true)
                .replace("&lt;", "<", ignoreCase = true)
                .replace("&gt;", ">", ignoreCase = true)
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true)
        return HTML_NUMERIC_ENTITY_REGEX.replace(named) { match ->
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
