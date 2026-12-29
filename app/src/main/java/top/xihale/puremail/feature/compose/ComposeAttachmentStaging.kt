package top.xihale.puremail.feature.compose

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Durable app-private staging storage for Compose attachments (`filesDir/compose_staging`).
 *
 * Unlike `cacheDir`, files under `filesDir` are not silently purged by Android under storage
 * pressure or by user-triggered cache clearing. Active Compose sessions register their staged
 * paths here so background maintenance (`CacheManager.enforceQuotas`) never evicts files
 * belonging to an active draft.
 */
object ComposeAttachmentStaging {
    const val DIR_COMPOSE_STAGING = "compose_staging"
    const val SUBDIR_PICKED = "compose_attachments"
    const val SUBDIR_SHARED = "shared_intents"
    const val SUBDIR_DRAFT_ATTACHMENTS = "draft-attachments"
    const val SUBDIR_FORWARD_ATTACHMENTS = "forward-attachments"
    const val SUBDIR_OUTBOX_EDIT_ATTACHMENTS = "outbox-edit-attachments"
    const val SUBDIR_INLINE_IMAGES = "inline-images"
    const val SUBDIR_RESIZED_IMAGES = "resized-images"

    private val activeSessionPaths = ConcurrentHashMap<String, Set<String>>()

    fun rootDir(context: Context): File = File(context.applicationContext.filesDir, DIR_COMPOSE_STAGING)

    fun pickedDir(context: Context): File = pickedDir(rootDir(context))

    fun pickedDir(stagingRoot: File): File = File(stagingRoot, SUBDIR_PICKED).apply { mkdirs() }

    fun sharedDir(context: Context): File = File(rootDir(context), SUBDIR_SHARED).apply { mkdirs() }

    fun outboxEditDir(context: Context): File = File(rootDir(context), SUBDIR_OUTBOX_EDIT_ATTACHMENTS).apply { mkdirs() }

    fun inlineImagesDir(stagingRoot: File): File = File(stagingRoot, SUBDIR_INLINE_IMAGES).apply { mkdirs() }

    fun resizedImagesDir(stagingRoot: File): File = File(stagingRoot, SUBDIR_RESIZED_IMAGES).apply { mkdirs() }

    fun updateActivePaths(
        sessionId: String,
        paths: Collection<String>,
    ) {
        val canonical = paths.mapNotNull(::canonicalPathOrNull).toSet()
        if (canonical.isEmpty()) {
            activeSessionPaths.remove(sessionId)
        } else {
            activeSessionPaths[sessionId] = canonical
        }
    }

    fun clearActivePaths(sessionId: String) {
        activeSessionPaths.remove(sessionId)
    }

    fun activePaths(): Set<String> = activeSessionPaths.values.flatten().toSet()

    fun isManagedPath(
        path: String,
        stagingRoot: File?,
    ): Boolean {
        val root = stagingRoot ?: return false
        val rootCanonical = canonicalPathOrNull(root.path) ?: return false
        return isManagedPath(path, rootCanonical)
    }

    private fun isManagedPath(
        path: String,
        rootCanonical: String,
    ): Boolean {
        val fileCanonical = canonicalPathOrNull(path) ?: return false
        val prefix = if (rootCanonical.endsWith(File.separator)) rootCanonical else "$rootCanonical${File.separator}"
        return fileCanonical.startsWith(prefix)
    }

    fun deleteManagedFiles(
        paths: Collection<String>,
        stagingRoot: File?,
    ): Long {
        val root = stagingRoot ?: return 0L
        val rootCanonical = canonicalPathOrNull(root.path) ?: return 0L
        var freedBytes = 0L
        for (path in paths) {
            if (!isManagedPath(path, rootCanonical)) continue
            runCatching {
                val file = File(path)
                if (file.exists() && file.isFile) {
                    val length = file.length().coerceAtLeast(0L)
                    if (file.delete()) {
                        freedBytes += length
                        pruneEmptyParentDirs(file.parentFile, rootCanonical)
                    }
                }
            }
        }
        return freedBytes
    }

    /**
     * Deletes orphaned files under [stagingRoot] whose `lastModified` timestamp is older than
     * [cutoffMillis], skipping any file whose canonical path is in [activePaths].
     */
    fun pruneOrphanedStagingFiles(
        stagingRoot: File,
        cutoffMillis: Long,
        activePaths: Set<String> = activePaths(),
    ): Long {
        if (!stagingRoot.exists() || !stagingRoot.isDirectory) return 0L
        val rootCanonical = canonicalPathOrNull(stagingRoot.path) ?: return 0L
        val canonicalActive = activePaths.mapNotNull(::canonicalPathOrNull).toSet()
        var freedBytes = 0L

        stagingRoot.walkBottomUp().forEach { entry ->
            val entryCanonical = canonicalPathOrNull(entry.path) ?: return@forEach
            if (entryCanonical == rootCanonical) return@forEach
            if (entry.isFile) {
                if (entryCanonical in canonicalActive) return@forEach
                if (entry.lastModified() < cutoffMillis) {
                    val size = entry.length().coerceAtLeast(0L)
                    if (entry.delete()) {
                        freedBytes += size
                    }
                }
            } else if (entry.isDirectory) {
                val children = entry.listFiles()
                if (children != null && children.isEmpty()) {
                    entry.delete()
                }
            }
        }
        return freedBytes
    }

    private fun pruneEmptyParentDirs(
        startDir: File?,
        rootCanonical: String,
    ) {
        var dir = startDir
        while (dir != null) {
            val dirCanonical = canonicalPathOrNull(dir.path) ?: break
            if (dirCanonical == rootCanonical) break
            val children = dir.listFiles()
            if (children == null || children.isNotEmpty()) break
            if (!dir.delete()) break
            dir = dir.parentFile
        }
    }

    private fun canonicalPathOrNull(path: String): String? = runCatching { File(path).canonicalPath }.getOrNull()
}
