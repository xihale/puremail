package top.xihale.puremail.feature.attachment

import androidx.compose.animation.core.snap
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentZoomPanTest {
    @Test
    fun computeAttachmentZoomPanUpdate_clampsImageMaxScaleAndBounds() {
        // At 5x max scale in a 400x800 viewport, maxX = 800, maxY = 1600.
        val clamped =
            computeAttachmentZoomPanUpdate(
                currentScale = 4f,
                currentOffset = Offset(x = 700f, y = -1500f),
                zoomChange = 2f,
                panChange = Offset(x = 250f, y = -300f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                maxScale = 5f,
            )
        assertEquals(5f, clamped.scale, 0.001f)
        assertEquals(800f, clamped.offset.x, 0.001f)
        assertEquals(-1600f, clamped.offset.y, 0.001f)
        assertEquals(-200f, clamped.overflowY, 0.001f)
    }

    @Test
    fun computeAttachmentZoomPanUpdate_snapsResetAtThreshold() {
        val atThreshold =
            computeAttachmentZoomPanUpdate(
                currentScale = 1.01f,
                currentOffset = Offset(x = 50f, y = -40f),
                zoomChange = 1f,
                panChange = Offset(x = 10f, y = 10f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                maxScale = 5f,
            )
        assertEquals(1f, atThreshold.scale, 0.001f)
        assertEquals(Offset.Zero, atThreshold.offset)
        assertEquals(0f, atThreshold.overflowY, 0.001f)

        val aboveThreshold =
            computeAttachmentZoomPanUpdate(
                currentScale = 1.02f,
                currentOffset = Offset.Zero,
                zoomChange = 1f,
                panChange = Offset(x = 2f, y = -3f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                maxScale = 5f,
            )
        assertEquals(1.02f, aboveThreshold.scale, 0.001f)
        assertEquals(2f, aboveThreshold.offset.x, 0.001f)
        assertEquals(-3f, aboveThreshold.offset.y, 0.001f)
        assertEquals(0f, aboveThreshold.overflowY, 0.001f)
    }

    @Test
    fun computeAttachmentZoomPanUpdate_handlesZeroAndNegativeContainerSizes() {
        val zeroSize =
            computeAttachmentZoomPanUpdate(
                currentScale = 2f,
                currentOffset = Offset(x = 100f, y = -100f),
                zoomChange = 1f,
                panChange = Offset(x = 20f, y = -30f),
                containerWidthPx = 0,
                containerHeightPx = 0,
                maxScale = 5f,
            )
        assertEquals(2f, zeroSize.scale, 0.001f)
        assertEquals(Offset.Zero, zeroSize.offset)
        assertEquals(-130f, zeroSize.overflowY, 0.001f)

        val negativeSize =
            computeAttachmentZoomPanUpdate(
                currentScale = 2f,
                currentOffset = Offset(x = 50f, y = 40f),
                zoomChange = 1f,
                panChange = Offset(x = 10f, y = 20f),
                containerWidthPx = -200,
                containerHeightPx = -400,
                maxScale = 5f,
            )
        assertEquals(2f, negativeSize.scale, 0.001f)
        assertEquals(Offset.Zero, negativeSize.offset)
        assertEquals(60f, negativeSize.overflowY, 0.001f)
    }

    @Test
    fun computeAttachmentDoubleTapTarget_resetsWhenAboveThreshold() {
        val reset =
            computeAttachmentDoubleTapTarget(
                currentScale = 1.06f,
                tapOffset = Offset(x = 100f, y = 100f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                doubleTapScale = 2.5f,
            )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(Offset.Zero, reset.offset)

        // At exactly 1.05f, should zoom in rather than reset.
        val zoomAtBoundary =
            computeAttachmentDoubleTapTarget(
                currentScale = 1.05f,
                tapOffset = Offset(x = 200f, y = 400f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                doubleTapScale = 2.5f,
            )
        assertEquals(2.5f, zoomAtBoundary.scale, 0.001f)
        assertEquals(Offset.Zero, zoomAtBoundary.offset)
    }

    @Test
    fun computeAttachmentDoubleTapTarget_zoomsToPointAndClampsEdges() {
        // Image double-tap (2.5x) on 400x800 viewport:
        // center = (200, 400), maxX = 300, maxY = 600.
        // Tap at (150, 300): rawX = (200 - 150) * 1.5 = 75, rawY = (400 - 300) * 1.5 = 150.
        val centeredTap =
            computeAttachmentDoubleTapTarget(
                currentScale = 1f,
                tapOffset = Offset(x = 150f, y = 300f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                doubleTapScale = 2.5f,
            )
        assertEquals(2.5f, centeredTap.scale, 0.001f)
        assertEquals(75f, centeredTap.offset.x, 0.001f)
        assertEquals(150f, centeredTap.offset.y, 0.001f)

        // Tap outside viewport bounds clamps to [-maxX, maxX] and [-maxY, maxY].
        // PDF double-tap (2.25x) on 400x800 viewport: maxX = 250, maxY = 500.
        val edgeTap =
            computeAttachmentDoubleTapTarget(
                currentScale = 1f,
                tapOffset = Offset(x = -100f, y = 1200f),
                containerWidthPx = 400,
                containerHeightPx = 800,
                doubleTapScale = 2.25f,
            )
        assertEquals(2.25f, edgeTap.scale, 0.001f)
        assertEquals(250f, edgeTap.offset.x, 0.001f)
        assertEquals(-500f, edgeTap.offset.y, 0.001f)
    }

    @Test
    fun computeAttachmentDoubleTapTarget_handlesZeroAndNegativeContainerSizes() {
        val zeroSize =
            computeAttachmentDoubleTapTarget(
                currentScale = 1f,
                tapOffset = Offset(x = 120f, y = 240f),
                containerWidthPx = 0,
                containerHeightPx = 0,
                doubleTapScale = 2.5f,
            )
        assertEquals(2.5f, zeroSize.scale, 0.001f)
        assertEquals(Offset.Zero, zeroSize.offset)

        val negativeSize =
            computeAttachmentDoubleTapTarget(
                currentScale = 1f,
                tapOffset = Offset(x = 120f, y = 240f),
                containerWidthPx = -100,
                containerHeightPx = -200,
                doubleTapScale = 2.25f,
            )
        assertEquals(2.25f, negativeSize.scale, 0.001f)
        assertEquals(Offset.Zero, negativeSize.offset)
    }

    @Test
    fun attachmentZoomPanState_snapsUnderReduceMotionAndPreservesStateOnToggle() {
        val state =
            AttachmentZoomPanState(
                coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                reduceMotion = true,
                zoomSpec = snap(),
                offsetSpec = snap(),
            )
        state.animateTo(targetScale = 2.5f, targetOffset = Offset(x = 40f, y = -60f))
        assertEquals(2.5f, state.scale, 0.001f)
        assertEquals(Offset(x = 40f, y = -60f), state.offset)

        // Updating reduceMotion keeps current scale and offset intact.
        state.reduceMotion = false
        assertEquals(2.5f, state.scale, 0.001f)
        assertEquals(Offset(x = 40f, y = -60f), state.offset)

        state.reduceMotion = true
        state.resetZoom()
        assertEquals(1f, state.scale, 0.001f)
        assertEquals(Offset.Zero, state.offset)
    }

    @Test
    fun isAttachmentZoomLocked_respectsPagerLockThreshold() {
        assertFalse(isAttachmentZoomLocked(1f))
        assertFalse(isAttachmentZoomLocked(1.01f))
        assertFalse(isAttachmentZoomLocked(ATTACHMENT_PAGER_LOCK_ZOOM_THRESHOLD))
        assertTrue(isAttachmentZoomLocked(ATTACHMENT_PAGER_LOCK_ZOOM_THRESHOLD + 0.001f))
        assertTrue(isAttachmentZoomLocked(2.5f))
    }
}
