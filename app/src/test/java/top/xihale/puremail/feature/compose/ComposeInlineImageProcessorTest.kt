package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.os.Build
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeInlineImageProcessorTest {
    private fun createQuadrantBitmap(
        width: Int = 40,
        height: Int = 20,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val color =
                    when {
                        x < width / 2 && y < height / 2 -> Color.RED
                        x >= width / 2 && y < height / 2 -> Color.GREEN
                        x < width / 2 && y >= height / 2 -> Color.BLUE
                        else -> Color.YELLOW
                    }
                bmp.setPixel(x, y, color)
            }
        }
        return bmp
    }

    private fun writeJpegWithExifOrientation(
        dir: File,
        name: String,
        width: Int,
        height: Int,
        orientation: Int,
    ): File {
        val file = File(dir, name)
        val bmp = createQuadrantBitmap(width = width, height = height)
        try {
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 95, out))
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
    fun `applyExifOrientation normalizes 90, 180, 270 rotations and all flip orientations`() {
        // 40x20 source: TL=RED, TR=GREEN, BL=BLUE, BR=YELLOW
        run {
            val rotated90 = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_ROTATE_90)
            try {
                assertEquals(20, rotated90.width)
                assertEquals(40, rotated90.height)
                // 90° CW: TL becomes TR, BL becomes TL
                assertEquals(Color.BLUE, rotated90.getPixel(2, 2))
                assertEquals(Color.RED, rotated90.getPixel(17, 2))
                assertEquals(Color.YELLOW, rotated90.getPixel(2, 37))
                assertEquals(Color.GREEN, rotated90.getPixel(17, 37))
            } finally {
                rotated90.recycle()
            }
        }

        run {
            val rotated180 = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_ROTATE_180)
            try {
                assertEquals(40, rotated180.width)
                assertEquals(20, rotated180.height)
                assertEquals(Color.YELLOW, rotated180.getPixel(2, 2))
                assertEquals(Color.BLUE, rotated180.getPixel(37, 2))
                assertEquals(Color.GREEN, rotated180.getPixel(2, 17))
                assertEquals(Color.RED, rotated180.getPixel(37, 17))
            } finally {
                rotated180.recycle()
            }
        }

        run {
            val rotated270 = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_ROTATE_270)
            try {
                assertEquals(20, rotated270.width)
                assertEquals(40, rotated270.height)
                // 270° CW (90° CCW): TR becomes TL, TL becomes BL
                assertEquals(Color.GREEN, rotated270.getPixel(2, 2))
                assertEquals(Color.YELLOW, rotated270.getPixel(17, 2))
                assertEquals(Color.RED, rotated270.getPixel(2, 37))
                assertEquals(Color.BLUE, rotated270.getPixel(17, 37))
            } finally {
                rotated270.recycle()
            }
        }

        run {
            val flipH = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
            try {
                assertEquals(40, flipH.width)
                assertEquals(20, flipH.height)
                assertEquals(Color.GREEN, flipH.getPixel(2, 2))
                assertEquals(Color.RED, flipH.getPixel(37, 2))
            } finally {
                flipH.recycle()
            }
        }

        run {
            val flipV = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_FLIP_VERTICAL)
            try {
                assertEquals(40, flipV.width)
                assertEquals(20, flipV.height)
                assertEquals(Color.BLUE, flipV.getPixel(2, 2))
                assertEquals(Color.RED, flipV.getPixel(2, 17))
            } finally {
                flipV.recycle()
            }
        }

        run {
            val transpose = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_TRANSPOSE)
            try {
                assertEquals(20, transpose.width)
                assertEquals(40, transpose.height)
                // Transpose: (x, y) -> (y, x): TL stays TL, TR moves to BL, BL moves to TR
                assertEquals(Color.RED, transpose.getPixel(2, 2))
                assertEquals(Color.BLUE, transpose.getPixel(17, 2))
                assertEquals(Color.GREEN, transpose.getPixel(2, 37))
                assertEquals(Color.YELLOW, transpose.getPixel(17, 37))
            } finally {
                transpose.recycle()
            }
        }

        run {
            val transverse = ComposeInlineImageProcessor.applyExifOrientation(createQuadrantBitmap(40, 20), ExifInterface.ORIENTATION_TRANSVERSE)
            try {
                assertEquals(20, transverse.width)
                assertEquals(40, transverse.height)
                // Transverse: anti-diagonal mirror: BR -> TL, BL -> BL? No, TR->TR, BL->BL, TL<->BR
                assertEquals(Color.YELLOW, transverse.getPixel(2, 2))
                assertEquals(Color.GREEN, transverse.getPixel(17, 2))
                assertEquals(Color.BLUE, transverse.getPixel(2, 37))
                assertEquals(Color.RED, transverse.getPixel(17, 37))
            } finally {
                transverse.recycle()
            }
        }
    }

    @Test
    fun `processAndStageStream rotates EXIF 90 and 270 portrait photos upright and downscales oversized dimensions`() {
        val tempDir = createTempDirectory("inline-exif-stream").toFile()
        try {
            val destDir = File(tempDir, "staged")
            // Stored landscape 2400x1200 with EXIF ROTATE_90 -> should become upright portrait 800x1600
            val portraitSource =
                writeJpegWithExifOrientation(
                    dir = tempDir,
                    name = "portrait-90.jpg",
                    width = 2400,
                    height = 1200,
                    orientation = ExifInterface.ORIENTATION_ROTATE_90,
                )

            val streamsOpened = AtomicInteger(0)
            val result =
                ComposeInlineImageProcessor.processAndStageStream(
                    openStream = {
                        streamsOpened.incrementAndGet()
                        FileInputStream(portraitSource)
                    },
                    originalFilename = "portrait-90.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                    declaredSizeBytes = portraitSource.length(),
                )

            assertNotNull(result)
            val staged = result!!
            assertTrue(staged.file.exists())
            assertEquals("image/jpeg", staged.mimeType)
            assertTrue("Expected multiple fresh stream opens (EXIF, bounds, decode)", streamsOpened.get() >= 3)

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(staged.file.absolutePath, bounds)
            assertEquals("Portrait height should be scaled to max 1600", 1600, bounds.outHeight)
            assertEquals("Portrait width should be 800 after 90-degree rotation", 800, bounds.outWidth)

            // Verify EXIF 270 also rotates upright
            val portrait270Source =
                writeJpegWithExifOrientation(
                    dir = tempDir,
                    name = "portrait-270.jpg",
                    width = 1000,
                    height = 500,
                    orientation = ExifInterface.ORIENTATION_ROTATE_270,
                )
            val staged270 =
                ComposeInlineImageProcessor.processAndStageStream(
                    openStream = { FileInputStream(portrait270Source) },
                    originalFilename = "portrait-270.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                    declaredSizeBytes = portrait270Source.length(),
                )
            assertNotNull(staged270)
            val bounds270 = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(staged270!!.file.absolutePath, bounds270)
            assertEquals(500, bounds270.outWidth)
            assertEquals(1000, bounds270.outHeight)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStream copies already upright small image directly without re-encoding`() {
        val tempDir = createTempDirectory("inline-direct-copy").toFile()
        try {
            val destDir = File(tempDir, "staged")
            val smallPng = File(tempDir, "diagram.png")
            val bmp = createQuadrantBitmap(width = 64, height = 48)
            try {
                smallPng.outputStream().use { out ->
                    assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            } finally {
                bmp.recycle()
            }
            val originalBytes = smallPng.readBytes()

            val result =
                ComposeInlineImageProcessor.processAndStageStream(
                    openStream = { FileInputStream(smallPng) },
                    originalFilename = "diagram.png",
                    originalMimeType = "image/png",
                    destDir = destDir,
                    declaredSizeBytes = originalBytes.size.toLong(),
                )

            assertNotNull(result)
            val staged = result!!
            assertEquals("diagram.png", staged.filename)
            assertEquals("image/png", staged.mimeType)
            assertEquals(originalBytes.size.toLong(), staged.sizeBytes)
            assertArrayEquals(originalBytes, staged.file.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageBytes and stageDataUriImage preserve EXIF orientation normalization`() {
        val tempDir = createTempDirectory("inline-bytes-exif").toFile()
        try {
            val destDir = File(tempDir, "staged")
            val sourceFile =
                writeJpegWithExifOrientation(
                    dir = tempDir,
                    name = "camera.jpg",
                    width = 600,
                    height = 300,
                    orientation = ExifInterface.ORIENTATION_ROTATE_90,
                )
            val rawBytes = sourceFile.readBytes()

            val fromBytes =
                ComposeInlineImageProcessor.processAndStageBytes(
                    rawBytes = rawBytes,
                    originalFilename = "camera.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                )
            assertNotNull(fromBytes)
            val bytesBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(fromBytes!!.file.absolutePath, bytesBounds)
            assertEquals(300, bytesBounds.outWidth)
            assertEquals(600, bytesBounds.outHeight)

            val dataUri = "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(rawBytes)}"
            val fromDataUri =
                ComposeInlineImageProcessor.stageDataUriImage(
                    dataUri = dataUri,
                    suggestedFilename = "camera.jpg",
                    destDir = destDir,
                )
            assertNotNull(fromDataUri)
            val uriBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(fromDataUri!!.file.absolutePath, uriBounds)
            assertEquals(300, uriBounds.outWidth)
            assertEquals(600, uriBounds.outHeight)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStreamResult reports unreadable when stream factory returns null`() {
        val tempDir = createTempDirectory("inline-unreadable").toFile()
        try {
            val destDir = File(tempDir, "staged")
            val outcome =
                ComposeInlineImageProcessor.processAndStageStreamResult(
                    openStream = { null as InputStream? },
                    originalFilename = "missing.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                )
            assertEquals(ComposeInlineImageProcessor.StreamStageResult.Unreadable, outcome)
            assertFalse(destDir.listFiles().orEmpty().isNotEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStream rotates EXIF 180 oversized photo upright and downscales in single transform`() {
        val tempDir = createTempDirectory("inline-exif-180").toFile()
        try {
            val destDir = File(tempDir, "staged")
            val source180 =
                writeJpegWithExifOrientation(
                    dir = tempDir,
                    name = "upside-down-180.jpg",
                    width = 2400,
                    height = 1200,
                    orientation = ExifInterface.ORIENTATION_ROTATE_180,
                )

            val staged =
                ComposeInlineImageProcessor.processAndStageStream(
                    openStream = { FileInputStream(source180) },
                    originalFilename = "upside-down-180.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                    declaredSizeBytes = source180.length(),
                )

            assertNotNull(staged)
            val decoded = BitmapFactory.decodeFile(staged!!.file.absolutePath)
            assertNotNull(decoded)
            try {
                assertEquals(1600, decoded.width)
                assertEquals(800, decoded.height)
                // After 180-degree rotation, original BR (YELLOW) is at TL and TL (RED) is at BR
                val tl = decoded.getPixel(40, 40)
                val br = decoded.getPixel(decoded.width - 40, decoded.height - 40)
                assertTrue("Expected top-left to be yellow-ish after 180 rotation", Color.red(tl) > 180 && Color.green(tl) > 180 && Color.blue(tl) < 80)
                assertTrue("Expected bottom-right to be red-ish after 180 rotation", Color.red(br) > 180 && Color.green(br) < 80 && Color.blue(br) < 80)
            } finally {
                decoded.recycle()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStream preserves small PNG, WebP, and JPEG pass-through and downscales oversized ones to JPEG`() {
        val tempDir = createTempDirectory("inline-formats").toFile()
        try {
            val destDir = File(tempDir, "staged")

            fun writeImage(
                name: String,
                width: Int,
                height: Int,
                format: Bitmap.CompressFormat,
            ): File {
                val file = File(tempDir, name)
                val bmp = createQuadrantBitmap(width = width, height = height)
                try {
                    file.outputStream().use { out ->
                        assertTrue(bmp.compress(format, 90, out))
                    }
                } finally {
                    bmp.recycle()
                }
                return file
            }

            @Suppress("DEPRECATION")
            val webpFormat =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    Bitmap.CompressFormat.WEBP
                }

            // Small images: pass-through preserving exact bytes, filename, and MIME type
            val smallCases =
                listOf(
                    Triple(writeImage("small.png", 120, 80, Bitmap.CompressFormat.PNG), "small.png", "image/png"),
                    Triple(writeImage("small.webp", 120, 80, webpFormat), "small.webp", "image/webp"),
                    Triple(writeImage("small.jpg", 120, 80, Bitmap.CompressFormat.JPEG), "small.jpg", "image/jpeg"),
                )
            for ((file, expectedName, expectedMime) in smallCases) {
                val originalBytes = file.readBytes()
                val staged =
                    ComposeInlineImageProcessor.processAndStageStream(
                        openStream = { FileInputStream(file) },
                        originalFilename = expectedName,
                        originalMimeType = expectedMime,
                        destDir = destDir,
                        declaredSizeBytes = file.length(),
                    )
                assertNotNull("Expected pass-through for $expectedName", staged)
                assertEquals(expectedName, staged!!.filename)
                assertEquals(expectedMime, staged.mimeType)
                assertArrayEquals(originalBytes, staged.file.readBytes())
            }

            // Oversized images (> 1600px): downscaled and encoded as JPEG with .jpg extension
            val largeCases =
                listOf(
                    Triple(writeImage("large.png", 2000, 1000, Bitmap.CompressFormat.PNG), "large.png", "image/png"),
                    Triple(writeImage("large.webp", 2000, 1000, webpFormat), "large.webp", "image/webp"),
                    Triple(writeImage("large.jpeg", 2000, 1000, Bitmap.CompressFormat.JPEG), "large.jpeg", "image/jpeg"),
                )
            for ((file, name, mime) in largeCases) {
                val staged =
                    ComposeInlineImageProcessor.processAndStageStream(
                        openStream = { FileInputStream(file) },
                        originalFilename = name,
                        originalMimeType = mime,
                        destDir = destDir,
                        declaredSizeBytes = file.length(),
                    )
                assertNotNull("Expected downscaled JPEG for $name", staged)
                assertEquals("large.jpg", staged!!.filename)
                assertEquals("image/jpeg", staged.mimeType)
                assertTrue(staged.sizeBytes <= ComposeInlineImageProcessor.MAX_INLINE_IMAGE_BYTES)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(staged.file.absolutePath, bounds)
                assertEquals(1600, bounds.outWidth)
                assertEquals(800, bounds.outHeight)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStream falls back to temp spool file for non-reopenable stream and deletes temp file`() {
        val tempDir = createTempDirectory("inline-oneshot").toFile()
        try {
            val destDir = File(tempDir, "staged")
            val source =
                writeJpegWithExifOrientation(
                    dir = tempDir,
                    name = "oneshot.jpg",
                    width = 2000,
                    height = 1000,
                    orientation = ExifInterface.ORIENTATION_ROTATE_90,
                )

            val openCount = AtomicInteger(0)
            val staged =
                ComposeInlineImageProcessor.processAndStageStream(
                    openStream = {
                        if (openCount.incrementAndGet() == 1) FileInputStream(source) else null
                    },
                    originalFilename = "oneshot.jpg",
                    originalMimeType = "image/jpeg",
                    destDir = destDir,
                    declaredSizeBytes = null,
                )

            assertNotNull("One-shot stream should succeed via spool fallback", staged)
            assertEquals(2, openCount.get())
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(staged!!.file.absolutePath, bounds)
            assertEquals(800, bounds.outWidth)
            assertEquals(1600, bounds.outHeight)

            // Verify only the final staged file exists and no temporary spool file leaked
            val remainingFiles = destDir.listFiles().orEmpty()
            assertEquals(1, remainingFiles.size)
            assertEquals(staged.file.name, remainingFiles.first().name)
            assertFalse(remainingFiles.any { it.name.endsWith(".tmp") })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `processAndStageStreamResult enforces MAX_INLINE_IMAGE_BYTES and deletes partial file on rejection`() {
        val tempDir = createTempDirectory("inline-byte-cap").toFile()
        try {
            val destDir = File(tempDir, "staged")
            // Non-image stream exceeding MAX_INLINE_IMAGE_BYTES (hits direct-copy cap path)
            val oversizedBytes = ByteArray(ComposeInlineImageProcessor.MAX_INLINE_IMAGE_BYTES.toInt() + 64 * 1024) { 0x42 }
            val sourceFile = File(tempDir, "huge.gif").apply { writeBytes(oversizedBytes) }

            val outcome =
                ComposeInlineImageProcessor.processAndStageStreamResult(
                    openStream = { FileInputStream(sourceFile) },
                    originalFilename = "huge.gif",
                    originalMimeType = "image/gif",
                    destDir = destDir,
                    declaredSizeBytes = sourceFile.length(),
                )

            assertEquals(ComposeInlineImageProcessor.StreamStageResult.Oversized, outcome)
            assertTrue(
                "Rejected oversized staged file must be deleted from disk",
                destDir.listFiles().orEmpty().isEmpty(),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
