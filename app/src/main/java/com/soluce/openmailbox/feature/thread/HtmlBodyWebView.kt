package com.soluce.openmailbox.feature.thread

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

/**
 * Sandboxed HTML email renderer using Android [WebView] with JavaScript disabled,
 * file/content access disabled, and remote network loads blocked unless
 * [allowRemoteImages] is explicitly enabled by the user.
 *
 * In dark mode on API 33+, uses Chromium Algorithmic Darkening over a clean
 * light-authored HTML document so both dark-text-no-background emails and
 * white-background table emails render cohesively in dark mode unless
 * [forceLightMode] is enabled. On API < 33 in dark mode (or when [forceLightMode]
 * is enabled), renders on a clean rounded white-paper surface so text is never
 * invisible black-on-black.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlBodyWebView(
    html: String?,
    plainText: String,
    allowRemoteImages: Boolean,
    forceLightMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (html.isNullOrBlank()) {
        SelectionContainer(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = plainText,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 15.5.sp,
                    lineHeight = 24.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        return
    }

    val context = LocalContext.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDarkTheme = surfaceColor.luminance() < 0.5f
    val useAlgorithmicDarkening =
        isDarkTheme && !forceLightMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val useLightPaper =
        forceLightMode || (isDarkTheme && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
    val webViewBgColor = if (useAlgorithmicDarkening) {
        surfaceColor.toArgb()
    } else {
        AndroidColor.WHITE
    }

    var pendingSuspiciousUrl by remember { mutableStateOf<String?>(null) }

    val renderKey = remember(
        html,
        allowRemoteImages,
        forceLightMode,
        useAlgorithmicDarkening,
        isDarkTheme,
    ) {
        HtmlRenderKey(
            htmlIdentity = System.identityHashCode(html),
            htmlLength = html.length,
            htmlHash = html.hashCode(),
            allowRemoteImages = allowRemoteImages,
            forceLightMode = forceLightMode,
            useAlgorithmicDarkening = useAlgorithmicDarkening,
            isDarkTheme = isDarkTheme,
        )
    }

    val currentAllowRemoteImages by rememberUpdatedState(allowRemoteImages)

    val wrappedHtml = remember(html, allowRemoteImages) {
        buildStyledHtmlDocument(
            bodyHtml = html,
            allowRemoteImages = allowRemoteImages,
        )
    }

    val webViewContent: @Composable (Modifier) -> Unit = { viewModifier ->
        AndroidView(
            modifier = viewModifier,
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    setBackgroundColor(webViewBgColor)
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    isNestedScrollingEnabled = false
                    @Suppress("DEPRECATION")
                    settings.apply {
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        databaseEnabled = false
                        setGeolocationEnabled(false)
                        setSupportMultipleWindows(false)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            safeBrowsingEnabled = true
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            isAlgorithmicDarkeningAllowed = useAlgorithmicDarkening
                        }
                        useWideViewPort = false
                        loadWithOverviewMode = false
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        cacheMode = if (allowRemoteImages) {
                            WebSettings.LOAD_DEFAULT
                        } else {
                            WebSettings.LOAD_NO_CACHE
                        }
                        blockNetworkLoads = !allowRemoteImages
                        blockNetworkImage = !allowRemoteImages
                        // Always allow inline data:image/* (resolved cid:) images;
                        // remote images are gated by blockNetwork*, CSP, and shouldInterceptRequest.
                        loadsImagesAutomatically = true
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val url = request.url?.toString()
                            if (!HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, currentAllowRemoteImages)) {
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
                        ): Boolean {
                            val url = request.url?.toString() ?: return true
                            if (HtmlSafetyPolicy.isAllowedExternalScheme(url)) {
                                if (HtmlSafetyPolicy.isSuspiciousLink(displayText = null, href = url)) {
                                    pendingSuspiciousUrl = url
                                } else {
                                    openExternalUrl(view.context, url)
                                }
                            }
                            return true
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            super.onPageFinished(view, url)
                            view.requestLayout()
                        }
                    }
                    tag = renderKey
                    loadDataWithBaseURL(null, wrappedHtml, "text/html", "UTF-8", null)
                }
            },
            update = { webView ->
                if (webView.tag != renderKey) {
                    webView.setBackgroundColor(webViewBgColor)
                    webView.settings.apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            isAlgorithmicDarkeningAllowed = useAlgorithmicDarkening
                        }
                        cacheMode = if (allowRemoteImages) {
                            WebSettings.LOAD_DEFAULT
                        } else {
                            WebSettings.LOAD_NO_CACHE
                        }
                        blockNetworkLoads = !allowRemoteImages
                        blockNetworkImage = !allowRemoteImages
                        loadsImagesAutomatically = true
                    }
                    webView.tag = renderKey
                    webView.loadDataWithBaseURL(null, wrappedHtml, "text/html", "UTF-8", null)
                }
            },
            onRelease = { webView ->
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.removeAllViews()
                webView.destroy()
            },
        )
    }

    if (useLightPaper) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = Color.White,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            webViewContent(Modifier.fillMaxWidth())
        }
    } else {
        webViewContent(modifier.fillMaxWidth())
    }

    val suspiciousUrl = pendingSuspiciousUrl
    if (suspiciousUrl != null) {
        SuspiciousLinkDialog(
            displayText = null,
            targetUrl = suspiciousUrl,
            onConfirm = {
                pendingSuspiciousUrl = null
                openExternalUrl(context, suspiciousUrl)
            },
            onDismiss = { pendingSuspiciousUrl = null },
        )
    }
}

@Immutable
private data class HtmlRenderKey(
    val htmlIdentity: Int,
    val htmlLength: Int,
    val htmlHash: Int,
    val allowRemoteImages: Boolean,
    val forceLightMode: Boolean,
    val useAlgorithmicDarkening: Boolean,
    val isDarkTheme: Boolean,
)

private val GMAIL_QUOTE_DIV_REGEX = Regex(
    pattern = """<div\b[^>]*\bclass\s*=\s*["'][^"']*\bgmail_quote\b[^"']*["'][^>]*>""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val GMAIL_QUOTE_BLOCKQUOTE_REGEX = Regex(
    pattern = """<blockquote\b[^>]*\bclass\s*=\s*["'][^"']*\bgmail_quote\b[^"']*["'][^>]*>""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val QQ_ORIGINAL_QUOTE_REGEX = Regex(
    pattern = """(?:<div\b[^>]*>\s*)?-{6,}(?:\s|&nbsp;)*(?:原始邮件|Original(?:\s+Message)?)(?:\s|&nbsp;)*-{6,}""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val CLOSING_BODY_TAG_REGEX = Regex(
    pattern = """</body\s*>""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val STRIP_NON_VISIBLE_HTML_REGEX = Regex(
    pattern = """<(?:style|head|script)\b[^>]*>[\s\S]*?</(?:style|head|script)>|<!--[\s\S]*?-->|<[^>]+>|&nbsp;""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private fun hasVisibleContentBefore(html: String, index: Int): Boolean {
    if (index <= 0) return false
    val prefix = html.substring(0, index)
    return STRIP_NON_VISIBLE_HTML_REGEX.replace(prefix, "").isNotBlank()
}

internal fun collapseQuotedReplies(bodyHtml: String): String {
    if (bodyHtml.contains("class=\"om-quote\"", ignoreCase = true)) {
        return bodyHtml
    }
    val candidateIndex = listOf(
        GMAIL_QUOTE_DIV_REGEX,
        GMAIL_QUOTE_BLOCKQUOTE_REGEX,
        QQ_ORIGINAL_QUOTE_REGEX,
    ).mapNotNull { regex ->
        regex.find(bodyHtml)?.range?.first
    }.filter { idx ->
        hasVisibleContentBefore(bodyHtml, idx)
    }.minOrNull() ?: return bodyHtml

    val closingBodyMatch = CLOSING_BODY_TAG_REGEX.find(bodyHtml, startIndex = candidateIndex)
    val endIndex = closingBodyMatch?.range?.first ?: bodyHtml.length
    if (endIndex <= candidateIndex) return bodyHtml

    val beforeQuote = bodyHtml.substring(0, candidateIndex)
    val quotedPart = bodyHtml.substring(candidateIndex, endIndex)
    val afterQuote = bodyHtml.substring(endIndex)

    return buildString(bodyHtml.length + 96) {
        append(beforeQuote)
        append("""<details class="om-quote"><summary class="om-quote-btn">•••</summary>""")
        append(quotedPart)
        append("</details>")
        append(afterQuote)
    }
}

private fun buildStyledHtmlDocument(
    bodyHtml: String,
    allowRemoteImages: Boolean,
): String {
    val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages)
    val processedBodyHtml = collapseQuotedReplies(bodyHtml)
    val hideBlockedRemoteImagesCss = if (!allowRemoteImages) {
        """
        img[src^="http://" i], img[src^="https://" i], img[src^="//"] {
          display: none !important;
        }
        """.trimIndent()
    } else {
        ""
    }
    return """
    <!DOCTYPE html>
    <html>
    <head>
      <meta http-equiv="Content-Security-Policy" content="$csp" />
      <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0" />
      <meta name="color-scheme" content="light" />
      <style>
        *, *::before, *::after {
          box-sizing: border-box !important;
          max-width: 100% !important;
        }
        html {
          width: 100% !important;
          max-width: 100% !important;
          overflow-x: hidden !important;
          margin: 0;
          padding: 0;
          background-color: #ffffff;
        }
        body {
          width: 100% !important;
          max-width: 100% !important;
          overflow-x: hidden !important;
          margin: 0;
          padding: 14px 16px;
          background-color: #ffffff;
          color: #1f1f1f;
          font-family: -apple-system, 'Roboto', system-ui, sans-serif;
          font-size: 15.5px;
          line-height: 1.6;
          overflow-wrap: anywhere;
          word-break: break-word;
          box-sizing: border-box !important;
        }
        div, section, article, header, footer, main, aside, nav, center, table, tbody, thead, tfoot, tr, td, th {
          min-width: 0 !important;
          max-width: 100% !important;
        }
        td, th, div, p, span {
          white-space: normal;
        }
        p {
          margin: 0 0 0.8em 0;
        }
        h1 {
          font-size: 1.35em;
          line-height: 1.3;
        }
        h2 {
          font-size: 1.2em;
        }
        h3 {
          font-size: 1.08em;
        }
        a {
          color: #0B57D0;
          text-decoration: underline;
          text-underline-offset: 2px;
          text-decoration-thickness: 1px;
          overflow-wrap: anywhere;
          word-break: break-word;
        }
        img {
          max-width: 100% !important;
          height: auto !important;
        }
        table {
          width: auto !important;
          max-width: 100% !important;
          height: auto !important;
          border-collapse: collapse;
        }
        td, th {
          max-width: 100% !important;
          min-width: 0 !important;
          word-break: break-word !important;
          overflow-wrap: anywhere !important;
        }
        hr {
          border: none;
          border-top: 1px solid rgba(128,128,128,0.28);
          margin: 14px 0;
        }
        pre, code {
          white-space: pre-wrap !important;
          overflow-wrap: anywhere;
          font-family: monospace;
          font-size: 0.9em;
          background: rgba(128,128,128,0.12);
          border-radius: 6px;
          padding: 2px 5px;
        }
        pre {
          max-width: 100% !important;
          padding: 10px 12px;
          overflow-x: auto !important;
          white-space: pre-wrap !important;
          word-break: break-word !important;
        }
        pre code {
          background: none;
          padding: 0;
          border-radius: 0;
        }
        blockquote {
          margin: 10px 0;
          padding: 2px 0 2px 12px;
          border-left: 3px solid #5F9EE8;
          opacity: 0.84;
        }
        details.om-quote {
          margin-top: 12px;
        }
        summary.om-quote-btn {
          display: inline-flex;
          align-items: center;
          padding: 2px 10px;
          border-radius: 12px;
          background: rgba(128,128,128,0.18);
          color: inherit;
          font-size: 13px;
          line-height: 1.2;
          letter-spacing: 2px;
          cursor: pointer;
          list-style: none;
          user-select: none;
          -webkit-tap-highlight-color: transparent;
        }
        summary.om-quote-btn::-webkit-details-marker {
          display: none;
        }
        details.om-quote[open] > summary.om-quote-btn {
          margin-bottom: 8px;
        }
        $hideBlockedRemoteImagesCss
      </style>
    </head>
    <body>$processedBodyHtml</body>
    </html>
""".trimIndent()
}
