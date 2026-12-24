package top.xihale.puremail.feature.attachment

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Reader
import java.io.StringReader

class PdfPreviewUtilsTest {
    @Test
    fun isPdfAttachment_matchesMimeAndExtensionCaseInsensitively() {
        assertTrue(isPdfAttachment("invoice.pdf", "application/octet-stream"))
        assertTrue(isPdfAttachment("REPORT.PDF", ""))
        assertTrue(isPdfAttachment("document", "application/pdf"))
        assertTrue(isPdfAttachment("document", "application/pdf; name=document.pdf"))
        assertFalse(isPdfAttachment("photo.png", "image/png"))
        assertFalse(isPdfAttachment("notes.txt", "text/plain"))
        assertFalse(isPdfAttachment("archive.pdf.zip", "application/zip"))
    }

    @Test
    fun computePdfBitmapSize_preservesAspectRatioAndClampsMaxDimension() {
        val (w1, h1) =
            computePdfBitmapSize(
                pageWidth = 595,
                pageHeight = 842,
                targetWidthPx = 1080,
                maxDimensionPx = 2048,
            )
        assertEquals(1080, w1)
        assertEquals(1528, h1)

        // Very tall page gets scaled down so height never exceeds maxDimensionPx
        val (w2, h2) =
            computePdfBitmapSize(
                pageWidth = 200,
                pageHeight = 1000,
                targetWidthPx = 1200,
                maxDimensionPx = 2048,
            )
        assertEquals(410, w2)
        assertEquals(2048, h2)

        // Oversized target width gets clamped
        val (w3, h3) =
            computePdfBitmapSize(
                pageWidth = 800,
                pageHeight = 600,
                targetWidthPx = 4000,
                maxDimensionPx = 2048,
            )
        assertEquals(2048, w3)
        assertEquals(1536, h3)

        // Degenerate zero dimensions do not divide by zero
        val (w4, h4) =
            computePdfBitmapSize(
                pageWidth = 0,
                pageHeight = 0,
                targetWidthPx = 0,
                maxDimensionPx = 2048,
            )
        assertEquals(1, w4)
        assertEquals(1, h4)
    }

    @Test
    fun computePdfZoomPanUpdate_pansWithinBoundsWithoutScrollingList() {
        // At 2x zoom in a 400x800 viewport, maxX = 200, maxY = 400.
        val update =
            computePdfZoomPanUpdate(
                currentScale = 2f,
                currentOffset = Offset.Zero,
                zoomChange = 1f,
                panChange = Offset(x = 120f, y = -150f),
                containerWidthPx = 400,
                containerHeightPx = 800,
            )
        assertEquals(2f, update.scale, 0.001f)
        assertEquals(120f, update.offset.x, 0.001f)
        assertEquals(-150f, update.offset.y, 0.001f)
        assertEquals(0f, update.listScrollDeltaPx, 0.001f)
    }

    @Test
    fun computePdfZoomPanUpdate_forwardsVerticalOverflowToListScroll() {
        // At 2.25x zoom in a 400x800 viewport, maxX = 250, maxY = 500.
        // Starting near bottom edge (offset.y = -450) and dragging up by -140px:
        // desiredY = -590, clampedY = -500, overflowY = -90 -> listScrollDeltaPx = +90 / 2.25 = +40.
        val forward =
            computePdfZoomPanUpdate(
                currentScale = 2.25f,
                currentOffset = Offset(x = 200f, y = -450f),
                zoomChange = 1f,
                panChange = Offset(x = 100f, y = -140f),
                containerWidthPx = 400,
                containerHeightPx = 800,
            )
        assertEquals(2.25f, forward.scale, 0.001f)
        assertEquals(250f, forward.offset.x, 0.001f)
        assertEquals(-500f, forward.offset.y, 0.001f)
        assertEquals(40f, forward.listScrollDeltaPx, 0.001f)

        // Starting at top edge (offset.y = +500) and dragging down by +90px:
        // desiredY = +590, clampedY = +500, overflowY = +90 -> listScrollDeltaPx = -90 / 2.25 = -40.
        val backward =
            computePdfZoomPanUpdate(
                currentScale = 2.25f,
                currentOffset = Offset(x = 0f, y = 500f),
                zoomChange = 1f,
                panChange = Offset(x = 0f, y = 90f),
                containerWidthPx = 400,
                containerHeightPx = 800,
            )
        assertEquals(2.25f, backward.scale, 0.001f)
        assertEquals(500f, backward.offset.y, 0.001f)
        assertEquals(-40f, backward.listScrollDeltaPx, 0.001f)
    }

    @Test
    fun computePdfZoomPanUpdate_resetsWhenZoomedOutAndClampsMaxScale() {
        val reset =
            computePdfZoomPanUpdate(
                currentScale = 1.5f,
                currentOffset = Offset(x = 80f, y = -100f),
                zoomChange = 0.5f,
                panChange = Offset(x = 20f, y = -20f),
                containerWidthPx = 400,
                containerHeightPx = 800,
            )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(Offset.Zero, reset.offset)
        assertEquals(0f, reset.listScrollDeltaPx, 0.001f)

        val clampedMax =
            computePdfZoomPanUpdate(
                currentScale = 3f,
                currentOffset = Offset.Zero,
                zoomChange = 2f,
                panChange = Offset.Zero,
                containerWidthPx = 400,
                containerHeightPx = 800,
            )
        assertEquals(4f, clampedMax.scale, 0.001f)
    }

    @Test
    fun computePdfRenderTargetWidth_reducesWidthOnOomRetries() {
        assertEquals(1500, computePdfRenderTargetWidth(baseTargetWidthPx = 1500, retryAttempt = 0, lowMemoryMode = false))
        assertEquals(1500, computePdfRenderTargetWidth(baseTargetWidthPx = 1500, retryAttempt = 1, lowMemoryMode = false))
        assertEquals(1500, computePdfRenderTargetWidth(baseTargetWidthPx = 1500, retryAttempt = 0, lowMemoryMode = true))
        assertEquals(900, computePdfRenderTargetWidth(baseTargetWidthPx = 1500, retryAttempt = 1, lowMemoryMode = true))
        assertEquals(600, computePdfRenderTargetWidth(baseTargetWidthPx = 1500, retryAttempt = 2, lowMemoryMode = true))
        // Respects minimum retry width floor
        assertEquals(360, computePdfRenderTargetWidth(baseTargetWidthPx = 720, retryAttempt = 2, lowMemoryMode = true))
    }

    @Test
    fun readTextPreview_detectsTruncationAndHandlesChunkedReaders() {
        val empty = readTextPreview(StringReader(""))
        assertEquals("", empty.text)
        assertFalse(empty.isTruncated)

        val exact = readTextPreview(StringReader("a".repeat(MAX_TEXT_PREVIEW_CHARS)))
        assertEquals(MAX_TEXT_PREVIEW_CHARS, exact.text.length)
        assertFalse(exact.isTruncated)

        val overLimit = readTextPreview(StringReader("b".repeat(MAX_TEXT_PREVIEW_CHARS + 1)))
        assertEquals(MAX_TEXT_PREVIEW_CHARS, overLimit.text.length)
        assertTrue(overLimit.isTruncated)

        // Chunked reader returning at most 17 chars per read() call
        val chunkedPayload = "0123456789".repeat(12)
        val chunkedReader =
            object : Reader() {
                private var index = 0

                override fun read(
                    cbuf: CharArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (index >= chunkedPayload.length) return -1
                    val toCopy = minOf(len, 17, chunkedPayload.length - index)
                    chunkedPayload.toCharArray(cbuf, off, index, index + toCopy)
                    index += toCopy
                    return toCopy
                }

                override fun close() = Unit
            }
        val chunkedResult = readTextPreview(chunkedReader, maxChars = 100)
        assertEquals(100, chunkedResult.text.length)
        assertTrue(chunkedResult.isTruncated)
    }
}
