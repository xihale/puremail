package top.xihale.puremail.feature.attachment

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.ZoomOut
import top.xihale.puremail.ui.motion.PureMailMotion
import java.io.File
import kotlin.math.roundToInt
import android.graphics.Color as AndroidColor

private const val DEFAULT_PDF_ASPECT_RATIO = 1f / 1.414f
private const val MAX_PDF_BITMAP_DIMENSION_PX = 2048
private const val MIN_PDF_RETRY_WIDTH_PX = 360
private const val MAX_PDF_CACHE_BYTES = 24 * 1024 * 1024
private const val LOW_RAM_PDF_CACHE_BYTES = 10 * 1024 * 1024
private const val PDF_MIN_SCALE = 1f
private const val PDF_MAX_SCALE = 4f
private const val PDF_ZOOMED_THRESHOLD = 1.02f
private const val PDF_RESET_SNAP_THRESHOLD = 1.01f

internal data class PdfZoomPanUpdate(
    val scale: Float,
    val offset: Offset,
    val listScrollDeltaPx: Float,
)

internal fun computePdfZoomPanUpdate(
    currentScale: Float,
    currentOffset: Offset,
    zoomChange: Float,
    panChange: Offset,
    containerWidthPx: Int,
    containerHeightPx: Int,
): PdfZoomPanUpdate {
    val newScale = (currentScale * zoomChange).coerceIn(PDF_MIN_SCALE, PDF_MAX_SCALE)
    if (newScale <= PDF_RESET_SNAP_THRESHOLD) {
        return PdfZoomPanUpdate(
            scale = PDF_MIN_SCALE,
            offset = Offset.Zero,
            listScrollDeltaPx = 0f,
        )
    }
    val safeWidth = containerWidthPx.coerceAtLeast(0)
    val safeHeight = containerHeightPx.coerceAtLeast(0)
    val maxX = (safeWidth * (newScale - 1f)) / 2f
    val maxY = (safeHeight * (newScale - 1f)) / 2f
    val nextX = (currentOffset.x + panChange.x).coerceIn(-maxX, maxX)
    val desiredY = currentOffset.y + panChange.y
    val clampedY = desiredY.coerceIn(-maxY, maxY)
    val overflowY = desiredY - clampedY
    val listScrollDeltaPx = if (overflowY != 0f) -overflowY / newScale else 0f
    return PdfZoomPanUpdate(
        scale = newScale,
        offset = Offset(x = nextX, y = clampedY),
        listScrollDeltaPx = listScrollDeltaPx,
    )
}

internal fun computePdfRenderTargetWidth(
    baseTargetWidthPx: Int,
    retryAttempt: Int,
    lowMemoryMode: Boolean,
): Int {
    val safeBase = baseTargetWidthPx.coerceIn(1, MAX_PDF_BITMAP_DIMENSION_PX)
    if (!lowMemoryMode || retryAttempt <= 0) return safeBase
    val scaleFactor = if (retryAttempt == 1) 0.6f else 0.4f
    val minWidth = MIN_PDF_RETRY_WIDTH_PX.coerceAtMost(safeBase)
    return (safeBase * scaleFactor).roundToInt().coerceIn(minWidth, safeBase)
}

internal fun isPdfAttachment(
    filename: String,
    mimeType: String,
): Boolean {
    val cleanMime = mimeType.substringBefore(';').trim()
    return cleanMime.equals("application/pdf", ignoreCase = true) ||
        filename.trim().endsWith(".pdf", ignoreCase = true)
}

internal fun computePdfBitmapSize(
    pageWidth: Int,
    pageHeight: Int,
    targetWidthPx: Int,
    maxDimensionPx: Int = MAX_PDF_BITMAP_DIMENSION_PX,
): Pair<Int, Int> {
    val safePageW = pageWidth.coerceAtLeast(1)
    val safePageH = pageHeight.coerceAtLeast(1)
    val safeMaxDim = maxDimensionPx.coerceAtLeast(1)
    val desiredW = targetWidthPx.coerceIn(1, safeMaxDim)

    var width = desiredW.toFloat()
    var height = width * (safePageH.toFloat() / safePageW.toFloat())
    if (height > safeMaxDim) {
        val ratio = safeMaxDim / height
        width *= ratio
        height = safeMaxDim.toFloat()
    }
    return width.roundToInt().coerceIn(1, safeMaxDim) to
        height.roundToInt().coerceIn(1, safeMaxDim)
}

internal sealed interface PdfOpenFailure {
    data object Encrypted : PdfOpenFailure

    data object Unsupported : PdfOpenFailure
}

private class PdfDocumentSession private constructor(
    private val fileDescriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    maxCacheBytes: Int,
) {
    val pageCount: Int = renderer.pageCount
    private val mutex = Mutex()

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var lowMemoryMode: Boolean = false

    private val bitmapCache =
        object : LruCache<Int, Bitmap>(maxCacheBytes) {
            override fun sizeOf(
                key: Int,
                value: Bitmap,
            ): Int = value.allocationByteCount
        }

    fun cachedPage(pageIndex: Int): Pair<Bitmap, Float>? {
        if (closed || pageIndex !in 0 until pageCount) return null
        val cached = bitmapCache.get(pageIndex) ?: return null
        if (cached.isRecycled) return null
        return cached to (cached.width.toFloat() / cached.height.coerceAtLeast(1).toFloat())
    }

    suspend fun renderPage(
        pageIndex: Int,
        targetWidthPx: Int,
        retryAttempt: Int = 0,
    ): Pair<Bitmap, Float>? {
        if (closed || pageIndex !in 0 until pageCount) return null
        bitmapCache.get(pageIndex)?.let { cached ->
            if (!cached.isRecycled) {
                return cached to (cached.width.toFloat() / cached.height.coerceAtLeast(1).toFloat())
            }
        }
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed || pageIndex !in 0 until pageCount) return@withLock null
                bitmapCache.get(pageIndex)?.let { cached ->
                    if (!cached.isRecycled) {
                        return@withLock cached to (cached.width.toFloat() / cached.height.coerceAtLeast(1).toFloat())
                    }
                }
                val effectiveTargetWidthPx =
                    computePdfRenderTargetWidth(
                        baseTargetWidthPx = targetWidthPx,
                        retryAttempt = retryAttempt,
                        lowMemoryMode = lowMemoryMode,
                    )
                try {
                    renderer.openPage(pageIndex).use { page ->
                        val aspectRatio = page.width.toFloat() / page.height.coerceAtLeast(1).toFloat()
                        val (bitmapW, bitmapH) =
                            computePdfBitmapSize(
                                pageWidth = page.width,
                                pageHeight = page.height,
                                targetWidthPx = effectiveTargetWidthPx,
                            )
                        val bitmap = createBitmap(bitmapW, bitmapH, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(AndroidColor.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (closed) {
                            bitmap.recycle()
                            return@withLock null
                        }
                        bitmapCache.put(pageIndex, bitmap)
                        bitmap to aspectRatio
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: OutOfMemoryError) {
                    lowMemoryMode = true
                    bitmapCache.evictAll()
                    null
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    fun requestClose() {
        if (closed) return
        closed = true
        cleanupScope.launch {
            mutex.withLock {
                bitmapCache.evictAll()
                runCatching { renderer.close() }
                runCatching { fileDescriptor.close() }
            }
        }
    }

    companion object {
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun open(
            file: File,
            maxCacheBytes: Int = MAX_PDF_CACHE_BYTES,
        ): PdfDocumentSession {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return try {
                val renderer = PdfRenderer(fd)
                if (renderer.pageCount <= 0) {
                    runCatching { renderer.close() }
                    runCatching { fd.close() }
                    throw IllegalStateException("PDF has no pages")
                }
                PdfDocumentSession(fd, renderer, maxCacheBytes = maxCacheBytes)
            } catch (err: Throwable) {
                runCatching { fd.close() }
                throw err
            }
        }
    }
}

@Composable
internal fun PdfPreviewPane(
    filePath: String,
    onFallback: (PdfOpenFailure) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val zoomSpec = PureMailMotion.fastSpatialSpec<Float>()
    val offsetSpec = PureMailMotion.fastSpatialSpec<Offset>()
    val maxCacheBytes =
        remember(context) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am?.isLowRamDevice == true) LOW_RAM_PDF_CACHE_BYTES else MAX_PDF_CACHE_BYTES
        }

    var session by remember(filePath) { mutableStateOf<PdfDocumentSession?>(null) }
    var isOpening by remember(filePath) { mutableStateOf(true) }
    val pageAspects = remember(filePath) { mutableStateMapOf<Int, Float>() }

    LaunchedEffect(filePath, maxCacheBytes) {
        isOpening = true
        val opened =
            withContext(Dispatchers.IO) {
                runCatching { PdfDocumentSession.open(File(filePath), maxCacheBytes = maxCacheBytes) }
            }
        opened
            .onSuccess { doc ->
                session = doc
                isOpening = false
            }.onFailure { err ->
                isOpening = false
                val failure =
                    if (err is SecurityException) {
                        PdfOpenFailure.Encrypted
                    } else {
                        PdfOpenFailure.Unsupported
                    }
                onFallback(failure)
            }
    }

    val activeSession = session
    DisposableEffect(activeSession) {
        onDispose {
            activeSession?.requestClose()
        }
    }

    if (isOpening) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ExpressiveLoadingIndicator(size = 32.dp)
        }
        return
    }

    val doc = activeSession ?: return
    val listState = rememberLazyListState()
    var scale by remember(filePath) { mutableFloatStateOf(PDF_MIN_SCALE) }
    var offset by remember(filePath) { mutableStateOf(Offset.Zero) }
    var animationJob by remember(filePath) { mutableStateOf<Job?>(null) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val targetWidthPx =
        remember(containerSize.width, density) {
            val horizontalPaddingPx = with(density) { (OpenMailboxSpacing.md * 2).roundToPx() }
            val baseWidth = (containerSize.width - horizontalPaddingPx).coerceAtLeast(720)
            (baseWidth * 1.5f).roundToInt().coerceIn(720, MAX_PDF_BITMAP_DIMENSION_PX)
        }

    val currentPageIndex by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0)) }
    }
    val isZoomed by remember {
        derivedStateOf { scale > PDF_ZOOMED_THRESHOLD }
    }

    fun animateViewportTo(
        targetScale: Float,
        targetOffset: Offset,
    ) {
        animationJob?.cancel()
        if (reduceMotion) {
            scale = targetScale
            offset = targetOffset
            animationJob = null
        } else {
            val startScale = scale
            val startOffset = offset
            animationJob =
                coroutineScope.launch {
                    launch {
                        animate(
                            initialValue = startScale,
                            targetValue = targetScale,
                            animationSpec = zoomSpec,
                        ) { value, _ ->
                            scale = value
                        }
                    }
                    launch {
                        animate(
                            typeConverter = Offset.VectorConverter,
                            initialValue = startOffset,
                            targetValue = targetOffset,
                            animationSpec = offsetSpec,
                        ) { value, _ ->
                            offset = value
                        }
                    }
                }
        }
    }

    fun resetZoom() {
        animateViewportTo(targetScale = PDF_MIN_SCALE, targetOffset = Offset.Zero)
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { containerSize = it }
                .pointerInput(filePath, reduceMotion) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            if (scale > 1.05f) {
                                resetZoom()
                            } else {
                                val targetScale = 2.25f
                                val centerX = containerSize.width / 2f
                                val centerY = containerSize.height / 2f
                                val rawX = (centerX - tapOffset.x) * (targetScale - 1f)
                                val rawY = (centerY - tapOffset.y) * (targetScale - 1f)
                                val maxX = (containerSize.width * (targetScale - 1f)) / 2f
                                val maxY = (containerSize.height * (targetScale - 1f)) / 2f
                                val targetOffset =
                                    Offset(
                                        x = rawX.coerceIn(-maxX, maxX),
                                        y = rawY.coerceIn(-maxY, maxY),
                                    )
                                animateViewportTo(targetScale = targetScale, targetOffset = targetOffset)
                            }
                        },
                    )
                }.pointerInput(filePath) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pointerCount = event.changes.count { it.pressed }
                            val zoomed = scale > PDF_ZOOMED_THRESHOLD
                            if (pointerCount >= 2 || zoomed) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val hasTransform = zoomChange != 1f || panChange != Offset.Zero
                                if (hasTransform) {
                                    animationJob?.cancel()
                                    animationJob = null
                                    val update =
                                        computePdfZoomPanUpdate(
                                            currentScale = scale,
                                            currentOffset = offset,
                                            zoomChange = zoomChange,
                                            panChange = panChange,
                                            containerWidthPx = containerSize.width,
                                            containerHeightPx = containerSize.height,
                                        )
                                    scale = update.scale
                                    offset = update.offset
                                    if (update.listScrollDeltaPx != 0f) {
                                        listState.dispatchRawDelta(update.listScrollDeltaPx)
                                    }
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) {
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
    ) {
        LazyColumn(
            state = listState,
            userScrollEnabled = !isZoomed,
            contentPadding =
                PaddingValues(
                    horizontal = OpenMailboxSpacing.md,
                    vertical = OpenMailboxSpacing.md,
                ),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
        ) {
            items(
                count = doc.pageCount,
                key = { pageIndex -> pageIndex },
                contentType = { "pdf_page" },
            ) { pageIndex ->
                PdfPageItem(
                    session = doc,
                    pageIndex = pageIndex,
                    targetWidthPx = targetWidthPx,
                    aspectRatio = pageAspects[pageIndex] ?: DEFAULT_PDF_ASPECT_RATIO,
                    onAspectResolved = { ratio ->
                        if (pageAspects[pageIndex] != ratio) {
                            pageAspects[pageIndex] = ratio
                        }
                    },
                )
            }
        }

        if (doc.pageCount > 1) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = 2.dp,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(OpenMailboxSpacing.md),
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.attach_pdf_page_indicator,
                            currentPageIndex + 1,
                            doc.pageCount,
                        ),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = isZoomed,
            enter = PureMailMotion.fadeEnter(),
            exit = PureMailMotion.fadeExit(),
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(OpenMailboxSpacing.md),
        ) {
            Surface(
                onClick = ::resetZoom,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)),
                shadowElevation = 4.dp,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ZoomOut,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.attach_pdf_reset_zoom),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfPageItem(
    session: PdfDocumentSession,
    pageIndex: Int,
    targetWidthPx: Int,
    aspectRatio: Float,
    onAspectResolved: (Float) -> Unit,
) {
    var bitmap by remember(session, pageIndex, targetWidthPx) {
        mutableStateOf(session.cachedPage(pageIndex)?.first)
    }
    var failed by remember(session, pageIndex, targetWidthPx) { mutableStateOf(false) }
    var retryAttempt by remember(session, pageIndex, targetWidthPx) { mutableIntStateOf(0) }

    LaunchedEffect(session, pageIndex, targetWidthPx, retryAttempt) {
        if (bitmap?.let { !it.isRecycled } == true) return@LaunchedEffect
        failed = false
        val result =
            session.renderPage(
                pageIndex = pageIndex,
                targetWidthPx = targetWidthPx,
                retryAttempt = retryAttempt,
            )
        if (result != null) {
            val (rendered, ratio) = result
            onAspectResolved(ratio)
            bitmap = rendered
        } else {
            failed = true
        }
    }

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color.White,
        border = thingsPaperBorder(),
        shadowElevation = 2.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio.coerceIn(0.3f, 3.5f)),
    ) {
        val currentBitmap = bitmap
        when {
            currentBitmap != null && !currentBitmap.isRecycled -> {
                val imageBitmap = remember(currentBitmap) { currentBitmap.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = stringResource(R.string.attach_pdf_page_cd, pageIndex + 1),
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Color.White),
                )
            }

            failed -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(OpenMailboxSpacing.lg),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                    .border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                        shape = CircleShape,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.attach_pdf_page_render_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(
                            onClick = {
                                bitmap = null
                                failed = false
                                retryAttempt += 1
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.error_action_retry),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            else -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    ExpressiveLoadingIndicator(size = 24.dp)
                }
            }
        }
    }
}
