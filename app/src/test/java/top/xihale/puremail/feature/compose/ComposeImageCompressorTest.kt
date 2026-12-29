@file:Suppress("ExifInterface")

package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeImageCompressorTest {
    private fun createPatternBitmap(
        width: Int,
        height: Int,
    ): Bitmap {
        val bmp = createBitmap(width, height)
        val pixels = IntArray(width * height)
        val rng = java.util.Random(42L)
        for (y in 0 until height) {
            val rowOffset = y * width
            val baseG = (y * 255 / height.coerceAtLeast(1)) and 0xFF
            for (x in 0 until width) {
                val baseR = (x * 255 / width.coerceAtLeast(1)) and 0xFF
                val noise = rng.nextInt(96) - 48
                val r = (baseR + noise).coerceIn(0, 255)
                val g = (baseG + noise).coerceIn(0, 255)
                val b = (((baseR + baseG) / 2) + rng.nextInt(96) - 48).coerceIn(0, 255)
                pixels[rowOffset + x] = Color.rgb(r, g, b)
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    private fun writePng(
        dir: File,
        name: String,
        width: Int,
        height: Int,
    ): File {
        val file = File(dir, name)
        val bmp = createPatternBitmap(width, height)
        try {
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    private fun writeJpegWithExif(
        dir: File,
        name: String,
        width: Int,
        height: Int,
        orientation: Int,
        quality: Int = 100,
    ): File {
        val file = File(dir, name)
        val bmp = createPatternBitmap(width, height)
        try {
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, quality, out))
            }
        } finally {
            bmp.recycle()
        }
        if (orientation != ExifInterface.ORIENTATION_UNDEFINED) {
            val exif = ExifInterface(file.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            exif.saveAttributes()
        }
        return file
    }

    @Test
    fun `isCompressibleImageAttachment accepts JPEG PNG WebP and rejects GIF SVG and non-photos`() {
        assertTrue(ComposeImageCompressor.isCompressibleImageAttachment("IMG_001.jpg", "image/jpeg"))
        assertTrue(ComposeImageCompressor.isCompressibleImageAttachment("IMG_002.JPEG", "image/jpeg"))
        assertTrue(ComposeImageCompressor.isCompressibleImageAttachment("shot.png", "image/png"))
        assertTrue(ComposeImageCompressor.isCompressibleImageAttachment("photo.webp", "image/webp"))
        assertTrue(ComposeImageCompressor.isCompressibleImageAttachment("photo.jpg", "application/octet-stream"))

        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("anim.gif", "image/gif"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("anim.gif", "image/*"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("logo.svg", "image/svg+xml"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("logo.svg", "application/octet-stream"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("report.pdf", "application/pdf"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("archive.zip", "application/zip"))
        assertFalse(ComposeImageCompressor.isCompressibleImageAttachment("video.mp4", "video/mp4"))
    }

    @Test
    fun `compressImageAttachment enforces Large 2048 Medium 1280 Small 800 dimensions and shrinks size`() {
        val tempDir = createTempDirectory("compressor-presets").toFile()
        try {
            val destDir = File(tempDir, "resized")
            val source = writePng(tempDir, "vacation.png", width = 3000, height = 1500)
            val originalSize = source.length()
            assertTrue("Source PNG should be non-trivial", originalSize > 10_000L)

            val actual =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = source,
                    originalFilename = "vacation.png",
                    originalMimeType = "image/png",
                    originalSizeBytes = originalSize,
                    preset = ComposeImageSizePreset.ACTUAL,
                    destDir = destDir,
                )
            assertEquals(source.absolutePath, actual.file.absolutePath)
            assertEquals("vacation.png", actual.filename)
            assertEquals("image/png", actual.mimeType)
            assertEquals(originalSize, actual.sizeBytes)
            assertFalse(actual.wasReencoded)

            val large =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = source,
                    originalFilename = "vacation.png",
                    originalMimeType = "image/png",
                    originalSizeBytes = originalSize,
                    preset = ComposeImageSizePreset.LARGE,
                    destDir = destDir,
                )
            assertTrue(large.wasReencoded)
            assertEquals("vacation.jpg", large.filename)
            assertEquals("image/jpeg", large.mimeType)
            assertTrue(large.sizeBytes < originalSize)
            val largeBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(large.file.absolutePath, largeBounds)
            assertEquals(2048, largeBounds.outWidth)
            assertEquals(1024, largeBounds.outHeight)

            val medium =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = source,
                    originalFilename = "vacation.png",
                    originalMimeType = "image/png",
                    originalSizeBytes = originalSize,
                    preset = ComposeImageSizePreset.MEDIUM,
                    destDir = destDir,
                )
            assertTrue(medium.wasReencoded)
            assertTrue(medium.sizeBytes < large.sizeBytes)
            val medBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(medium.file.absolutePath, medBounds)
            assertEquals(1280, medBounds.outWidth)
            assertEquals(640, medBounds.outHeight)

            val small =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = source,
                    originalFilename = "vacation.png",
                    originalMimeType = "image/png",
                    originalSizeBytes = originalSize,
                    preset = ComposeImageSizePreset.SMALL,
                    destDir = destDir,
                )
            assertTrue(small.wasReencoded)
            assertTrue(small.sizeBytes < medium.sizeBytes)
            val smallBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(small.file.absolutePath, smallBounds)
            assertEquals(800, smallBounds.outWidth)
            assertEquals(400, smallBounds.outHeight)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `compressImageAttachment preserves EXIF 90 and 270 portrait orientation upright`() {
        val tempDir = createTempDirectory("compressor-exif").toFile()
        try {
            val destDir = File(tempDir, "resized")
            val portrait90 =
                writeJpegWithExif(
                    dir = tempDir,
                    name = "portrait90.jpg",
                    width = 2400,
                    height = 1200,
                    orientation = ExifInterface.ORIENTATION_ROTATE_90,
                    quality = 100,
                )
            val resized =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = portrait90,
                    originalFilename = "portrait90.jpg",
                    originalMimeType = "image/jpeg",
                    originalSizeBytes = portrait90.length(),
                    preset = ComposeImageSizePreset.MEDIUM,
                    destDir = destDir,
                )
            assertTrue(resized.wasReencoded)
            assertEquals("portrait90.jpg", resized.filename)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(resized.file.absolutePath, bounds)
            assertEquals("Portrait width after 90° rotation", 640, bounds.outWidth)
            assertEquals("Portrait height capped to 1280", 1280, bounds.outHeight)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `compressImageAttachment keeps original bytes when re-encoding would produce a larger file`() {
        val tempDir = createTempDirectory("compressor-no-bloat").toFile()
        try {
            val destDir = File(tempDir, "resized")
            // Already tiny low-quality JPEG (quality 10) -> re-encoding at quality 85 would bloat it
            val tinyJpeg =
                writeJpegWithExif(
                    dir = tempDir,
                    name = "tiny.jpg",
                    width = 300,
                    height = 200,
                    orientation = ExifInterface.ORIENTATION_NORMAL,
                    quality = 10,
                )
            val originalSize = tinyJpeg.length()
            val result =
                ComposeImageCompressor.compressImageAttachment(
                    sourceFile = tinyJpeg,
                    originalFilename = "tiny.jpg",
                    originalMimeType = "image/jpeg",
                    originalSizeBytes = originalSize,
                    preset = ComposeImageSizePreset.LARGE,
                    destDir = destDir,
                )
            assertFalse("Should keep original when JPEG re-encode is larger", result.wasReencoded)
            assertEquals(tinyJpeg.absolutePath, result.file.absolutePath)
            assertEquals(originalSize, result.sizeBytes)
            assertTrue(
                "Candidate larger file should have been deleted",
                destDir.listFiles().orEmpty().isEmpty(),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `compressImageAttachmentPresets decodes once across Large Medium Small with matching dimensions and EXIF uprightness`() {
        val tempDir = createTempDirectory("compressor-single-pass").toFile()
        val decodeCount = AtomicInteger(0)
        val probeCount = AtomicInteger(0)
        ComposeImageCompressor.onFullDecodeObserver = { decodeCount.incrementAndGet() }
        ComposeImageCompressor.onHeaderProbeObserver = { probeCount.incrementAndGet() }
        try {
            val destDir = File(tempDir, "resized")
            val portrait90 =
                writeJpegWithExif(
                    dir = tempDir,
                    name = "portrait_single_pass.jpg",
                    width = 2400,
                    height = 1200,
                    orientation = ExifInterface.ORIENTATION_ROTATE_90,
                    quality = 100,
                )
            val originalSize = portrait90.length()

            val batch =
                ComposeImageCompressor.compressImageAttachmentPresets(
                    sourceFile = portrait90,
                    originalFilename = "portrait_single_pass.jpg",
                    originalMimeType = "image/jpeg",
                    originalSizeBytes = originalSize,
                    presets = ComposeImageSizePreset.COMPRESSED_PRESETS,
                    destDir = destDir,
                )

            assertEquals("Single-pass should perform exactly 1 full decode", 1, decodeCount.get())
            assertEquals("Single-pass should perform exactly 1 header probe", 1, probeCount.get())
            assertEquals(1200, batch.orientedWidth)
            assertEquals(2400, batch.orientedHeight)

            val large = batch.results[ComposeImageSizePreset.LARGE]!!
            val medium = batch.results[ComposeImageSizePreset.MEDIUM]!!
            val small = batch.results[ComposeImageSizePreset.SMALL]!!

            assertTrue(large.wasReencoded)
            assertTrue(medium.wasReencoded)
            assertTrue(small.wasReencoded)
            assertEquals("portrait_single_pass.jpg", large.filename)
            assertEquals("image/jpeg", large.mimeType)
            assertTrue(large.sizeBytes < originalSize)
            assertTrue(medium.sizeBytes < large.sizeBytes)
            assertTrue(small.sizeBytes < medium.sizeBytes)

            val largeBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(large.file.absolutePath, largeBounds)
            assertEquals(1024, largeBounds.outWidth)
            assertEquals(2048, largeBounds.outHeight)

            val medBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(medium.file.absolutePath, medBounds)
            assertEquals(640, medBounds.outWidth)
            assertEquals(1280, medBounds.outHeight)

            val smallBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(small.file.absolutePath, smallBounds)
            assertEquals(400, smallBounds.outWidth)
            assertEquals(800, smallBounds.outHeight)
        } finally {
            ComposeImageCompressor.onFullDecodeObserver = null
            ComposeImageCompressor.onHeaderProbeObserver = null
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `compressImageAttachmentPresets cleans up all temporary files when cancelled mid-pass`() {
        val tempDir = createTempDirectory("compressor-cancel-cleanup").toFile()
        try {
            val destDir = File(tempDir, "resized")
            val source = writePng(tempDir, "cancel_test.png", width = 2400, height = 1200)
            var checkCalls = 0
            var cancelled = false
            try {
                ComposeImageCompressor.compressImageAttachmentPresets(
                    sourceFile = source,
                    originalFilename = "cancel_test.png",
                    originalMimeType = "image/png",
                    originalSizeBytes = source.length(),
                    presets = ComposeImageSizePreset.COMPRESSED_PRESETS,
                    destDir = destDir,
                    checkCancelled = {
                        checkCalls++
                        // Cancel after LARGE has been written, during MEDIUM processing
                        if (checkCalls >= 7) {
                            throw CancellationException("Cancelled mid-pass")
                        }
                    },
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Expected CancellationException to be thrown", cancelled)
            assertTrue(
                "All temp files from cancelled pass should be deleted",
                destDir.listFiles().orEmpty().isEmpty(),
            )
            assertTrue("Original source file must remain untouched", source.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `estimateCompressedSizeBytesInMemory returns monotonic estimates with and without cached dimensions`() {
        val original = 5_000_000L
        assertEquals(
            original,
            ComposeImageCompressor.estimateCompressedSizeBytesInMemory(original, ComposeImageSizePreset.ACTUAL),
        )
        val estLarge = ComposeImageCompressor.estimateCompressedSizeBytesInMemory(original, ComposeImageSizePreset.LARGE)
        val estMed = ComposeImageCompressor.estimateCompressedSizeBytesInMemory(original, ComposeImageSizePreset.MEDIUM)
        val estSmall = ComposeImageCompressor.estimateCompressedSizeBytesInMemory(original, ComposeImageSizePreset.SMALL)
        assertTrue(estLarge in 1L until original)
        assertTrue(estMed in 1L until estLarge)
        assertTrue(estSmall in 1L until estMed)

        val cachedLarge =
            ComposeImageCompressor.estimateCompressedSizeBytesInMemory(
                originalSizeBytes = original,
                preset = ComposeImageSizePreset.LARGE,
                cachedWidth = 4000,
                cachedHeight = 3000,
            )
        val cachedSmall =
            ComposeImageCompressor.estimateCompressedSizeBytesInMemory(
                originalSizeBytes = original,
                preset = ComposeImageSizePreset.SMALL,
                cachedWidth = 4000,
                cachedHeight = 3000,
            )
        assertTrue(cachedLarge in 1L until original)
        assertTrue(cachedSmall in 1L until cachedLarge)
    }
}
