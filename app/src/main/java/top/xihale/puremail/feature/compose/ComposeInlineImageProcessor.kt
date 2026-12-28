package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Downscales oversized inline photos during import so each inline image stays safely below
 * both `mail-mime`'s 2 MiB inline display limit (`INLINE_IMAGE_LIMIT`) and total outgoing
 * attachment ceilings (`MAX_ATTACHMENTS_BYTES`).
 */
internal object ComposeInlineImageProcessor {
    const val MAX_INLINE_IMAGE_DIMENSION_PX = 1600
    const val MAX_INLINE_IMAGE_BYTES = 1_500_000L

    data class ProcessedInlineImage(
        val file: File,
        val filename: String,
        val mimeType: String,
        val sizeBytes: Long,
        val contentId: String,
    )

    fun generateContentId(): String = "inline-${UUID.randomUUID()}@puremail.local"

    /**
     * Processes raw image bytes (downscaling/recompressing if oversized or larger than
     * [MAX_INLINE_IMAGE_DIMENSION_PX]) and writes the result into [destDir].
     */
    fun processAndStageBytes(
        rawBytes: ByteArray,
        originalFilename: String,
        originalMimeType: String,
        destDir: File,
        contentId: String = generateContentId(),
    ): ProcessedInlineImage? {
        if (rawBytes.isEmpty()) return null
        destDir.mkdirs()

        val cleanName = sanitizeAttachmentFilename(originalFilename)
        val normalizedMime = normalizeImageMimeType(originalMimeType, cleanName)
        val prepared =
            downscaleIfNeeded(
                rawBytes = rawBytes,
                filename = cleanName,
                mimeType = normalizedMime,
            ) ?: return null

        if (prepared.bytes.size.toLong() > MAX_INLINE_IMAGE_BYTES) {
            return null
        }

        val uniqueName = "${UUID.randomUUID()}-${prepared.filename}"
        val destFile = File(destDir, uniqueName)
        destFile.writeBytes(prepared.bytes)
        return ProcessedInlineImage(
            file = destFile,
            filename = prepared.filename,
            mimeType = prepared.mimeType,
            sizeBytes = prepared.bytes.size.toLong(),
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

    private data class EncodedImage(
        val bytes: ByteArray,
        val filename: String,
        val mimeType: String,
    )

    private fun downscaleIfNeeded(
        rawBytes: ByteArray,
        filename: String,
        mimeType: String,
    ): EncodedImage? {
        // Probe image dimensions without allocating pixel memory.
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
        runCatching {
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        }
        val origWidth = bounds.outWidth
        val origHeight = bounds.outHeight

        // If BitmapFactory cannot decode (e.g. JVM unit tests without full native image codecs
        // or animated GIF), keep original bytes as long as they fit within the ceiling.
        if (origWidth <= 0 || origHeight <= 0) {
            return if (rawBytes.size.toLong() <= MAX_INLINE_IMAGE_BYTES) {
                EncodedImage(rawBytes, filename, mimeType)
            } else {
                null
            }
        }

        val needsDimensionScale = max(origWidth, origHeight) > MAX_INLINE_IMAGE_DIMENSION_PX
        val needsByteReduction = rawBytes.size.toLong() > MAX_INLINE_IMAGE_BYTES
        if (!needsDimensionScale && !needsByteReduction) {
            return EncodedImage(rawBytes, filename, mimeType)
        }

        var sampleSize = 1
        while (max(origWidth / sampleSize, origHeight / sampleSize) > MAX_INLINE_IMAGE_DIMENSION_PX * 2) {
            sampleSize *= 2
        }
        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        var bitmap =
            runCatching {
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            }.getOrNull()
                ?: return if (rawBytes.size.toLong() <= MAX_INLINE_IMAGE_BYTES) {
                    EncodedImage(rawBytes, filename, mimeType)
                } else {
                    null
                }

        try {
            val longestEdge = max(bitmap.width, bitmap.height)
            if (longestEdge > MAX_INLINE_IMAGE_DIMENSION_PX) {
                val ratio = MAX_INLINE_IMAGE_DIMENSION_PX.toFloat() / longestEdge.toFloat()
                val targetW = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
                val targetH = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
                val scaled = bitmap.scale(targetW, targetH)
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }

            val jpegFilename = replaceExtensionWithJpg(filename)
            val qualities = intArrayOf(85, 75, 65, 55)
            for (quality in qualities) {
                val compressed = compressBitmap(bitmap, Bitmap.CompressFormat.JPEG, quality)
                if (compressed.size.toLong() <= MAX_INLINE_IMAGE_BYTES) {
                    return EncodedImage(compressed, jpegFilename, "image/jpeg")
                }
            }

            // Final fallback: halve dimensions and compress at quality 60.
            val halfW = (bitmap.width / 2).coerceAtLeast(1)
            val halfH = (bitmap.height / 2).coerceAtLeast(1)
            val smaller = bitmap.scale(halfW, halfH)
            if (smaller !== bitmap) {
                bitmap.recycle()
                bitmap = smaller
            }
            val finalBytes = compressBitmap(bitmap, Bitmap.CompressFormat.JPEG, 60)
            return if (finalBytes.size.toLong() <= MAX_INLINE_IMAGE_BYTES) {
                EncodedImage(finalBytes, jpegFilename, "image/jpeg")
            } else {
                null
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun compressBitmap(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int,
    ): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(format, quality, stream)
        return stream.toByteArray()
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
