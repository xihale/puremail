package com.soluce.openmailbox.feature.thread

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Sandboxed HTML email renderer using Android [WebView] with JavaScript disabled,
 * file/content access disabled, and remote network loads blocked unless
 * [allowRemoteImages] is explicitly enabled by the user.
 * External link clicks open in the user's browser instead of navigating in-place.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlBodyWebView(
    html: String?,
    plainText: String,
    allowRemoteImages: Boolean,
    modifier: Modifier = Modifier,
) {
    if (html.isNullOrBlank()) {
        SelectionContainer(modifier = modifier.fillMaxWidth()) {
            Text(
                text = plainText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        return
    }

    val textHex = MaterialTheme.colorScheme.onSurface.toHexCss()
    val linkHex = MaterialTheme.colorScheme.primary.toHexCss()
    val quoteBorderHex = MaterialTheme.colorScheme.outlineVariant.toHexCss()
    val bgHex = MaterialTheme.colorScheme.surfaceContainerLowest.toHexCss()

    val wrappedHtml = remember(html, textHex, linkHex, quoteBorderHex, bgHex) {
        buildStyledHtmlDocument(
            bodyHtml = html,
            textHex = textHex,
            linkHex = linkHex,
            quoteBorderHex = quoteBorderHex,
            bgHex = bgHex,
        )
    }

    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    setSupportZoom(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    blockNetworkLoads = !allowRemoteImages
                    blockNetworkImage = !allowRemoteImages
                    loadsImagesAutomatically = allowRemoteImages
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val url = request.url ?: return true
                        val scheme = url.scheme?.lowercase()
                        if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                view.context.startActivity(intent)
                            }
                        }
                        return true
                    }
                }
                tag = Pair(wrappedHtml, allowRemoteImages)
                loadDataWithBaseURL(null, wrappedHtml, "text/html", "UTF-8", null)
            }
        },
        update = { webView ->
            val currentKey = Pair(wrappedHtml, allowRemoteImages)
            if (webView.tag != currentKey) {
                webView.settings.apply {
                    blockNetworkLoads = !allowRemoteImages
                    blockNetworkImage = !allowRemoteImages
                    loadsImagesAutomatically = allowRemoteImages
                }
                webView.tag = currentKey
                webView.loadDataWithBaseURL(null, wrappedHtml, "text/html", "UTF-8", null)
            }
        },
    )
}

private fun Color.toHexCss(): String {
    val argb = toArgb()
    return String.format("#%06X", 0xFFFFFF and argb)
}

private fun buildStyledHtmlDocument(
    bodyHtml: String,
    textHex: String,
    linkHex: String,
    quoteBorderHex: String,
    bgHex: String,
): String = """
    <!DOCTYPE html>
    <html>
    <head>
      <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0" />
      <style>
        html, body {
          margin: 0;
          padding: 0;
          background-color: transparent;
          color: $textHex;
          font-family: -apple-system, Roboto, sans-serif;
          font-size: 15px;
          line-height: 1.55;
          word-wrap: break-word;
          overflow-wrap: break-word;
        }
        a { color: $linkHex; text-decoration: none; }
        img { max-width: 100%; height: auto; border-radius: 8px; }
        pre, code {
          white-space: pre-wrap;
          word-break: break-word;
          font-family: monospace;
          font-size: 13px;
        }
        blockquote {
          margin: 8px 0;
          padding-left: 12px;
          border-left: 2px solid $quoteBorderHex;
          opacity: 0.85;
        }
        table { max-width: 100%; border-collapse: collapse; }
      </style>
    </head>
    <body>$bodyHtml</body>
    </html>
""".trimIndent()
