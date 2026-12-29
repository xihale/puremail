package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

/**
 * Repeatable before-and-after benchmark comparing the legacy 3*N sequential
 * [ComposeImageCompressor.compressImageAttachment] loop against the single-pass 1*N
 * [ComposeImageCompressor.compressImageAttachmentPresets] pipeline with bounded 2-worker
 * concurrency on [Dispatchers.IO].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeImageSizeBenchmarkTest {
    private data class BenchmarkStats(
        val durationMs: Long,
        val fullDecodeCount: Int,
        val variantCount: Int,
    )

    private fun generatePhotoFixtures(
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
        val baseBitmap = createBitmap(width, height)
        baseBitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val templateFile = File(dir, "photo-template.jpg")
        try {
            templateFile.outputStream().use { out ->
                assertTrue(baseBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
            }
        } finally {
            baseBitmap.recycle()
        }
        val templateBytes = templateFile.readBytes()
        templateFile.delete()

        return (0 until count).map { index ->
            File(dir, "photo-$index.jpg").apply {
                writeBytes(templateBytes)
            }
        }
    }

    /**
     * Legacy baseline: outer loop by preset, inner loop by photo, invoking
     * [ComposeImageCompressor.compressImageAttachment] sequentially (3 * N full decodes).
     */
    private fun runLegacySequential3xN(
        photos: List<File>,
        destDir: File,
    ): BenchmarkStats {
        destDir.mkdirs()
        val decodes = AtomicInteger(0)
        ComposeImageCompressor.onFullDecodeObserver = { decodes.incrementAndGet() }
        try {
            var produced = 0
            val startNs = System.nanoTime()
            for (preset in ComposeImageSizePreset.COMPRESSED_PRESETS) {
                for (file in photos) {
                    val result =
                        ComposeImageCompressor.compressImageAttachment(
                            sourceFile = file,
                            originalFilename = file.name,
                            originalMimeType = "image/jpeg",
                            originalSizeBytes = file.length(),
                            preset = preset,
                            destDir = destDir,
                        )
                    assertTrue(result.wasReencoded)
                    produced++
                }
            }
            val durationMs = (System.nanoTime() - startNs) / 1_000_000L
            return BenchmarkStats(
                durationMs = durationMs,
                fullDecodeCount = decodes.get(),
                variantCount = produced,
            )
        } finally {
            ComposeImageCompressor.onFullDecodeObserver = null
        }
    }

    /**
     * Optimized path: single-pass [ComposeImageCompressor.compressImageAttachmentPresets] per photo
     * (1 * N full decodes) with bounded 2-worker concurrency on [Dispatchers.IO].
     */
    private fun runSinglePassBoundedParallel1xN(
        photos: List<File>,
        destDir: File,
    ): BenchmarkStats {
        destDir.mkdirs()
        val decodes = AtomicInteger(0)
        ComposeImageCompressor.onFullDecodeObserver = { decodes.incrementAndGet() }
        try {
            val semaphore = Semaphore(ComposeViewModel.MAX_CONCURRENT_IMAGE_COMPRESSION_TASKS)
            val startNs = System.nanoTime()
            val batches =
                runBlocking {
                    photos
                        .map { file ->
                            async(Dispatchers.IO) {
                                semaphore.withPermit {
                                    ComposeImageCompressor.compressImageAttachmentPresets(
                                        sourceFile = file,
                                        originalFilename = file.name,
                                        originalMimeType = "image/jpeg",
                                        originalSizeBytes = file.length(),
                                        presets = ComposeImageSizePreset.COMPRESSED_PRESETS,
                                        destDir = destDir,
                                    )
                                }
                            }
                        }.awaitAll()
                }
            val durationMs = (System.nanoTime() - startNs) / 1_000_000L
            var produced = 0
            for (batch in batches) {
                for (preset in ComposeImageSizePreset.COMPRESSED_PRESETS) {
                    val result = batch.results[preset]!!
                    assertTrue(result.wasReencoded)
                    produced++
                }
            }
            // Verify output dimensions of first photo match expected presets
            val firstResults = batches.first().results
            val largeBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(firstResults[ComposeImageSizePreset.LARGE]!!.file.absolutePath, largeBounds)
            assertEquals(2048, largeBounds.outWidth)
            assertEquals(1536, largeBounds.outHeight)

            val medBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(firstResults[ComposeImageSizePreset.MEDIUM]!!.file.absolutePath, medBounds)
            assertEquals(1280, medBounds.outWidth)
            assertEquals(960, medBounds.outHeight)

            val smallBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(firstResults[ComposeImageSizePreset.SMALL]!!.file.absolutePath, smallBounds)
            assertEquals(800, smallBounds.outWidth)
            assertEquals(600, smallBounds.outHeight)

            return BenchmarkStats(
                durationMs = durationMs,
                fullDecodeCount = decodes.get(),
                variantCount = produced,
            )
        } finally {
            ComposeImageCompressor.onFullDecodeObserver = null
        }
    }

    @Test
    fun `single-pass bounded parallel 6-photo batch reduces decodes 3x and wall-clock latency vs legacy 3xN sequential`() {
        val tempDir = createTempDirectory("image-size-benchmark").toFile()
        try {
            val photoCount = 6
            val photos = generatePhotoFixtures(tempDir, count = photoCount)

            // Warm up codecs on 1 photo before measuring
            val warmupDir = File(tempDir, "warmup")
            runLegacySequential3xN(photos.take(1), File(warmupDir, "legacy"))
            runSinglePassBoundedParallel1xN(photos.take(1), File(warmupDir, "single-pass"))

            val baselineStats = runLegacySequential3xN(photos, File(tempDir, "baseline-out"))
            val optimizedStats = runSinglePassBoundedParallel1xN(photos, File(tempDir, "optimized-out"))

            println(
                "ComposeImageSizeBenchmark (${photoCount}x 2400x1800 JPEGs): " +
                    "baseline=${baselineStats.durationMs}ms (decodes=${baselineStats.fullDecodeCount}), " +
                    "optimized=${optimizedStats.durationMs}ms (decodes=${optimizedStats.fullDecodeCount})",
            )

            assertEquals(photoCount * 3, baselineStats.variantCount)
            assertEquals(photoCount * 3, optimizedStats.variantCount)
            assertEquals(photoCount * 3, baselineStats.fullDecodeCount)
            assertEquals(photoCount, optimizedStats.fullDecodeCount)
            assertTrue(
                "Expected single-pass bounded-parallel batch (${optimizedStats.durationMs}ms) " +
                    "to be faster than legacy 3*N sequential (${baselineStats.durationMs}ms)",
                optimizedStats.durationMs < baselineStats.durationMs,
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
