package top.xihale.puremail.feature.thread

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxLightColorScheme
import top.xihale.puremail.ui.motion.PureMailMotion
import java.io.ByteArrayInputStream
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.roundToInt
import android.graphics.Color as AndroidColor

private val MIN_INITIAL_HEIGHT_DP = 96.dp
internal const val MIN_MEASURED_HEIGHT_CSS_PX = 48
internal const val MAX_MEASURED_HEIGHT_CSS_PX = 20_000
private val MIN_MEASURED_HEIGHT_DP = MIN_MEASURED_HEIGHT_CSS_PX.dp
private val MAX_MEASURED_HEIGHT_DP = MAX_MEASURED_HEIGHT_CSS_PX.dp
private const val READY_FALLBACK_DELAY_MS = 350L
private const val ASYNC_STYLE_HTML_THRESHOLD_CHARS = 8_192
private const val MAX_POOLED_WEBVIEWS = 2
private const val FIND_DEBOUNCE_MS = 120L
private const val MAX_FIND_SYNC_STEPS = 256
private const val MAX_MOBILE_HORIZONTAL_PADDING_PX = 8
private const val CLAMPED_HORIZONTAL_PADDING_PX = 0

/**
 * Rendering mode for HTML email bodies.
 *
 * - [CLEAN]: Unified Editorial Reader that harmonizes typography, flattens layout tables,
 *   prunes empty remote-image voids, unifies CTAs, and collapses boilerplate footers.
 * - [ORIGINAL]: Lossless original HTML rendered with light/dark theme adaptation
 *   (`#FFFFFF` paper in light mode, app surface + dark color-scheme in dark mode).
 */
enum class HtmlRenderMode {
    CLEAN,
    ORIGINAL,
}

/**
 * Sandboxed HTML email renderer using Android [WebView] with CSP `script-src 'none'`,
 * file/content access disabled, and remote network loads blocked unless
 * [allowRemoteImages] is explicitly enabled by the user.
 *
 * By default ([HtmlRenderMode.CLEAN]), normalizes the email document into a calm,
 * minimalist editorial reading flow matching the active Material 3
 * [MaterialTheme.colorScheme] (disabling Chromium algorithmic darkening so dark/light
 * email traps never invert or black out). When [HtmlRenderMode.ORIGINAL] is selected,
 * preserves the original email layout and follows the active light/dark theme
 * (injecting color-only dark theme overrides when dark mode is active so
 * hardcoded light email tables adapt cleanly on all API levels).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlBodyWebView(
    html: String?,
    plainText: String,
    allowRemoteImages: Boolean,
    modifier: Modifier = Modifier,
    renderMode: HtmlRenderMode = HtmlRenderMode.CLEAN,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    forceLightTheme: Boolean = false,
    readingTextScalePercent: Int = SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT,
    isParentScrollingProvider: () -> Boolean = { false },
    findQuery: String = "",
    activeMatchIndex: Int = -1,
    onFindMatchCountChanged: ((Int) -> Unit)? = null,
    onActiveMatchOffsetChanged: ((Int) -> Unit)? = null,
) {
    val clampedReadingTextScale = SettingsRepository.clampReadingTextScalePercent(readingTextScalePercent)
    val currentOnFindMatchCountChanged by rememberUpdatedState(onFindMatchCountChanged)
    val currentOnActiveMatchOffsetChanged by rememberUpdatedState(onActiveMatchOffsetChanged)
    if (html.isNullOrBlank()) {
        PlainTextFindBody(
            text = plainText,
            findQuery = findQuery,
            activeMatchIndex = activeMatchIndex,
            onFindMatchCountChanged = onFindMatchCountChanged,
            onActiveMatchOffsetChanged = onActiveMatchOffsetChanged,
            readingTextScalePercent = clampedReadingTextScale,
            modifier = modifier,
        )
        return
    }

    val context = LocalContext.current
    val density = LocalDensity.current
    val colorScheme = MaterialTheme.colorScheme
    val isAppDarkTheme = containerColor.luminance() < 0.5f
    val showLightPaperCard = forceLightTheme && isAppDarkTheme
    val effectiveSurfaceColor =
        if (forceLightTheme) {
            OpenMailboxLightColorScheme.surfaceContainerLow
        } else {
            containerColor
        }

    val isOriginalMode = renderMode == HtmlRenderMode.ORIGINAL
    val themePalette =
        remember(
            forceLightTheme,
            containerColor,
            colorScheme.surfaceContainerLow,
            colorScheme.surfaceContainer,
            colorScheme.onSurface,
            colorScheme.onSurfaceVariant,
            colorScheme.primary,
            colorScheme.onPrimary,
            colorScheme.primaryContainer,
            colorScheme.onPrimaryContainer,
            colorScheme.outlineVariant,
        ) {
            resolveHtmlThemePalette(
                colorScheme = colorScheme,
                containerColor = containerColor,
                forceLightTheme = forceLightTheme,
            )
        }

    val containerBgColor = effectiveSurfaceColor
    val webViewBgColorArgb = effectiveSurfaceColor.toArgb()

    var pendingSuspiciousLink by remember { mutableStateOf<Pair<String?, String>?>(null) }

    val renderKey =
        remember(
            html,
            allowRemoteImages,
            renderMode,
            themePalette,
        ) {
            HtmlRenderKey(
                htmlIdentity = System.identityHashCode(html),
                htmlLength = html.length,
                htmlHash = html.hashCode(),
                allowRemoteImages = allowRemoteImages,
                renderMode = renderMode,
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

    val contentAlphaState =
        animateFloatAsState(
            targetValue = if (isReady) 1f else 0f,
            animationSpec = PureMailMotion.fastEffectsSpec(),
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

    val syncWrappedHtml =
        remember(html, allowRemoteImages, renderMode, themePalette) {
            if (html.length < ASYNC_STYLE_HTML_THRESHOLD_CHARS) {
                buildStyledHtmlDocument(
                    bodyHtml = html,
                    allowRemoteImages = allowRemoteImages,
                    renderMode = renderMode,
                    palette = themePalette,
                )
            } else {
                null
            }
        }
    val asyncWrappedHtml by produceState<Pair<HtmlRenderKey, String>?>(
        initialValue = null,
        key1 = renderKey,
        key2 = syncWrappedHtml != null,
    ) {
        if (syncWrappedHtml != null) {
            value = null
            return@produceState
        }
        value = null
        val styled =
            withContext(Dispatchers.Default) {
                buildStyledHtmlDocument(
                    bodyHtml = html,
                    allowRemoteImages = allowRemoteImages,
                    renderMode = renderMode,
                    palette = themePalette,
                )
            }
        value = renderKey to styled
    }
    val wrappedHtml = syncWrappedHtml ?: asyncWrappedHtml?.takeIf { it.first == renderKey }?.second

    var webViewRef by remember { mutableStateOf<AutoSizingWebView?>(null) }
    val currentScrollingProvider by rememberUpdatedState(isParentScrollingProvider)
    val currentActiveMatchIndex by rememberUpdatedState(activeMatchIndex)
    LaunchedEffect(webViewRef) {
        val webView = webViewRef ?: return@LaunchedEffect
        snapshotFlow { currentScrollingProvider() }
            .distinctUntilChanged()
            .collect { scrolling -> webView.setParentScrolling(scrolling) }
    }
    LaunchedEffect(webViewRef, findQuery) {
        val webView = webViewRef ?: return@LaunchedEffect
        if (findQuery.isBlank()) {
            webView.clearFindSearch()
            currentOnFindMatchCountChanged?.invoke(0)
        } else {
            delay(FIND_DEBOUNCE_MS)
            webView.updateFindQuery(findQuery, currentActiveMatchIndex)
        }
    }
    LaunchedEffect(webViewRef, activeMatchIndex) {
        val webView = webViewRef ?: return@LaunchedEffect
        webView.updateActiveFindMatchIndex(activeMatchIndex)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, webViewRef) {
        val webView = webViewRef
        if (webView == null) {
            onDispose {}
        } else {
            val observer =
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_PAUSE -> webView.onPause()
                        Lifecycle.Event.ON_RESUME -> webView.onResume()
                        else -> Unit
                    }
                }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
    }

    val containerTopPaddingPx =
        with(density) {
            when {
                showLightPaperCard -> 16.dp.roundToPx()
                isOriginalMode -> 4.dp.roundToPx()
                else -> 0
            }
        }
    val currentContainerTopPaddingPx by rememberUpdatedState(containerTopPaddingPx)
    val currentDensityScale by rememberUpdatedState(density.density)
    val outerContainerModifier =
        when {
            showLightPaperCard -> {
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(containerBgColor)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
            }

            isOriginalMode -> {
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .background(containerBgColor)
            }

            else -> {
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .background(containerBgColor)
            }
        }
    Box(
        modifier = outerContainerModifier,
    ) {
        AndroidView(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(contentHeightDp),
            factory = { ctx ->
                HtmlWebViewPool.acquire(ctx).apply {
                    webViewRef = this
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    setParentScrolling(currentScrollingProvider())
                    setBackgroundColor(webViewBgColorArgb)
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = true
                    isNestedScrollingEnabled = false
                    onContentHeightChanged = { heightCssPx ->
                        currentOnContentHeightChanged(heightCssPx)
                    }
                    this.onFindMatchCountChanged = { count ->
                        currentOnFindMatchCountChanged?.invoke(count)
                    }
                    this.onActiveMatchOffsetCssPxChanged = { cssPx ->
                        val offsetPx = currentContainerTopPaddingPx + (cssPx * currentDensityScale).roundToInt()
                        currentOnActiveMatchOffsetChanged?.invoke(offsetPx.coerceAtLeast(0))
                    }
                    settings.apply {
                        // CSP `script-src 'none'` blocks all email scripts & inline handlers;
                        // host-only `evaluateJavascript` runs in the isolated host context
                        // to normalize desktop spacer tables and measure `#puremail-body-root`.
                        javaScriptEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        setSupportMultipleWindows(false)
                        safeBrowsingEnabled = true
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            isAlgorithmicDarkeningAllowed = false
                        }
                        useWideViewPort = false
                        loadWithOverviewMode = false
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        cacheMode =
                            if (allowRemoteImages) {
                                WebSettings.LOAD_DEFAULT
                            } else {
                                WebSettings.LOAD_NO_CACHE
                            }
                        blockNetworkLoads = !allowRemoteImages
                        blockNetworkImage = !allowRemoteImages
                        // Always allow inline data:image/* (resolved cid:) images;
                        // remote images are gated by blockNetwork*, CSP, and shouldInterceptRequest.
                        loadsImagesAutomatically = true
                        textZoom = clampedReadingTextScale
                    }
                    webViewClient =
                        object : WebViewClient() {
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

                            override fun onPageCommitVisible(
                                view: WebView,
                                url: String?,
                            ) {
                                super.onPageCommitVisible(view, url)
                                val autoView = view as? AutoSizingWebView ?: return
                                val gen = autoView.currentGeneration()
                                autoView.syncContentHeight()
                                autoView.scheduleDelayedHeightChecks()
                                autoView.postVisualStateReady(gen) {
                                    currentOnReady()
                                }
                            }

                            override fun onPageFinished(
                                view: WebView,
                                url: String?,
                            ) {
                                super.onPageFinished(view, url)
                                val autoView = view as? AutoSizingWebView ?: return
                                val gen = autoView.currentGeneration()
                                autoView.syncContentHeight()
                                autoView.scheduleDelayedHeightChecks()
                                autoView.onPageFinishedForFind(gen)
                                autoView.postVisualStateReady(gen) {
                                    currentOnReady()
                                }
                            }
                        }
                    if (wrappedHtml != null) {
                        tag = renderKey
                        loadHtmlDocument(wrappedHtml)
                    } else {
                        tag = null
                    }
                }
            },
            update = { webView ->
                webView.setBackgroundColor(webViewBgColorArgb)
                val textZoomChanged = webView.settings.textZoom != clampedReadingTextScale
                if (textZoomChanged) {
                    webView.settings.textZoom = clampedReadingTextScale
                }
                if (wrappedHtml != null && webView.tag != renderKey) {
                    webView.settings.apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            isAlgorithmicDarkeningAllowed = false
                        }
                        cacheMode =
                            if (allowRemoteImages) {
                                WebSettings.LOAD_DEFAULT
                            } else {
                                WebSettings.LOAD_NO_CACHE
                            }
                        blockNetworkLoads = !allowRemoteImages
                        blockNetworkImage = !allowRemoteImages
                        loadsImagesAutomatically = true
                        textZoom = clampedReadingTextScale
                    }
                    webView.tag = renderKey
                    webView.loadHtmlDocument(wrappedHtml)
                } else if (textZoomChanged) {
                    webView.onTextZoomUpdated()
                }
            },
            onRelease = { webView ->
                if (webViewRef === webView) {
                    webViewRef = null
                }
                HtmlWebViewPool.release(webView)
            },
        )
        // Fade a solid cover above the WebView instead of applying alpha/graphicsLayer
        // directly to AndroidView, which forces an offscreen HWUI RenderLayer and can
        // SIGSEGV inside GLFunctorDrawable::onDraw / SkSurface::getCanvas().
        if (contentAlphaState.value < 1f) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = 1f - contentAlphaState.value }
                        .background(containerBgColor),
            )
        }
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
private class AutoSizingWebView(
    context: Context,
) : WebView(context) {
    var onContentHeightChanged: ((Int) -> Unit)? = null
    var onFindMatchCountChanged: ((Int) -> Unit)? = null
    var onActiveMatchOffsetCssPxChanged: ((Int) -> Unit)? = null

    private var isInitialized: Boolean = false
    private var isDestroyed: Boolean = false
    private var loadGeneration: Long = 0L
    private var findSearchGeneration: Long = 0L
    private var lastReportedContentHeight: Int = 0
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var isParentScrolling: Boolean = false
    private var pendingRecheckAfterScroll: Boolean = false
    private var deferredRecheckRunnable: Runnable? = null
    private val delayedRunnables = mutableListOf<Runnable>()
    private var activeFindQuery: String = ""
    private var desiredActiveMatchIndex: Int = -1
    private var currentWebViewMatchOrdinal: Int = -1
    private var currentWebViewMatchCount: Int = 0
    private var pendingFindSyncSteps: Int = 0
    private var isPageLoadedForFind: Boolean = false

    init {
        isInitialized = true
    }

    override fun onDetachedFromWindow() {
        cancelPendingChecks()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (isInitialized && !isDestroyed && oldw > 0 && w > 0 && w != oldw) {
            post {
                if (!isDestroyed) {
                    scheduleDelayedHeightChecks()
                }
            }
        }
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
                        val shouldClaim =
                            shouldWebViewClaimHorizontalDrag(
                                dx = dx,
                                dy = dy,
                                canScrollInDragDirection = canScrollHorizontally(scrollDir),
                            )
                        parent?.requestDisallowInterceptTouchEvent(shouldClaim)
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

    override fun onOverScrolled(
        scrollX: Int,
        scrollY: Int,
        clampedX: Boolean,
        clampedY: Boolean,
    ) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        if (clampedX) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
    }

    fun loadHtmlDocument(html: String) {
        if (!isInitialized || isDestroyed) return
        cancelPendingChecks()
        pendingRecheckAfterScroll = false
        isPageLoadedForFind = false
        currentWebViewMatchOrdinal = -1
        currentWebViewMatchCount = 0
        pendingFindSyncSteps = 0
        loadGeneration += 1L
        lastReportedContentHeight = 0
        loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        scheduleDelayedHeightChecks()
    }

    fun updateFindQuery(
        query: String,
        targetMatchIndex: Int,
    ) {
        if (!isInitialized || isDestroyed) return
        if (query.isBlank()) {
            clearFindSearch()
            return
        }
        activeFindQuery = query
        desiredActiveMatchIndex = targetMatchIndex
        findSearchGeneration += 1L
        currentWebViewMatchOrdinal = -1
        currentWebViewMatchCount = 0
        pendingFindSyncSteps = 0
        if (isPageLoadedForFind) {
            executeFindAllAsync()
        }
    }

    fun updateActiveFindMatchIndex(targetMatchIndex: Int) {
        desiredActiveMatchIndex = targetMatchIndex
        if (!isInitialized || isDestroyed || activeFindQuery.isBlank() || !isPageLoadedForFind) return
        val count = currentWebViewMatchCount
        if (count <= 0 || targetMatchIndex !in 0 until count) return
        val current = currentWebViewMatchOrdinal
        if (current == targetMatchIndex) {
            measureActiveFindMatchOffset(targetMatchIndex)
            return
        }
        val forwardDistance =
            if (current < 0) {
                targetMatchIndex
            } else {
                (targetMatchIndex - current + count) % count
            }
        val backwardDistance =
            if (current < 0) {
                count - targetMatchIndex
            } else {
                (current - targetMatchIndex + count) % count
            }
        val forward = forwardDistance <= backwardDistance
        val steps = minOf(forwardDistance, backwardDistance)
        if (steps <= 0) {
            measureActiveFindMatchOffset(targetMatchIndex)
            return
        }
        pendingFindSyncSteps = (steps - 1).coerceAtMost(MAX_FIND_SYNC_STEPS)
        findNext(forward)
    }

    fun onPageFinishedForFind(expectedGeneration: Long) {
        if (!isInitialized || isDestroyed || expectedGeneration != loadGeneration) return
        isPageLoadedForFind = true
        if (activeFindQuery.isNotBlank()) {
            findSearchGeneration += 1L
            executeFindAllAsync()
        }
    }

    fun clearFindSearch() {
        activeFindQuery = ""
        desiredActiveMatchIndex = -1
        currentWebViewMatchOrdinal = -1
        currentWebViewMatchCount = 0
        pendingFindSyncSteps = 0
        findSearchGeneration += 1L
        if (isInitialized && !isDestroyed) {
            clearMatches()
        }
    }

    private fun executeFindAllAsync() {
        if (!isInitialized || isDestroyed || activeFindQuery.isBlank()) return
        val expectedLoadGen = loadGeneration
        val expectedFindGen = findSearchGeneration
        setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            if (isDestroyed || expectedLoadGen != loadGeneration || expectedFindGen != findSearchGeneration) {
                return@setFindListener
            }
            if (!isDoneCounting) return@setFindListener
            currentWebViewMatchOrdinal = activeMatchOrdinal
            currentWebViewMatchCount = numberOfMatches
            onFindMatchCountChanged?.invoke(numberOfMatches)
            if (
                numberOfMatches > 0 &&
                desiredActiveMatchIndex in 0 until numberOfMatches &&
                activeMatchOrdinal != desiredActiveMatchIndex
            ) {
                if (pendingFindSyncSteps > 0) {
                    pendingFindSyncSteps -= 1
                    val forwardDistance = (desiredActiveMatchIndex - activeMatchOrdinal + numberOfMatches) % numberOfMatches
                    val backwardDistance = (activeMatchOrdinal - desiredActiveMatchIndex + numberOfMatches) % numberOfMatches
                    findNext(forwardDistance <= backwardDistance)
                }
            } else {
                pendingFindSyncSteps = 0
                if (
                    numberOfMatches > 0 &&
                    desiredActiveMatchIndex in 0 until numberOfMatches &&
                    activeMatchOrdinal == desiredActiveMatchIndex
                ) {
                    measureActiveFindMatchOffset(desiredActiveMatchIndex)
                }
            }
        }
        pendingFindSyncSteps = if (desiredActiveMatchIndex > 0) MAX_FIND_SYNC_STEPS else 0
        findAllAsync(activeFindQuery)
    }

    private fun measureActiveFindMatchOffset(targetMatchIndex: Int) {
        if (!isInitialized || isDestroyed || activeFindQuery.isBlank() || targetMatchIndex < 0) return
        val expectedLoadGen = loadGeneration
        val expectedFindGen = findSearchGeneration
        val expectedQuery = activeFindQuery
        evaluateJavascript(buildFindMatchOffsetJs(expectedQuery, targetMatchIndex)) { rawResult ->
            if (
                isDestroyed ||
                expectedLoadGen != loadGeneration ||
                expectedFindGen != findSearchGeneration ||
                desiredActiveMatchIndex != targetMatchIndex
            ) {
                return@evaluateJavascript
            }
            val offsetCssPx = parseFindMatchOffsetCssPx(rawResult) ?: return@evaluateJavascript
            onActiveMatchOffsetCssPxChanged?.invoke(offsetCssPx)
        }
    }

    fun setParentScrolling(scrolling: Boolean) {
        if (!isInitialized || isDestroyed) return
        if (isParentScrolling == scrolling) return
        isParentScrolling = scrolling
        if (scrolling) {
            pendingRecheckAfterScroll = true
        } else if (pendingRecheckAfterScroll) {
            scheduleDeferredRecheck()
        }
    }

    private fun scheduleDeferredRecheck() {
        if (!isInitialized || isDestroyed) return
        deferredRecheckRunnable?.let { removeCallbacks(it) }
        val generation = loadGeneration
        val runnable =
            Runnable {
                deferredRecheckRunnable = null
                if (isDestroyed || generation != loadGeneration) return@Runnable
                if (isParentScrolling) {
                    pendingRecheckAfterScroll = true
                } else {
                    pendingRecheckAfterScroll = false
                    syncContentHeight()
                }
            }
        deferredRecheckRunnable = runnable
        postDelayed(runnable, SCROLL_IDLE_RECHECK_DELAY_MS)
    }

    fun currentGeneration(): Long = loadGeneration

    fun postVisualStateReady(
        expectedGeneration: Long,
        onReady: () -> Unit,
    ) {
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

    fun onTextZoomUpdated() {
        if (!isInitialized || isDestroyed) return
        lastReportedContentHeight = 0
        scheduleDelayedHeightChecks()
    }

    fun scheduleDelayedHeightChecks() {
        if (!isInitialized || isDestroyed) return
        cancelPendingChecks()
        val generation = loadGeneration
        syncContentHeight()
        for (delayMs in HEIGHT_RECHECK_DELAYS_MS) {
            val runnable =
                Runnable {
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
            val runnable =
                Runnable {
                    if (!isDestroyed && generation == loadGeneration) {
                        syncContentHeight()
                    }
                }
            delayedRunnables.add(runnable)
            postDelayed(runnable, delayMs)
        }
    }

    fun resolveClickedLinkDisplayText(
        targetUrl: String,
        onResolved: (String?) -> Unit,
    ) {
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
        if (isParentScrolling) {
            pendingRecheckAfterScroll = true
            return
        }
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
        if (isParentScrolling) {
            pendingRecheckAfterScroll = true
            return
        }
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
        deferredRecheckRunnable?.let { removeCallbacks(it) }
        deferredRecheckRunnable = null
    }

    fun resetForPool() {
        onContentHeightChanged = null
        onFindMatchCountChanged = null
        onActiveMatchOffsetCssPxChanged = null
        cancelPendingChecks()
        activeFindQuery = ""
        desiredActiveMatchIndex = -1
        currentWebViewMatchOrdinal = -1
        currentWebViewMatchCount = 0
        pendingFindSyncSteps = 0
        isPageLoadedForFind = false
        loadGeneration += 1L
        findSearchGeneration += 1L
        lastReportedContentHeight = 0
        isParentScrolling = false
        pendingRecheckAfterScroll = false
        tag = null
        settings.textZoom = SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT
        setFindListener(null)
        clearMatches()
        webViewClient = BLANK_WEB_VIEW_CLIENT
        setBackgroundColor(AndroidColor.TRANSPARENT)
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        onPause()
        (parent as? ViewGroup)?.removeView(this)
    }

    fun cleanup() {
        isDestroyed = true
        onContentHeightChanged = null
        onFindMatchCountChanged = null
        onActiveMatchOffsetCssPxChanged = null
        activeFindQuery = ""
        desiredActiveMatchIndex = -1
        currentWebViewMatchOrdinal = -1
        currentWebViewMatchCount = 0
        pendingFindSyncSteps = 0
        isPageLoadedForFind = false
        findSearchGeneration += 1L
        cancelPendingChecks()
        setFindListener(null)
        clearMatches()
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        removeAllViews()
        destroy()
    }

    companion object {
        private const val SCROLL_IDLE_RECHECK_DELAY_MS = 80L
        private val HEIGHT_RECHECK_DELAYS_MS = longArrayOf(60L, 220L, 600L, 1200L, 2400L)
        private val TAP_RECHECK_DELAYS_MS = longArrayOf(80L, 240L)
        private val BLANK_WEB_VIEW_CLIENT = WebViewClient()
    }
}

private object HtmlWebViewPool {
    private val pool = ArrayDeque<AutoSizingWebView>(MAX_POOLED_WEBVIEWS)

    fun acquire(activityContext: Context): AutoSizingWebView {
        val recycled = pool.pollFirst()
        if (recycled != null) {
            (recycled.context as? MutableContextWrapper)?.baseContext = activityContext
            recycled.onResume()
            return recycled
        }
        return AutoSizingWebView(MutableContextWrapper(activityContext))
    }

    fun release(webView: AutoSizingWebView) {
        val appContext = webView.context.applicationContext
        if (pool.size >= MAX_POOLED_WEBVIEWS) {
            webView.cleanup()
            return
        }
        webView.resetForPool()
        (webView.context as? MutableContextWrapper)?.baseContext = appContext
        pool.addLast(webView)
    }

    fun clear() {
        while (pool.isNotEmpty()) {
            pool.removeFirst().cleanup()
        }
    }
}

internal fun clearHtmlWebViewPool() {
    HtmlWebViewPool.clear()
}

internal fun shouldWebViewClaimHorizontalDrag(
    dx: Float,
    dy: Float,
    canScrollInDragDirection: Boolean,
): Boolean = kotlin.math.abs(dx) > kotlin.math.abs(dy) && canScrollInDragDirection

internal fun shouldHandleExternalNavigation(
    url: String?,
    hasGesture: Boolean,
): Boolean = hasGesture && !url.isNullOrBlank() && HtmlSafetyPolicy.isAllowedExternalScheme(url)

internal fun clampMeasuredHeightDp(heightCssPx: Int): Dp = heightCssPx.dp.coerceIn(MIN_MEASURED_HEIGHT_DP, MAX_MEASURED_HEIGHT_DP)

internal fun parseMeasuredCssHeight(rawJsResult: String?): Int {
    if (rawJsResult.isNullOrBlank() || rawJsResult == "null" || rawJsResult == "undefined") return 0
    val cleaned = rawJsResult.trim().trim('"')
    val parsed = cleaned.toDoubleOrNull() ?: return 0
    if (!parsed.isFinite() || parsed <= 0.0) return 0
    return kotlin.math
        .ceil(parsed)
        .coerceAtMost(MAX_MEASURED_HEIGHT_CSS_PX.toDouble())
        .toInt()
}

internal fun parseFindMatchOffsetCssPx(rawJsResult: String?): Int? {
    if (rawJsResult.isNullOrBlank()) return null
    val cleaned = rawJsResult.trim().trim('"')
    if (cleaned == "null" || cleaned == "undefined") return null
    val parsed = cleaned.toDoubleOrNull() ?: return null
    if (!parsed.isFinite() || parsed < 0.0) return null
    return parsed
        .roundToInt()
        .coerceIn(0, MAX_MEASURED_HEIGHT_CSS_PX)
}

internal fun buildFindMatchOffsetJs(
    query: String,
    targetMatchIndex: Int,
): String {
    val quotedQuery = quoteJsString(query)
    val safeTarget = targetMatchIndex.coerceAtLeast(0)
    return """
(function() {
  var needle = $quotedQuery.toLowerCase();
  if (!needle) return null;
  var targetIndex = $safeTarget;
  var root = document.getElementById('puremail-body-root') || document.body;
  if (!root || !document.createTreeWalker || !document.createRange) return null;
  var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
  var matchCount = 0;
  var node;
  while ((node = walker.nextNode())) {
    var parent = node.parentElement;
    if (!parent) continue;
    var tag = parent.tagName;
    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT') continue;
    var style = window.getComputedStyle ? window.getComputedStyle(parent) : null;
    if (style && (style.display === 'none' || style.visibility === 'hidden')) continue;
    var text = node.nodeValue;
    if (!text) continue;
    var lower = text.toLowerCase();
    var start = 0;
    while (start <= lower.length - needle.length) {
      var found = lower.indexOf(needle, start);
      if (found < 0) break;
      if (matchCount === targetIndex) {
        var range = document.createRange();
        range.setStart(node, found);
        range.setEnd(node, found + needle.length);
        var rect = range.getBoundingClientRect();
        if (rect && (rect.height > 0 || rect.width > 0)) {
          var scrollY = window.scrollY || document.documentElement.scrollTop || 0;
          return Math.max(0, Math.round(rect.top + scrollY));
        }
        return null;
      }
      matchCount++;
      start = found + needle.length;
    }
  }
  return null;
})();
        """.trimIndent()
}

internal fun quoteJsString(value: String): String =
    buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> {
                    append("\\\\")
                }

                '"' -> {
                    append("\\\"")
                }

                '\n' -> {
                    append("\\n")
                }

                '\r' -> {
                    append("\\r")
                }

                '\t' -> {
                    append("\\t")
                }

                '\u2028' -> {
                    append("\\u2028")
                }

                '\u2029' -> {
                    append("\\u2029")
                }

                else -> {
                    if (ch.code < 0x20) {
                        append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

internal fun parseJsStringResult(rawJsResult: String?): String? {
    if (rawJsResult.isNullOrBlank()) return null
    val trimmed = rawJsResult.trim()
    if (trimmed == "null" || trimmed == "undefined") return null
    val unquoted =
        if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
            val sb = StringBuilder(trimmed.length - 2)
            var i = 1
            val end = trimmed.length - 1
            while (i < end) {
                val c = trimmed[i]
                if (c == '\\' && i + 1 < end) {
                    when (val next = trimmed[i + 1]) {
                        '"' -> {
                            sb.append('"')
                            i += 2
                        }

                        '\\' -> {
                            sb.append('\\')
                            i += 2
                        }

                        '/' -> {
                            sb.append('/')
                            i += 2
                        }

                        'b' -> {
                            sb.append('\b')
                            i += 2
                        }

                        'f' -> {
                            sb.append('\u000C')
                            i += 2
                        }

                        'n' -> {
                            sb.append('\n')
                            i += 2
                        }

                        'r' -> {
                            sb.append('\r')
                            i += 2
                        }

                        't' -> {
                            sb.append('\t')
                            i += 2
                        }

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

                        else -> {
                            sb.append(next)
                            i += 2
                        }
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

internal val LAYOUT_NORMALIZE_AND_MEASURE_JS: String =
    """
(function() {
  var root = document.getElementById('puremail-body-root');
  if (!root) return Math.ceil(document.body ? document.body.scrollHeight : 0);

  if (!root.dataset.omNormalized) {
    root.dataset.omNormalized = '1';
    var mode = root.getAttribute('data-om-mode') || 'clean';
    var isDark = root.getAttribute('data-om-dark') === '1';
    var allowRemote = root.getAttribute('data-om-remote-images') === '1';

    if (mode === 'clean') {
      var cleanText = function(s) {
        return (s || '').replace(/[\s\u00a0\u200b-\u200f\u034f\u00ad\ufeff]+/g, ' ').trim();
      };
      var compactTextLen = function(s) {
        return (s || '').replace(/[\s\u00a0\u200b-\u200f\u034f\u00ad\ufeff]/g, '').length;
      };
      var isNonNeutralBg = function(val) {
        if (!val) return false;
        var v = String(val).trim().toLowerCase();
        if (!v || v === 'transparent' || v === 'none' || v === 'inherit' || v === 'initial' || v === 'unset') return false;
        if (v === '#fff' || v === '#ffffff' || v === 'white' || v === 'rgb(255, 255, 255)' || v === 'rgb(255,255,255)') return false;
        if (/rgba\([^)]*,\s*0(?:\.0+)?\s*\)/.test(v)) return false;
        return true;
      };
      var isMutedGrayColor = function(val) {
        if (!val) return false;
        var v = String(val).trim().toLowerCase();
        if (v === 'gray' || v === 'grey' || v === 'darkgray' || v === 'darkgrey' || v === 'silver' || v === 'dimgray' || v === 'dimgrey') {
          return true;
        }
        var r = -1, g = -1, b = -1, a = 1;
        var hex3 = v.match(/^#([0-9a-f])([0-9a-f])([0-9a-f])${'$'}/);
        var hex6 = v.match(/^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})${'$'}/);
        var rgbm = v.match(/^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([\d.]+))?\s*\)${'$'}/);
        if (hex3) {
          r = parseInt(hex3[1] + hex3[1], 16);
          g = parseInt(hex3[2] + hex3[2], 16);
          b = parseInt(hex3[3] + hex3[3], 16);
        } else if (hex6) {
          r = parseInt(hex6[1], 16);
          g = parseInt(hex6[2], 16);
          b = parseInt(hex6[3], 16);
        } else if (rgbm) {
          r = parseInt(rgbm[1], 10);
          g = parseInt(rgbm[2], 10);
          b = parseInt(rgbm[3], 10);
          if (rgbm[4] !== undefined) a = parseFloat(rgbm[4]);
        } else {
          return false;
        }
        if (a < 0.72) return true;
        var maxC = Math.max(r, g, b);
        var minC = Math.min(r, g, b);
        var luma = 0.299 * r + 0.587 * g + 0.114 * b;
        return (maxC - minC) <= 34 && luma >= 128 && luma <= 205;
      };
      var isRemoteSrc = function(src) {
        return /^(?:https?:)?\/\//i.test((src || '').trim());
      };
      var hiddenSet = new Set();
      var visibleImgSet = new Set();
      var isHiddenEl = function(el) {
        return !el || hiddenSet.has(el) || (el.style && el.style.display === 'none');
      };
      var hideNode = function(el) {
        if (!el) return;
        hiddenSet.add(el);
        el.classList.add('om-hidden');
        el.style.setProperty('display', 'none', 'important');
      };
      var isVisibleImg = function(img) {
        return !!img && !isHiddenEl(img) && visibleImgSet.has(img);
      };
      var isLinkHeavyBar = function(el, minLinks, maxChars, minRatio) {
        var txt = cleanText(el.textContent);
        if (!txt || txt.length > maxChars) return false;
        if (el.querySelector('h1, h2, table.om-data-table, table.om-kv-table, a.om-cta-btn')) return false;
        var barLinks = el.querySelectorAll('a[href]');
        if (barLinks.length < minLinks) return false;
        var linkChars = 0;
        for (var li = 0; li < barLinks.length; li++) {
          linkChars += compactTextLen(barLinks[li].textContent);
        }
        var totalCompact = compactTextLen(txt);
        return totalCompact > 0 && (linkChars / totalCompact) >= minRatio;
      };

      // 1. Strip hidden preheaders, zero-height spacers, and 1x1 tracking pixels;
      //    classify small inline icons (<= 28px) and preserve originally muted ink.
      //    Phase 1a (Read): snapshot all computed styles & image dimensions before any mutation.
      var monoFontRe = /(?:mono|courier|consolas|menlo|monaco|fira\s*code|jetbrains|sfmono|inconsolata|source\s*code)/i;
      var classifyLoadedImg = function(imgEl) {
        var iw = imgEl.naturalWidth || imgEl.width || parseInt(imgEl.getAttribute('width') || '0', 10) || 0;
        var ih = imgEl.naturalHeight || imgEl.height || parseInt(imgEl.getAttribute('height') || '0', 10) || 0;
        if ((iw > 0 && iw <= 2) || (ih > 0 && ih <= 2)) {
          hideNode(imgEl);
        } else if (iw > 2 && iw <= 28 && ih > 2 && ih <= 28) {
          imgEl.classList.add('om-inline-icon');
        }
      };
      var allEls = root.querySelectorAll('*');
      var elCount = allEls.length;
      var elIndex = new Map();
      var pDisplay = new Array(elCount);
      var pOpacity = new Float64Array(elCount);
      var pOverflow = new Array(elCount);
      var pFontSize = new Float64Array(elCount);
      var pMaxHeight = new Float64Array(elCount);
      var pWidth = new Float64Array(elCount);
      var pHeight = new Float64Array(elCount);
      var pImgW = new Int32Array(elCount);
      var pImgH = new Int32Array(elCount);
      for (var pr = 0; pr < elCount; pr++) {
        var preEl1 = allEls[pr];
        var preTag = preEl1.tagName;
        pFontSize[pr] = NaN;
        pMaxHeight[pr] = NaN;
        pWidth[pr] = NaN;
        pHeight[pr] = NaN;
        pOpacity[pr] = 1;
        if (preTag === 'STYLE' || preTag === 'SCRIPT' || preTag === 'META' || preTag === 'LINK') continue;
        elIndex.set(preEl1, pr);
        var pcs = window.getComputedStyle(preEl1);
        if (pcs) {
          pDisplay[pr] = pcs.display;
          pOpacity[pr] = parseFloat(pcs.opacity);
          pOverflow[pr] = pcs.overflow;
          pFontSize[pr] = parseFloat(pcs.fontSize);
          pMaxHeight[pr] = parseFloat(pcs.maxHeight);
          pWidth[pr] = parseFloat(pcs.width);
          pHeight[pr] = parseFloat(pcs.height);
          if (pcs.display === 'none') {
            hiddenSet.add(preEl1);
          }
        }
        if (preTag === 'IMG') {
          var iw0 = preEl1.naturalWidth || preEl1.width || parseInt(preEl1.getAttribute('width') || '0', 10) || 0;
          var ih0 = preEl1.naturalHeight || preEl1.height || parseInt(preEl1.getAttribute('height') || '0', 10) || 0;
          pImgW[pr] = iw0;
          pImgH[pr] = ih0;
          var imgSrc = preEl1.getAttribute('src') || '';
          var imgHiddenByStyle = pcs && (pcs.display === 'none' || pcs.visibility === 'hidden' || parseFloat(pcs.opacity) === 0);
          var imgTiny = (iw0 > 0 && iw0 <= 2) || (ih0 > 0 && ih0 <= 2);
          if ((allowRemote || !isRemoteSrc(imgSrc)) && !imgHiddenByStyle && !imgTiny) {
            visibleImgSet.add(preEl1);
          }
        }
      }
      //    Phase 1b (Bottom-up O(N) propagation): compute descendant font-size >= 8 and structural tags.
      var hasVisibleFontDescendant = new Uint8Array(elCount);
      var hasStructuralDescendant = new Uint8Array(elCount);
      var isStructuralTag = function(t) {
        return t === 'TABLE' || t === 'TR' || t === 'TD' || t === 'P' ||
          t === 'H1' || t === 'H2' || t === 'H3' || t === 'H4' ||
          t === 'UL' || t === 'OL' || t === 'IMG';
      };
      for (var pb = elCount - 1; pb >= 0; pb--) {
        var bEl = allEls[pb];
        var bParent = bEl.parentElement;
        if (!bParent) continue;
        var parentIdx = elIndex.get(bParent);
        if (parentIdx === undefined) continue;
        if ((!isNaN(pFontSize[pb]) && pFontSize[pb] >= 8) || hasVisibleFontDescendant[pb]) {
          hasVisibleFontDescendant[parentIdx] = 1;
        }
        if (isStructuralTag(bEl.tagName) || hasStructuralDescendant[pb]) {
          hasStructuralDescendant[parentIdx] = 1;
        }
      }
      //    Phase 1c (Write): apply all Pass 1 class and style mutations without further style reads.
      var fontResetAncestor = new Uint8Array(elCount);
      for (var p = 0; p < elCount; p++) {
        var pe = allEls[p];
        var tag = pe.tagName;
        if (tag === 'STYLE' || tag === 'SCRIPT' || tag === 'META' || tag === 'LINK') continue;
        var peParent = pe.parentElement;
        var peParentIdx = peParent ? elIndex.get(peParent) : undefined;
        var underResetAncestor = peParentIdx !== undefined && fontResetAncestor[peParentIdx] === 1;
        if (underResetAncestor) {
          fontResetAncestor[p] = 1;
        }
        if (tag === 'IMG') {
          var iw = pImgW[p];
          var ih = pImgH[p];
          if ((iw > 0 && iw <= 2) || (ih > 0 && ih <= 2)) {
            hideNode(pe);
          } else if (iw > 2 && iw <= 28 && ih > 2 && ih <= 28) {
            pe.classList.add('om-inline-icon');
          }
          if (allowRemote && !pe.complete) {
            pe.addEventListener('load', function() { classifyLoadedImg(this); }, { once: true });
          }
          continue;
        }
        if (tag !== 'PRE' && tag !== 'CODE' && tag !== 'KBD' && tag !== 'SAMP') {
          var inlineFf = (pe.style && pe.style.fontFamily) || pe.getAttribute('face') || '';
          if (inlineFf && monoFontRe.test(inlineFf) && !pe.querySelector('table')) {
            var monoTxt = cleanText(pe.textContent);
            if (monoTxt.length > 0 && monoTxt.length <= 240) {
              pe.classList.add('om-mono');
            }
          }
        }
        if (tag !== 'A' && !/^H[1-6]${'$'}/.test(tag)) {
          var origColor = (pe.style && pe.style.color) || pe.getAttribute('color') || '';
          var isLeafishMutedCandidate = !pe.querySelector('h1, h2, h3, h4, h5, h6, table, b, strong, a[href]') &&
            cleanText(pe.textContent).length <= 220;
          if (origColor && isLeafishMutedCandidate && isMutedGrayColor(origColor)) {
            pe.classList.add('om-muted');
          }
        }
        if (pDisplay[p] === undefined) continue;
        var pfs = pFontSize[p];
        var pmh = pMaxHeight[p];
        var pw = pWidth[p];
        var ph = pHeight[p];
        var isHardHiddenPreheader =
          pDisplay[p] === 'none' ||
          pOpacity[p] === 0 ||
          (!isNaN(pmh) && pmh <= 1 && pOverflow[p] === 'hidden') ||
          (!isNaN(pw) && pw <= 1 && !isNaN(ph) && ph <= 1 && pOverflow[p] === 'hidden');
        if (isHardHiddenPreheader) {
          hideNode(pe);
        } else if (!isNaN(pfs) && pfs < 1.5 && tag !== 'BR' && tag !== 'HR') {
          var inlineFsRaw = (pe.style && pe.style.fontSize) || '';
          var hasOwnTinyFont = inlineFsRaw.length > 0 && parseFloat(inlineFsRaw) < 1.5;
          if (underResetAncestor && !hasOwnTinyFont) {
            continue;
          }
          var isTableWrapper = tag === 'TABLE' || tag === 'TBODY' || tag === 'THEAD' ||
            tag === 'TFOOT' || tag === 'TR' || tag === 'TD' || tag === 'TH';
          var hasStructuralChild = hasStructuralDescendant[p] === 1;
          var hasVisibleFontChild = hasVisibleFontDescendant[p] === 1;
          if (isTableWrapper || hasStructuralChild || hasVisibleFontChild) {
            // Standard MJML/Steam whitespace-collapse wrapper (e.g. td style="font-size:0pt;line-height:0pt"):
            // reset font-size/line-height without hiding nested content.
            pe.style.removeProperty('font-size');
            pe.style.removeProperty('line-height');
            fontResetAncestor[p] = 1;
          } else {
            hideNode(pe);
          }
        }
      }

      // 2. Bulletproof CTA harmonization: detect styled <a> buttons AND single-link
      //    styled <td>/<div> button wrappers (e.g. GitHub green CTA) before flattening.
      //    Remove inline background/color/border so inline !important never breaks contrast.
      var harmonizeCta = function(anchor, wrapper) {
        anchor.classList.add('om-cta-btn');
        anchor.classList.remove('om-muted');
        anchor.style.removeProperty('background');
        anchor.style.removeProperty('background-color');
        anchor.style.removeProperty('background-image');
        anchor.style.removeProperty('color');
        anchor.style.removeProperty('-webkit-text-fill-color');
        anchor.style.removeProperty('border');
        anchor.style.removeProperty('border-color');
        anchor.style.setProperty('background-color', 'var(--om-primary)', 'important');
        anchor.style.setProperty('color', 'var(--om-on-primary)', 'important');
        anchor.style.setProperty('-webkit-text-fill-color', 'var(--om-on-primary)', 'important');
        var innerNodes = anchor.querySelectorAll('*');
        for (var q = 0; q < innerNodes.length; q++) {
          var child = innerNodes[q];
          child.classList.remove('om-muted');
          child.style.removeProperty('background');
          child.style.removeProperty('background-color');
          child.style.removeProperty('color');
          child.style.removeProperty('-webkit-text-fill-color');
          child.style.setProperty('color', 'var(--om-on-primary)', 'important');
          child.style.setProperty('-webkit-text-fill-color', 'var(--om-on-primary)', 'important');
        }
        if (wrapper) {
          wrapper.classList.add('om-cta-wrap');
          wrapper.removeAttribute('bgcolor');
          wrapper.style.removeProperty('background');
          wrapper.style.removeProperty('background-color');
          wrapper.style.removeProperty('background-image');
          wrapper.style.removeProperty('border');
          wrapper.style.removeProperty('border-color');
          wrapper.style.setProperty('background-color', 'transparent', 'important');
        }
      };
      var links = root.querySelectorAll('a[href]');
      var ctaAnchors = [];
      for (var m = 0; m < links.length; m++) {
        var a = links[m];
        if (isHiddenEl(a)) continue;
        var aText = cleanText(a.textContent);
        if (!aText || aText.length > 64) continue;
        var acs = window.getComputedStyle(a);
        if (!acs || acs.display === 'none') {
          hiddenSet.add(a);
          continue;
        }
        var aInlineBg = (a.style && (a.style.backgroundColor || a.style.background)) || '';
        var aBg = isNonNeutralBg(aInlineBg) ? aInlineBg : (acs.backgroundColor || '');
        var apt = parseFloat(acs.paddingTop) || 0;
        var apb = parseFloat(acs.paddingBottom) || 0;
        var apl = parseFloat(acs.paddingLeft) || 0;
        var apr = parseFloat(acs.paddingRight) || 0;
        var abr = parseFloat(acs.borderRadius) || 0;
        var hasBtnPadding = (apt >= 6 || apb >= 6) && (apl >= 10 || apr >= 10);
        if (isNonNeutralBg(aBg) && (hasBtnPadding || abr >= 3)) {
          ctaAnchors.push(a);
        }
      }
      for (var ca = 0; ca < ctaAnchors.length; ca++) {
        harmonizeCta(ctaAnchors[ca], null);
      }
      var ctaWrappers = root.querySelectorAll('td, div');
      for (var w = 0; w < ctaWrappers.length; w++) {
        var wrap = ctaWrappers[w];
        var wrapLinks = wrap.querySelectorAll('a[href]');
        if (wrapLinks.length !== 1) continue;
        var innerA = wrapLinks[0];
        if (innerA.classList.contains('om-cta-btn')) continue;
        var innerText = cleanText(innerA.textContent);
        var wrapText = cleanText(wrap.textContent);
        if (!innerText || innerText.length > 64 || wrapText !== innerText) continue;
        var bgAttr = wrap.getAttribute('bgcolor') || '';
        var inlineBg = (wrap.style && (wrap.style.backgroundColor || wrap.style.background)) || '';
        var hasStyledBg = isNonNeutralBg(bgAttr) || isNonNeutralBg(inlineBg);
        if (!hasStyledBg) continue;
        var wStyle = wrap.style;
        var hasWrapPadding = (parseFloat(wStyle.paddingTop) || 0) >= 6 ||
          (parseFloat(wStyle.paddingBottom) || 0) >= 6 ||
          (parseFloat(wStyle.paddingLeft) || 0) >= 10 ||
          (parseFloat(wStyle.paddingRight) || 0) >= 10 ||
          (parseFloat(wStyle.borderRadius) || 0) >= 3 ||
          bgAttr.length > 0;
        if (hasWrapPadding) {
          harmonizeCta(innerA, wrap);
        }
      }

      // 3. Classify tables into compact data tables, 2-column key-value summary cards,
      //    or layout tables (flattened to full-width block flow).
      //    Phase 3a (Read & Classify): complete all getComputedStyle reads before table mutations.
      var getDirectRows = function(table) {
        var out = [];
        for (var c = 0; c < table.children.length; c++) {
          var ch = table.children[c];
          if (ch.tagName === 'TR') {
            out.push(ch);
          } else if (ch.tagName === 'TBODY' || ch.tagName === 'THEAD' || ch.tagName === 'TFOOT') {
            for (var r = 0; r < ch.children.length; r++) {
              if (ch.children[r].tagName === 'TR') out.push(ch.children[r]);
            }
          }
        }
        return out;
      };
      var priceOrValRe = /(?:^[\s+\-]*[$€£¥₺₹]\s*[\d,.]+|[\d,.]+\s*(?:USD|EUR|GBP|CNY|TRY|JPY|HKD|CAD|AUD)${'$'}|^[\d,.]+%?${'$'})/i;
      var tables = root.querySelectorAll('table');
      var tablePlans = [];
      for (var t = 0; t < tables.length; t++) {
        var tbl = tables[t];
        var role = (tbl.getAttribute('role') || '').toLowerCase();
        var hasNestedTable = tbl.querySelector('table') !== null;
        var rows = getDirectRows(tbl);
        var maxCols = 0;
        var hasTh = false;
        var hasSevereBlockCell = false;
        var hasBlockHeavyCell = false;
        var hasVeryLongCell = false;
        var nonEmptyCellCount = 0;
        var totalCellChars = 0;
        var kvValidRows = 0;
        var kvKeyTotal = 0;
        var kvValTotal = 0;
        var kvDisqualified = false;
        for (var rIdx = 0; rIdx < rows.length; rIdx++) {
          var row = rows[rIdx];
          var rowCells = [];
          for (var cIdx = 0; cIdx < row.children.length; cIdx++) {
            var cell = row.children[cIdx];
            if (cell.tagName !== 'TD' && cell.tagName !== 'TH') continue;
            rowCells.push(cell);
            if (cell.tagName === 'TH') hasTh = true;
            if (cell.querySelector('h1, h2, ul, ol, blockquote, hr')) {
              hasSevereBlockCell = true;
              hasBlockHeavyCell = true;
            } else if (cell.querySelector('div, p, h3')) {
              hasBlockHeavyCell = true;
            }
            var cLen = compactTextLen(cell.textContent);
            if (cLen > 240) hasVeryLongCell = true;
            if (cLen > 160) hasBlockHeavyCell = true;
            if (cLen > 0) {
              nonEmptyCellCount++;
              totalCellChars += cLen;
            }
          }
          if (rowCells.length > maxCols) maxCols = rowCells.length;
          var nonEmptyRowCells = [];
          for (var nec = 0; nec < rowCells.length; nec++) {
            if (compactTextLen(rowCells[nec].textContent) > 0) nonEmptyRowCells.push(rowCells[nec]);
          }
          if (nonEmptyRowCells.length === 2) {
            var kLen = cleanText(nonEmptyRowCells[0].textContent).length;
            var vLen = cleanText(nonEmptyRowCells[1].textContent).length;
            if (kLen > 55 || vLen > 140) {
              kvDisqualified = true;
            } else if (kLen >= 2 && vLen >= 1) {
              kvValidRows++;
              kvKeyTotal += kLen;
              kvValTotal += vLen;
            }
          } else if (nonEmptyRowCells.length > 0) {
            kvDisqualified = true;
          }
        }
        var avgCellLen = nonEmptyCellCount > 0 ? (totalCellChars / nonEmptyCellCount) : 0;
        var isThDataTable = hasTh &&
          !hasSevereBlockCell &&
          !hasVeryLongCell &&
          avgCellLen <= 120;
        var isPlainDataTable = !hasTh &&
          rows.length >= 2 &&
          !hasBlockHeavyCell &&
          avgCellLen <= 80;
        var isCompactData = !hasNestedTable &&
          role !== 'presentation' &&
          role !== 'none' &&
          maxCols >= 2 &&
          maxCols <= 4 &&
          (isThDataTable || isPlainDataTable);
        var isKeyValueTable = !isCompactData &&
          !hasNestedTable &&
          !hasTh &&
          !hasSevereBlockCell &&
          !kvDisqualified &&
          maxCols === 2 &&
          kvValidRows >= 2 &&
          rows.length <= 14 &&
          (kvKeyTotal / kvValidRows) <= 34 &&
          (kvValTotal / kvValidRows) <= 85 &&
          !tbl.querySelector('a.om-cta-btn');
        if (isCompactData) {
          // Auto-hide completely empty columns (e.g. GitHub CI empty status icon column).
          // When a table has both header (th) and body (td) rows, check body cells so a
          // named header like "Status" above all-blocked icon cells is also pruned.
          var bodyRows = [];
          for (var brIdx = 0; brIdx < rows.length; brIdx++) {
            if (rows[brIdx].querySelector('td')) bodyRows.push(rows[brIdx]);
          }
          var rowsToCheck = (hasTh && bodyRows.length > 0) ? bodyRows : rows;
          var emptyCols = [];
          for (var col = 0; col < maxCols; col++) {
            var colHasContent = false;
            for (var rr = 0; rr < rowsToCheck.length; rr++) {
              var cCell = rowsToCheck[rr].children[col];
              if (!cCell) continue;
              if (compactTextLen(cCell.textContent) > 0) {
                colHasContent = true;
                break;
              }
              var cImgs = cCell.querySelectorAll('img');
              for (var ci = 0; ci < cImgs.length; ci++) {
                if (isVisibleImg(cImgs[ci])) { colHasContent = true; break; }
              }
              if (colHasContent) break;
            }
            if (!colHasContent) emptyCols.push(col);
          }
          tablePlans.push({ tbl: tbl, kind: 'data', rows: rows, emptyCols: emptyCols });
        } else if (isKeyValueTable) {
          tablePlans.push({ tbl: tbl, kind: 'kv' });
        } else {
          // Preserve side-by-side 2-column receipt/summary rows (e.g. Stripe 1-row-per-table items
          // like "Total | $8.00" or "Amount paid | $8.00") instead of stacking onto two lines.
          var kvInlineRows = [];
          for (var lr = 0; lr < rows.length; lr++) {
            var lRow = rows[lr];
            var lCells = [];
            for (var lc = 0; lc < lRow.children.length; lc++) {
              var lCell = lRow.children[lc];
              if (lCell.tagName !== 'TD' && lCell.tagName !== 'TH') continue;
              if (compactTextLen(lCell.textContent) > 0) lCells.push(lCell);
            }
            if (lCells.length === 2 &&
                !lCells[0].querySelector('h1, h2, a.om-cta-btn, table.om-data-table') &&
                !lCells[1].querySelector('h1, h2, a.om-cta-btn, table.om-data-table')) {
              var lkTxt = cleanText(lCells[0].textContent);
              var lvTxt = cleanText(lCells[1].textContent);
              var lvCs = window.getComputedStyle(lCells[1]);
              var lvAlign = ((lCells[1].getAttribute('align') || '') + ' ' +
                ((lCells[1].style && lCells[1].style.textAlign) || '') + ' ' +
                ((lvCs && lvCs.textAlign) || '')).toLowerCase();
              var lvIsRightOrVal = lvAlign.indexOf('right') >= 0 || lvAlign.indexOf('end') >= 0 || priceOrValRe.test(lvTxt);
              if (lkTxt.length >= 1 && lkTxt.length <= 56 && lvTxt.length >= 1 && lvTxt.length <= 36 && lvIsRightOrVal) {
                kvInlineRows.push({ row: lRow, keyCell: lCells[0], valCell: lCells[1] });
              }
            }
          }
          tablePlans.push({ tbl: tbl, kind: 'layout', kvInlineRows: kvInlineRows });
        }
      }
      //    Phase 3b (Write): apply table classifications, empty-column hiding, scroll wrappers, and inline KV rows.
      for (var tp = 0; tp < tablePlans.length; tp++) {
        var plan = tablePlans[tp];
        var pTbl = plan.tbl;
        if (plan.kind === 'data') {
          pTbl.classList.add('om-data-table');
          for (var ecIdx = 0; ecIdx < plan.emptyCols.length; ecIdx++) {
            var eCol = plan.emptyCols[ecIdx];
            for (var rr2 = 0; rr2 < plan.rows.length; rr2++) {
              var emptyCell = plan.rows[rr2].children[eCol];
              if (emptyCell) hideNode(emptyCell);
            }
          }
          // Count remaining visible columns; wrap >= 3-column data tables in a horizontal
          // scroll container so multi-column tables (e.g. pricing grids) never split words mid-syllable.
          var visibleCols = 0;
          if (plan.rows.length > 0) {
            for (var vcIdx = 0; vcIdx < plan.rows[0].children.length; vcIdx++) {
              var vcCell = plan.rows[0].children[vcIdx];
              if (vcCell.tagName !== 'TD' && vcCell.tagName !== 'TH') continue;
              if (!isHiddenEl(vcCell)) visibleCols++;
            }
          }
          if (visibleCols >= 3 && pTbl.parentElement && !pTbl.parentElement.classList.contains('om-table-scroll')) {
            var scrollWrap = document.createElement('div');
            scrollWrap.className = 'om-table-scroll';
            pTbl.classList.add('om-data-table-wide');
            pTbl.parentElement.insertBefore(scrollWrap, pTbl);
            scrollWrap.appendChild(pTbl);
          }
        } else if (plan.kind === 'kv') {
          pTbl.classList.add('om-kv-table');
        } else {
          pTbl.classList.add('om-layout-table');
          for (var kr = 0; kr < plan.kvInlineRows.length; kr++) {
            var kvItem = plan.kvInlineRows[kr];
            kvItem.row.classList.add('om-kv-inline-row');
            kvItem.keyCell.classList.add('om-kv-inline-key');
            kvItem.valCell.classList.add('om-kv-inline-val');
            for (var sc = 0; sc < kvItem.row.children.length; sc++) {
              var sCell = kvItem.row.children[sc];
              if (sCell !== kvItem.keyCell && sCell !== kvItem.valCell) {
                hideNode(sCell);
              }
            }
          }
        }
      }

      // 3b. Promote self-contained callout / summary / alert boxes to elevated paper cards
      //     so key information stands out visually instead of flattening into text soup,
      //     while preventing uniform-background marketing template rows from fragmenting into boxes.
      var footerRe = /(unsubscribe|manage\s+(?:your\s+)?(?:email\s+)?preferences|email\s+preferences|notification\s+settings|opt[\s-]?out|view\s+(?:this\s+email\s+)?in\s+(?:your\s+)?browser|privacy\s+policy|terms\s+of\s+(?:service|use)|all\s+rights\s+reserved|©|copyright\s+\d{4}|you\s+are\s+receiving\s+this|sent\s+to\s+\S+@\S+|do\s+not\s+reply|automated\s+(?:message|email)|confidential(?:ity)?\s+notice|intended\s+recipient|powered\s+by|download\s+(?:our|the)\s+app|follow\s+us|退订|取消订阅|管理邮件偏好|通知设置|版权所有|隐私政策|隐私条款|服务条款|使用条款|请勿(?:直接)?回复|系统自动发送|保密声明)/i;
      var docTextTotal = cleanText(root.textContent).length;
      if (docTextTotal >= 80) {
        var cardCandidates = root.querySelectorAll('div, section, td');
        var eligibleCards = [];
        var bgFreq = {};
        for (var cc = 0; cc < cardCandidates.length; cc++) {
          var card = cardCandidates[cc];
          if (card.closest('blockquote, pre, code, details, .om-data-table, .om-kv-table, .om-kv-inline-row, .om-cta-wrap')) continue;
          if (card.querySelector('table.om-layout-table')) continue;
          var cardBgAttr = (card.getAttribute('bgcolor') || '').trim().toLowerCase();
          var cardInlineBg = ((card.style && (card.style.backgroundColor || card.style.background)) || '').trim().toLowerCase();
          var normBg = isNonNeutralBg(cardInlineBg) ? cardInlineBg : (isNonNeutralBg(cardBgAttr) ? cardBgAttr : '');
          var hasCardBg = normBg.length > 0;
          var cBorderL = parseFloat(card.style && card.style.borderLeftWidth) || 0;
          var cBorderAll = parseFloat(card.style && card.style.borderWidth) || 0;
          var cRadius = parseFloat(card.style && card.style.borderRadius) || 0;
          var hasExplicitBorder = cBorderL >= 2 || (cBorderAll >= 1 && cRadius >= 4);
          if (!hasCardBg && !hasExplicitBorder) continue;
          var cardTxt = cleanText(card.textContent);
          if (cardTxt.length < 24 || cardTxt.length > 520) continue;
          if (cardTxt.length >= docTextTotal * 0.65) continue;
          if (footerRe.test(cardTxt) && !card.querySelector('h1, h2, h3, a.om-cta-btn')) continue;
          if (normBg) {
            bgFreq[normBg] = (bgFreq[normBg] || 0) + 1;
          }
          eligibleCards.push({ el: card, bg: normBg, hasExplicitBorder: hasExplicitBorder });
        }
        var promotedCardCount = 0;
        for (var ec = 0; ec < eligibleCards.length && promotedCardCount < 3; ec++) {
          var item = eligibleCards[ec];
          // If 3+ blocks share the same background color without explicit callout borders,
          // they are marketing template rows rather than standalone callouts.
          if (!item.hasExplicitBorder && item.bg && (bgFreq[item.bg] || 0) >= 3) continue;
          if (item.el.closest('.om-callout-card') || item.el.querySelector('.om-callout-card')) continue;
          item.el.classList.add('om-callout-card');
          promotedCardCount++;
        }
      }

      // 4. Unified editorial typography hierarchy, alignment normalization & raw URL tidying.
      //    Phase 4a (Read): snapshot computed typography styles before any mutation.
      var typoEls = root.querySelectorAll('h1, h2, h3, h4, h5, h6, p, div, span, td, th, li, font, center, a');
      var typoSnapshots = [];
      for (var ur = 0; ur < typoEls.length; ur++) {
        var rTe = typoEls[ur];
        if (isHiddenEl(rTe)) continue;
        if (rTe.closest('pre, code, summary, .om-cta-btn, .om-data-table, .om-kv-table')) continue;
        var tcs = window.getComputedStyle(rTe);
        if (!tcs || tcs.display === 'none') {
          hiddenSet.add(rTe);
          continue;
        }
        typoSnapshots.push({
          el: rTe,
          fs: parseFloat(tcs.fontSize),
          fw: parseInt(tcs.fontWeight, 10) || 400,
          textAlign: tcs.textAlign
        });
      }
      //    Phase 4b (Write): apply typography hierarchy, URL shortening, and alignment overrides.
      var rootFs = parseFloat(window.getComputedStyle(document.documentElement).fontSize) || 15.5;
      for (var u = 0; u < typoSnapshots.length; u++) {
        var tSnap = typoSnapshots[u];
        var te = tSnap.el;
        var isSemanticHeading = /^H[1-6]${'$'}/.test(te.tagName);
        var hasExplicitSize = (te.style && te.style.fontSize) ||
          te.tagName === 'FONT' ||
          isSemanticHeading;
        var teText = cleanText(te.textContent);
        var teLen = teText.length;
        var fs = (tSnap.fs / rootFs) * 15.5;
        var fw = tSnap.fw;
        var isShortStandalone = teLen > 0 && teLen <= 120 && !te.querySelector('p, div, table, ul, ol, blockquote');
        if (!isNaN(fs) && fs >= 1.5 && (hasExplicitSize || fs >= 19 || fs <= 12.5)) {
          if (te.tagName === 'H1' || (isShortStandalone && fs >= 22)) {
            te.classList.remove('om-muted');
            te.style.setProperty('font-size', '1.35rem', 'important');
            te.style.setProperty('font-weight', '700', 'important');
            te.style.setProperty('line-height', '1.28', 'important');
            te.style.setProperty('letter-spacing', '-0.02em', 'important');
          } else if (te.tagName === 'H2' || (isShortStandalone && fs >= 19)) {
            te.classList.remove('om-muted');
            te.style.setProperty('font-size', '1.16rem', 'important');
            te.style.setProperty('font-weight', '600', 'important');
            te.style.setProperty('line-height', '1.35', 'important');
            te.style.setProperty('letter-spacing', '-0.012em', 'important');
          } else if (isSemanticHeading || (isShortStandalone && fs >= 17 && fw >= 600)) {
            te.classList.remove('om-muted');
            te.style.setProperty('font-size', '1.03rem', 'important');
            te.style.setProperty('font-weight', '600', 'important');
            te.style.setProperty('line-height', '1.4', 'important');
          } else if (fs <= 12.5) {
            te.style.setProperty('font-size', '0.84rem', 'important');
            te.style.setProperty('line-height', '1.5', 'important');
            if (te.tagName !== 'A' && fs <= 11.5 && fw < 600 && !te.querySelector('b, strong, h1, h2, h3, a[href]')) {
              te.style.setProperty('color', 'var(--om-on-surface-variant)', 'important');
            }
          } else {
            te.style.setProperty('font-size', '1rem', 'important');
            te.style.setProperty('line-height', '1.65', 'important');
          }
        }
        // Shorten verbose raw tracking URLs displayed directly as link text (preserving orig text for phishing check).
        if (te.tagName === 'A' && te.hasAttribute('href') && /^https?:\/\/\S{48,}${'$'}/i.test(teText)) {
          try {
            var parsedUrl = new URL(teText);
            var shortPath = parsedUrl.pathname && parsedUrl.pathname.length > 1
              ? parsedUrl.pathname.slice(0, 18) + (parsedUrl.pathname.length > 18 || parsedUrl.search ? '…' : '')
              : (parsedUrl.search ? '/…' : '');
            te.dataset.omOrigText = teText;
            te.textContent = parsedUrl.hostname.replace(/^www\./i, '') + shortPath;
          } catch (e) {}
        }
        // Left-align centered long paragraphs (> 50 chars) for calm reading rhythm.
        if (te.tagName === 'P' || te.tagName === 'DIV' || te.tagName === 'TD' || te.tagName === 'LI' || te.tagName === 'CENTER') {
          var alignAttr = (te.getAttribute('align') || '').toLowerCase();
          if ((tSnap.textAlign === 'center' || alignAttr === 'center' || te.tagName === 'CENTER') &&
              !te.classList.contains('om-cta-wrap') &&
              teLen > 50) {
            te.style.setProperty('text-align', 'left', 'important');
          }
        }
      }

      // 4b. Auto-linkify bare https?:// URLs inside <pre> blocks (e.g. legacy license/plain emails)
      //     so URLs become clickable and pass through standard phishing/scheme checks.
      var preBlocks = root.querySelectorAll('pre');
      var bareUrlRe = /https?:\/\/[^\s<>"'`]+/gi;
      for (var prIdx = 0; prIdx < preBlocks.length; prIdx++) {
        var preEl = preBlocks[prIdx];
        var walker = document.createTreeWalker(preEl, NodeFilter.SHOW_TEXT, null, false);
        var textNodes = [];
        var curNode;
        while ((curNode = walker.nextNode())) {
          if (!curNode.parentElement || curNode.parentElement.closest('a')) continue;
          if (curNode.nodeValue && curNode.nodeValue.indexOf('http') >= 0) {
            textNodes.push(curNode);
          }
        }
        for (var tn = 0; tn < textNodes.length; tn++) {
          var tNode = textNodes[tn];
          var val = tNode.nodeValue;
          bareUrlRe.lastIndex = 0;
          var match;
          var lastIdx = 0;
          var frag = null;
          while ((match = bareUrlRe.exec(val)) !== null) {
            var rawUrl = match[0];
            var cleanUrl = rawUrl.replace(/[.,;:!?)\]]+${'$'}/, '');
            if (cleanUrl.length < 10) continue;
            if (!frag) frag = document.createDocumentFragment();
            if (match.index > lastIdx) {
              frag.appendChild(document.createTextNode(val.slice(lastIdx, match.index)));
            }
            var linkEl = document.createElement('a');
            linkEl.setAttribute('href', cleanUrl);
            linkEl.textContent = cleanUrl;
            frag.appendChild(linkEl);
            lastIdx = match.index + cleanUrl.length;
          }
          if (frag) {
            if (lastIdx < val.length) {
              frag.appendChild(document.createTextNode(val.slice(lastIdx)));
            }
            tNode.parentNode.replaceChild(frag, tNode);
          }
        }
      }

      // 5. Clamp excessive desktop padding/margins and remap harsh light-mode borders
      //    (outer card border removal for DIV/SECTION/CENTER is handled by #om-md3-theme CSS).
      //    Phase 5a (Read): snapshot box-model styles before any mutation.
      var containers = root.querySelectorAll('div, section, article, center, p, td, th');
      var containerSnapshots = [];
      for (var kr5 = 0; kr5 < containers.length; kr5++) {
        var rEl = containers[kr5];
        if (isHiddenEl(rEl)) continue;
        if (rEl.closest('blockquote, pre, code, details, ul, ol, .om-data-table, .om-kv-table, .om-kv-inline-row, .om-callout-card')) continue;
        var cs = window.getComputedStyle(rEl);
        if (!cs || cs.display === 'none') {
          hiddenSet.add(rEl);
          continue;
        }
        containerSnapshots.push({
          el: rEl,
          pl: parseFloat(cs.paddingLeft) || 0,
          pr: parseFloat(cs.paddingRight) || 0,
          pt: parseFloat(cs.paddingTop) || 0,
          pb: parseFloat(cs.paddingBottom) || 0,
          ml: parseFloat(cs.marginLeft) || 0,
          mr: parseFloat(cs.marginRight) || 0,
          mt: parseFloat(cs.marginTop) || 0,
          mb: parseFloat(cs.marginBottom) || 0,
          btW: parseFloat(cs.borderTopWidth) || 0,
          bbW: parseFloat(cs.borderBottomWidth) || 0
        });
      }
      //    Phase 5b (Write): apply padding/margin clamping and border-color remapping.
      for (var k = 0; k < containerSnapshots.length; k++) {
        var cSnap = containerSnapshots[k];
        var el = cSnap.el;
        if (cSnap.pl > $MAX_MOBILE_HORIZONTAL_PADDING_PX) {
          el.style.setProperty('padding-left', '${CLAMPED_HORIZONTAL_PADDING_PX}px', 'important');
        }
        if (cSnap.pr > $MAX_MOBILE_HORIZONTAL_PADDING_PX) {
          el.style.setProperty('padding-right', '${CLAMPED_HORIZONTAL_PADDING_PX}px', 'important');
        }
        if (cSnap.pt > 24) el.style.setProperty('padding-top', '12px', 'important');
        if (cSnap.pb > 24) el.style.setProperty('padding-bottom', '12px', 'important');
        var inlineMl = (el.style && el.style.marginLeft) || '';
        var inlineMr = (el.style && el.style.marginRight) || '';
        var isAutoCentered = inlineMl === 'auto' || inlineMr === 'auto';
        if (!isAutoCentered) {
          if (cSnap.ml > $MAX_MOBILE_HORIZONTAL_PADDING_PX) el.style.setProperty('margin-left', '0px', 'important');
          if (cSnap.mr > $MAX_MOBILE_HORIZONTAL_PADDING_PX) el.style.setProperty('margin-right', '0px', 'important');
        }
        if (cSnap.mt > 24) el.style.setProperty('margin-top', '12px', 'important');
        if (cSnap.mb > 24) el.style.setProperty('margin-bottom', '12px', 'important');
        if (cSnap.btW > 0) el.style.setProperty('border-top-color', 'var(--om-outline-variant)', 'important');
        if (cSnap.bbW > 0) el.style.setProperty('border-bottom-color', 'var(--om-outline-variant)', 'important');
      }
      // Strip residual bgcolor attributes and inline background/box-shadow styles (including !important)
      // after CTA and callout-card classification so embedded light card surfaces cannot defeat CLEAN theme.
      var bgNodes = root.querySelectorAll('[bgcolor], [style*="background" i], [style*="box-shadow" i]');
      for (var bgI = 0; bgI < bgNodes.length; bgI++) {
        var bgEl = bgNodes[bgI];
        if (bgEl.classList.contains('om-cta-btn') ||
            bgEl.classList.contains('om-callout-card') ||
            bgEl.classList.contains('om-data-table') ||
            bgEl.classList.contains('om-kv-table') ||
            bgEl.classList.contains('om-table-scroll') ||
            bgEl.classList.contains('om-mono')) {
          continue;
        }
        if (bgEl.closest('.om-cta-btn, .om-mono, pre, code, summary')) continue;
        bgEl.removeAttribute('bgcolor');
        bgEl.style.removeProperty('background');
        bgEl.style.removeProperty('background-color');
        bgEl.style.removeProperty('background-image');
        bgEl.style.removeProperty('box-shadow');
      }

      // 6. Recursive bottom-up empty-void pruning, <br> collapsing, and redundant <hr> cleanup.
      //    Uses in-memory hiddenSet & visibleImgSet with zero getComputedStyle calls.
      var prunable = root.querySelectorAll('td, th, tr, thead, tbody, tfoot, table, div, p, center, a, section, span');
      for (var b = prunable.length - 1; b >= 0; b--) {
        var node = prunable[b];
        if (isHiddenEl(node)) continue;
        if (node.closest('pre, code, summary, .om-data-table, .om-kv-table')) continue;
        if (compactTextLen(node.textContent) > 0) continue;
        var hasVisibleMedia = false;
        var nImgs = node.querySelectorAll('img');
        for (var ni = 0; ni < nImgs.length; ni++) {
          if (isVisibleImg(nImgs[ni])) { hasVisibleMedia = true; break; }
        }
        if (!hasVisibleMedia && node.querySelector('hr, svg, video, canvas, input, button, details')) {
          hasVisibleMedia = true;
        }
        if (!hasVisibleMedia) {
          hideNode(node);
        }
      }

      var brs = root.querySelectorAll('br');
      for (var bi = 0; bi < brs.length; bi++) {
        var br = brs[bi];
        if (isHiddenEl(br) || br.closest('pre, code')) continue;
        var prev = br.previousSibling;
        while (prev && ((prev.nodeType === 3 && compactTextLen(prev.nodeValue) === 0) ||
            (prev.nodeType === 1 && isHiddenEl(prev)))) {
          prev = prev.previousSibling;
        }
        if (!prev) {
          hideNode(br);
        } else if (prev.nodeType === 1 && prev.tagName === 'BR') {
          // Keep up to 2 consecutive <br>s (intentional paragraph breaks); hide 3rd+.
          var prev2 = prev.previousSibling;
          while (prev2 && ((prev2.nodeType === 3 && compactTextLen(prev2.nodeValue) === 0) ||
              (prev2.nodeType === 1 && isHiddenEl(prev2)))) {
            prev2 = prev2.previousSibling;
          }
          if (prev2 && prev2.nodeType === 1 && prev2.tagName === 'BR') {
            hideNode(br);
          }
        }
      }

      var hrs = root.querySelectorAll('hr');
      for (var hi = 0; hi < hrs.length; hi++) {
        var hr = hrs[hi];
        if (isHiddenEl(hr)) continue;
        var hPrev = hr.previousElementSibling;
        while (hPrev && isHiddenEl(hPrev)) {
          hPrev = hPrev.previousElementSibling;
        }
        var hNext = hr.nextElementSibling;
        while (hNext && isHiddenEl(hNext)) {
          hNext = hNext.nextElementSibling;
        }
        if (!hPrev || !hNext || hPrev.tagName === 'HR') {
          hideNode(hr);
        }
      }

      // 7. Prune leading "view in browser" / top-nav clutter and auto-collapse trailing
      //    unsubscribe/legal/social boilerplate footers (supporting both div- and table-based layouts).
      //    Never insert <details> directly inside TABLE/TBODY/THEAD/TFOOT/TR structural containers.
      var isTableStructTag = function(tagName) {
        return tagName === 'TABLE' || tagName === 'TBODY' || tagName === 'THEAD' ||
          tagName === 'TFOOT' || tagName === 'TR';
      };
      var getVisibleChildren = function(container) {
        var list = [];
        for (var vc = 0; vc < container.children.length; vc++) {
          var child = container.children[vc];
          if (child.tagName === 'STYLE' || child.tagName === 'SCRIPT' || child.tagName === 'BR') continue;
          if (!isHiddenEl(child)) list.push(child);
        }
        return list;
      };
      var hostContainer = root;
      for (var depth = 0; depth < 8; depth++) {
        var vChildren = getVisibleChildren(hostContainer);
        if (vChildren.length === 1 &&
            vChildren[0].tagName !== 'DETAILS' &&
            !vChildren[0].classList.contains('om-data-table') &&
            !vChildren[0].classList.contains('om-kv-table')) {
          hostContainer = vChildren[0];
        } else {
          break;
        }
      }
      var isTableHost = isTableStructTag(hostContainer.tagName);
      var topBlocks = getVisibleChildren(hostContainer);
      var totalDocTextLen = cleanText(root.textContent).length;

      // 7a. Prune leading "view in browser" utility line or top navigation link bar.
      var leadingChromeRe = /(?:view\s+(?:this\s+email\s+)?(?:in\s+(?:your\s+)?browser|online)|can'?t\s+(?:see|read|view)\s+this\s+email|trouble\s+viewing|open\s+in\s+browser|displaying\s+correctly|在浏览器中查看|网页版查看|无法正常(?:查看|显示)|如无法正常)/i;
      if (topBlocks.length >= 2 && totalDocTextLen >= 100) {
        var prunedTop = 0;
        for (var ti = 0; ti < Math.min(2, topBlocks.length - 1); ti++) {
          var tBlk = topBlocks[ti];
          if (tBlk.querySelector('h1, h2, table.om-data-table, table.om-kv-table, a.om-cta-btn, .om-callout-card')) break;
          var tTxt = cleanText(tBlk.textContent);
          var isViewInBrowser = tTxt.length > 0 && tTxt.length <= 140 && leadingChromeRe.test(tTxt);
          var isTopNavBar = isLinkHeavyBar(tBlk, 3, 160, 0.8);
          if ((isViewInBrowser || isTopNavBar) && (totalDocTextLen - tTxt.length) >= 60) {
            hideNode(tBlk);
            prunedTop++;
          } else {
            break;
          }
        }
        if (prunedTop > 0) {
          topBlocks = getVisibleChildren(hostContainer);
          totalDocTextLen = cleanText(root.textContent).length;
        }
      }

      // 7b. Collapse trailing unsubscribe / legal / social boilerplate footers.
      if (topBlocks.length >= 2 && totalDocTextLen >= 80) {
        var trailingFooters = [];
        var footerTextLen = 0;
        for (var fi = topBlocks.length - 1; fi >= 1 && trailingFooters.length < 6; fi--) {
          var blk = topBlocks[fi];
          if (blk.tagName === 'DETAILS' ||
              blk.querySelector('h1, h2, table.om-data-table, table.om-kv-table, a.om-cta-btn, details.om-quote, details.om-footer-collapse')) {
            break;
          }
          var bText = cleanText(blk.textContent);
          var isFooterBlock = bText.length >= 10 && bText.length <= 600 &&
            (footerRe.test(bText) || isLinkHeavyBar(blk, 2, 180, 0.75));
          if (isFooterBlock) {
            trailingFooters.unshift(blk);
            footerTextLen += bText.length;
          } else {
            break;
          }
        }
        var precedingTextLen = 0;
        var hasKeyPreceding = false;
        var splitIdx = topBlocks.length - trailingFooters.length;
        for (var pi = 0; pi < splitIdx; pi++) {
          precedingTextLen += cleanText(topBlocks[pi].textContent).length;
          if (topBlocks[pi].querySelector('h1, h2, a.om-cta-btn, table.om-data-table, table.om-kv-table, .om-callout-card')) {
            hasKeyPreceding = true;
          }
        }
        if (trailingFooters.length > 0 &&
            trailingFooters.length < topBlocks.length &&
            (precedingTextLen >= 40 || hasKeyPreceding) &&
            footerTextLen <= 1200) {
          var footerDetails = document.createElement('details');
          footerDetails.className = 'om-footer-collapse';
          var footerSummary = document.createElement('summary');
          footerSummary.className = 'om-footer-btn';
          footerSummary.textContent = '···';
          footerDetails.appendChild(footerSummary);
          if (!isTableHost && !isTableStructTag(hostContainer.tagName)) {
            hostContainer.insertBefore(footerDetails, trailingFooters[0]);
            for (var tf = 0; tf < trailingFooters.length; tf++) {
              footerDetails.appendChild(trailingFooters[tf]);
            }
          } else {
            // Safely lift trailing layout-table footer rows outside any TABLE/TBODY/TR container.
            var anchor = hostContainer;
            while (anchor && anchor.parentElement && isTableStructTag(anchor.parentElement.tagName)) {
              anchor = anchor.parentElement;
            }
            if (anchor && anchor.parentElement && !isTableStructTag(anchor.parentElement.tagName)) {
              for (var tfr = 0; tfr < trailingFooters.length; tfr++) {
                var fRow = trailingFooters[tfr];
                var rowWrap = document.createElement('div');
                rowWrap.className = 'om-footer-row';
                var fCells = fRow.querySelectorAll('td, th');
                if (fCells.length > 0) {
                  for (var fc = 0; fc < fCells.length; fc++) {
                    while (fCells[fc].firstChild) {
                      rowWrap.appendChild(fCells[fc].firstChild);
                    }
                  }
                } else {
                  while (fRow.firstChild) {
                    rowWrap.appendChild(fRow.firstChild);
                  }
                }
                footerDetails.appendChild(rowWrap);
                hideNode(fRow);
              }
              if (anchor.nextSibling) {
                anchor.parentElement.insertBefore(footerDetails, anchor.nextSibling);
              } else {
                anchor.parentElement.appendChild(footerDetails);
              }
            }
          }
        }
      }
    }

    // 8. Record clicked anchor textContent in capture phase (host-only under script-src 'none')
    //    so shouldOverrideUrlLoading can run displayText <-> href phishing checks safely.
    root.addEventListener('click', function(ev) {
      var el = ev.target;
      while (el && el !== root && el.nodeType === 1) {
        if (el.tagName === 'A' && el.hasAttribute('href')) {
          var rawTxt = (el.dataset && el.dataset.omOrigText) ? el.dataset.omOrigText : (el.textContent || '');
          var txt = rawTxt.replace(/\s+/g, ' ').trim();
          window.__omLastClickedLink = {
            href: el.href || '',
            text: txt.length > 512 ? txt.slice(0, 512) : txt
          };
          break;
        }
        el = el.parentElement;
      }
    }, true);

    // 8b. Original dark-mode contrast-preserving pass: adapt neutral white layout wrappers
    //     to --om-surface while preserving styled a[href] buttons, td[bgcolor] cells,
    //     colored callouts/badges, dark sections, and img/svg media, fixing foreground
    //     colors (and -webkit-text-fill-color) when contrast falls below 4.5:1.
    if (mode === 'original' && isDark) {
      var parseCssColor = function(val) {
        if (!val) return null;
        var v = String(val).trim().toLowerCase();
        if (!v || v === 'none' || v === 'inherit' || v === 'initial' || v === 'unset') return null;
        if (v === 'transparent') return { r: 0, g: 0, b: 0, a: 0 };
        if (v === 'white') return { r: 255, g: 255, b: 255, a: 1 };
        if (v === 'black') return { r: 0, g: 0, b: 0, a: 1 };
        var rgbm = v.match(/^rgba?\(\s*(\d+)\s*[,\s]\s*(\d+)\s*[,\s]\s*(\d+)(?:\s*[,\/]\s*([\d.]+))?\s*\)${'$'}/);
        if (rgbm) {
          return {
            r: parseInt(rgbm[1], 10),
            g: parseInt(rgbm[2], 10),
            b: parseInt(rgbm[3], 10),
            a: rgbm[4] !== undefined ? parseFloat(rgbm[4]) : 1
          };
        }
        var hex3 = v.match(/^#([0-9a-f])([0-9a-f])([0-9a-f])${'$'}/);
        if (hex3) {
          return {
            r: parseInt(hex3[1] + hex3[1], 16),
            g: parseInt(hex3[2] + hex3[2], 16),
            b: parseInt(hex3[3] + hex3[3], 16),
            a: 1
          };
        }
        var hex6 = v.match(/^#?([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})${'$'}/);
        if (hex6) {
          return {
            r: parseInt(hex6[1], 16),
            g: parseInt(hex6[2], 16),
            b: parseInt(hex6[3], 16),
            a: 1
          };
        }
        return null;
      };
      var compositeOver = function(fg, bg) {
        if (!fg) return bg;
        var a = fg.a;
        if (a >= 0.999) return { r: fg.r, g: fg.g, b: fg.b, a: 1 };
        if (a <= 0.001) return bg;
        return {
          r: Math.round(fg.r * a + bg.r * (1 - a)),
          g: Math.round(fg.g * a + bg.g * (1 - a)),
          b: Math.round(fg.b * a + bg.b * (1 - a)),
          a: 1
        };
      };
      var toLinear = function(c) {
        var s = c / 255;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
      };
      var relLum = function(rgb) {
        return 0.2126 * toLinear(rgb.r) + 0.7152 * toLinear(rgb.g) + 0.0722 * toLinear(rgb.b);
      };
      var contrastRatio = function(c1, c2) {
        var l1 = relLum(c1);
        var l2 = relLum(c2);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
      };
      var isNeutralWhiteBg = function(rgb) {
        if (!rgb || rgb.a < 0.85) return false;
        var maxC = Math.max(rgb.r, rgb.g, rgb.b);
        var minC = Math.min(rgb.r, rgb.g, rgb.b);
        return minC >= 245 && (maxC - minC) <= 12;
      };
      var isWrapperTag = function(t) {
        return t === 'TABLE' || t === 'THEAD' || t === 'TBODY' || t === 'TFOOT' ||
          t === 'TR' || t === 'TD' || t === 'TH' || t === 'DIV' || t === 'SECTION' ||
          t === 'ARTICLE' || t === 'HEADER' || t === 'FOOTER' || t === 'MAIN' ||
          t === 'CENTER' || t === 'P' || t === 'UL' || t === 'OL' || t === 'LI' ||
          t === 'BLOCKQUOTE';
      };

      // Phase 8b-1 (Read): snapshot CSS custom properties and computed styles before any mutation.
      var rootCs = window.getComputedStyle(document.documentElement);
      var bodyDarkCs = window.getComputedStyle(document.body);
      var surfaceRgb = parseCssColor(rootCs ? rootCs.getPropertyValue('--om-surface') : '') ||
        parseCssColor(bodyDarkCs ? bodyDarkCs.backgroundColor : '') ||
        { r: 28, g: 27, b: 31, a: 1 };
      var onSurfaceRgb = parseCssColor(rootCs ? rootCs.getPropertyValue('--om-on-surface') : '') ||
        parseCssColor(bodyDarkCs ? bodyDarkCs.color : '') ||
        { r: 242, g: 244, b: 248, a: 1 };
      var primaryRgb = parseCssColor(rootCs ? rootCs.getPropertyValue('--om-primary') : '') ||
        { r: 76, g: 150, b: 255, a: 1 };
      var darkTextRgb = { r: 28, g: 27, b: 31, a: 1 };
      var darkLinkRgb = { r: 11, g: 87, b: 208, a: 1 };
      var pureWhiteRgb = { r: 255, g: 255, b: 255, a: 1 };

      var origEls = root.querySelectorAll('*');
      var origCount = origEls.length;
      var origIdx = new Map();
      var origSnaps = new Array(origCount);
      for (var oi = 0; oi < origCount; oi++) {
        var oEl = origEls[oi];
        origIdx.set(oEl, oi);
        var oTag = oEl.tagName;
        var inSvg = oTag === 'SVG' || !!(oEl.closest && oEl.closest('svg'));
        if (inSvg || oTag === 'IMG' || oTag === 'STYLE' || oTag === 'SCRIPT' ||
            oTag === 'META' || oTag === 'LINK' || oTag === 'BR' || oTag === 'HR' ||
            oTag === 'VIDEO' || oTag === 'CANVAS' || oTag === 'IFRAME') {
          origSnaps[oi] = { skip: true, tag: oTag };
          continue;
        }
        var ocs = window.getComputedStyle(oEl);
        var hasDirectText = false;
        var cNodes = oEl.childNodes;
        for (var cn = 0; cn < cNodes.length; cn++) {
          if (cNodes[cn].nodeType === 3 && /\S/.test(cNodes[cn].nodeValue || '')) {
            hasDirectText = true;
            break;
          }
        }
        var isInlinePillCandidate = false;
        if (oTag === 'TD' || oTag === 'TH' || oTag === 'DIV') {
          var brVal = ocs ? (parseFloat(ocs.borderRadius) || 0) : 0;
          if (brVal >= 4 && !oEl.querySelector('table, p, h1, h2, h3, h4, h5, h6, ul, ol')) {
            var compactTxt = (oEl.textContent || '').replace(/\s+/g, ' ').trim();
            if (compactTxt.length > 0 && compactTxt.length <= 64) {
              isInlinePillCandidate = true;
            }
          }
        }
        origSnaps[oi] = {
          skip: false,
          tag: oTag,
          hidden: !ocs || ocs.display === 'none' || ocs.visibility === 'hidden' || parseFloat(ocs.opacity) === 0,
          bgStr: ocs ? ocs.backgroundColor : '',
          bgImg: ocs ? ocs.backgroundImage : 'none',
          fgStr: ocs ? ocs.color : '',
          webkitFillStr: ocs ? ocs.webkitTextFillColor : '',
          bgAttr: oEl.getAttribute('bgcolor') || '',
          hasDirectText: hasDirectText,
          hasText: /\S/.test(oEl.textContent || ''),
          isInlinePill: isInlinePillCandidate,
          inAnchor: oTag === 'A' || !!(oEl.closest && oEl.closest('a[href]'))
        };
      }

      // Phase 8b-2 (Compute & Write): adapt neutral white wrappers and enforce >= 4.5:1 text contrast.
      var effBgs = new Array(origCount);
      var inFilledAnchor = new Uint8Array(origCount);
      for (var ow = 0; ow < origCount; ow++) {
        var wEl = origEls[ow];
        var snap = origSnaps[ow];
        var pIdx = wEl.parentElement ? origIdx.get(wEl.parentElement) : undefined;
        var parentBg = (pIdx !== undefined && effBgs[pIdx]) ? effBgs[pIdx] : surfaceRgb;
        var parentInFilledAnchor = pIdx !== undefined && inFilledAnchor[pIdx] === 1;
        if (!snap || snap.skip) {
          effBgs[ow] = parentBg;
          if (parentInFilledAnchor) inFilledAnchor[ow] = 1;
          continue;
        }

        var ownBg = parseCssColor(snap.bgStr);
        if ((!ownBg || ownBg.a <= 0.05) && snap.bgAttr) {
          ownBg = parseCssColor(snap.bgAttr);
        }
        var hasBgImage = snap.bgImg && snap.bgImg !== 'none';
        var hasVisibleOwnBg = ownBg && ownBg.a > 0.05;
        var effBg = parentBg;
        var hasPreservedOwnFill = false;

        if (hasVisibleOwnBg) {
          var stripWrapper = !hasBgImage &&
            isWrapperTag(snap.tag) &&
            !snap.isInlinePill &&
            isNeutralWhiteBg(ownBg) &&
            relLum(parentBg) < 0.25;
          if (stripWrapper) {
            wEl.style.setProperty('background-color', 'transparent', 'important');
            effBg = parentBg;
          } else {
            effBg = compositeOver(ownBg, parentBg);
            hasPreservedOwnFill = true;
          }
        }
        effBgs[ow] = effBg;
        if (parentInFilledAnchor || (snap.tag === 'A' && hasPreservedOwnFill)) {
          inFilledAnchor[ow] = 1;
        }

        if (snap.hidden) continue;
        var shouldCheckText = snap.hasDirectText ||
          (snap.hasText && (snap.tag === 'A' || snap.tag === 'SPAN' || snap.tag === 'FONT'));
        if (!shouldCheckText) continue;

        var rawFg = parseCssColor(snap.webkitFillStr) || parseCssColor(snap.fgStr);
        if (!rawFg || rawFg.a <= 0.05) continue;
        var effFg = compositeOver(rawFg, effBg);
        if (contrastRatio(effFg, effBg) >= 4.5) continue;

        var targetColor;
        var bgLum = relLum(effBg);
        var isPlainLink = snap.inAnchor && inFilledAnchor[ow] === 0;
        if (isPlainLink && bgLum < 0.25 && contrastRatio(primaryRgb, effBg) >= 4.5) {
          targetColor = 'var(--om-primary)';
        } else if (isPlainLink && bgLum >= 0.25 && contrastRatio(darkLinkRgb, effBg) >= 4.5) {
          targetColor = '#0B57D0';
        } else {
          var onSurfaceCr = contrastRatio(onSurfaceRgb, effBg);
          var whiteCr = contrastRatio(pureWhiteRgb, effBg);
          var darkCr = contrastRatio(darkTextRgb, effBg);
          if (darkCr >= onSurfaceCr && darkCr >= whiteCr) {
            targetColor = '#1C1B1F';
          } else if (onSurfaceCr >= 4.5) {
            targetColor = 'var(--om-on-surface)';
          } else {
            targetColor = '#FFFFFF';
          }
        }
        wEl.style.setProperty('color', targetColor, 'important');
        var hasExplicitWebkitFill = snap.webkitFillStr && snap.fgStr && snap.webkitFillStr !== snap.fgStr;
        if (hasExplicitWebkitFill || snap.inAnchor || snap.tag === 'SPAN' || snap.tag === 'FONT') {
          wEl.style.setProperty('-webkit-text-fill-color', targetColor, 'important');
        }
      }
    }
  }

  // 9. Measure intrinsic height of #puremail-body-root + body vertical padding (viewport-independent).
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
    val onPrimaryHex: String,
    val primaryContainerHex: String,
    val onPrimaryContainerHex: String,
    val outlineVariantHex: String,
)

internal fun resolveHtmlThemePalette(
    colorScheme: ColorScheme,
    containerColor: Color,
    forceLightTheme: Boolean,
): HtmlThemePalette {
    val effectiveScheme = if (forceLightTheme) OpenMailboxLightColorScheme else colorScheme
    val surfaceColor = if (forceLightTheme) OpenMailboxLightColorScheme.surfaceContainerLow else containerColor
    val isDarkTheme = if (forceLightTheme) false else surfaceColor.luminance() < 0.5f
    val innerWellColor =
        if (surfaceColor == effectiveScheme.surfaceContainerLow) {
            effectiveScheme.surfaceContainer
        } else {
            effectiveScheme.surfaceContainerLow
        }
    return HtmlThemePalette(
        isDark = isDarkTheme,
        surfaceHex = colorToCssHex(surfaceColor.toArgb()),
        surfaceContainerLowHex = colorToCssHex(innerWellColor.toArgb()),
        onSurfaceHex = colorToCssHex(effectiveScheme.onSurface.toArgb()),
        onSurfaceVariantHex = colorToCssHex(effectiveScheme.onSurfaceVariant.toArgb()),
        primaryHex = colorToCssHex(effectiveScheme.primary.toArgb()),
        onPrimaryHex = colorToCssHex(effectiveScheme.onPrimary.toArgb()),
        primaryContainerHex = colorToCssHex(effectiveScheme.primaryContainer.toArgb()),
        onPrimaryContainerHex = colorToCssHex(effectiveScheme.onPrimaryContainer.toArgb()),
        outlineVariantHex = colorToCssHex(effectiveScheme.outlineVariant.toArgb()),
    )
}

@Immutable
private data class HtmlRenderKey(
    val htmlIdentity: Int,
    val htmlLength: Int,
    val htmlHash: Int,
    val allowRemoteImages: Boolean,
    val renderMode: HtmlRenderMode,
    val palette: HtmlThemePalette,
)

internal fun colorToCssHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0x00FFFFFF)

private val META_COLOR_SCHEME_REGEX =
    Regex(
        pattern = """<meta\b[^>]*\bname\s*=\s*["']?(?:supported-)?color-schemes?["']?[^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

internal fun stripColorSchemeMeta(html: String): String = META_COLOR_SCHEME_REGEX.replace(html, "")

private val ZERO_WIDTH_SPACER_FLOOD_REGEX =
    Regex(
        pattern = """(?:(?:\u200B|\u200C|\u200D|\uFEFF|\u034F|\u00AD|&zwnj;|&zwj;|&#847;|&#x34f;|&#8203;|&#8204;|&#8205;|&#65279;)(?:\s|&nbsp;|&#160;)*){3,}""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val HIDDEN_PREHEADER_BLOCK_REGEX =
    Regex(
        pattern = """<(div|span|p)\b[^>]*\bstyle\s*=\s*["'][^"']*(?:display\s*:\s*none|max-height\s*:\s*0(?:px)?\b|font-size\s*:\s*0(?:px|pt|em|rem)?\b|opacity\s*:\s*0(?:\.0+)?\b)[^"']*["'][^>]*>[^<]*</\1>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

internal fun stripClientPreheadersAndZeroWidth(html: String): String {
    var result = HIDDEN_PREHEADER_BLOCK_REGEX.replace(html, "")
    result = ZERO_WIDTH_SPACER_FLOOD_REGEX.replace(result, "")
    return result
}

private val GMAIL_QUOTE_DIV_REGEX =
    Regex(
        pattern = """<div\b[^>]*\bclass\s*=\s*["'][^"']*\bgmail_quote\b[^"']*["'][^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val GMAIL_QUOTE_BLOCKQUOTE_REGEX =
    Regex(
        pattern = """<blockquote\b[^>]*\bclass\s*=\s*["'][^"']*\bgmail_quote\b[^"']*["'][^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val APPLE_MAIL_QUOTE_REGEX =
    Regex(
        pattern = """<blockquote\b[^>]*\btype\s*=\s*["']?cite["']?[^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val OUTLOOK_QUOTE_REGEX =
    Regex(
        pattern = """<div\b[^>]*\bid\s*=\s*["']?(?:divRplyFwdMsg|appendonsend)["']?[^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val QQ_ORIGINAL_QUOTE_REGEX =
    Regex(
        pattern = """(?:<div\b[^>]*>\s*)?-{6,}(?:\s|&nbsp;)*(?:原始邮件|Original(?:\s+Message)?)(?:\s|&nbsp;)*-{6,}""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val QQ_MODERN_ORIGINAL_QUOTE_REGEX =
    Regex(
        pattern = """(?:<(?:div|p|blockquote)\b[^>]*>\s*)*(?:<hr\b[^>]*>\s*)?(?:<(?:b|strong|span|font)\b[^>]*>\s*)*(?:原始邮件|Original\s+Message)(?:\s|&nbsp;|<[^>]+>)+(?:发件人|发送人|From)(?:\s|&nbsp;|<[^>]+>)*[：:]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val EN_ON_WROTE_QUOTE_REGEX =
    Regex(
        pattern = """(?:<(?:div|p)\b[^>]*>\s*)?On\s+[^<\n]{8,140}\bwrote\s*:""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val ZH_ON_WROTE_QUOTE_REGEX =
    Regex(
        pattern = """(?:<(?:div|p)\b[^>]*>\s*)?(?:在\s*[^<\n]{4,140}|[^<\n]{1,120}于\s*\d{4}年[^<\n]{1,80})写道\s*[：:]""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val CLOSING_BODY_TAG_REGEX =
    Regex(
        pattern = """</body\s*>""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val STRIP_NON_VISIBLE_HTML_REGEX =
    Regex(
        pattern = """<(?:style|head|script)\b[^>]*>[\s\S]*?</(?:style|head|script)>|<!--[\s\S]*?-->|<[^>]+>|&nbsp;""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private fun hasVisibleContentBefore(
    html: String,
    index: Int,
): Boolean {
    if (index <= 0) return false
    val prefix = html.substring(0, index)
    return STRIP_NON_VISIBLE_HTML_REGEX.replace(prefix, "").isNotBlank()
}

private val QUOTE_START_REGEXES =
    arrayOf(
        GMAIL_QUOTE_DIV_REGEX,
        GMAIL_QUOTE_BLOCKQUOTE_REGEX,
        APPLE_MAIL_QUOTE_REGEX,
        OUTLOOK_QUOTE_REGEX,
        QQ_ORIGINAL_QUOTE_REGEX,
        QQ_MODERN_ORIGINAL_QUOTE_REGEX,
        EN_ON_WROTE_QUOTE_REGEX,
        ZH_ON_WROTE_QUOTE_REGEX,
    )

internal fun collapseQuotedReplies(bodyHtml: String): String {
    if (bodyHtml.contains("class=\"om-quote\"", ignoreCase = true)) {
        return bodyHtml
    }
    var candidateIndex = Int.MAX_VALUE
    for (regex in QUOTE_START_REGEXES) {
        val matchIndex = regex.find(bodyHtml)?.range?.first ?: continue
        if (matchIndex < candidateIndex && hasVisibleContentBefore(bodyHtml, matchIndex)) {
            candidateIndex = matchIndex
        }
    }
    if (candidateIndex == Int.MAX_VALUE) return bodyHtml

    val closingBodyMatch = CLOSING_BODY_TAG_REGEX.find(bodyHtml, startIndex = candidateIndex)
    val endIndex = closingBodyMatch?.range?.first ?: bodyHtml.length
    if (endIndex <= candidateIndex) return bodyHtml

    return buildString(bodyHtml.length + 96) {
        append(bodyHtml, 0, candidateIndex)
        append("""<details class="om-quote"><summary class="om-quote-btn">•••</summary>""")
        append(bodyHtml, candidateIndex, endIndex)
        append("</details>")
        append(bodyHtml, endIndex, bodyHtml.length)
    }
}

internal fun buildStyledHtmlDocument(
    bodyHtml: String,
    allowRemoteImages: Boolean,
    renderMode: HtmlRenderMode,
    palette: HtmlThemePalette,
): String {
    val isCleanMode = renderMode == HtmlRenderMode.CLEAN
    val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages)
    val sanitizedBodyHtml =
        if (isCleanMode) {
            stripColorSchemeMeta(collapseQuotedReplies(stripClientPreheadersAndZeroWidth(bodyHtml)))
        } else {
            stripColorSchemeMeta(bodyHtml)
        }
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

    val colorSchemeMeta = if (palette.isDark) "dark" else "light"

    val baseBgHex = if (!isCleanMode && !palette.isDark) "#ffffff" else palette.surfaceHex
    val baseFgHex = if (!isCleanMode && !palette.isDark) "#1c1b1f" else palette.onSurfaceHex

    val harmonizedOverrideBlock =
        if (isCleanMode) {
            """
            <style id="om-md3-theme">
              :root {
                --om-surface: ${palette.surfaceHex};
                --om-surface-container-low: ${palette.surfaceContainerLowHex};
                --om-on-surface: ${palette.onSurfaceHex};
                --om-on-surface-variant: ${palette.onSurfaceVariantHex};
                --om-primary: ${palette.primaryHex};
                --om-on-primary: ${palette.onPrimaryHex};
                --om-primary-container: ${palette.primaryContainerHex};
                --om-on-primary-container: ${palette.onPrimaryContainerHex};
                --om-outline-variant: ${palette.outlineVariantHex};
              }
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
                font-size: 96.875%;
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
                font-size: 1rem;
                line-height: 1.65;
              }
              #puremail-body-root {
                display: flow-root !important;
                width: 100% !important;
                max-width: 100% !important;
                height: auto !important;
                min-height: 0 !important;
              }
              #puremail-body-root,
              #puremail-body-root * {
                font-family: -apple-system, 'Roboto', system-ui, sans-serif !important;
              }
              #puremail-body-root pre,
              #puremail-body-root code,
              #puremail-body-root pre *,
              #puremail-body-root code *,
              #puremail-body-root kbd,
              #puremail-body-root samp,
              #puremail-body-root .om-mono,
              #puremail-body-root .om-mono * {
                font-family: ui-monospace, 'Roboto Mono', SFMono-Regular, Menlo, Consolas, monospace !important;
              }
              #puremail-body-root span.om-mono {
                background-color: ${palette.surfaceContainerLowHex} !important;
                border-radius: 6px !important;
                padding: 1px 5px !important;
                font-size: 0.84rem !important;
              }
              #puremail-body-root > :first-child {
                margin-top: 0 !important;
              }
              #puremail-body-root table:not(.om-data-table):not(.om-kv-table),
              #puremail-body-root thead, #puremail-body-root tbody, #puremail-body-root tfoot,
              #puremail-body-root tr, #puremail-body-root td, #puremail-body-root th,
              #puremail-body-root div:not(.om-callout-card):not(.om-table-scroll),
              #puremail-body-root section:not(.om-callout-card),
              #puremail-body-root article, #puremail-body-root header, #puremail-body-root footer,
              #puremail-body-root main, #puremail-body-root aside, #puremail-body-root nav,
              #puremail-body-root figure, #puremail-body-root form, #puremail-body-root fieldset,
              #puremail-body-root center:not(.om-callout-card),
              #puremail-body-root span:not(.om-mono),
              #puremail-body-root p, #puremail-body-root font,
              #puremail-body-root b, #puremail-body-root strong, #puremail-body-root em,
              #puremail-body-root i, #puremail-body-root small, #puremail-body-root label,
              #puremail-body-root h1, #puremail-body-root h2, #puremail-body-root h3,
              #puremail-body-root h4, #puremail-body-root h5, #puremail-body-root h6,
              #puremail-body-root li, #puremail-body-root ul, #puremail-body-root ol {
                background-color: transparent !important;
                background-image: none !important;
                color: inherit !important;
                border-color: ${palette.outlineVariantHex} !important;
                box-shadow: none !important;
              }
              #puremail-body-root div:not(.om-callout-card):not(.om-table-scroll),
              #puremail-body-root section:not(.om-callout-card),
              #puremail-body-root center:not(.om-callout-card) {
                border: none !important;
              }
              h1 {
                font-size: 1.35rem !important;
                font-weight: 700 !important;
                line-height: 1.28 !important;
                letter-spacing: -0.02em !important;
                margin: 18px 0 8px 0 !important;
              }
              h2 {
                font-size: 1.16rem !important;
                font-weight: 600 !important;
                line-height: 1.35 !important;
                letter-spacing: -0.012em !important;
                margin: 16px 0 6px 0 !important;
              }
              h3, h4, h5, h6 {
                font-size: 1.03rem !important;
                font-weight: 600 !important;
                line-height: 1.4 !important;
                margin: 12px 0 4px 0 !important;
              }
              p {
                margin: 0 0 12px 0;
              }
              table.om-layout-table,
              table.om-layout-table > thead,
              table.om-layout-table > tbody,
              table.om-layout-table > tfoot,
              table.om-layout-table > tr,
              table.om-layout-table > thead > tr,
              table.om-layout-table > tbody > tr,
              table.om-layout-table > tfoot > tr,
              table.om-layout-table > tr > td,
              table.om-layout-table > thead > tr > td,
              table.om-layout-table > tbody > tr > td,
              table.om-layout-table > tfoot > tr > td,
              table.om-layout-table > tr > th,
              table.om-layout-table > thead > tr > th,
              table.om-layout-table > tbody > tr > th,
              table.om-layout-table > tfoot > tr > th {
                display: block !important;
                width: 100% !important;
                max-width: 100% !important;
                padding: 0 !important;
                margin: 0 !important;
                border: none !important;
              }
              table.om-layout-table > tbody > tr + tr > td:not(:empty),
              table.om-layout-table > tr + tr > td:not(:empty) {
                margin-top: 6px !important;
              }
              table.om-layout-table > tbody > tr > td + td:not(:empty),
              table.om-layout-table > tr > td + td:not(:empty) {
                margin-top: 4px !important;
              }
              table.om-layout-table > tbody > tr.om-kv-inline-row,
              table.om-layout-table > tr.om-kv-inline-row,
              table.om-layout-table tr.om-kv-inline-row {
                display: flex !important;
                flex-direction: row !important;
                justify-content: space-between !important;
                align-items: baseline !important;
                gap: 12px !important;
                width: 100% !important;
                padding: 6px 0 !important;
              }
              table.om-layout-table > tbody > tr.om-kv-inline-row > td.om-kv-inline-key,
              table.om-layout-table > tr.om-kv-inline-row > td.om-kv-inline-key,
              table.om-layout-table tr.om-kv-inline-row > td.om-kv-inline-key {
                display: block !important;
                width: auto !important;
                max-width: none !important;
                flex: 1 1 auto !important;
                text-align: left !important;
                margin-top: 0 !important;
              }
              table.om-layout-table > tbody > tr.om-kv-inline-row > td.om-kv-inline-val,
              table.om-layout-table > tr.om-kv-inline-row > td.om-kv-inline-val,
              table.om-layout-table tr.om-kv-inline-row > td.om-kv-inline-val {
                display: block !important;
                width: auto !important;
                max-width: none !important;
                flex: 0 0 auto !important;
                text-align: right !important;
                margin-top: 0 !important;
                white-space: nowrap !important;
                font-variant-numeric: tabular-nums !important;
              }
              table.om-layout-table tr.om-kv-inline-row > td:not(.om-kv-inline-key):not(.om-kv-inline-val),
              table.om-layout-table tr.om-kv-inline-row > th:not(.om-kv-inline-key):not(.om-kv-inline-val) {
                display: none !important;
              }
              #puremail-body-root .om-muted {
                color: ${palette.onSurfaceVariantHex} !important;
              }
              #puremail-body-root .om-callout-card {
                display: block !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                border-radius: 14px !important;
                padding: 14px 16px !important;
                margin: 14px 0 !important;
              }
              #puremail-body-root table.om-data-table {
                display: table !important;
                width: 100% !important;
                border-collapse: separate !important;
                border-spacing: 0 !important;
                margin: 14px 0 !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                border-radius: 14px !important;
                overflow: hidden !important;
                font-variant-numeric: tabular-nums !important;
              }
              #puremail-body-root table.om-data-table th,
              #puremail-body-root table.om-data-table td {
                padding: 9px 12px !important;
                border-top: none !important;
                border-left: none !important;
                border-right: none !important;
                border-bottom: 0.5px solid ${palette.outlineVariantHex} !important;
                text-align: left !important;
                vertical-align: top !important;
                font-size: 0.9rem !important;
                line-height: 1.45 !important;
              }
              #puremail-body-root table.om-data-table th,
              #puremail-body-root table.om-data-table thead td {
                background-color: ${palette.surfaceContainerLowHex} !important;
                color: ${palette.onSurfaceVariantHex} !important;
                font-weight: 600 !important;
                font-size: 0.81rem !important;
              }
              #puremail-body-root table.om-data-table tr:last-child td {
                border-bottom: none !important;
              }
              #puremail-body-root .om-table-scroll {
                display: block !important;
                width: 100% !important;
                max-width: 100% !important;
                overflow-x: auto !important;
                -webkit-overflow-scrolling: touch !important;
                margin: 14px 0 !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                border-radius: 14px !important;
              }
              #puremail-body-root .om-table-scroll > table.om-data-table {
                display: table !important;
                width: max-content !important;
                min-width: 100% !important;
                max-width: none !important;
                margin: 0 !important;
                border: none !important;
                border-radius: 0 !important;
                overflow: visible !important;
              }
              #puremail-body-root .om-table-scroll > table.om-data-table th,
              #puremail-body-root .om-table-scroll > table.om-data-table td {
                min-width: 96px !important;
                max-width: 220px !important;
                font-size: 0.84rem !important;
                line-height: 1.45 !important;
                word-break: normal !important;
                overflow-wrap: break-word !important;
              }
              #puremail-body-root table.om-kv-table {
                display: table !important;
                width: 100% !important;
                border-collapse: separate !important;
                border-spacing: 0 !important;
                margin: 14px 0 !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                border-radius: 14px !important;
                overflow: hidden !important;
                font-variant-numeric: tabular-nums !important;
              }
              #puremail-body-root table.om-kv-table td,
              #puremail-body-root table.om-kv-table th {
                padding: 10px 14px !important;
                border: none !important;
                border-bottom: 0.5px solid ${palette.outlineVariantHex} !important;
                vertical-align: top !important;
                font-size: 0.9rem !important;
                line-height: 1.45 !important;
              }
              #puremail-body-root table.om-kv-table tr:last-child td,
              #puremail-body-root table.om-kv-table tr:last-child th {
                border-bottom: none !important;
              }
              #puremail-body-root table.om-kv-table td:first-child,
              #puremail-body-root table.om-kv-table th:first-child {
                color: ${palette.onSurfaceVariantHex} !important;
                width: 38% !important;
                text-align: left !important;
                font-weight: 500 !important;
              }
              #puremail-body-root table.om-kv-table td:last-child,
              #puremail-body-root table.om-kv-table th:last-child {
                color: ${palette.onSurfaceHex} !important;
                text-align: right !important;
                font-weight: 500 !important;
              }
              #puremail-body-root a[href]:not(.om-cta-btn),
              #puremail-body-root a[href]:not(.om-cta-btn) * {
                color: ${palette.primaryHex} !important;
                -webkit-text-fill-color: ${palette.primaryHex} !important;
                text-decoration: underline !important;
                text-underline-offset: 2px !important;
                text-decoration-thickness: 1px !important;
              }
              a {
                color: ${palette.primaryHex} !important;
                text-decoration: underline;
                text-underline-offset: 2px;
                text-decoration-thickness: 1px;
                overflow-wrap: anywhere;
                word-break: break-word;
              }
              #puremail-body-root a.om-cta-btn,
              a.om-cta-btn {
                display: inline-block !important;
                background-color: ${palette.primaryHex} !important;
                color: ${palette.onPrimaryHex} !important;
                -webkit-text-fill-color: ${palette.onPrimaryHex} !important;
                border: none !important;
                border-radius: 12px !important;
                padding: 10px 20px !important;
                font-size: 0.94rem !important;
                font-weight: 600 !important;
                line-height: 1.3 !important;
                text-decoration: none !important;
                margin: 8px 0 !important;
              }
              #puremail-body-root a.om-cta-btn *,
              a.om-cta-btn * {
                color: ${palette.onPrimaryHex} !important;
                -webkit-text-fill-color: ${palette.onPrimaryHex} !important;
                font-weight: 600 !important;
                text-decoration: none !important;
              }
              .om-cta-wrap {
                padding: 6px 0 !important;
                border: none !important;
                background: transparent !important;
              }
              .om-footer-row {
                margin: 4px 0 !important;
              }
              details:not(.om-quote):not(.om-footer-collapse) {
                margin: 10px 0 !important;
                padding: 10px 14px !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                border-radius: 12px !important;
              }
              details:not(.om-quote):not(.om-footer-collapse) > summary {
                font-weight: 600 !important;
                font-size: 0.94rem !important;
                line-height: 1.4 !important;
                color: ${palette.onSurfaceHex} !important;
                cursor: pointer !important;
                list-style: none !important;
                display: flex !important;
                align-items: center !important;
                gap: 8px !important;
                user-select: none;
                -webkit-tap-highlight-color: transparent;
              }
              details:not(.om-quote):not(.om-footer-collapse) > summary::-webkit-details-marker {
                display: none;
              }
              details:not(.om-quote):not(.om-footer-collapse) > summary::before {
                content: "▸";
                display: inline-block;
                font-size: 0.78em;
                color: ${palette.onSurfaceVariantHex};
                transition: transform 0.15s ease;
              }
              details:not(.om-quote):not(.om-footer-collapse)[open] > summary::before {
                transform: rotate(90deg);
              }
              details:not(.om-quote):not(.om-footer-collapse)[open] > summary {
                margin-bottom: 8px !important;
              }
              blockquote {
                margin: 12px 0 !important;
                padding: 10px 14px !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                border-left: 3px solid ${palette.primaryHex} !important;
                border-radius: 0 10px 10px 0 !important;
                color: ${palette.onSurfaceVariantHex} !important;
                opacity: 1 !important;
              }
              pre {
                margin: 10px 0 !important;
                padding: 12px 14px !important;
                background-color: ${palette.surfaceContainerLowHex} !important;
                color: ${palette.onSurfaceHex} !important;
                border-radius: 10px !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
                font-size: 0.84rem !important;
                line-height: 1.5 !important;
                overflow-x: auto !important;
                white-space: pre-wrap !important;
                overflow-wrap: break-word !important;
                word-break: break-word !important;
              }
              code {
                background-color: ${palette.surfaceContainerLowHex} !important;
                color: ${palette.onSurfaceHex} !important;
                font-size: 0.84rem !important;
                border-radius: 6px !important;
                padding: 2px 5px !important;
              }
              pre code {
                background-color: transparent !important;
                padding: 0 !important;
                border-radius: 0 !important;
                white-space: pre-wrap !important;
              }
              #puremail-body-root hr,
              hr {
                border: none !important;
                border-top: 1px solid ${palette.outlineVariantHex} !important;
                background: transparent !important;
                background-color: transparent !important;
                height: 0 !important;
                margin: 14px 0 !important;
              }
              summary.om-quote-btn,
              summary.om-footer-btn {
                background-color: ${palette.surfaceContainerLowHex} !important;
                color: ${palette.onSurfaceVariantHex} !important;
                border: 0.5px solid ${palette.outlineVariantHex} !important;
              }
              details.om-footer-collapse {
                margin-top: 16px !important;
              }
              details.om-footer-collapse[open] {
                color: ${palette.onSurfaceVariantHex} !important;
                font-size: 0.84rem !important;
              }
              img {
                max-width: 100% !important;
                height: auto !important;
                border-radius: 10px !important;
              }
              img.om-inline-icon {
                display: inline-block !important;
                vertical-align: middle !important;
                border-radius: 4px !important;
                margin: 0 3px !important;
              }
              #puremail-body-root .om-hidden,
              .om-hidden {
                display: none !important;
                height: 0 !important;
                margin: 0 !important;
                padding: 0 !important;
              }
              $hideBlockedRemoteImagesCss
            </style>
            """.trimIndent()
        } else if (palette.isDark) {
            """
            <style id="om-original-dark">
              :root {
                color-scheme: dark;
                --om-surface: ${palette.surfaceHex};
                --om-on-surface: ${palette.onSurfaceHex};
                --om-primary: ${palette.primaryHex};
                --om-outline-variant: ${palette.outlineVariantHex};
              }
              html, body {
                background-color: ${palette.surfaceHex} !important;
                color: ${palette.onSurfaceHex} !important;
              }
              a[href]:not([style*="background"]) {
                color: ${palette.primaryHex};
              }
              $hideBlockedRemoteImagesCss
            </style>
            """.trimIndent()
        } else {
            ""
        }

    val modeAttr = if (isCleanMode) "clean" else "original"
    val darkAttr = if (palette.isDark) "1" else "0"
    val remoteImagesAttr = if (allowRemoteImages) "1" else "0"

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
              font-size: 96.875%;
            }
            body {
              width: 100% !important;
              max-width: 100% !important;
              height: auto !important;
              min-height: 0 !important;
              overflow-x: auto !important;
              -webkit-overflow-scrolling: touch;
              margin: 0 !important;
              padding: ${if (!isCleanMode) "14px 16px" else "12px 0"} !important;
              background-color: $baseBgHex;
              color: $baseFgHex;
              font-family: -apple-system, 'Roboto', system-ui, sans-serif;
              font-size: 1rem;
              line-height: 1.62;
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
            details.om-quote,
            details.om-footer-collapse {
              margin-top: 12px;
            }
            summary.om-quote-btn,
            summary.om-footer-btn {
              display: inline-flex;
              align-items: center;
              padding: 2px 10px;
              border-radius: 12px;
              background: rgba(128,128,128,0.18);
              color: inherit;
              font-size: 0.84rem;
              line-height: 1.2;
              letter-spacing: 2px;
              cursor: pointer;
              list-style: none;
              user-select: none;
              -webkit-tap-highlight-color: transparent;
            }
            summary.om-quote-btn::-webkit-details-marker,
            summary.om-footer-btn::-webkit-details-marker {
              display: none;
            }
            details.om-quote[open] > summary.om-quote-btn,
            details.om-footer-collapse[open] > summary.om-footer-btn {
              margin-bottom: 8px;
            }
            $hideBlockedRemoteImagesCss
          </style>
        </head>
        <body><div id="puremail-body-root" data-om-mode="$modeAttr" data-om-remote-images="$remoteImagesAttr" data-om-dark="$darkAttr">$sanitizedBodyHtml</div>
        $harmonizedOverrideBlock
        </body>
        </html>
        """.trimIndent()
}
