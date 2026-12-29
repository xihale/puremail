package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.core.graphics.scale
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Downscales oversized inline photos and normalizes EXIF orientation during import so each
 * inline image renders upright and stays safely below both `mail-mime`'s 2 MiB inline display
 * limit (`INLINE_IMAGE_LIMIT`) and total outgoing attachment ceilings (`MAX_ATTACHMENTS_BYTES`).
 */
internal object ComposeInlineImageProcessor {
    const val MAX_INLINE_IMAGE_DIMENSION_PX = 1600
    const val MAX_INLINE_IMAGE_BYTES = 1_500_000L
    private const val MAX_ONE_SHOT_SPOOL_BYTES = 50L * 1024L * 1024L
    private const val SPOOL_RESULT_OVERSIZED = -1L
    private const val STREAM_COPY_BUFFER_BYTES = 16 * 1024
    private val ADAPTIVE_JPEG_QUALITIES = intArrayOf(85, 70, 55)

    data class ProcessedInlineImage(
        val file: File,
        val filename: String,
        val mimeType: String,
        val sizeBytes: Long,
        val contentId: String,
    )

    sealed interface StreamStageResult {
        data class Success(
            val image: ProcessedInlineImage,
        ) : StreamStageResult

        data object Unreadable : StreamStageResult

        data object Oversized : StreamStageResult
    }

    fun generateContentId(): String = "inline-${UUID.randomUUID()}@puremail.local"

    /**
     * Streams an inline photo from [openStream] without reading raw source bytes into heap,
     * normalizes EXIF orientation, downscales/recompresses when needed, and writes the staged
     * result into [destDir].
     */
    fun processAndStageStream(
        openStream: () -> InputStream?,
        originalFilename: String,
        originalMimeType: String,
        destDir: File,
        declaredSizeBytes: Long? = null,
        contentId: String = generateContentId(),
        onDestFileCreated: ((File) -> Unit)? = null,
        checkCancelled: () -> Unit = {},
    ): ProcessedInlineImage? =
        when (
            val result =
                processAndStageStreamResult(
                    openStream = openStream,
                    originalFilename = originalFilename,
                    originalMimeType = originalMimeType,
                    destDir = destDir,
                    declaredSizeBytes = declaredSizeBytes,
                    contentId = contentId,
                    onDestFileCreated = onDestFileCreated,
                    checkCancelled = checkCancelled,
                )
        ) {
            is StreamStageResult.Success -> result.image

            StreamStageResult.Unreadable,
            StreamStageResult.Oversized,
            -> null
        }

    /**
     * Streaming inline photo processor returning a typed [StreamStageResult] so callers can
     * distinguish unreadable sources from oversized images.
     */
    fun processAndStageStreamResult(
        openStream: () -> InputStream?,
        originalFilename: String,
        originalMimeType: String,
        destDir: File,
        declaredSizeBytes: Long? = null,
        contentId: String = generateContentId(),
        onDestFileCreated: ((File) -> Unit)? = null,
        checkCancelled: () -> Unit = {},
    ): StreamStageResult {
        checkCancelled()
        destDir.mkdirs()

        val cleanName = sanitizeAttachmentFilename(originalFilename)
        val normalizedMime = normalizeImageMimeType(originalMimeType, cleanName)

        val firstStream = openStream() ?: return StreamStageResult.Unreadable
        val secondStream =
            try {
                openStream()
            } catch (t: Throwable) {
                runCatching { firstStream.close() }
                throw t
            }

        if (secondStream == null) {
            // One-shot content provider: spool firstStream once to a temp file in destDir,
            // process via reopenable FileInputStream passes, and always delete the temp file.
            val spoolFile = File(destDir, "spool-${UUID.randomUUID()}.tmp")
            return try {
                val spooledBytes =
                    spoolStreamToTempFile(
                        source = firstStream,
                        spoolFile = spoolFile,
                        maxBytes = MAX_ONE_SHOT_SPOOL_BYTES,
                        checkCancelled = checkCancelled,
                    )
                when {
                    spooledBytes == SPOOL_RESULT_OVERSIZED -> {
                        StreamStageResult.Oversized
                    }

                    spooledBytes <= 0L -> {
                        StreamStageResult.Unreadable
                    }

                    else -> {
                        val reopenable: () -> InputStream? = {
                            runCatching { FileInputStream(spoolFile) }.getOrNull()
                        }
                        val orientation =
                            readExifOrientationFromFactory(reopenable)
                                ?: return StreamStageResult.Unreadable
                        checkCancelled()
                        val bounds =
                            probeImageBounds(reopenable)
                                ?: return StreamStageResult.Unreadable
                        checkCancelled()
                        stageFromProbedStream(
                            openStream = reopenable,
                            orientation = orientation,
                            bounds = bounds,
                            cleanName = cleanName,
                            normalizedMime = normalizedMime,
                            destDir = destDir,
                            declaredSizeBytes = declaredSizeBytes ?: spooledBytes,
                            contentId = contentId,
                            onDestFileCreated = onDestFileCreated,
                            checkCancelled = checkCancelled,
                        )
                    }
                }
            } finally {
                runCatching { spoolFile.delete() }
            }
        }

        // Reopenable stream: use firstStream for EXIF orientation and secondStream for bounds probe.
        val orientation =
            try {
                firstStream.use(::readExifOrientation)
            } catch (t: Throwable) {
                runCatching { secondStream.close() }
                throw t
            }
        checkCancelled()

        val bounds =
            try {
                secondStream.use(::probeImageBoundsFromStream)
            } catch (t: Throwable) {
                throw t
            }
        checkCancelled()

        return stageFromProbedStream(
            openStream = openStream,
            orientation = orientation,
            bounds = bounds,
            cleanName = cleanName,
            normalizedMime = normalizedMime,
            destDir = destDir,
            declaredSizeBytes = declaredSizeBytes,
            contentId = contentId,
            onDestFileCreated = onDestFileCreated,
            checkCancelled = checkCancelled,
        )
    }

    private fun stageFromProbedStream(
        openStream: () -> InputStream?,
        orientation: Int,
        bounds: BitmapFactory.Options,
        cleanName: String,
        normalizedMime: String,
        destDir: File,
        declaredSizeBytes: Long?,
        contentId: String,
        onDestFileCreated: ((File) -> Unit)?,
        checkCancelled: () -> Unit,
    ): StreamStageResult {
        val origWidth = bounds.outWidth
        val origHeight = bounds.outHeight
        val needsOrientationTransform = isExifTransformNeeded(orientation)

        // If BitmapFactory cannot decode bounds (e.g. animated GIF or JVM test fixture),
        // stream-copy directly up to MAX_INLINE_IMAGE_BYTES.
        if (origWidth <= 0 || origHeight <= 0) {
            return copyStreamDirectlyIfWithinLimit(
                openStream = openStream,
                filename = cleanName,
                mimeType = normalizedMime,
                destDir = destDir,
                contentId = contentId,
                onDestFileCreated = onDestFileCreated,
                checkCancelled = checkCancelled,
            )
        }

        val swapsAxes = orientationSwapsDimensions(orientation)
        val orientedOrigWidth = if (swapsAxes) origHeight else origWidth
        val orientedOrigHeight = if (swapsAxes) origWidth else origHeight
        val needsDimensionScale = max(orientedOrigWidth, orientedOrigHeight) > MAX_INLINE_IMAGE_DIMENSION_PX
        val declaredExceedsLimit = declaredSizeBytes != null && declaredSizeBytes > MAX_INLINE_IMAGE_BYTES

        // Fast path: upright image within dimension and byte limits -> direct fixed-buffer stream copy.
        if (!needsOrientationTransform && !needsDimensionScale && !declaredExceedsLimit) {
            val directResult =
                copyStreamDirectlyIfWithinLimit(
                    openStream = openStream,
                    filename = cleanName,
                    mimeType = normalizedMime,
                    destDir = destDir,
                    contentId = contentId,
                    onDestFileCreated = onDestFileCreated,
                    checkCancelled = checkCancelled,
                )
            when (directResult) {
                is StreamStageResult.Success -> {
                    return directResult
                }

                StreamStageResult.Unreadable -> {
                    return StreamStageResult.Unreadable
                }

                StreamStageResult.Oversized -> {
                    // Declared size was unknown or underestimated; fall through to recompression.
                }
            }
        }

        // Pass 3: Subsampled decode, combined EXIF + scale Matrix transform, and direct file JPEG compression.
        var sampleSize = 1
        while (max(orientedOrigWidth / sampleSize, orientedOrigHeight / sampleSize) > MAX_INLINE_IMAGE_DIMENSION_PX * 2) {
            sampleSize *= 2
        }
        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        val decodedStream = openStream() ?: return StreamStageResult.Unreadable
        var bitmap =
            runCatching {
                decodedStream.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
            }.getOrNull()

        if (bitmap == null) {
            return if (!needsOrientationTransform) {
                copyStreamDirectlyIfWithinLimit(
                    openStream = openStream,
                    filename = cleanName,
                    mimeType = normalizedMime,
                    destDir = destDir,
                    contentId = contentId,
                    onDestFileCreated = onDestFileCreated,
                    checkCancelled = checkCancelled,
                )
            } else {
                StreamStageResult.Oversized
            }
        }

        val jpegFilename = replaceExtensionWithJpg(cleanName)
        var destFile: File? = null
        try {
            checkCancelled()
            val combinedMatrix =
                buildCombinedTransformMatrix(
                    srcWidth = bitmap.width,
                    srcHeight = bitmap.height,
                    orientation = orientation,
                    maxDimensionPx = MAX_INLINE_IMAGE_DIMENSION_PX,
                )
            if (combinedMatrix != null) {
                val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, combinedMatrix, true)
                if (transformed !== bitmap) {
                    bitmap.recycle()
                    bitmap = transformed
                }
            }
            checkCancelled()

            val targetFile = File(destDir, "${UUID.randomUUID()}-$jpegFilename")
            destFile = targetFile
            onDestFileCreated?.invoke(targetFile)

            for (quality in ADAPTIVE_JPEG_QUALITIES) {
                checkCancelled()
                val writtenBytes = compressBitmapToFile(bitmap, targetFile, quality)
                if (writtenBytes != null && writtenBytes <= MAX_INLINE_IMAGE_BYTES) {
                    return StreamStageResult.Success(
                        ProcessedInlineImage(
                            file = targetFile,
                            filename = jpegFilename,
                            mimeType = "image/jpeg",
                            sizeBytes = writtenBytes,
                            contentId = contentId,
                        ),
                    )
                }
            }

            // Final fallback: halve dimensions and compress directly to file at quality 60.
            checkCancelled()
            val halfW = (bitmap.width / 2).coerceAtLeast(1)
            val halfH = (bitmap.height / 2).coerceAtLeast(1)
            val smaller = bitmap.scale(halfW, halfH)
            if (smaller !== bitmap) {
                bitmap.recycle()
                bitmap = smaller
            }
            checkCancelled()
            val finalBytes = compressBitmapToFile(bitmap, targetFile, 60)
            return if (finalBytes != null && finalBytes <= MAX_INLINE_IMAGE_BYTES) {
                StreamStageResult.Success(
                    ProcessedInlineImage(
                        file = targetFile,
                        filename = jpegFilename,
                        mimeType = "image/jpeg",
                        sizeBytes = finalBytes,
                        contentId = contentId,
                    ),
                )
            } else {
                runCatching { targetFile.delete() }
                StreamStageResult.Oversized
            }
        } catch (t: Throwable) {
            destFile?.let { file -> runCatching { file.delete() } }
            throw t
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    /**
     * Processes raw image bytes (applying EXIF orientation and downscaling/recompressing if
     * oversized or larger than [MAX_INLINE_IMAGE_DIMENSION_PX]) and writes the result into [destDir].
     */
    fun processAndStageBytes(
        rawBytes: ByteArray,
        originalFilename: String,
        originalMimeType: String,
        destDir: File,
        contentId: String = generateContentId(),
    ): ProcessedInlineImage? {
        if (rawBytes.isEmpty()) return null
        return processAndStageStream(
            openStream = { ByteArrayInputStream(rawBytes) },
            originalFilename = originalFilename,
            originalMimeType = originalMimeType,
            destDir = destDir,
            declaredSizeBytes = rawBytes.size.toLong(),
            contentId = contentId,
        )
    }

    /**
     * Decodes a `data:image/<subtype>;base64,<payload>` URI (produced by `mail-mime` when
     * rendering saved drafts with inline images) into a staged file for block editing.
     */
    fun stageDataUriImage(
        dataUri: String,
        suggestedFilename: String?,
        destDir: File,
        contentId: String = generateContentId(),
    ): ProcessedInlineImage? {
        val trimmed = dataUri.trim()
        if (!trimmed.startsWith("data:", ignoreCase = true)) return null
        val commaIndex = trimmed.indexOf(',')
        if (commaIndex <= 5) return null
        val meta = trimmed.substring(5, commaIndex)
        if (!meta.contains(";base64", ignoreCase = true)) return null
        val mimeType = meta.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (!mimeType.startsWith("image/")) return null

        val payload = trimmed.substring(commaIndex + 1)
        val decoded =
            runCatching {
                Base64.getMimeDecoder().decode(payload)
            }.getOrNull() ?: return null
        if (decoded.isEmpty()) return null

        val ext =
            when (mimeType) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                else -> "jpg"
            }
        val filename =
            suggestedFilename
                ?.takeIf { it.isNotBlank() }
                ?.let(::sanitizeAttachmentFilename)
                ?: "inline-image.$ext"

        return processAndStageBytes(
            rawBytes = decoded,
            originalFilename = filename,
            originalMimeType = mimeType,
            destDir = destDir,
            contentId = contentId,
        )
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
        maxDimensionPx: Int = MAX_INLINE_IMAGE_DIMENSION_PX,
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

    private fun readExifOrientationFromFactory(openStream: () -> InputStream?): Int? {
        val stream = openStream() ?: return null
        return stream.use(::readExifOrientation)
    }

    private fun probeImageBounds(openStream: () -> InputStream?): BitmapFactory.Options? {
        val stream = openStream() ?: return null
        return stream.use(::probeImageBoundsFromStream)
    }

    private fun probeImageBoundsFromStream(inputStream: InputStream): BitmapFactory.Options {
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
        runCatching {
            BitmapFactory.decodeStream(inputStream, null, bounds)
        }
        return bounds
    }

    private fun spoolStreamToTempFile(
        source: InputStream,
        spoolFile: File,
        maxBytes: Long,
        checkCancelled: () -> Unit,
    ): Long {
        var totalBytes = 0L
        source.use { input ->
            FileOutputStream(spoolFile).use { output ->
                val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
                while (true) {
                    checkCancelled()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > maxBytes) {
                        return SPOOL_RESULT_OVERSIZED
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
        return totalBytes
    }

    private fun copyStreamDirectlyIfWithinLimit(
        openStream: () -> InputStream?,
        filename: String,
        mimeType: String,
        destDir: File,
        contentId: String,
        onDestFileCreated: ((File) -> Unit)?,
        checkCancelled: () -> Unit,
    ): StreamStageResult {
        val stream = openStream() ?: return StreamStageResult.Unreadable
        val uniqueName = "${UUID.randomUUID()}-$filename"
        val destFile = File(destDir, uniqueName)
        onDestFileCreated?.invoke(destFile)
        var totalBytes = 0L
        var exceededLimit = false
        try {
            stream.use { input ->
                destFile.outputStream().use { output ->
                    val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        totalBytes += read
                        if (totalBytes > MAX_INLINE_IMAGE_BYTES) {
                            exceededLimit = true
                            break
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
        if (exceededLimit) {
            runCatching { destFile.delete() }
            return StreamStageResult.Oversized
        }
        if (totalBytes <= 0L) {
            runCatching { destFile.delete() }
            return StreamStageResult.Unreadable
        }
        return StreamStageResult.Success(
            ProcessedInlineImage(
                file = destFile,
                filename = filename,
                mimeType = mimeType,
                sizeBytes = totalBytes,
                contentId = contentId,
            ),
        )
    }

    private fun compressBitmapToFile(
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

    private fun normalizeImageMimeType(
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
            else -> "image/jpeg"
        }
    }

    private fun replaceExtensionWithJpg(filename: String): String {
        val dot = filename.lastIndexOf('.')
        val stem = if (dot > 0) filename.substring(0, dot) else filename
        return "$stem.jpg"
    }
}
