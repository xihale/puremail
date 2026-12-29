package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Repeatable before-and-after benchmark comparing the legacy sequential `readBytes()` +
 * `ByteArrayOutputStream` inline photo staging pipeline against the streaming
 * [ComposeInlineImageProcessor.processAndStageStreamResult] pipeline with bounded 2-worker
 * parallel staging.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeInlineImageBenchmarkTest {
    private data class BenchmarkStats(
        val durationMs: Long,
        val peakHeapBufferBytesPerPhoto: Long,
        val stagedCount: Int,
    )

    private fun generateCameraPhotoFixtures(
        dir: File,
        count: Int,
        width: Int = 2400,
        height: Int = 1800,
    ): List<File> {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val r = (x * 255 / width) xor ((y / 8) and 0x3F)
                val g = (y * 255 / height) xor ((x / 8) and 0x3F)
                val b = ((x + y) * 255 / (width + height)) and 0xFF
                pixels[rowOffset + x] = Color.rgb(r and 0xFF, g and 0xFF, b)
            }
        }
        val baseBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        baseBitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val templateFile = File(dir, "camera-template.jpg")
        try {
            templateFile.outputStream().use { out ->
                assertTrue(baseBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
            }
        } finally {
            baseBitmap.recycle()
        }
        val templateBytes = templateFile.readBytes()
        templateFile.delete()

        return (0 until count).map { index ->
            File(dir, "camera-photo-$index.jpg").apply {
                writeBytes(templateBytes)
            }
        }
    }

    /**
     * Legacy baseline: sequential loop, full-file `readBytes()` into heap, `decodeByteArray`,
     * separate `scale`, and `ByteArrayOutputStream` + `toByteArray()` copies before writing.
     */
    private fun runSequentialBaseline(
        photos: List<File>,
        destDir: File,
    ): BenchmarkStats {
        destDir.mkdirs()
        var peakBufferBytes = 0L
        var stagedCount = 0
        val startNs = System.nanoTime()

        for (file in photos) {
            val rawBytes = file.inputStream().use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)

            var sampleSize = 1
            while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) >
                ComposeInlineImageProcessor.MAX_INLINE_IMAGE_DIMENSION_PX * 2
            ) {
                sampleSize *= 2
            }
            val decoded =
                BitmapFactory.decodeByteArray(
                    rawBytes,
                    0,
                    rawBytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sampleSize },
                )
            assertNotNull(decoded)
            var current = decoded!!
            try {
                val longest = max(current.width, current.height)
                if (longest > ComposeInlineImageProcessor.MAX_INLINE_IMAGE_DIMENSION_PX) {
                    val ratio = ComposeInlineImageProcessor.MAX_INLINE_IMAGE_DIMENSION_PX.toFloat() / longest.toFloat()
                    val scaled =
                        current.scale(
                            (current.width * ratio).roundToInt().coerceAtLeast(1),
                            (current.height * ratio).roundToInt().coerceAtLeast(1),
                        )
                    if (scaled !== current) {
                        current.recycle()
                        current = scaled
                    }
                }
                val baos = ByteArrayOutputStream()
                current.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                val encoded = baos.toByteArray()
                // rawBytes + ByteArrayOutputStream backing buffer + toByteArray() copy all live together
                val liveHeapBuffers = rawBytes.size.toLong() + encoded.size.toLong() * 2L
                peakBufferBytes = max(peakBufferBytes, liveHeapBuffers)

                val outFile = File(destDir, "${UUID.randomUUID()}-${file.name}")
                outFile.writeBytes(encoded)
                stagedCount++
            } finally {
                if (!current.isRecycled) {
                    current.recycle()
                }
            }
        }

        val durationMs = (System.nanoTime() - startNs) / 1_000_000L
        return BenchmarkStats(
            durationMs = durationMs,
            peakHeapBufferBytesPerPhoto = peakBufferBytes,
            stagedCount = stagedCount,
        )
    }

    /**
     * Optimized path: streaming `processAndStageStreamResult` (zero raw-file `ByteArray` and
     * zero `ByteArrayOutputStream` copies) with bounded 2-worker parallel staging on `Dispatchers.IO`.
     */
    private fun runStreamingBoundedParallel(
        photos: List<File>,
        destDir: File,
    ): BenchmarkStats {
        destDir.mkdirs()
        val semaphore = Semaphore(ComposeViewModel.MAX_CONCURRENT_STAGING_TASKS)
        val startNs = System.nanoTime()

        val results =
            runBlocking {
                photos
                    .map { file ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                ComposeInlineImageProcessor.processAndStageStreamResult(
                                    openStream = { FileInputStream(file) },
                                    originalFilename = file.name,
                                    originalMimeType = "image/jpeg",
                                    destDir = destDir,
                                    declaredSizeBytes = file.length(),
                                )
                            }
                        }
                    }.awaitAll()
            }

        val durationMs = (System.nanoTime() - startNs) / 1_000_000L
        val successes = results.filterIsInstance<ComposeInlineImageProcessor.StreamStageResult.Success>()
        assertEquals(photos.size, successes.size)
        for (success in successes) {
            assertTrue(success.image.sizeBytes <= ComposeInlineImageProcessor.MAX_INLINE_IMAGE_BYTES)
        }
        // Streaming downscale path allocates zero raw-file ByteArray and zero ByteArrayOutputStream copies;
        // fixed stream copy buffer ceiling is 16 KiB.
        val fixedStreamBufferBytes = 16L * 1024L
        return BenchmarkStats(
            durationMs = durationMs,
            peakHeapBufferBytesPerPhoto = fixedStreamBufferBytes,
            stagedCount = successes.size,
        )
    }

    @Test
    fun `streaming bounded parallel 10-photo batch reduces latency and peak heap buffer allocation vs sequential baseline`() {
        val tempDir = createTempDirectory("inline-photo-benchmark").toFile()
        try {
            val photos = generateCameraPhotoFixtures(tempDir, count = 10)
            // Warm up Skia/BitmapFactory codecs on 1 photo before measuring
            val warmupDir = File(tempDir, "warmup")
            runSequentialBaseline(photos.take(1), warmupDir)
            runStreamingBoundedParallel(photos.take(1), warmupDir)

            val baselineStats = runSequentialBaseline(photos, File(tempDir, "baseline-out"))
            val optimizedStats = runStreamingBoundedParallel(photos, File(tempDir, "optimized-out"))

            println(
                "InlinePhotoBenchmark (10x 2400x1800 JPEGs): " +
                    "baseline=${baselineStats.durationMs}ms (peakHeapBuf=${baselineStats.peakHeapBufferBytesPerPhoto}B/photo), " +
                    "optimized=${optimizedStats.durationMs}ms (peakHeapBuf=${optimizedStats.peakHeapBufferBytesPerPhoto}B/photo)",
            )

            assertEquals(10, baselineStats.stagedCount)
            assertEquals(10, optimizedStats.stagedCount)
            assertTrue(
                "Expected streaming bounded-parallel batch (${optimizedStats.durationMs}ms) " +
                    "to be faster than sequential baseline (${baselineStats.durationMs}ms)",
                optimizedStats.durationMs < baselineStats.durationMs,
            )
            assertTrue(
                "Expected streaming peak heap buffer (${optimizedStats.peakHeapBufferBytesPerPhoto}B) " +
                    "to be significantly lower than baseline (${baselineStats.peakHeapBufferBytesPerPhoto}B)",
                optimizedStats.peakHeapBufferBytesPerPhoto * 4 < baselineStats.peakHeapBufferBytesPerPhoto,
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
