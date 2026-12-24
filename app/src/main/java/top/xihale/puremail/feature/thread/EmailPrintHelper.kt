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
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.formatFullDateTime
import java.io.ByteArrayInputStream

@Immutable
data class PrintableMessage(
    val subject: String,
    val from: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val receivedAt: Double,
    val htmlBody: String?,
    val textBody: String,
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
    private val COLOR_SCHEME_META_REGEX =
        Regex(
            pattern = "<meta\\b[^>]*\\bname\\s*=\\s*[\"']?(?:color-scheme|supported-color-schemes)[\"']?[^>]*>",
            option = RegexOption.IGNORE_CASE,
        )
    private val DOCUMENT_WRAPPER_TAG_REGEX =
        Regex(
            pattern = "</?(?:!doctype|html|head|body)\\b[^>]*>",
            option = RegexOption.IGNORE_CASE,
        )

    fun print(
        context: Context,
        jobTitle: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean,
        timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        is24HourSystem: Boolean = true,
        onError: (() -> Unit)? = null,
        onPrintStarted: (() -> Unit)? = null,
    ): WebView? {
        if (messages.isEmpty()) {
            onError?.invoke()
            return null
        }

        val activityContext = findActivity(context) ?: context
        val printManager = activityContext.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            onError?.invoke()
            return null
        }

        val resources = context.resources
        val safeJobName = sanitizeJobName(jobTitle, fallback = DEFAULT_JOB_NAME)
        val html =
            buildPrintHtml(
                threadSubject = jobTitle,
                messages = messages,
                allowRemoteImages = allowRemoteImages,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                fromLabel = resources.getString(R.string.thread_header_from),
                toLabel = resources.getString(R.string.thread_header_to),
                ccLabel = resources.getString(R.string.thread_header_cc),
                dateLabel = resources.getString(R.string.thread_header_date),
                noSubjectLabel = resources.getString(R.string.thread_no_subject),
            )

        return runCatching {
            val webView = WebView(activityContext)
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
                    if (allowRemoteImages) {
                        WebSettings.LOAD_DEFAULT
                    } else {
                        WebSettings.LOAD_NO_CACHE
                    }
                blockNetworkLoads = !allowRemoteImages
                blockNetworkImage = !allowRemoteImages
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
                        if (!HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, allowRemoteImages)) {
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

    internal fun buildPrintHtml(
        threadSubject: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean,
        timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        is24HourSystem: Boolean = true,
        fromLabel: String = "From",
        toLabel: String = "To",
        ccLabel: String = "Cc",
        dateLabel: String = "Date",
        noSubjectLabel: String = "(No subject)",
    ): String {
        val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages)
        val displayTitle = threadSubject.takeIf { it.isNotBlank() } ?: noSubjectLabel
        val escapedTitle = escapeHtml(displayTitle)
        val hideBlockedRemoteImagesCss =
            if (!allowRemoteImages) {
                """
                img[src^="http://" i], img[src^="https://" i], img[src^="//"] {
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

                    append("<article class=\"print-message\">")
                    append("<header class=\"message-header\">")
                    if (index == 0 || messageSubject != displayTitle) {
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

                    append("<div class=\"message-body\">")
                    val rawHtml = message.htmlBody
                    if (!rawHtml.isNullOrBlank()) {
                        append(sanitizeBodyFragment(rawHtml))
                    } else {
                        append("<pre class=\"plain-text\">")
                        append(escapeHtml(message.textBody))
                        append("</pre>")
                    }
                    append("</div>")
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

    private fun sanitizeBodyFragment(html: String): String =
        html
            .replace(COLOR_SCHEME_META_REGEX, "")
            .replace(DOCUMENT_WRAPPER_TAG_REGEX, "")

    private tailrec fun findActivity(context: Context): Activity? =
        when (context) {
            is Activity -> context
            is ContextWrapper -> findActivity(context.baseContext)
            else -> null
        }
}
