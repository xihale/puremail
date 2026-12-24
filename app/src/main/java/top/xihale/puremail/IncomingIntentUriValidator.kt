package top.xihale.puremail

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import top.xihale.puremail.feature.compose.MAX_COMPOSE_ATTACHMENT_BYTES
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class IncomingUriTooLargeException : IOException("Incoming URI stream exceeded maximum allowed size")

/**
 * Validates incoming external intent URIs and opened file descriptors before PureMail
 * queries metadata or copies stream contents into local temp files.
 */
internal object IncomingIntentUriValidator {
    private const val COPY_BUFFER_BYTES = 16 * 1024

    fun isAllowedUri(
        context: Context,
        uri: Uri,
    ): Boolean =
        isAllowedUriParts(
            scheme = uri.scheme,
            authority = uri.authority,
            packageName = context.packageName,
            resolveProviderPackage = { authority -> resolveProviderPackageName(context, authority) },
        )

    fun isAllowedUriParts(
        scheme: String?,
        authority: String?,
        packageName: String,
        resolveProviderPackage: (String) -> String? = { null },
    ): Boolean {
        if (!scheme.equals("content", ignoreCase = true)) {
            return false
        }
        val normalizedAuthority = normalizeAuthority(authority) ?: return false
        val normalizedPackage = packageName.trim().lowercase()
        if (normalizedPackage.isBlank()) {
            return false
        }
        if (normalizedAuthority == "$normalizedPackage.fileprovider" ||
            normalizedAuthority == normalizedPackage ||
            normalizedAuthority.startsWith("$normalizedPackage.")
        ) {
            return false
        }
        val providerPackage = runCatching { resolveProviderPackage(normalizedAuthority) }.getOrNull()
        if (providerPackage != null && providerPackage.trim().equals(normalizedPackage, ignoreCase = true)) {
            return false
        }
        return true
    }

    fun isAllowedFileDescriptor(
        context: Context,
        pfd: ParcelFileDescriptor,
    ): Boolean {
        val fileUid = runCatching { Os.fstat(pfd.fileDescriptor).st_uid }.getOrNull() ?: return false
        val processUid = Os.getuid()
        val procFdPath = "/proc/self/fd/${pfd.fd}"
        val resolvedPaths =
            buildList {
                runCatching { File(procFdPath).canonicalPath }.getOrNull()?.let(::add)
                runCatching { Os.readlink(procFdPath) }.getOrNull()?.let { target ->
                    add(target)
                    if (target.startsWith("/")) {
                        runCatching { File(target).canonicalPath }.getOrNull()?.let(::add)
                    }
                }
            }
        return isAllowedDescriptorMetadata(
            resolvedPaths = resolvedPaths,
            fileUid = fileUid,
            processUid = processUid,
            privateDirs = collectPrivateDirectories(context),
        )
    }

    fun isAllowedDescriptorMetadata(
        resolvedPath: String?,
        fileUid: Int,
        processUid: Int,
        privateDirs: List<String>,
    ): Boolean =
        isAllowedDescriptorMetadata(
            resolvedPaths = listOfNotNull(resolvedPath),
            fileUid = fileUid,
            processUid = processUid,
            privateDirs = privateDirs,
        )

    fun isAllowedDescriptorMetadata(
        resolvedPaths: List<String>,
        fileUid: Int,
        processUid: Int,
        privateDirs: List<String>,
    ): Boolean {
        if (fileUid == processUid) {
            return false
        }
        val normalizedPrivateDirs = privateDirs.mapNotNull(::normalizeDirectoryPath)
        if (normalizedPrivateDirs.isEmpty()) {
            return true
        }
        for (rawPath in resolvedPaths) {
            if (isPathWithinAnyDirectory(rawPath, normalizedPrivateDirs)) {
                return false
            }
        }
        return true
    }

    fun copyValidatedUriToTempFile(
        context: Context,
        uri: Uri,
        target: File,
        maxBytes: Long = MAX_COMPOSE_ATTACHMENT_BYTES,
    ): Boolean {
        if (!isAllowedUri(context, uri)) {
            target.delete()
            return false
        }
        return try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: return false
            afd.use { descriptor ->
                val declaredLength = descriptor.declaredLength
                if (declaredLength != AssetFileDescriptor.UNKNOWN_LENGTH && declaredLength > maxBytes) {
                    return false
                }
                val pfd = descriptor.parcelFileDescriptor ?: return false
                if (!isAllowedFileDescriptor(context, pfd)) {
                    return false
                }
                descriptor.createInputStream().use { input ->
                    target.outputStream().use { output ->
                        copyStreamWithLimit(
                            input = input,
                            output = output,
                            maxBytes = maxBytes,
                            declaredLength = declaredLength,
                        )
                    }
                }
                true
            }
        } catch (_: Exception) {
            target.delete()
            false
        }
    }

    @Throws(IOException::class)
    fun copyStreamWithLimit(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long = MAX_COMPOSE_ATTACHMENT_BYTES,
        declaredLength: Long = AssetFileDescriptor.UNKNOWN_LENGTH,
    ): Long {
        if (declaredLength >= 0L && declaredLength > maxBytes) {
            throw IncomingUriTooLargeException()
        }
        var totalBytes = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            totalBytes += read
            if (totalBytes > maxBytes) {
                throw IncomingUriTooLargeException()
            }
            output.write(buffer, 0, read)
        }
        return totalBytes
    }

    private fun normalizeAuthority(authority: String?): String? {
        val trimmed = authority?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // Strip optional Android multi-user prefix such as "0@authority".
        val withoutUser = trimmed.substringAfterLast('@')
        return withoutUser.trim().lowercase().takeIf { it.isNotBlank() }
    }

    private fun resolveProviderPackageName(
        context: Context,
        authority: String,
    ): String? =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager
                    .resolveContentProvider(
                        authority,
                        PackageManager.ComponentInfoFlags.of(0L),
                    )?.packageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveContentProvider(authority, 0)?.packageName
            }
        }.getOrNull()

    private fun collectPrivateDirectories(context: Context): List<String> =
        buildList {
            context.applicationInfo?.dataDir?.let(::add)
            context.applicationInfo?.deviceProtectedDataDir?.let(::add)
            context.filesDir
                ?.parentFile
                ?.path
                ?.let(::add)
            context.cacheDir?.path?.let(::add)
            context.noBackupFilesDir?.path?.let(::add)
        }.distinct()

    private fun normalizeDirectoryPath(rawDir: String): String? {
        val trimmed = rawDir.trim().takeIf { it.isNotBlank() } ?: return null
        val canonical = runCatching { File(trimmed).canonicalPath }.getOrDefault(trimmed)
        return canonical.trimEnd('/').takeIf { it.isNotBlank() }
    }

    private fun isPathWithinAnyDirectory(
        rawPath: String,
        normalizedDirs: List<String>,
    ): Boolean {
        val trimmed = rawPath.trim()
        if (!trimmed.startsWith("/")) {
            return false
        }
        val candidates =
            buildSet {
                add(trimmed.trimEnd('/'))
                runCatching { File(trimmed).canonicalPath.trimEnd('/') }.getOrNull()?.let(::add)
            }
        return candidates.any { candidate ->
            normalizedDirs.any { dir ->
                candidate == dir || candidate.startsWith("$dir/")
            }
        }
    }
}

internal fun shouldDeferExternalIntentUriProcessing(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    isLocked: Boolean,
): Boolean = !settingsLoaded || (appLockEnabled && isLocked)
