package top.xihale.puremail.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import top.xihale.puremail.R
import java.io.File

internal val UNSAFE_FILENAME_CHARS_REGEX = Regex("[\\\\/:*?\"<>|]")

internal fun sanitizeDownloadFilename(
    filename: String,
    fallbackName: String = "attachment",
): String {
    val raw =
        filename
            .trim()
            .ifBlank { fallbackName.trim().ifBlank { "attachment" } }
    val sanitized = raw.replace(UNSAFE_FILENAME_CHARS_REGEX, "_")
    return if (sanitized == "." || sanitized == "..") "attachment" else sanitized
}

internal fun resolveUniqueTargetFile(
    directory: File,
    safeName: String,
): File {
    var target = File(directory, safeName)
    if (target.exists()) {
        val dot = safeName.lastIndexOf('.')
        val base = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var n = 1
        while (target.exists()) {
            target = File(directory, "$base ($n)$ext")
            n++
        }
    }
    return target
}

internal fun copyAttachmentToDirectory(
    source: File,
    directory: File,
    filename: String,
    missingSourceMessage: String = "Attachment file not found",
): File {
    require(source.exists()) { missingSourceMessage }
    directory.mkdirs()
    val safeName = sanitizeDownloadFilename(filename = filename, fallbackName = source.name)
    val target = resolveUniqueTargetFile(directory, safeName)
    source.copyTo(target, overwrite = false)
    return target
}

fun saveToDownloads(
    context: Context,
    sourcePath: String,
    filename: String,
    mimeType: String,
): Result<Pair<String, Uri>> =
    runCatching {
        val source = File(sourcePath)
        val missingMessage = context.getString(R.string.attach_error_file_not_found)
        require(source.exists()) { missingMessage }
        val safeName = sanitizeDownloadFilename(filename = filename, fallbackName = source.name)
        val resolvedMime = mimeType.ifBlank { "application/octet-stream" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error(context.getString(R.string.attach_error_create_download))
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input -> input.copyTo(out) }
                } ?: error(context.getString(R.string.attach_error_open_download_stream))
                val done =
                    ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                resolver.update(uri, done, null, null)
                safeName to uri
            } catch (err: Throwable) {
                resolver.delete(uri, null, null)
                throw err
            }
        } else {
            val dir =
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "attachments")
            val target =
                copyAttachmentToDirectory(
                    source = source,
                    directory = dir,
                    filename = safeName,
                    missingSourceMessage = missingMessage,
                )
            val uri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    target,
                )
            target.name to uri
        }
    }
