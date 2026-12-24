package top.xihale.puremail.feature.attachment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
