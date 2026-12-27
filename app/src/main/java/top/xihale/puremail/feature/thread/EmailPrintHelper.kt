package top.xihale.puremail.feature.thread

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Build
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.formatFullDateTime
import java.io.ByteArrayInputStream
import java.util.Locale

@Immutable
data class PrintableMessage(
    val subject: String,
    val from: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val receivedAt: Double,
    val htmlBody: String?,
    val textBody: String,
    val attachments: List<Attachment> = emptyList(),
    val allowRemoteImages: Boolean = false,
)

/**
 * Formats one or more email messages into a light-mode HTML print document and hands it off
 * to Android [PrintManager] via a sandboxed offscreen [WebView].
 */
object EmailPrintHelper {
    private const val MAX_JOB_NAME_LENGTH = 80
    private const val DEFAULT_JOB_NAME = "PureMail"

    private val CONTROL_AND_INVALID_JOB_CHARS = Regex("[\\p{Cntrl}/\\\\:*?\"<>|]+")
    private val WHITESPACE_RUN = Regex("\\s+")
    private val DANGEROUS_PAIRED_TAG_REGEX =
        Regex(
            pattern = "<(script|iframe|object|embed|applet|title)\\b[^>]*>[\\s\\S]*?</\\1\\s*>",
            option = RegexOption.IGNORE_CASE,
        )
    private val DANGEROUS_UNCLOSED_TAG_REGEX =
        Regex(
            pattern = "<(?:script|iframe|object|embed|applet|title)\\b[^>]*>",
            option = RegexOption.IGNORE_CASE,
        )
    private val METADATA_AND_WRAPPER_TAG_REGEX =
        Regex(
            pattern = "</?(?:!doctype|html|head|body|meta|link|base)\\b[^>]*>",
            option = RegexOption.IGNORE_CASE,
        )
    private val STYLE_BLOCK_REGEX =
        Regex(
            pattern = "<style\\b[^>]*>([\\s\\S]*?)</style\\s*>",
            option = RegexOption.IGNORE_CASE,
        )
    private val UNCLOSED_STYLE_TAG_REGEX =
        Regex(
            pattern = "<style\\b[^>]*>[\\s\\S]*$",
            option = RegexOption.IGNORE_CASE,
        )
    private val HTML_TAG_REGEX =
        Regex(
            pattern = "<([a-z][a-z0-9:-]*)\\b([^>]*)>",
            option = RegexOption.IGNORE_CASE,
        )
    private val REMOTE_SRC_ATTR_REGEX =
        Regex(
            pattern = """\bsrc\s*=\s*(?:"\s*(?:https?:|//)[^"]*"|'\s*(?:https?:|//)[^']*'|(?i:https?:|//)[^\s"'=<>`]+)""",
            option = RegexOption.IGNORE_CASE,
        )
    private val REMOTE_OTHER_URL_ATTR_REGEX =
        Regex(
            pattern = """\b(?:srcset|poster|background)\s*=\s*(?:"[^"]*(?:https?:|//)[^"]*"|'[^']*(?:https?:|//)[^']*'|(?:https?:|//)[^\s"'=<>`]+)""",
            option = RegexOption.IGNORE_CASE,
        )
    private val INLINE_STYLE_ATTR_REGEX =
        Regex(
            pattern = """(\bstyle\s*=\s*)(?:"([^"]*)"|'([^']*)')""",
            option = RegexOption.IGNORE_CASE,
        )
    private val REMOTE_CSS_URL_REGEX =
        Regex(
            pattern = """url\(\s*(?:"\s*(?:https?:|//)[^"]*"|'\s*(?:https?:|//)[^']*'|(?i:https?:|//)[^)\s]+)\s*\)""",
            option = RegexOption.IGNORE_CASE,
        )
    private val COLOR_SCHEME_DECLARATION_REGEX =
        Regex(
            pattern = """(?:^|;)\s*(?:color-scheme|supported-color-schemes)\s*:[^;]*""",
            option = RegexOption.IGNORE_CASE,
        )
    private val PREFERS_DARK_MEDIA_REGEX =
        Regex(
            pattern = """prefers-color-scheme\s*:\s*dark\b""",
            option = RegexOption.IGNORE_CASE,
        )
    private val PURE_GLOBAL_SELECTOR_REGEX =
        Regex(
            pattern = """^(?:html|body|:root)(?:[.#:\[][^\s>+~]*)?(?:\s*(?:>|\s)\s*(?:body|:root)(?:[.#:\[][^\s>+~]*)?)*$""",
            option = RegexOption.IGNORE_CASE,
        )
    private val LEADING_GLOBAL_SELECTOR_REGEX =
        Regex(
            pattern = """^(?:html|body|:root)(?:[.#:\[][^\s>+~]*)?(?:\s*(?:>|\s)\s*(?:body|:root)(?:[.#:\[][^\s>+~]*)?)*(\s*>\s*|\s+)""",
            option = RegexOption.IGNORE_CASE,
        )

    suspend fun print(
        context: Context,
        jobTitle: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean = messages.any { it.allowRemoteImages },
        timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        is24HourSystem: Boolean = true,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        onError: (() -> Unit)? = null,
        onPrintStarted: (() -> Unit)? = null,
    ): WebView? =
        printInternal(
            context = context,
            jobTitle = jobTitle,
            messages = messages,
            allowRemoteImages = allowRemoteImages,
            timeFormat = timeFormat,
            is24HourSystem = is24HourSystem,
            dispatcher = dispatcher,
            onError = onError,
            onPrintStarted = onPrintStarted,
        )

    internal suspend fun printInternal(
        context: Context,
        jobTitle: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean = messages.any { it.allowRemoteImages },
        timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        is24HourSystem: Boolean = true,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        webViewFactory: (Context) -> WebView = { WebView(it) },
        onError: (() -> Unit)? = null,
        onPrintStarted: (() -> Unit)? = null,
    ): WebView? {
        if (messages.isEmpty()) {
            onError?.invoke()
            return null
        }

        val activity = findActivity(context)
        val activityContext = activity ?: context
        val printManager = activityContext.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            onError?.invoke()
            return null
        }

        val allowAnyRemoteImages = allowRemoteImages || messages.any { it.allowRemoteImages }
        val resources = context.resources
        val safeJobName = sanitizeJobName(jobTitle, fallback = DEFAULT_JOB_NAME)
        val fromLabel = resources.getString(R.string.thread_header_from)
        val toLabel = resources.getString(R.string.thread_header_to)
        val ccLabel = resources.getString(R.string.thread_header_cc)
        val dateLabel = resources.getString(R.string.thread_header_date)
        val noSubjectLabel = resources.getString(R.string.thread_no_subject)
        val attachmentsLabel = resources.getString(R.string.inbox_attachments_sheet_title)

        val html =
            withContext(dispatcher) {
                buildPrintHtml(
                    threadSubject = jobTitle,
                    messages = messages,
                    allowRemoteImages = allowAnyRemoteImages,
                    timeFormat = timeFormat,
                    is24HourSystem = is24HourSystem,
                    fromLabel = fromLabel,
                    toLabel = toLabel,
                    ccLabel = ccLabel,
                    dateLabel = dateLabel,
                    noSubjectLabel = noSubjectLabel,
                    attachmentsLabel = attachmentsLabel,
                )
            }

        return withContext(mainDispatcher) {
            if (activity != null && (activity.isFinishing || activity.isDestroyed)) {
                return@withContext null
            }

            runCatching {
                val webView = webViewFactory(activityContext)
                webView.setBackgroundColor(Color.WHITE)
                webView.settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    setSupportMultipleWindows(false)
                    safeBrowsingEnabled = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        isAlgorithmicDarkeningAllowed = false
                    }
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode =
                        if (allowAnyRemoteImages) {
                            WebSettings.LOAD_DEFAULT
                        } else {
                            WebSettings.LOAD_NO_CACHE
                        }
                    blockNetworkLoads = !allowAnyRemoteImages
                    blockNetworkImage = !allowAnyRemoteImages
                    loadsImagesAutomatically = true
                }

                var printStarted = false
                webView.webViewClient =
                    object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val url = request.url?.toString()
                            if (!HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, allowAnyRemoteImages)) {
                                return WebResourceResponse(
                                    "text/plain",
                                    "UTF-8",
                                    403,
                                    "Blocked",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean = true

                        override fun onPageFinished(
                            view: WebView,
                            url: String?,
                        ) {
                            super.onPageFinished(view, url)
                            if (printStarted) return
                            printStarted = true
                            runCatching {
                                val adapter = view.createPrintDocumentAdapter(safeJobName)
                                printManager.print(
                                    safeJobName,
                                    adapter,
                                    PrintAttributes.Builder().build(),
                                )
                            }.onSuccess {
                                onPrintStarted?.invoke()
                            }.onFailure {
                                onError?.invoke()
                            }
                        }
                    }

                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                webView
            }.onFailure {
                onError?.invoke()
            }.getOrNull()
        }
    }

    internal fun buildPrintHtml(
        threadSubject: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean = messages.any { it.allowRemoteImages },
        timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        is24HourSystem: Boolean = true,
        fromLabel: String = "From",
        toLabel: String = "To",
        ccLabel: String = "Cc",
        dateLabel: String = "Date",
        noSubjectLabel: String = "(No subject)",
        attachmentsLabel: String = "Attachments",
    ): String {
        val documentAllowsRemoteImages = allowRemoteImages || messages.any { it.allowRemoteImages }
        val csp = HtmlSafetyPolicy.buildCspHeader(documentAllowsRemoteImages)
        val displayTitle = threadSubject.takeIf { it.isNotBlank() } ?: noSubjectLabel
        val escapedTitle = escapeHtml(displayTitle)
        val hasBlockedRemoteImageMessage = !documentAllowsRemoteImages || messages.any { !it.allowRemoteImages }
        val hideBlockedRemoteImagesCss =
            if (hasBlockedRemoteImageMessage) {
                """
                .print-message[data-remote-images="blocked"] img[src^="http://" i],
                .print-message[data-remote-images="blocked"] img[src^="https://" i],
                .print-message[data-remote-images="blocked"] img[src^="//"],
                .print-message[data-remote-images="blocked"] img[data-remote-image-blocked="true"] {
                  display: none !important;
                }
                """.trimIndent()
            } else {
                ""
            }

        val messagesMarkup =
            buildString {
                messages.forEachIndexed { index, message ->
                    val messageSubject = message.subject.takeIf { it.isNotBlank() } ?: displayTitle
                    val fromText = formatAddresses(message.from)
                    val toText = formatAddresses(message.to)
                    val ccText = formatAddresses(message.cc)
                    val formattedDate =
                        formatFullDateTime(
                            epochMillis = message.receivedAt,
                            timeFormat = timeFormat,
                            is24HourSystem = is24HourSystem,
                        )
                    val scopeId = "print-msg-$index"
                    val remoteImagesAttr = if (message.allowRemoteImages) "allowed" else "blocked"

                    append("<article class=\"print-message\" data-remote-images=\"$remoteImagesAttr\">")
                    append("<header class=\"message-header\">")
                    if (messageSubject != displayTitle) {
                        append("<h2 class=\"message-subject\">")
                        append(escapeHtml(messageSubject))
                        append("</h2>")
                    }
                    append("<dl class=\"header-grid\">")
                    if (fromText.isNotBlank()) {
                        appendHeaderRow(fromLabel, fromText)
                    }
                    if (toText.isNotBlank()) {
                        appendHeaderRow(toLabel, toText)
                    }
                    if (ccText.isNotBlank()) {
                        appendHeaderRow(ccLabel, ccText)
                    }
                    appendHeaderRow(dateLabel, formattedDate)
                    append("</dl>")
                    append("</header>")

                    append("<div class=\"message-body\" id=\"$scopeId\">")
                    val rawHtml = message.htmlBody
                    if (!rawHtml.isNullOrBlank()) {
                        append(
                            sanitizeBodyFragment(
                                html = rawHtml,
                                scopeSelector = "#$scopeId",
                                allowRemoteImages = message.allowRemoteImages,
                            ),
                        )
                    } else {
                        append("<pre class=\"plain-text\">")
                        append(escapeHtml(message.textBody))
                        append("</pre>")
                    }
                    append("</div>")

                    if (message.attachments.isNotEmpty()) {
                        appendAttachmentsSection(
                            attachmentsLabel = attachmentsLabel,
                            attachments = message.attachments,
                        )
                    }
                    append("</article>")
                }
            }

        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <meta name="color-scheme" content="light">
              <meta http-equiv="Content-Security-Policy" content="$csp">
              <title>$escapedTitle</title>
              <style>
                @page {
                  margin: 14mm;
                }
                :root {
                  color-scheme: light only;
                }
                html, body {
                  margin: 0;
                  padding: 0;
                  background: #ffffff !important;
                  color: #191c1e !important;
                  font-family: -apple-system, 'Roboto', 'Noto Sans', system-ui, sans-serif;
                  font-size: 13.5px;
                  line-height: 1.55;
                  -webkit-print-color-adjust: exact;
                  print-color-adjust: exact;
                }
                .print-root {
                  padding: 8px 4px;
                  background: #ffffff !important;
                  color: #191c1e !important;
                }
                .thread-title {
                  margin: 0 0 16px 0;
                  padding-bottom: 10px;
                  border-bottom: 2px solid #191c1e;
                  font-size: 20px;
                  line-height: 1.3;
                  font-weight: 600;
                  color: #191c1e;
                  word-break: break-word;
                }
                .print-message {
                  margin-bottom: 20px;
                  padding-bottom: 16px;
                  border-bottom: 1px solid #d8dadc;
                }
                .print-message:last-child {
                  margin-bottom: 0;
                  padding-bottom: 0;
                  border-bottom: none;
                }
                .message-header {
                  margin-bottom: 12px;
                  padding: 10px 12px;
                  background: #f6f7f9;
                  border: 1px solid #e0e3e5;
                  border-radius: 6px;
                  page-break-inside: avoid;
                  break-inside: avoid;
                }
                .message-subject {
                  margin: 0 0 8px 0;
                  font-size: 15px;
                  line-height: 1.35;
                  font-weight: 600;
                  color: #191c1e;
                  word-break: break-word;
                }
                .header-grid {
                  margin: 0;
                  display: grid;
                  grid-template-columns: auto 1fr;
                  column-gap: 10px;
                  row-gap: 4px;
                  font-size: 12.5px;
                }
                .header-grid dt {
                  margin: 0;
                  font-weight: 600;
                  color: #3f4850;
                  white-space: nowrap;
                }
                .header-grid dd {
                  margin: 0;
                  color: #191c1e;
                  word-break: break-word;
                }
                .message-body {
                  color: #191c1e;
                  overflow-wrap: break-word;
                  word-wrap: break-word;
                }
                .message-body img {
                  max-width: 100% !important;
                  height: auto !important;
                }
                .message-body table {
                  max-width: 100% !important;
                }
                .message-attachments {
                  margin-top: 12px;
                  padding: 8px 12px;
                  background: #f6f7f9;
                  border: 1px solid #e0e3e5;
                  border-radius: 6px;
                  font-size: 12.5px;
                  page-break-inside: avoid;
                  break-inside: avoid;
                }
                .attachments-title {
                  margin: 0 0 6px 0;
                  font-size: 12px;
                  font-weight: 600;
                  color: #3f4850;
                }
                .attachment-list {
                  margin: 0;
                  padding-left: 18px;
                  color: #191c1e;
                }
                .attachment-item {
                  margin: 2px 0;
                  word-break: break-word;
                }
                .attachment-size {
                  color: #5c6670;
                  margin-left: 6px;
                  white-space: nowrap;
                }
                .plain-text {
                  margin: 0;
                  white-space: pre-wrap;
                  word-break: break-word;
                  font-family: inherit;
                  font-size: 13.5px;
                  line-height: 1.6;
                  color: #191c1e;
                }
                $hideBlockedRemoteImagesCss
                @media print {
                  .print-message {
                    page-break-before: auto;
                    break-before: auto;
                  }
                  .message-header {
                    page-break-after: avoid;
                    break-after: avoid;
                  }
                }
              </style>
            </head>
            <body>
              <main class="print-root">
                <h1 class="thread-title">$escapedTitle</h1>
                $messagesMarkup
              </main>
            </body>
            </html>
            """.trimIndent()
    }

    internal fun escapeHtml(input: String): String =
        buildString(input.length) {
            for (ch in input) {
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

    internal fun sanitizeJobName(
        rawTitle: String,
        fallback: String = DEFAULT_JOB_NAME,
    ): String {
        val cleaned =
            rawTitle
                .replace(CONTROL_AND_INVALID_JOB_CHARS, " ")
                .replace(WHITESPACE_RUN, " ")
                .trim()
        val nonBlank = cleaned.ifEmpty { fallback }
        return if (nonBlank.length > MAX_JOB_NAME_LENGTH) {
            nonBlank.take(MAX_JOB_NAME_LENGTH).trimEnd()
        } else {
            nonBlank
        }
    }

    internal fun formatAddresses(addresses: List<Address>): String =
        addresses.joinToString(", ") { address ->
            val name = address.name?.trim().orEmpty()
            val email = address.email.trim()
            when {
                name.isNotEmpty() && !name.equals(email, ignoreCase = true) -> "$name <$email>"
                email.isNotEmpty() -> email
                else -> name
            }
        }

    private fun StringBuilder.appendHeaderRow(
        label: String,
        value: String,
    ) {
        append("<dt>")
        append(escapeHtml(label))
        append("</dt><dd>")
        append(escapeHtml(value))
        append("</dd>")
    }

    private fun StringBuilder.appendAttachmentsSection(
        attachmentsLabel: String,
        attachments: List<Attachment>,
    ) {
        append("<section class=\"message-attachments\">")
        append("<h3 class=\"attachments-title\">")
        append(escapeHtml(attachmentsLabel))
        append(" (")
        append(attachments.size)
        append(")</h3>")
        append("<ul class=\"attachment-list\">")
        for (attachment in attachments) {
            val filename = attachment.filename.ifBlank { "attachment" }
            val sizeText = formatFileSize(attachment.size.coerceAtLeast(0.0))
            append("<li class=\"attachment-item\">")
            append("<span class=\"attachment-name\">")
            append(escapeHtml(filename))
            append("</span>")
            append("<span class=\"attachment-size\">")
            append(escapeHtml(sizeText))
            append("</span>")
            append("</li>")
        }
        append("</ul>")
        append("</section>")
    }

    internal fun sanitizeBodyFragment(
        html: String,
        scopeSelector: String,
        allowRemoteImages: Boolean,
    ): String {
        var sanitized =
            html
                .replace(DANGEROUS_PAIRED_TAG_REGEX, "")
                .replace(DANGEROUS_UNCLOSED_TAG_REGEX, "")
                .replace(METADATA_AND_WRAPPER_TAG_REGEX, "")

        val scopedStyles = mutableListOf<String>()
        sanitized =
            STYLE_BLOCK_REGEX.replace(sanitized) { match ->
                val rawCss = match.groupValues[1]
                val scopedCss =
                    scopeCssBlock(
                        css = rawCss,
                        scopeSelector = scopeSelector,
                        allowRemoteImages = allowRemoteImages,
                    )
                if (scopedCss.isNotBlank()) {
                    scopedStyles.add(scopedCss)
                }
                ""
            }
        sanitized = sanitized.replace(UNCLOSED_STYLE_TAG_REGEX, "")

        sanitized =
            HTML_TAG_REGEX.replace(sanitized) { match ->
                val tagName = match.groupValues[1]
                val rawAttrs = match.groupValues[2]
                val updatedAttrs =
                    sanitizeTagAttributes(
                        tagName = tagName,
                        rawAttrs = rawAttrs,
                        allowRemoteImages = allowRemoteImages,
                    )
                if (updatedAttrs == rawAttrs) {
                    match.value
                } else {
                    "<$tagName$updatedAttrs>"
                }
            }

        return if (scopedStyles.isEmpty()) {
            sanitized
        } else {
            "<style>${scopedStyles.joinToString("\n")}</style>$sanitized"
        }
    }

    private fun sanitizeTagAttributes(
        tagName: String,
        rawAttrs: String,
        allowRemoteImages: Boolean,
    ): String {
        var attrs = rawAttrs

        attrs =
            INLINE_STYLE_ATTR_REGEX.replace(attrs) { match ->
                val prefix = match.groupValues[1]
                val doubleQuoted = match.groups[2]?.value
                val singleQuoted = match.groups[3]?.value
                val rawStyle = doubleQuoted ?: singleQuoted.orEmpty()
                val quote = if (doubleQuoted != null) '"' else '\''
                val sanitizedStyle = sanitizeDeclarations(rawStyle, allowRemoteImages)
                "$prefix$quote$sanitizedStyle$quote"
            }

        if (!allowRemoteImages) {
            val isImageTag = tagName.equals("img", ignoreCase = true)
            attrs =
                REMOTE_SRC_ATTR_REGEX.replace(attrs) {
                    if (isImageTag) "data-remote-image-blocked=\"true\"" else ""
                }
            attrs = REMOTE_OTHER_URL_ATTR_REGEX.replace(attrs, "")
        }

        return attrs
    }

    internal fun scopeCssBlock(
        css: String,
        scopeSelector: String,
        allowRemoteImages: Boolean,
    ): String {
        val withoutComments = stripCssComments(css)
        val result = StringBuilder()
        var index = 0
        val length = withoutComments.length

        while (index < length) {
            index = skipWhitespace(withoutComments, index)
            if (index >= length) break

            val preludeStart = index
            var inSingleQuote = false
            var inDoubleQuote = false
            var parenDepth = 0

            while (index < length) {
                val ch = withoutComments[index]
                when {
                    ch == '\\' && (inSingleQuote || inDoubleQuote) -> {
                        index += 2
                        continue
                    }

                    ch == '\'' && !inDoubleQuote -> {
                        inSingleQuote = !inSingleQuote
                    }

                    ch == '"' && !inSingleQuote -> {
                        inDoubleQuote = !inDoubleQuote
                    }

                    !inSingleQuote && !inDoubleQuote -> {
                        when (ch) {
                            '(' -> parenDepth++
                            ')' -> if (parenDepth > 0) parenDepth--
                            ';' -> if (parenDepth == 0) break
                            '{' -> if (parenDepth == 0) break
                            '}' -> if (parenDepth == 0) break
                        }
                    }
                }
                index++
            }

            if (index >= length) break
            val terminator = withoutComments[index]
            val prelude = withoutComments.substring(preludeStart, index).trim()
            index++ // consume terminator

            if (terminator == ';' || terminator == '}') {
                // Drop statement at-rules (@import, @charset, @namespace) and stray tokens.
                continue
            }

            // terminator == '{': find matching closing '}'
            val bodyStart = index
            var braceDepth = 1
            inSingleQuote = false
            inDoubleQuote = false
            while (index < length && braceDepth > 0) {
                val ch = withoutComments[index]
                when {
                    ch == '\\' && (inSingleQuote || inDoubleQuote) -> {
                        index += 2
                        continue
                    }

                    ch == '\'' && !inDoubleQuote -> {
                        inSingleQuote = !inSingleQuote
                    }

                    ch == '"' && !inSingleQuote -> {
                        inDoubleQuote = !inDoubleQuote
                    }

                    !inSingleQuote && !inDoubleQuote -> {
                        if (ch == '{') {
                            braceDepth++
                        } else if (ch == '}') {
                            braceDepth--
                            if (braceDepth == 0) break
                        }
                    }
                }
                index++
            }

            val bodyEnd = index
            if (index < length && withoutComments[index] == '}') {
                index++ // consume closing '}'
            }

            val body = withoutComments.substring(bodyStart, bodyEnd)
            if (prelude.isEmpty()) continue

            if (prelude.startsWith("@")) {
                val atKeyword =
                    prelude
                        .substring(1)
                        .takeWhile { !it.isWhitespace() && it != '(' }
                        .lowercase(Locale.ROOT)
                when (atKeyword) {
                    "media" -> {
                        if (PREFERS_DARK_MEDIA_REGEX.containsMatchIn(prelude)) {
                            continue
                        }
                        val scopedInner = scopeCssBlock(body, scopeSelector, allowRemoteImages)
                        if (scopedInner.isNotBlank()) {
                            result
                                .append(prelude)
                                .append(" { ")
                                .append(scopedInner)
                                .append(" }\n")
                        }
                    }

                    "supports", "layer", "container" -> {
                        val scopedInner = scopeCssBlock(body, scopeSelector, allowRemoteImages)
                        if (scopedInner.isNotBlank()) {
                            result
                                .append(prelude)
                                .append(" { ")
                                .append(scopedInner)
                                .append(" }\n")
                        }
                    }

                    else -> {
                        // Drop @page, @font-face, @keyframes, and unknown global at-rules.
                    }
                }
            } else {
                val scopedSelectors = scopeSelectorList(prelude, scopeSelector)
                val sanitizedDeclarations = sanitizeDeclarations(body, allowRemoteImages)
                if (scopedSelectors.isNotEmpty() && sanitizedDeclarations.isNotBlank()) {
                    result
                        .append(scopedSelectors.joinToString(", "))
                        .append(" { ")
                        .append(sanitizedDeclarations)
                        .append(" }\n")
                }
            }
        }

        return result.toString().trim()
    }

    private fun scopeSelectorList(
        selectorList: String,
        scopeSelector: String,
    ): List<String> {
        val rawSelectors = splitTopLevelCommas(selectorList)
        val scoped = mutableListOf<String>()
        for (raw in rawSelectors) {
            val selector = raw.trim()
            if (selector.isEmpty()) continue
            if (PURE_GLOBAL_SELECTOR_REGEX.matches(selector)) {
                // Drop global document overrides (html, body, :root) so they cannot alter page chrome.
                continue
            }
            val leadingMatch = LEADING_GLOBAL_SELECTOR_REGEX.find(selector)
            val rewritten =
                if (leadingMatch != null) {
                    val combinator = leadingMatch.groupValues[1]
                    val rest = selector.substring(leadingMatch.range.last + 1).trimStart()
                    if (rest.isEmpty()) {
                        continue
                    } else if (combinator.contains('>')) {
                        "$scopeSelector > $rest"
                    } else {
                        "$scopeSelector $rest"
                    }
                } else {
                    "$scopeSelector $selector"
                }
            scoped.add(rewritten)
        }
        return scoped
    }

    private fun sanitizeDeclarations(
        declarations: String,
        allowRemoteImages: Boolean,
    ): String {
        var cleaned = declarations.replace(COLOR_SCHEME_DECLARATION_REGEX, "")
        if (!allowRemoteImages) {
            cleaned = cleaned.replace(REMOTE_CSS_URL_REGEX, "none")
        }
        return cleaned.trim().trimStart(';').trim()
    }

    private fun stripCssComments(css: String): String {
        val out = StringBuilder(css.length)
        var i = 0
        var inSingleQuote = false
        var inDoubleQuote = false
        while (i < css.length) {
            val ch = css[i]
            if (ch == '\\' && (inSingleQuote || inDoubleQuote) && i + 1 < css.length) {
                out.append(ch).append(css[i + 1])
                i += 2
                continue
            }
            if (ch == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote
                out.append(ch)
                i++
                continue
            }
            if (ch == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote
                out.append(ch)
                i++
                continue
            }
            if (!inSingleQuote && !inDoubleQuote && ch == '/' && i + 1 < css.length && css[i + 1] == '*') {
                val endIdx = css.indexOf("*/", startIndex = i + 2)
                if (endIdx < 0) break
                i = endIdx + 2
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun splitTopLevelCommas(input: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var parenDepth = 0
        var bracketDepth = 0
        var inSingleQuote = false
        var inDoubleQuote = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch == '\\' && (inSingleQuote || inDoubleQuote) -> {
                    i += 2
                    continue
                }

                ch == '\'' && !inDoubleQuote -> {
                    inSingleQuote = !inSingleQuote
                }

                ch == '"' && !inSingleQuote -> {
                    inDoubleQuote = !inDoubleQuote
                }

                !inSingleQuote && !inDoubleQuote -> {
                    when (ch) {
                        '(' -> {
                            parenDepth++
                        }

                        ')' -> {
                            if (parenDepth > 0) parenDepth--
                        }

                        '[' -> {
                            bracketDepth++
                        }

                        ']' -> {
                            if (bracketDepth > 0) bracketDepth--
                        }

                        ',' -> {
                            if (parenDepth == 0 && bracketDepth == 0) {
                                parts.add(input.substring(start, i))
                                start = i + 1
                            }
                        }
                    }
                }
            }
            i++
        }
        parts.add(input.substring(start))
        return parts
    }

    private fun skipWhitespace(
        text: String,
        start: Int,
    ): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) {
            i++
        }
        return i
    }

    private tailrec fun findActivity(context: Context): Activity? =
        when (context) {
            is Activity -> context
            is ContextWrapper -> findActivity(context.baseContext)
            else -> null
        }
}
