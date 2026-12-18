package top.xihale.puremail.feature.thread

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream
import java.util.Locale

private val MIN_INITIAL_HEIGHT_DP = 96.dp
internal const val MIN_MEASURED_HEIGHT_CSS_PX = 48
internal const val MAX_MEASURED_HEIGHT_CSS_PX = 20_000
private val MIN_MEASURED_HEIGHT_DP = MIN_MEASURED_HEIGHT_CSS_PX.dp
private val MAX_MEASURED_HEIGHT_DP = MAX_MEASURED_HEIGHT_CSS_PX.dp
private const val READY_FALLBACK_DELAY_MS = 350L
private const val FADE_IN_DURATION_MS = 120
private const val MAX_MOBILE_HORIZONTAL_PADDING_PX = 20
private const val CLAMPED_HORIZONTAL_PADDING_PX = 12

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

    var pendingSuspiciousLink by remember { mutableStateOf<Pair<String?, String>?>(null) }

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

    val contentAlphaState = animateFloatAsState(
        targetValue = if (isReady) 1f else 0f,
        animationSpec = tween(durationMillis = FADE_IN_DURATION_MS),
        label = "htmlWebViewFadeIn",
    )

    val currentAllowRemoteImages by rememberUpdatedState(allowRemoteImages)
    val currentOnReady by rememberUpdatedState(newValue = { isReady = true })
    val currentOnContentHeightChanged by rememberUpdatedState(
        newValue = { heightCssPx: Int ->
            val targetDp = clampMeasuredHeightDp(heightCssPx)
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
                    .graphicsLayer { alpha = contentAlphaState.value },
                factory = { ctx ->
                    AutoSizingWebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(webViewBgColorArgb)
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = true
                        isNestedScrollingEnabled = false
                        onContentHeightChanged = { heightCssPx ->
                            currentOnContentHeightChanged(heightCssPx)
                        }
                        @Suppress("DEPRECATION")
                        settings.apply {
                            // CSP `script-src 'none'` blocks all email scripts & inline handlers;
                            // host-only `evaluateJavascript` runs in the isolated host context
                            // to normalize desktop spacer tables and measure `#puremail-body-root`.
                            javaScriptEnabled = true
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
                                val url = request.url?.toString()
                                if (shouldHandleExternalNavigation(url = url, hasGesture = request.hasGesture())) {
                                    val targetUrl = url!!
                                    val autoView = view as? AutoSizingWebView
                                    if (autoView != null) {
                                        autoView.resolveClickedLinkDisplayText(targetUrl) { displayText ->
                                            if (HtmlSafetyPolicy.isSuspiciousLink(displayText = displayText, href = targetUrl)) {
                                                pendingSuspiciousLink = displayText to targetUrl
                                            } else {
                                                openExternalUrl(view.context, targetUrl)
                                            }
                                        }
                                    } else if (HtmlSafetyPolicy.isSuspiciousLink(displayText = null, href = targetUrl)) {
                                        pendingSuspiciousLink = null to targetUrl
                                    } else {
                                        openExternalUrl(view.context, targetUrl)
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

    val suspiciousLink = pendingSuspiciousLink
    if (suspiciousLink != null) {
        val (displayText, suspiciousUrl) = suspiciousLink
        SuspiciousLinkDialog(
            displayText = displayText,
            targetUrl = suspiciousUrl,
            onConfirm = {
                pendingSuspiciousLink = null
                openExternalUrl(context, suspiciousUrl)
            },
            onDismiss = { pendingSuspiciousLink = null },
        )
    }
}

/**
 * [WebView] subclass that measures the intrinsic height of `#puremail-body-root`
 * via host-only `evaluateJavascript` (while email scripts remain blocked by CSP
 * `script-src 'none'`).
 *
 * Measuring `#puremail-body-root`'s `getBoundingClientRect().height` is completely
 * independent of the WebView's own layout height, eliminating the classic Chromium
 * `getContentHeight()` + `PreDrawListener` infinite-growth feedback loop during scroll.
 */
private class AutoSizingWebView(context: Context) : WebView(context) {
    var onContentHeightChanged: ((Int) -> Unit)? = null

    private var isInitialized: Boolean = false
    private var isDestroyed: Boolean = false
    private var loadGeneration: Long = 0L
    private var lastReportedContentHeight: Int = 0
    private var downX: Float = 0f
    private var downY: Float = 0f
    private val delayedRunnables = mutableListOf<Runnable>()

    init {
        isInitialized = true
    }

    override fun onDetachedFromWindow() {
        cancelPendingChecks()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        val scrollDir = if (dx > 0f) -1 else 1
                        if (canScrollHorizontally(scrollDir) || canScrollHorizontally(-scrollDir)) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
        val handled = super.onTouchEvent(event)
        // Re-measure shortly after tap release so `<details class="om-quote">`
        // expand/collapse updates height without ever firing during LazyColumn scroll.
        if (event?.actionMasked == MotionEvent.ACTION_UP) {
            scheduleTapHeightRecheck()
        }
        return handled
    }

    fun loadHtmlDocument(html: String) {
        if (!isInitialized || isDestroyed) return
        cancelPendingChecks()
        loadGeneration += 1L
        lastReportedContentHeight = 0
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
        cancelPendingChecks()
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

    private fun scheduleTapHeightRecheck() {
        if (!isInitialized || isDestroyed) return
        val generation = loadGeneration
        for (delayMs in TAP_RECHECK_DELAYS_MS) {
            val runnable = Runnable {
                if (!isDestroyed && generation == loadGeneration) {
                    syncContentHeight()
                }
            }
            delayedRunnables.add(runnable)
            postDelayed(runnable, delayMs)
        }
    }

    fun resolveClickedLinkDisplayText(targetUrl: String, onResolved: (String?) -> Unit) {
        if (!isInitialized || isDestroyed) {
            onResolved(null)
            return
        }
        val expectedGen = loadGeneration
        evaluateJavascript(buildResolveClickedLinkTextJs(targetUrl)) { rawResult ->
            if (isDestroyed || expectedGen != loadGeneration) return@evaluateJavascript
            onResolved(parseJsStringResult(rawResult))
        }
    }

    fun syncContentHeight() {
        if (!isInitialized || isDestroyed) return
        val expectedGen = loadGeneration
        evaluateJavascript(LAYOUT_NORMALIZE_AND_MEASURE_JS) { rawResult ->
            if (isDestroyed || expectedGen != loadGeneration) return@evaluateJavascript
            val measured = parseMeasuredCssHeight(rawResult)
            if (measured > 0) {
                reportHeightIfMeaningful(measured)
            }
        }
    }

    private fun reportHeightIfMeaningful(measuredCssPx: Int) {
        if (measuredCssPx <= 0) return
        // Ignore 1-2px subpixel rounding jitter once initial height is settled.
        if (lastReportedContentHeight > 0 && kotlin.math.abs(measuredCssPx - lastReportedContentHeight) <= 2) {
            return
        }
        lastReportedContentHeight = measuredCssPx
        onContentHeightChanged?.invoke(measuredCssPx)
    }

    private fun cancelPendingChecks() {
        for (runnable in delayedRunnables) {
            removeCallbacks(runnable)
        }
        delayedRunnables.clear()
    }

    fun cleanup() {
        isDestroyed = true
        onContentHeightChanged = null
        cancelPendingChecks()
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        removeAllViews()
        destroy()
    }

    companion object {
        private val HEIGHT_RECHECK_DELAYS_MS = longArrayOf(60L, 220L, 600L, 1200L)
        private val TAP_RECHECK_DELAYS_MS = longArrayOf(80L, 240L)
    }
}

internal fun shouldHandleExternalNavigation(url: String?, hasGesture: Boolean): Boolean =
    hasGesture && !url.isNullOrBlank() && HtmlSafetyPolicy.isAllowedExternalScheme(url)

internal fun clampMeasuredHeightDp(heightCssPx: Int): Dp =
    heightCssPx.dp.coerceIn(MIN_MEASURED_HEIGHT_DP, MAX_MEASURED_HEIGHT_DP)

internal fun parseMeasuredCssHeight(rawJsResult: String?): Int {
    if (rawJsResult.isNullOrBlank() || rawJsResult == "null" || rawJsResult == "undefined") return 0
    val cleaned = rawJsResult.trim().trim('"')
    val parsed = cleaned.toDoubleOrNull() ?: return 0
    if (!parsed.isFinite() || parsed <= 0.0) return 0
    return kotlin.math.ceil(parsed)
        .coerceAtMost(MAX_MEASURED_HEIGHT_CSS_PX.toDouble())
        .toInt()
}

internal fun quoteJsString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\u2028' -> append("\\u2028")
            '\u2029' -> append("\\u2029")
            else -> if (ch.code < 0x20) {
                append(String.format(Locale.US, "\\u%04x", ch.code))
            } else {
                append(ch)
            }
        }
    }
    append('"')
}

internal fun parseJsStringResult(rawJsResult: String?): String? {
    if (rawJsResult.isNullOrBlank()) return null
    val trimmed = rawJsResult.trim()
    if (trimmed == "null" || trimmed == "undefined") return null
    val unquoted = if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
        val sb = StringBuilder(trimmed.length - 2)
        var i = 1
        val end = trimmed.length - 1
        while (i < end) {
            val c = trimmed[i]
            if (c == '\\' && i + 1 < end) {
                when (val next = trimmed[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000C'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < end) {
                            val code = trimmed.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(next)
                                i += 2
                            }
                        } else {
                            sb.append(next)
                            i += 2
                        }
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(c)
                i += 1
            }
        }
        sb.toString()
    } else {
        trimmed
    }
    return unquoted.trim().takeIf { it.isNotEmpty() }
}

internal fun buildResolveClickedLinkTextJs(targetUrl: String): String {
    val quotedTarget = quoteJsString(targetUrl)
    return """
(function() {
  var target = $quotedTarget;
  var normalize = function(s) {
    if (!s) return null;
    var t = String(s).replace(/\s+/g, ' ').trim();
    if (!t) return null;
    return t.length > 512 ? t.slice(0, 512) : t;
  };
  var last = window.__omLastClickedLink;
  window.__omLastClickedLink = null;
  if (last && last.href === target) {
    var lastText = normalize(last.text);
    if (lastText) return lastText;
  }
  var active = document.activeElement;
  while (active && active.nodeType === 1) {
    if (active.tagName === 'A' && active.href === target) {
      var activeText = normalize(active.textContent);
      if (activeText) return activeText;
      break;
    }
    active = active.parentElement;
  }
  var root = document.getElementById('puremail-body-root') || document.body;
  if (root) {
    var anchors = root.querySelectorAll('a[href]');
    var matchedText = null;
    var matchCount = 0;
    for (var i = 0; i < anchors.length; i++) {
      if (anchors[i].href === target) {
        var candidate = normalize(anchors[i].textContent);
        if (candidate) {
          if (matchCount === 0) {
            matchedText = candidate;
          } else if (matchedText !== candidate) {
            matchedText = null;
          }
          matchCount++;
        }
      }
    }
    if (matchedText) return matchedText;
  }
  return null;
})();
    """.trimIndent()
}

internal val LAYOUT_NORMALIZE_AND_MEASURE_JS: String = """
(function() {
  var root = document.getElementById('puremail-body-root');
  if (!root) return Math.ceil(document.body ? document.body.scrollHeight : 0);

  if (!root.dataset.omNormalized) {
    root.dataset.omNormalized = '1';

    // 1. Neutralize pure spacer <td>/<th> cells in multi-cell rows (e.g. 3-column centering tables).
    var cells = root.querySelectorAll('td, th');
    for (var i = 0; i < cells.length; i++) {
      var cell = cells[i];
      var row = cell.parentElement;
      var siblingCount = row ? row.children.length : 1;
      if (siblingCount > 1) {
        var text = (cell.textContent || '').replace(/[\s\u00a0\u200b\ufeff]/g, '');
        var hasRealImg = false;
        var imgs = cell.querySelectorAll('img');
        for (var j = 0; j < imgs.length; j++) {
          var img = imgs[j];
          var w = img.naturalWidth || img.width || parseInt(img.getAttribute('width') || '0', 10) || 0;
          var h = img.naturalHeight || img.height || parseInt(img.getAttribute('height') || '0', 10) || 0;
          if (w > 4 && h > 4) { hasRealImg = true; break; }
        }
        if (text.length === 0 && !hasRealImg) {
          cell.style.setProperty('display', 'none', 'important');
          continue;
        }
        if (cell.hasAttribute('width') || (cell.style && cell.style.width)) {
          cell.style.setProperty('width', 'auto', 'important');
        }
      }
    }

    // 2. Clamp excessive desktop horizontal padding/margins on mobile viewports,
    //    while preserving `auto` / symmetric horizontal centering margins.
    var containers = root.querySelectorAll('table, td, th, div, section, article, center');
    for (var k = 0; k < containers.length; k++) {
      var el = containers[k];
      var cs = window.getComputedStyle(el);
      if (!cs) continue;
      var pl = parseFloat(cs.paddingLeft) || 0;
      var pr = parseFloat(cs.paddingRight) || 0;
      if (pl > $MAX_MOBILE_HORIZONTAL_PADDING_PX) {
        el.style.setProperty('padding-left', '${CLAMPED_HORIZONTAL_PADDING_PX}px', 'important');
      }
      if (pr > $MAX_MOBILE_HORIZONTAL_PADDING_PX) {
        el.style.setProperty('padding-right', '${CLAMPED_HORIZONTAL_PADDING_PX}px', 'important');
      }
      var inlineMl = (el.style && el.style.marginLeft) || '';
      var inlineMr = (el.style && el.style.marginRight) || '';
      var isAutoCentered = inlineMl === 'auto' || inlineMr === 'auto';
      var ml = parseFloat(cs.marginLeft) || 0;
      var mr = parseFloat(cs.marginRight) || 0;
      var isSymmetricCenter = ml > 24 && mr > 24 && Math.abs(ml - mr) <= 2;
      if (!isAutoCentered && !isSymmetricCenter) {
        if (ml > 24) {
          el.style.setProperty('margin-left', '0px', 'important');
        }
        if (mr > 24) {
          el.style.setProperty('margin-right', '0px', 'important');
        }
      }
    }

    // 3. Tag ONLY genuine CTA button links with `.om-cta-btn` (non-transparent background
    //    AND real button padding) so inline links with `padding:0` or `background:transparent`
    //    never turn into pill blobs.
    var links = root.querySelectorAll('a');
    for (var m = 0; m < links.length; m++) {
      var a = links[m];
      var acs = window.getComputedStyle(a);
      if (!acs) continue;
      var bg = acs.backgroundColor || '';
      var isTransparent = !bg || bg === 'transparent' || /rgba\([^)]*,\s*0(?:\.0+)?\s*\)/.test(bg);
      var apt = parseFloat(acs.paddingTop) || 0;
      var apb = parseFloat(acs.paddingBottom) || 0;
      var apl = parseFloat(acs.paddingLeft) || 0;
      var apr = parseFloat(acs.paddingRight) || 0;
      var hasButtonPadding = (apt >= 6 || apb >= 6) && (apl >= 10 || apr >= 10);
      if (!isTransparent && hasButtonPadding) {
        a.classList.add('om-cta-btn');
      }
    }

    // 4. Record clicked anchor textContent in capture phase (host-only under script-src 'none')
    //    so shouldOverrideUrlLoading can run displayText <-> href phishing checks safely.
    root.addEventListener('click', function(ev) {
      var el = ev.target;
      while (el && el !== root && el.nodeType === 1) {
        if (el.tagName === 'A' && el.hasAttribute('href')) {
          var txt = (el.textContent || '').replace(/\s+/g, ' ').trim();
          window.__omLastClickedLink = {
            href: el.href || '',
            text: txt.length > 512 ? txt.slice(0, 512) : txt
          };
          break;
        }
        el = el.parentElement;
      }
    }, true);
  }

  // 5. Measure intrinsic height of #puremail-body-root + body vertical padding (viewport-independent).
  var bodyCs = window.getComputedStyle(document.body);
  var padY = (parseFloat(bodyCs.paddingTop) || 0) + (parseFloat(bodyCs.paddingBottom) || 0);
  var rectHeight = root.getBoundingClientRect().height || 0;
  return Math.ceil(rectHeight + padY);
})();
""".trimIndent()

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
          html {
            margin: 0 !important;
            padding: 0 !important;
            width: 100% !important;
            max-width: 100% !important;
            height: auto !important;
            min-height: 0 !important;
            box-sizing: border-box !important;
            background-color: ${palette.surfaceHex} !important;
            color: ${palette.onSurfaceHex} !important;
          }
          body {
            margin: 0 !important;
            padding: 12px 0 !important;
            width: 100% !important;
            max-width: 100% !important;
            height: auto !important;
            min-height: 0 !important;
            box-sizing: border-box !important;
            background-color: ${palette.surfaceHex} !important;
            color: ${palette.onSurfaceHex} !important;
          }
          #puremail-body-root {
            display: flow-root !important;
            width: 100% !important;
            max-width: 100% !important;
            height: auto !important;
            min-height: 0 !important;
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
          a.om-cta-btn {
            display: inline-block;
            background-color: ${palette.primaryContainerHex} !important;
            color: ${palette.onPrimaryContainerHex} !important;
            border-radius: 10px !important;
            text-decoration: none !important;
          }
          a.om-cta-btn * {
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
          overflow-x: auto !important;
          -webkit-overflow-scrolling: touch;
          margin: 0 !important;
          padding: 0 !important;
          background-color: $baseBgHex;
        }
        body {
          width: 100% !important;
          max-width: 100% !important;
          height: auto !important;
          min-height: 0 !important;
          overflow-x: auto !important;
          -webkit-overflow-scrolling: touch;
          margin: 0 !important;
          padding: ${if (forceLightMode) "14px 16px" else "12px 0"} !important;
          background-color: $baseBgHex;
          color: $baseFgHex;
          font-family: -apple-system, 'Roboto', system-ui, sans-serif;
          font-size: 15.5px;
          line-height: 1.6;
          overflow-wrap: break-word;
          word-break: normal;
          box-sizing: border-box !important;
        }
        #puremail-body-root {
          display: flow-root !important;
          width: 100% !important;
          height: auto !important;
          min-height: 0 !important;
          overflow-x: auto !important;
          -webkit-overflow-scrolling: touch;
        }
        div, section, article, header, footer, main, aside, nav, center, table, tbody, thead, tfoot, tr, td, th {
          min-width: 0 !important;
          max-width: 100% !important;
        }
        table, tbody, thead, tfoot, tr, td, th {
          height: auto !important;
          min-height: 0 !important;
        }
        td:empty, th:empty {
          width: 0 !important;
          padding: 0 !important;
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
          word-break: normal;
          overflow-wrap: break-word;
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
    <body><div id="puremail-body-root">$sanitizedBodyHtml</div>
    $harmonizedOverrideBlock
    </body>
    </html>
""".trimIndent()
}
