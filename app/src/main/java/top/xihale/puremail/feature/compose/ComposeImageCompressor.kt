@file:Suppress("ExifInterface")

package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * User-selectable size presets for regular photo attachments in Compose.
 */
enum class ComposeImageSizePreset(
    val maxDimensionPx: Int?,
    val jpegQuality: Int?,
) {
    ACTUAL(maxDimensionPx = null, jpegQuality = null),
    LARGE(maxDimensionPx = 2048, jpegQuality = 85),
    MEDIUM(maxDimensionPx = 1280, jpegQuality = 80),
    SMALL(maxDimensionPx = 800, jpegQuality = 75),
    ;

    companion object {
        val COMPRESSED_PRESETS: List<ComposeImageSizePreset> = listOf(LARGE, MEDIUM, SMALL)
    }
}

/**
 * Shared bitmap decoding, EXIF orientation normalization, downscaling, and JPEG compression
 * utilities reused by both regular photo attachment presets and inline CID image processing.
 */
internal object ComposeImageCompressor {
    private val COMPRESSIBLE_MIME_TYPES =
        setOf(
            "image/jpeg",
            "image/jpg",
            "image/png",
            "image/webp",
            "image/heic",
            "image/heif",
        )

    private val NON_COMPRESSIBLE_MIME_TYPES =
        setOf(
            "image/gif",
            "image/svg+xml",
        )

    private val COMPRESSIBLE_EXTENSIONS =
        setOf(
            "jpg",
            "jpeg",
            "png",
            "webp",
            "heic",
            "heif",
        )

    private val NON_COMPRESSIBLE_EXTENSIONS =
        setOf(
            "gif",
            "svg",
        )

    data class CompressedImageResult(
        val file: File,
        val filename: String,
        val mimeType: String,
        val sizeBytes: Long,
        val wasReencoded: Boolean,
    )

    data class MultiPresetCompressionResult(
        val results: Map<ComposeImageSizePreset, CompressedImageResult>,
        val orientedWidth: Int? = null,
        val orientedHeight: Int? = null,
    )

    @Volatile
    internal var onFullDecodeObserver: (() -> Unit)? = null

    @Volatile
    internal var onHeaderProbeObserver: (() -> Unit)? = null

    /**
     * Returns true for raster photo attachments (JPEG, PNG, WebP, HEIC/HEIF) that can safely be
     * downscaled and JPEG-recompressed. Excludes non-image files, animated GIFs, and SVGs.
     */
    fun isCompressibleImageAttachment(
        filename: String,
        mimeType: String,
    ): Boolean {
        val normalizedMime = mimeType.trim().lowercase(Locale.ROOT)
        val ext = filename.substringAfterLast('.', missingDelimiterValue = "").trim().lowercase(Locale.ROOT)
        if (normalizedMime in NON_COMPRESSIBLE_MIME_TYPES || ext in NON_COMPRESSIBLE_EXTENSIONS) {
            return false
        }
        if (normalizedMime in COMPRESSIBLE_MIME_TYPES) {
            return true
        }
        if (normalizedMime.isEmpty() || normalizedMime == "image/*" || normalizedMime == "application/octet-stream") {
            return ext in COMPRESSIBLE_EXTENSIONS
        }
        return false
    }

    /**
     * Produces an attachment file for [preset] from [sourceFile] without ever modifying
     * [sourceFile]. Preserves EXIF orientation upright, caps the long edge to
     * [ComposeImageSizePreset.maxDimensionPx], and guarantees the output never exceeds
     * [originalSizeBytes] (keeping original bytes if re-encoding would bloat the file).
     */
    fun compressImageAttachment(
        sourceFile: File,
        originalFilename: String,
        originalMimeType: String,
        originalSizeBytes: Long,
        preset: ComposeImageSizePreset,
        destDir: File,
        checkCancelled: () -> Unit = {},
    ): CompressedImageResult {
        val batch =
            compressImageAttachmentPresets(
                sourceFile = sourceFile,
                originalFilename = originalFilename,
                originalMimeType = originalMimeType,
                originalSizeBytes = originalSizeBytes,
                presets = listOf(preset),
                destDir = destDir,
                checkCancelled = checkCancelled,
            )
        return batch.results[preset]
            ?: CompressedImageResult(
                file = sourceFile,
                filename = originalFilename,
                mimeType = originalMimeType,
                sizeBytes = originalSizeBytes.takeIf { it > 0L } ?: sourceFile.length().coerceAtLeast(0L),
                wasReencoded = false,
            )
    }

    /**
     * Single-pass multi-preset compression for [sourceFile] without ever modifying [sourceFile].
     * Reads EXIF orientation once, probes image bounds once, decodes the bitmap once at the
     * sample size required for the largest requested compressed preset, orients the decoded bitmap
     * once, and progressively scales down from largest to smallest preset (recycling each
     * intermediate bitmap as soon as it is no longer needed).
     *
     * On cancellation or error, all temporary files created during this pass are deleted before
     * rethrowing.
     */
    fun compressImageAttachmentPresets(
        sourceFile: File,
        originalFilename: String,
        originalMimeType: String,
        originalSizeBytes: Long,
        presets: Collection<ComposeImageSizePreset>,
        destDir: File,
        checkCancelled: () -> Unit = {},
    ): MultiPresetCompressionResult {
        checkCancelled()
        val effectiveOriginalSize = originalSizeBytes.takeIf { it > 0L } ?: sourceFile.length().coerceAtLeast(0L)
        val originalResult =
            CompressedImageResult(
                file = sourceFile,
                filename = originalFilename,
                mimeType = originalMimeType,
                sizeBytes = effectiveOriginalSize,
                wasReencoded = false,
            )

        val results = LinkedHashMap<ComposeImageSizePreset, CompressedImageResult>()
        if (ComposeImageSizePreset.ACTUAL in presets) {
            results[ComposeImageSizePreset.ACTUAL] = originalResult
        }

        val sortedCompressedPresets =
            presets
                .asSequence()
                .filter { it.maxDimensionPx != null && it.jpegQuality != null }
                .distinct()
                .sortedByDescending { it.maxDimensionPx!! }
                .toList()

        if (sortedCompressedPresets.isEmpty()) {
            return MultiPresetCompressionResult(results = results)
        }

        fun fallbackRemaining(
            orientedWidth: Int? = null,
            orientedHeight: Int? = null,
        ): MultiPresetCompressionResult {
            for (preset in sortedCompressedPresets) {
                results.putIfAbsent(preset, originalResult)
            }
            return MultiPresetCompressionResult(
                results = results,
                orientedWidth = orientedWidth,
                orientedHeight = orientedHeight,
            )
        }

        if (!sourceFile.isFile || effectiveOriginalSize <= 0L) {
            return fallbackRemaining()
        }
        if (!isCompressibleImageAttachment(originalFilename, originalMimeType)) {
            return fallbackRemaining()
        }

        val reopenable: () -> InputStream? = {
            runCatching { FileInputStream(sourceFile) }.getOrNull()
        }
        val orientation = readExifOrientationFromFactory(reopenable) ?: return fallbackRemaining()
        checkCancelled()
        val bounds = probeImageBounds(reopenable) ?: return fallbackRemaining()
        checkCancelled()

        val origWidth = bounds.outWidth
        val origHeight = bounds.outHeight
        if (origWidth <= 0 || origHeight <= 0) {
            return fallbackRemaining()
        }

        val swapsAxes = orientationSwapsDimensions(orientation)
        val orientedOrigWidth = if (swapsAxes) origHeight else origWidth
        val orientedOrigHeight = if (swapsAxes) origWidth else origHeight

        val largestMaxDimensionPx = sortedCompressedPresets.first().maxDimensionPx!!
        val sampleSize =
            computeInSampleSize(
                orientedWidth = orientedOrigWidth,
                orientedHeight = orientedOrigHeight,
                maxDimensionPx = largestMaxDimensionPx,
            )
        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        val decodedStream = reopenable() ?: return fallbackRemaining(orientedOrigWidth, orientedOrigHeight)
        onFullDecodeObserver?.invoke()
        var bitmap =
            runCatching {
                decodedStream.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
            }.getOrNull() ?: return fallbackRemaining(orientedOrigWidth, orientedOrigHeight)

        destDir.mkdirs()
        val cleanName = sanitizeAttachmentFilename(originalFilename)
        val outputFilename = outputJpegFilename(cleanName)
        val createdFiles = ArrayList<File>(sortedCompressedPresets.size)
        var inProgressFile: File? = null
        var currentOrientation = orientation
        try {
            for (preset in sortedCompressedPresets) {
                checkCancelled()
                val maxDimensionPx = preset.maxDimensionPx!!
                val jpegQuality = preset.jpegQuality!!
                val combinedMatrix =
                    buildCombinedTransformMatrix(
                        srcWidth = bitmap.width,
                        srcHeight = bitmap.height,
                        orientation = currentOrientation,
                        maxDimensionPx = maxDimensionPx,
                    )
                if (combinedMatrix != null) {
                    val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, combinedMatrix, true)
                    if (transformed !== bitmap) {
                        bitmap.recycle()
                        bitmap = transformed
                    }
                }
                currentOrientation = ExifInterface.ORIENTATION_NORMAL
                checkCancelled()

                val candidateFile = File(destDir, "${preset.name.lowercase(Locale.ROOT)}-${UUID.randomUUID()}-$outputFilename")
                inProgressFile = candidateFile
                val writtenBytes = compressBitmapToFile(bitmap, candidateFile, jpegQuality)
                checkCancelled()
                if (writtenBytes == null || writtenBytes >= effectiveOriginalSize) {
                    runCatching { candidateFile.delete() }
                    inProgressFile = null
                    results[preset] = originalResult
                } else {
                    createdFiles += candidateFile
                    inProgressFile = null
                    results[preset] =
                        CompressedImageResult(
                            file = candidateFile,
                            filename = outputFilename,
                            mimeType = "image/jpeg",
                            sizeBytes = writtenBytes,
                            wasReencoded = true,
                        )
                }
            }
            return MultiPresetCompressionResult(
                results = results,
                orientedWidth = orientedOrigWidth,
                orientedHeight = orientedOrigHeight,
            )
        } catch (t: Throwable) {
            inProgressFile?.let { file -> runCatching { file.delete() } }
            createdFiles.forEach { file -> runCatching { file.delete() } }
            throw t
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    /**
     * Pure in-memory size estimate for displaying immediate preview totals in the image size
     * picker on the main thread without performing any file I/O or bitmap header decodes.
     * Uses cached image dimensions when available, otherwise falls back to preset area heuristics.
     */
    fun estimateCompressedSizeBytesInMemory(
        originalSizeBytes: Long,
        preset: ComposeImageSizePreset,
        cachedWidth: Int? = null,
        cachedHeight: Int? = null,
    ): Long {
        val effectiveOriginal = originalSizeBytes.coerceAtLeast(0L)
        val maxDimensionPx = preset.maxDimensionPx ?: return effectiveOriginal
        val quality = preset.jpegQuality ?: return effectiveOriginal
        if (effectiveOriginal <= 0L) return 0L

        val areaFactor =
            if (cachedWidth != null && cachedHeight != null && cachedWidth > 0 && cachedHeight > 0) {
                val longestEdge = max(cachedWidth, cachedHeight)
                val scale = if (longestEdge > maxDimensionPx) maxDimensionPx.toDouble() / longestEdge.toDouble() else 1.0
                scale * scale
            } else {
                when (preset) {
                    ComposeImageSizePreset.LARGE -> 0.65
                    ComposeImageSizePreset.MEDIUM -> 0.40
                    ComposeImageSizePreset.SMALL -> 0.20
                    ComposeImageSizePreset.ACTUAL -> 1.0
                }
            }
        val qualityFactor =
            when (quality) {
                in 85..100 -> 0.85
                in 78..84 -> 0.65
                else -> 0.45
            }
        val estimated = (effectiveOriginal.toDouble() * areaFactor * qualityFactor).roundToLong().coerceAtLeast(1L)
        return min(effectiveOriginal, estimated)
    }

    /**
     * Header-only size estimate that probes image bounds from disk. Do not invoke on the main thread;
     * use [estimateCompressedSizeBytesInMemory] for immediate main-thread previews.
     */
    fun estimateCompressedSizeBytes(
        sourceFile: File,
        originalSizeBytes: Long,
        preset: ComposeImageSizePreset,
    ): Long {
        val effectiveOriginal = originalSizeBytes.coerceAtLeast(0L)
        if (preset.maxDimensionPx == null || preset.jpegQuality == null) return effectiveOriginal
        if (effectiveOriginal <= 0L || !sourceFile.isFile) return effectiveOriginal

        val bounds =
            runCatching {
                FileInputStream(sourceFile).use(::probeImageBoundsFromStream)
            }.getOrNull() ?: return effectiveOriginal

        val origWidth = bounds.outWidth
        val origHeight = bounds.outHeight
        if (origWidth <= 0 || origHeight <= 0) {
            return effectiveOriginal
        }

        return estimateCompressedSizeBytesInMemory(
            originalSizeBytes = effectiveOriginal,
            preset = preset,
            cachedWidth = origWidth,
            cachedHeight = origHeight,
        )
    }

    internal fun computeInSampleSize(
        orientedWidth: Int,
        orientedHeight: Int,
        maxDimensionPx: Int,
    ): Int {
        var sampleSize = 1
        while (max(orientedWidth / sampleSize, orientedHeight / sampleSize) > maxDimensionPx * 2) {
            sampleSize *= 2
        }
        return sampleSize
    }

    internal fun isExifTransformNeeded(orientation: Int): Boolean =
        orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED

    internal fun orientationSwapsDimensions(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

    internal fun buildCombinedTransformMatrix(
        srcWidth: Int,
        srcHeight: Int,
        orientation: Int,
        maxDimensionPx: Int,
    ): Matrix? {
        val swapsAxes = orientationSwapsDimensions(orientation)
        val orientedWidth = if (swapsAxes) srcHeight else srcWidth
        val orientedHeight = if (swapsAxes) srcWidth else srcHeight
        val longestEdge = max(orientedWidth, orientedHeight)
        val exifMatrix = buildExifTransformMatrix(orientation)
        if (longestEdge <= maxDimensionPx || orientedWidth <= 0 || orientedHeight <= 0) {
            return exifMatrix
        }
        val ratio = maxDimensionPx.toFloat() / longestEdge.toFloat()
        val targetW = (orientedWidth * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (orientedHeight * ratio).roundToInt().coerceAtLeast(1)
        val scaleX = targetW.toFloat() / orientedWidth.toFloat()
        val scaleY = targetH.toFloat() / orientedHeight.toFloat()
        return (exifMatrix ?: Matrix()).apply {
            postScale(scaleX, scaleY)
        }
    }

    internal fun buildExifTransformMatrix(orientation: Int): Matrix? =
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                Matrix().apply { setScale(-1f, 1f) }
            }

            ExifInterface.ORIENTATION_ROTATE_180 -> {
                Matrix().apply { setRotate(180f) }
            }

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                Matrix().apply { setScale(1f, -1f) }
            }

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                Matrix().apply {
                    setRotate(90f)
                    postScale(-1f, 1f)
                }
            }

            ExifInterface.ORIENTATION_ROTATE_90 -> {
                Matrix().apply { setRotate(90f) }
            }

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                Matrix().apply {
                    setRotate(270f)
                    postScale(-1f, 1f)
                }
            }

            ExifInterface.ORIENTATION_ROTATE_270 -> {
                Matrix().apply { setRotate(270f) }
            }

            else -> {
                null
            }
        }

    internal fun applyExifOrientation(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap {
        val matrix = buildExifTransformMatrix(orientation) ?: return bitmap
        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) {
            bitmap.recycle()
        }
        return transformed
    }

    internal fun readExifOrientation(inputStream: InputStream): Int =
        runCatching {
            ExifInterface(inputStream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    internal fun readExifOrientationFromFactory(openStream: () -> InputStream?): Int? {
        val stream = openStream() ?: return null
        return stream.use(::readExifOrientation)
    }

    internal fun probeImageBounds(openStream: () -> InputStream?): BitmapFactory.Options? {
        val stream = openStream() ?: return null
        return stream.use(::probeImageBoundsFromStream)
    }

    internal fun probeImageBoundsFromStream(inputStream: InputStream): BitmapFactory.Options {
        onHeaderProbeObserver?.invoke()
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
        runCatching {
            BitmapFactory.decodeStream(inputStream, null, bounds)
        }
        return bounds
    }

    internal fun compressBitmapToFile(
        bitmap: Bitmap,
        destFile: File,
        quality: Int,
    ): Long? {
        val compressed =
            FileOutputStream(destFile).use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            }
        if (!compressed) return null
        val length = destFile.length()
        return length.takeIf { it > 0L }
    }

    internal fun normalizeImageMimeType(
        rawMime: String,
        filename: String,
    ): String {
        val trimmed = rawMime.trim().lowercase(Locale.ROOT)
        if (trimmed.startsWith("image/") && trimmed != "image/*") {
            return trimmed
        }
        val lower = filename.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".svg") -> "image/svg+xml"
            else -> "image/jpeg"
        }
    }

    internal fun replaceExtensionWithJpg(filename: String): String {
        val dot = filename.lastIndexOf('.')
        val stem = if (dot > 0) filename.substring(0, dot) else filename
        return "$stem.jpg"
    }

    private fun outputJpegFilename(filename: String): String {
        val lower = filename.lowercase(Locale.ROOT)
        return if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            filename
        } else {
            replaceExtensionWithJpg(filename)
        }
    }
}
