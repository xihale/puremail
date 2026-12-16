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
import androidx.compose.runtime.Immutable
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

    val onSurface = MaterialTheme.colorScheme.onSurface
    val primary = MaterialTheme.colorScheme.primary
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val surfaceContainerLowest = MaterialTheme.colorScheme.surfaceContainerLowest

    val textHex = remember(onSurface) { onSurface.toHexCss() }
    val linkHex = remember(primary) { primary.toHexCss() }
    val quoteBorderHex = remember(outlineVariant) { outlineVariant.toHexCss() }
    val bgHex = remember(surfaceContainerLowest) { surfaceContainerLowest.toHexCss() }

    val renderKey = remember(html, textHex, linkHex, quoteBorderHex, bgHex, allowRemoteImages) {
        HtmlRenderKey(
            htmlIdentity = System.identityHashCode(html),
            htmlLength = html.length,
            htmlHash = html.hashCode(),
            textHex = textHex,
            linkHex = linkHex,
            quoteBorderHex = quoteBorderHex,
            bgHex = bgHex,
            allowRemoteImages = allowRemoteImages,
        )
    }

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
                    cacheMode = if (allowRemoteImages) {
                        WebSettings.LOAD_DEFAULT
                    } else {
                        WebSettings.LOAD_NO_CACHE
                    }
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
                tag = renderKey
                loadDataWithBaseURL(null, wrappedHtml, "text/html", "UTF-8", null)
            }
        },
        update = { webView ->
            if (webView.tag != renderKey) {
                webView.settings.apply {
                    cacheMode = if (allowRemoteImages) {
                        WebSettings.LOAD_DEFAULT
                    } else {
                        WebSettings.LOAD_NO_CACHE
                    }
                    blockNetworkLoads = !allowRemoteImages
                    blockNetworkImage = !allowRemoteImages
                    loadsImagesAutomatically = allowRemoteImages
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

@Immutable
private data class HtmlRenderKey(
    val htmlIdentity: Int,
    val htmlLength: Int,
    val htmlHash: Int,
    val textHex: String,
    val linkHex: String,
    val quoteBorderHex: String,
    val bgHex: String,
    val allowRemoteImages: Boolean,
)

private val UPPER_HEX_DIGITS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'A', 'B', 'C', 'D', 'E', 'F',
)

private fun Color.toHexCss(): String {
    val rgb = 0xFFFFFF and toArgb()
    val chars = CharArray(7)
    chars[0] = '#'
    chars[1] = UPPER_HEX_DIGITS[(rgb ushr 20) and 0xF]
    chars[2] = UPPER_HEX_DIGITS[(rgb ushr 16) and 0xF]
    chars[3] = UPPER_HEX_DIGITS[(rgb ushr 12) and 0xF]
    chars[4] = UPPER_HEX_DIGITS[(rgb ushr 8) and 0xF]
    chars[5] = UPPER_HEX_DIGITS[(rgb ushr 4) and 0xF]
    chars[6] = UPPER_HEX_DIGITS[rgb and 0xF]
    return String(chars)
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
