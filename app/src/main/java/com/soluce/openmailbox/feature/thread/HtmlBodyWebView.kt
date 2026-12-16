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
import androidx.compose.ui.draw.clip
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
        SelectionContainer(modifier = modifier.fillMaxWidth()) {
            Text(
                text = plainText,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        return
    }

    val context = LocalContext.current
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val surfaceContainerLow = MaterialTheme.colorScheme.surfaceContainerLow
    val useAlgorithmicDarkening =
        isDarkTheme && !forceLightMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val useLightPaper =
        forceLightMode || (isDarkTheme && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
    val webViewBgColor = if (useAlgorithmicDarkening) {
        surfaceContainerLow.toArgb()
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
                        useWideViewPort = true
                        loadWithOverviewMode = true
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
            modifier = modifier.fillMaxWidth(),
        ) {
            webViewContent(
                Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
            )
        }
    } else {
        webViewContent(
            modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium),
        )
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

private fun buildStyledHtmlDocument(
    bodyHtml: String,
    allowRemoteImages: Boolean,
): String {
    val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages)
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
      <meta name="viewport" content="width=device-width, initial-scale=1.0" />
      <meta name="color-scheme" content="light" />
      <style>
        html {
          margin: 0;
          padding: 0;
          background-color: #ffffff;
        }
        body {
          margin: 0;
          padding: 10px 12px;
          background-color: #ffffff;
          color: #1f1f1f;
          font-family: -apple-system, Roboto, sans-serif;
          font-size: 15px;
          line-height: 1.55;
          overflow-wrap: anywhere;
          word-break: break-word;
          box-sizing: border-box;
        }
        a {
          color: #0B57D0;
          text-decoration: underline;
          overflow-wrap: anywhere;
          word-break: break-word;
        }
        img {
          max-width: 100% !important;
          height: auto !important;
        }
        table {
          max-width: 100% !important;
          border-collapse: collapse;
        }
        pre, code {
          white-space: pre-wrap;
          overflow-wrap: anywhere;
          font-family: monospace;
          font-size: 13px;
        }
        blockquote {
          margin: 8px 0;
          padding-left: 12px;
          border-left: 2px solid #DADCE0;
          opacity: 0.85;
        }
        $hideBlockedRemoteImagesCss
      </style>
    </head>
    <body>$bodyHtml</body>
    </html>
""".trimIndent()
}
