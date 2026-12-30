package top.xihale.puremail.feature.attachment

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.ui.motion.PureMailMotion

internal const val ATTACHMENT_MIN_SCALE = 1f
internal const val ATTACHMENT_RESET_SNAP_THRESHOLD = 1.01f
internal const val ATTACHMENT_PAGER_LOCK_ZOOM_THRESHOLD = 1.02f
internal const val ATTACHMENT_DOUBLE_TAP_RESET_THRESHOLD = 1.05f

internal fun isAttachmentZoomLocked(scale: Float): Boolean = scale > ATTACHMENT_PAGER_LOCK_ZOOM_THRESHOLD

internal data class AttachmentZoomPanUpdate(
    val scale: Float,
    val offset: Offset,
    val overflowY: Float,
)

internal data class AttachmentZoomPanTarget(
    val scale: Float,
    val offset: Offset,
)

internal fun computeAttachmentZoomPanUpdate(
    currentScale: Float,
    currentOffset: Offset,
    zoomChange: Float,
    panChange: Offset,
    containerWidthPx: Int,
    containerHeightPx: Int,
    maxScale: Float,
): AttachmentZoomPanUpdate {
    val safeMaxScale = maxScale.coerceAtLeast(ATTACHMENT_MIN_SCALE)
    val newScale = (currentScale * zoomChange).coerceIn(ATTACHMENT_MIN_SCALE, safeMaxScale)
    if (newScale <= ATTACHMENT_RESET_SNAP_THRESHOLD) {
        return AttachmentZoomPanUpdate(
            scale = ATTACHMENT_MIN_SCALE,
            offset = Offset.Zero,
            overflowY = 0f,
        )
    }
    val safeWidth = containerWidthPx.coerceAtLeast(0)
    val safeHeight = containerHeightPx.coerceAtLeast(0)
    val maxX = (safeWidth * (newScale - 1f)) / 2f
    val maxY = (safeHeight * (newScale - 1f)) / 2f
    val nextX = clampAxis(currentOffset.x + panChange.x, maxX)
    val desiredY = currentOffset.y + panChange.y
    val clampedY = clampAxis(desiredY, maxY)
    val overflowY = desiredY - clampedY
    return AttachmentZoomPanUpdate(
        scale = newScale,
        offset = Offset(x = nextX, y = clampedY),
        overflowY = overflowY,
    )
}

internal fun computeAttachmentDoubleTapTarget(
    currentScale: Float,
    tapOffset: Offset,
    containerWidthPx: Int,
    containerHeightPx: Int,
    doubleTapScale: Float,
): AttachmentZoomPanTarget {
    if (currentScale > ATTACHMENT_DOUBLE_TAP_RESET_THRESHOLD) {
        return AttachmentZoomPanTarget(
            scale = ATTACHMENT_MIN_SCALE,
            offset = Offset.Zero,
        )
    }
    val targetScale = doubleTapScale.coerceAtLeast(ATTACHMENT_MIN_SCALE)
    val safeWidth = containerWidthPx.coerceAtLeast(0)
    val safeHeight = containerHeightPx.coerceAtLeast(0)
    val centerX = safeWidth / 2f
    val centerY = safeHeight / 2f
    val rawX = (centerX - tapOffset.x) * (targetScale - 1f)
    val rawY = (centerY - tapOffset.y) * (targetScale - 1f)
    val maxX = (safeWidth * (targetScale - 1f)) / 2f
    val maxY = (safeHeight * (targetScale - 1f)) / 2f
    return AttachmentZoomPanTarget(
        scale = targetScale,
        offset =
            Offset(
                x = clampAxis(rawX, maxX),
                y = clampAxis(rawY, maxY),
            ),
    )
}

private fun clampAxis(
    value: Float,
    maxAbs: Float,
): Float = if (maxAbs <= 0f) 0f else value.coerceIn(-maxAbs, maxAbs)

@Stable
internal class AttachmentZoomPanState(
    private val coroutineScope: CoroutineScope,
    reduceMotion: Boolean,
    zoomSpec: FiniteAnimationSpec<Float>,
    offsetSpec: FiniteAnimationSpec<Offset>,
) {
    var scale: Float by mutableFloatStateOf(ATTACHMENT_MIN_SCALE)
        private set

    var offset: Offset by mutableStateOf(Offset.Zero)
        private set

    internal var reduceMotion: Boolean = reduceMotion
    internal var zoomSpec: FiniteAnimationSpec<Float> = zoomSpec
    internal var offsetSpec: FiniteAnimationSpec<Offset> = offsetSpec

    private var animationJob: Job? = null

    fun snapTo(
        targetScale: Float,
        targetOffset: Offset,
    ) {
        animationJob?.cancel()
        animationJob = null
        scale = targetScale
        offset = targetOffset
    }

    fun animateTo(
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
        animateTo(targetScale = ATTACHMENT_MIN_SCALE, targetOffset = Offset.Zero)
    }
}

@Composable
internal fun rememberAttachmentZoomPanState(key: Any?): AttachmentZoomPanState {
    val coroutineScope = rememberCoroutineScope()
    val reduceMotion = LocalReduceMotion.current
    val zoomSpec = PureMailMotion.fastSpatialSpec<Float>()
    val offsetSpec = PureMailMotion.fastSpatialSpec<Offset>()
    return remember(key) {
        AttachmentZoomPanState(
            coroutineScope = coroutineScope,
            reduceMotion = reduceMotion,
            zoomSpec = zoomSpec,
            offsetSpec = offsetSpec,
        )
    }.apply {
        this.reduceMotion = reduceMotion
        this.zoomSpec = zoomSpec
        this.offsetSpec = offsetSpec
    }
}

internal fun Modifier.attachmentZoomPanGraphicsLayer(state: AttachmentZoomPanState): Modifier =
    graphicsLayer {
        scaleX = state.scale
        scaleY = state.scale
        translationX = state.offset.x
        translationY = state.offset.y
    }
