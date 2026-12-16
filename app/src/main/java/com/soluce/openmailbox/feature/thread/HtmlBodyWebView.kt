package com.soluce.openmailbox.feature.thread

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.SystemClock
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream
import java.util.Locale

private val MIN_INITIAL_HEIGHT_DP = 96.dp
private val MIN_MEASURED_HEIGHT_DP = 48.dp
private const val CONTENT_HEIGHT_BUFFER_DP = 4
private const val READY_FALLBACK_DELAY_MS = 350L
private const val FADE_IN_DURATION_MS = 120

/**
 * Sandboxed HTML email renderer using Android [WebView] with JavaScript disabled,
 * file/content access disabled, and remote network loads blocked unless
 * [allowRemoteImages] is explicitly enabled by the user.
 *
 * By default (`!forceLightMode`), harmonizes the email document with the active
 * Material 3 [MaterialTheme.colorScheme] via injected CSS on all API levels
 * (disabling Chromium algorithmic darkening so dark/light email traps such as
 * `<meta name="color-scheme" content="light dark">` never invert or black out).
 * When [forceLightMode] is enabled, renders the original email styling on a
 * clean white paper surface so users can inspect original newsletter artwork.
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
    val colorScheme = MaterialTheme.colorScheme
    val surfaceColor = colorScheme.surface
    val isDarkTheme = surfaceColor.luminance() < 0.5f

    val themePalette = remember(
        isDarkTheme,
        colorScheme.surface,
        colorScheme.surfaceContainerLow,
        colorScheme.onSurface,
        colorScheme.onSurfaceVariant,
        colorScheme.primary,
        colorScheme.primaryContainer,
        colorScheme.onPrimaryContainer,
        colorScheme.outlineVariant,
    ) {
        HtmlThemePalette(
            isDark = isDarkTheme,
            surfaceHex = colorToCssHex(colorScheme.surface.toArgb()),
            surfaceContainerLowHex = colorToCssHex(colorScheme.surfaceContainerLow.toArgb()),
            onSurfaceHex = colorToCssHex(colorScheme.onSurface.toArgb()),
            onSurfaceVariantHex = colorToCssHex(colorScheme.onSurfaceVariant.toArgb()),
            primaryHex = colorToCssHex(colorScheme.primary.toArgb()),
            primaryContainerHex = colorToCssHex(colorScheme.primaryContainer.toArgb()),
            onPrimaryContainerHex = colorToCssHex(colorScheme.onPrimaryContainer.toArgb()),
            outlineVariantHex = colorToCssHex(colorScheme.outlineVariant.toArgb()),
        )
    }

    val containerBgColor = if (forceLightMode) Color.White else surfaceColor
    val webViewBgColorArgb = if (forceLightMode) AndroidColor.WHITE else surfaceColor.toArgb()

    var pendingSuspiciousUrl by remember { mutableStateOf<String?>(null) }

    val renderKey = remember(
        html,
        allowRemoteImages,
        forceLightMode,
        themePalette,
    ) {
        HtmlRenderKey(
            htmlIdentity = System.identityHashCode(html),
            htmlLength = html.length,
            htmlHash = html.hashCode(),
            allowRemoteImages = allowRemoteImages,
            forceLightMode = forceLightMode,
            palette = themePalette,
        )
    }

    var contentHeightDp by remember(renderKey) { mutableStateOf(MIN_INITIAL_HEIGHT_DP) }
    var isReady by remember(renderKey) { mutableStateOf(false) }

    // Safety fallback so the WebView can never remain invisible even if
    // onPageCommitVisible / postVisualStateCallback are delayed or skipped.
    LaunchedEffect(renderKey) {
        delay(READY_FALLBACK_DELAY_MS)
        isReady = true
    }

    val contentAlpha by animateFloatAsState(
        targetValue = if (isReady) 1f else 0f,
        animationSpec = tween(durationMillis = FADE_IN_DURATION_MS),
        label = "htmlWebViewFadeIn",
    )

    val currentAllowRemoteImages by rememberUpdatedState(allowRemoteImages)
    val currentOnReady by rememberUpdatedState(newValue = { isReady = true })
    val currentOnContentHeightChanged by rememberUpdatedState(
        newValue = { heightCssPx: Int ->
            val targetDp = (heightCssPx + CONTENT_HEIGHT_BUFFER_DP)
                .dp
                .coerceAtLeast(MIN_MEASURED_HEIGHT_DP)
            if (contentHeightDp != targetDp) {
                contentHeightDp = targetDp
            }
        },
    )

    val wrappedHtml = remember(html, allowRemoteImages, forceLightMode, themePalette) {
        buildStyledHtmlDocument(
            bodyHtml = html,
            allowRemoteImages = allowRemoteImages,
            forceLightMode = forceLightMode,
            palette = themePalette,
        )
    }

    val webViewContent: @Composable (Modifier) -> Unit = { viewModifier ->
        Box(
            modifier = viewModifier
                .fillMaxWidth()
                .background(containerBgColor),
        ) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(contentHeightDp)
                    .graphicsLayer { alpha = contentAlpha },
                factory = { ctx ->
                    AutoSizingWebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(webViewBgColorArgb)
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false
                        isNestedScrollingEnabled = false
                        onContentHeightChanged = { heightCssPx ->
                            currentOnContentHeightChanged(heightCssPx)
                        }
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
                                isAlgorithmicDarkeningAllowed = false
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

                            override fun onPageCommitVisible(view: WebView, url: String?) {
                                super.onPageCommitVisible(view, url)
                                val autoView = view as? AutoSizingWebView ?: return
                                val gen = autoView.currentGeneration()
                                autoView.syncContentHeight()
                                autoView.scheduleDelayedHeightChecks()
                                autoView.postVisualStateReady(gen) {
                                    currentOnReady()
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                super.onPageFinished(view, url)
                                val autoView = view as? AutoSizingWebView ?: return
                                val gen = autoView.currentGeneration()
                                autoView.syncContentHeight()
                                autoView.scheduleDelayedHeightChecks()
                                autoView.postVisualStateReady(gen) {
                                    currentOnReady()
                                }
                            }
                        }
                        tag = renderKey
                        loadHtmlDocument(wrappedHtml)
                    }
                },
                update = { webView ->
                    if (webView.tag != renderKey) {
                        webView.setBackgroundColor(webViewBgColorArgb)
                        webView.settings.apply {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                isAlgorithmicDarkeningAllowed = false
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
                        webView.loadHtmlDocument(wrappedHtml)
                    }
                },
                onRelease = { webView ->
                    webView.cleanup()
                },
            )
        }
    }

    if (forceLightMode) {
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
        webViewContent(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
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

/**
 * [WebView] subclass that reliably tracks Chromium [getContentHeight] updates
 * inside Compose `LazyColumn` so complex emails never collapse to `0dp` and
 * dynamically expand when inline elements (such as `<details>` quotes) open.
 */
private class AutoSizingWebView(context: Context) : WebView(context) {
    var onContentHeightChanged: ((Int) -> Unit)? = null

    private var isInitialized: Boolean = false
    private var isDestroyed: Boolean = false
    private var loadGeneration: Long = 0L
    private var lastReportedContentHeight: Int = 0
    private var lastThrottledCheckUptimeMs: Long = 0L
    private var pendingImmediateCheck: Boolean = false
    private val delayedRunnables = mutableListOf<Runnable>()

    private val immediateCheckRunnable = Runnable {
        pendingImmediateCheck = false
        syncContentHeight()
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncContentHeightThrottled()
        true
    }

    init {
        isInitialized = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isDestroyed) {
            val vto = viewTreeObserver
            if (vto != null && vto.isAlive) {
                vto.addOnPreDrawListener(preDrawListener)
            }
        }
    }

    override fun onDetachedFromWindow() {
        removePreDrawListenerSafely()
        cancelPendingChecks()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        syncContentHeightThrottled()
    }

    override fun invalidate() {
        super.invalidate()
        syncContentHeightThrottled()
    }

    override fun onOverScrolled(
        scrollX: Int,
        scrollY: Int,
        clampedX: Boolean,
        clampedY: Boolean,
    ) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        syncContentHeightThrottled()
    }

    fun loadHtmlDocument(html: String) {
        if (!isInitialized || isDestroyed) return
        cancelPendingChecks()
        loadGeneration += 1L
        lastReportedContentHeight = 0
        lastThrottledCheckUptimeMs = 0L
        loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        scheduleDelayedHeightChecks()
    }

    fun currentGeneration(): Long = loadGeneration

    fun postVisualStateReady(expectedGeneration: Long, onReady: () -> Unit) {
        if (!isInitialized || isDestroyed || expectedGeneration != loadGeneration) return
        postVisualStateCallback(
            expectedGeneration,
            object : VisualStateCallback() {
                override fun onComplete(completedRequestId: Long) {
                    if (isDestroyed || completedRequestId != loadGeneration) return
                    syncContentHeight()
                    onReady()
                }
            },
        )
    }

    fun scheduleDelayedHeightChecks() {
        if (!isInitialized || isDestroyed) return
        val generation = loadGeneration
        syncContentHeight()
        for (delayMs in HEIGHT_RECHECK_DELAYS_MS) {
            val runnable = Runnable {
                if (!isDestroyed && generation == loadGeneration) {
                    syncContentHeight()
                }
            }
            delayedRunnables.add(runnable)
            postDelayed(runnable, delayMs)
        }
    }

    fun syncContentHeight() {
        if (!isInitialized || isDestroyed) return
        val measured = contentHeight
        if (measured > 0 && measured != lastReportedContentHeight) {
            lastReportedContentHeight = measured
            onContentHeightChanged?.invoke(measured)
        }
    }

    private fun syncContentHeightThrottled() {
        if (!isInitialized || isDestroyed || pendingImmediateCheck) return
        val now = SystemClock.uptimeMillis()
        if (now - lastThrottledCheckUptimeMs < HEIGHT_CHECK_THROTTLE_MS) return
        lastThrottledCheckUptimeMs = now
        pendingImmediateCheck = true
        post(immediateCheckRunnable)
    }

    private fun removePreDrawListenerSafely() {
        val vto = viewTreeObserver
        if (vto != null && vto.isAlive) {
            vto.removeOnPreDrawListener(preDrawListener)
        }
    }

    private fun cancelPendingChecks() {
        removeCallbacks(immediateCheckRunnable)
        pendingImmediateCheck = false
        for (runnable in delayedRunnables) {
            removeCallbacks(runnable)
        }
        delayedRunnables.clear()
    }

    fun cleanup() {
        isDestroyed = true
        onContentHeightChanged = null
        removePreDrawListenerSafely()
        cancelPendingChecks()
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        removeAllViews()
        destroy()
    }

    companion object {
        private val HEIGHT_RECHECK_DELAYS_MS = longArrayOf(50L, 200L, 500L)
        private const val HEIGHT_CHECK_THROTTLE_MS = 50L
    }
}

@Immutable
internal data class HtmlThemePalette(
    val isDark: Boolean,
    val surfaceHex: String,
    val surfaceContainerLowHex: String,
    val onSurfaceHex: String,
    val onSurfaceVariantHex: String,
    val primaryHex: String,
    val primaryContainerHex: String,
    val onPrimaryContainerHex: String,
    val outlineVariantHex: String,
)

@Immutable
private data class HtmlRenderKey(
    val htmlIdentity: Int,
    val htmlLength: Int,
    val htmlHash: Int,
    val allowRemoteImages: Boolean,
    val forceLightMode: Boolean,
    val palette: HtmlThemePalette,
)

internal fun colorToCssHex(argb: Int): String =
    String.format(Locale.US, "#%06X", argb and 0x00FFFFFF)

private val META_COLOR_SCHEME_REGEX = Regex(
    pattern = """<meta\b[^>]*\bname\s*=\s*["']?(?:supported-)?color-schemes?["']?[^>]*>""",
    options = setOf(RegexOption.IGNORE_CASE),
)

internal fun stripColorSchemeMeta(html: String): String =
    META_COLOR_SCHEME_REGEX.replace(html, "")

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

internal fun buildStyledHtmlDocument(
    bodyHtml: String,
    allowRemoteImages: Boolean,
    forceLightMode: Boolean,
    palette: HtmlThemePalette,
): String {
    val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages)
    val sanitizedBodyHtml = stripColorSchemeMeta(collapseQuotedReplies(bodyHtml))
    val hideBlockedRemoteImagesCss = if (!allowRemoteImages) {
        """
        img[src^="http://" i], img[src^="https://" i], img[src^="//"] {
          display: none !important;
        }
        """.trimIndent()
    } else {
        ""
    }

    val colorSchemeMeta = if (forceLightMode) {
        "light"
    } else if (palette.isDark) {
        "dark"
    } else {
        "light"
    }

    val baseBgHex = if (forceLightMode) "#ffffff" else palette.surfaceHex
    val baseFgHex = if (forceLightMode) "#1c1b1f" else palette.onSurfaceHex

    val harmonizedOverrideBlock = if (!forceLightMode) {
        """
        <style id="om-md3-theme">
          html, body {
            margin: 0 !important;
            padding: 12px 0 !important;
            width: 100% !important;
            max-width: 100% !important;
            box-sizing: border-box !important;
            background-color: ${palette.surfaceHex} !important;
            color: ${palette.onSurfaceHex} !important;
          }
          table, thead, tbody, tfoot, tr, td, th,
          div, section, article, header, footer, main, center,
          span, p, font, h1, h2, h3, h4, h5, h6, li, ul, ol {
            background-color: transparent !important;
            background-image: none !important;
            color: inherit !important;
            border-color: ${palette.outlineVariantHex} !important;
          }
          a {
            color: ${palette.primaryHex} !important;
            text-decoration: underline;
            text-underline-offset: 2px;
            text-decoration-thickness: 1px;
            overflow-wrap: anywhere;
            word-break: break-word;
          }
          a[style*="background"], a[style*="padding"] {
            display: inline-block;
            background-color: ${palette.primaryContainerHex} !important;
            color: ${palette.onPrimaryContainerHex} !important;
            border-radius: 10px !important;
            text-decoration: none !important;
          }
          a[style*="background"] *, a[style*="padding"] * {
            color: ${palette.onPrimaryContainerHex} !important;
          }
          blockquote {
            margin: 10px 0;
            padding: 8px 12px;
            background-color: ${palette.surfaceContainerLowHex} !important;
            border-left: 3px solid ${palette.outlineVariantHex} !important;
            border-radius: 0 8px 8px 0;
            color: ${palette.onSurfaceVariantHex} !important;
          }
          pre, code {
            background-color: ${palette.surfaceContainerLowHex} !important;
            color: ${palette.onSurfaceHex} !important;
          }
          pre code {
            background-color: transparent !important;
          }
          hr {
            border: none;
            border-top: 1px solid ${palette.outlineVariantHex} !important;
          }
          summary.om-quote-btn {
            background-color: ${palette.surfaceContainerLowHex} !important;
            color: ${palette.onSurfaceVariantHex} !important;
            border: 1px solid ${palette.outlineVariantHex} !important;
          }
          img {
            max-width: 100% !important;
            height: auto !important;
            border-radius: 6px;
          }
          $hideBlockedRemoteImagesCss
        </style>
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
      <meta name="color-scheme" content="$colorSchemeMeta" />
      <style>
        *, *::before, *::after {
          box-sizing: border-box !important;
          max-width: 100% !important;
        }
        html {
          width: 100% !important;
          max-width: 100% !important;
          height: auto !important;
          min-height: 0 !important;
          overflow-x: hidden !important;
          margin: 0 !important;
          padding: 0 !important;
          background-color: $baseBgHex;
        }
        body {
          width: 100% !important;
          max-width: 100% !important;
          height: auto !important;
          min-height: 0 !important;
          overflow-x: hidden !important;
          margin: 0 !important;
          padding: ${if (forceLightMode) "14px 16px" else "12px 0"} !important;
          background-color: $baseBgHex;
          color: $baseFgHex;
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
    <body>$sanitizedBodyHtml
    $harmonizedOverrideBlock
    </body>
    </html>
""".trimIndent()
}
