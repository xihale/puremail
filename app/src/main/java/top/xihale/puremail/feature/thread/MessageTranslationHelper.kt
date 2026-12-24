package top.xihale.puremail.feature.thread

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import top.xihale.puremail.util.HtmlPlainText

internal object MessageTranslationHelper {
    internal const val MAX_TRANSLATION_CHARS = 12_000
    private const val MAX_RAW_HTML_CHARS = 120_000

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

    internal fun stripHtmlForTranslation(rawHtml: String): String =
        HtmlPlainText.stripToPlainText(
            rawHtml = rawHtml,
            maxRawChars = MAX_RAW_HTML_CHARS,
            inlineTagReplacement = " ",
            blockTagMode = HtmlPlainText.BlockTagMode.OPEN_AND_CLOSE,
        )
}
