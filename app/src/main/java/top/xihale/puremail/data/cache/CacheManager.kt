package top.xihale.puremail.data.cache

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.xihale.puremail.data.AccountAvatarRepository
import top.xihale.puremail.data.BodyPrefetchPolicy
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.compose.ComposeAttachmentStaging
import top.xihale.puremail.feature.thread.clearHtmlWebViewPool
import top.xihale.puremail.util.runSuspendCatching
import java.io.File

data class CacheStorageBreakdown(
    val bodyCacheBytes: Long = 0L,
    val bodyCount: Long = 0L,
    val emailCount: Long = 0L,
    val databaseBytes: Long = 0L,
    val attachmentCacheBytes: Long = 0L,
    val attachmentFileCount: Int = 0,
    val imageAndAvatarCacheBytes: Long = 0L,
    val webViewAndTempBytes: Long = 0L,
    val memoryStats: MemoryCacheStats = MemoryCacheStats(),
) {
    val totalClearableBytes: Long
        get() = bodyCacheBytes + attachmentCacheBytes + imageAndAvatarCacheBytes + webViewAndTempBytes
}

/**
 * Unified cache coordinator spanning:
 * - L1 in-memory LRU cache ([MemoryMailCache])
 * - L2 SQLite body cache (via Rust `mail-store`)
 * - L2 attachment disk cache (`cacheDir/attachments`) with LRU quota eviction
 * - Image (Coil) & avatar disk caches (`cacheDir/image_cache`, `cacheDir/avatars`)
 * - WebView & transient export/intent caches (`cacheDir/eml`, `cacheDir/shared_intents`, WebView)
 */
class CacheManager(
    private val context: Context,
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val accountAvatarRepository: AccountAvatarRepository?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext

    val attachmentsCacheDir: File
        get() = File(appContext.cacheDir, DIR_ATTACHMENTS)

    val imageCacheDir: File
        get() = File(appContext.cacheDir, DIR_IMAGE_CACHE)

    val avatarsCacheDir: File
        get() = File(appContext.cacheDir, DIR_AVATARS)

    val emlCacheDir: File
        get() = File(appContext.cacheDir, DIR_EML)

    val sharedIntentsCacheDir: File
        get() = File(appContext.cacheDir, DIR_SHARED_INTENTS)

    val composeStagingDir: File
        get() = ComposeAttachmentStaging.rootDir(appContext)

    suspend fun computeStorageBreakdown(): CacheStorageBreakdown =
        withContext(ioDispatcher) {
            val coreStats = runCatching { mailRepository.bodyCacheStats() }.getOrNull()
            val (attBytes, attFiles) = directorySizeAndCount(attachmentsCacheDir)
            val imageBytes =
                directorySizeAndCount(imageCacheDir).first +
                    directorySizeAndCount(avatarsCacheDir).first
            val tempBytes =
                directorySizeAndCount(emlCacheDir).first +
                    directorySizeAndCount(sharedIntentsCacheDir).first +
                    webViewCacheDirs().sumOf { directorySizeAndCount(it).first }

            CacheStorageBreakdown(
                bodyCacheBytes = coreStats?.bodyBytes ?: 0L,
                bodyCount = coreStats?.bodyCount ?: 0L,
                emailCount = coreStats?.emailCount ?: 0L,
                databaseBytes = coreStats?.databaseBytes ?: 0L,
                attachmentCacheBytes = attBytes,
                attachmentFileCount = attFiles,
                imageAndAvatarCacheBytes = imageBytes,
                webViewAndTempBytes = tempBytes,
                memoryStats = mailRepository.memoryCache.stats(),
            )
        }

    suspend fun clearAttachmentCache(): Long =
        withContext(ioDispatcher) {
            deleteDirectoryContents(attachmentsCacheDir)
        }

    suspend fun clearBodyCache(compactDb: Boolean = true): Long =
        withContext(ioDispatcher) {
            mailRepository.memoryCache.clearBodies()
            val clearedCount = runCatching { mailRepository.clearAllBodies() }.getOrDefault(0L)
            if (compactDb) {
                runCatching { mailRepository.compactDatabase() }
            }
            clearedCount
        }

    suspend fun clearImageAndAvatarCache(): Long =
        withContext(ioDispatcher) {
            runCatching {
                val loader = SingletonImageLoader.get(appContext)
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
            }
            val imageBytes = deleteDirectoryContents(imageCacheDir)
            val avatarBytes =
                accountAvatarRepository?.clearAllCache()
                    ?: deleteDirectoryContents(avatarsCacheDir)
            imageBytes + avatarBytes
        }

    suspend fun clearWebViewAndTempCache(): Long =
        withContext(ioDispatcher) {
            var freed = 0L
            freed += deleteDirectoryContents(emlCacheDir)
            freed += deleteDirectoryContents(sharedIntentsCacheDir)
            runCatching {
                withContext(Dispatchers.Main) {
                    clearHtmlWebViewPool()
                }
            }
            webViewCacheDirs().forEach { dir ->
                freed += deleteDirectoryContents(dir)
            }
            freed
        }

    suspend fun clearAllCaches(compactDb: Boolean = true): CacheStorageBreakdown {
        mailRepository.memoryCache.clearAll()
        clearAttachmentCache()
        clearBodyCache(compactDb = compactDb)
        clearImageAndAvatarCache()
        clearWebViewAndTempCache()
        return computeStorageBreakdown()
    }

    suspend fun compactDatabase(): Long =
        withContext(ioDispatcher) {
            runCatching { mailRepository.compactDatabase() }.getOrDefault(0L)
        }

    /**
     * Touches an attachment cache file and its parent directory (`{emailId}-{index}`)
     * so LRU eviction preserves recently opened attachments.
     */
    suspend fun touchAttachmentFile(path: String) {
        withContext(ioDispatcher) {
            runCatching {
                val file = File(path)
                val now = System.currentTimeMillis()
                if (file.exists()) {
                    file.setLastModified(now)
                    file.parentFile?.let { parent ->
                        if (parent.parentFile?.canonicalPath == attachmentsCacheDir.canonicalPath) {
                            parent.setLastModified(now)
                        }
                    }
                }
            }
        }
    }

    /**
     * Enforces user-configured disk cache quotas:
     * 1. LRU-evicts `cacheDir/attachments` above `attachmentCacheLimitMb`
     * 2. Evicts SQLite `email_body` entries above `bodyCacheLimitMb` / `bodyCacheRetentionDays`
     * 3. Removes stale (>24h) transient exports in `eml/` and `shared_intents/`
     */
    suspend fun enforceQuotas() =
        withContext(ioDispatcher) {
            val current = settingsRepository.settings.value

            val attachmentLimitBytes =
                if (current.attachmentCacheLimitMb > 0) {
                    current.attachmentCacheLimitMb.toLong() * BYTES_PER_MIB
                } else {
                    Long.MAX_VALUE
                }
            trimAttachmentCache(attachmentsCacheDir, attachmentLimitBytes)

            val bodyLimitBytes =
                current.bodyCacheLimitMb
                    .takeIf { it > 0 }
                    ?.let { it.toLong() * BYTES_PER_MIB }
            val bodyRetentionDays = current.bodyCacheRetentionDays.takeIf { it > 0 }
            if (bodyLimitBytes != null || bodyRetentionDays != null) {
                val evicted =
                    runCatching {
                        mailRepository.evictBodies(
                            maxBytes = bodyLimitBytes,
                            maxAgeDays = bodyRetentionDays,
                            preserveFlaggedAndUnread = true,
                        )
                    }.getOrDefault(0L)
                if (evicted > 0L) {
                    mailRepository.memoryCache.clearBodies()
                }
            }

            val staleCutoff = System.currentTimeMillis() - TRANSIENT_MAX_AGE_MS
            pruneStaleFiles(emlCacheDir, staleCutoff)
            pruneStaleFiles(sharedIntentsCacheDir, staleCutoff)
            pruneOrphanedComposeStaging()
        }

    /**
     * Prunes orphaned files in `filesDir/compose_staging` older than [maxAgeMs] while
     * preserving any files currently referenced by active Compose sessions or queued local drafts.
     */
    suspend fun pruneOrphanedComposeStaging(maxAgeMs: Long = ORPHANED_COMPOSE_STAGING_MAX_AGE_MS): Long =
        withContext(ioDispatcher) {
            val cutoff = System.currentTimeMillis() - maxAgeMs
            val protectedPaths =
                ComposeAttachmentStaging.activePaths() +
                    runSuspendCatching { mailRepository.localFallbackAttachmentPaths() }.getOrDefault(emptySet())
            ComposeAttachmentStaging.pruneOrphanedStagingFiles(
                stagingRoot = composeStagingDir,
                cutoffMillis = cutoff,
                activePaths = protectedPaths,
            )
        }

    /**
     * Returns whether background email body prefetching is currently permitted
     * by the user's [BodyPrefetchPolicy] and active network state.
     */
    fun canPrefetchBodies(): Boolean {
        val policy = settingsRepository.settings.value.bodyPrefetchPolicy
        return when (policy) {
            BodyPrefetchPolicy.OFF -> false
            BodyPrefetchPolicy.ALWAYS -> isNetworkAvailable(requireUnmetered = false)
            BodyPrefetchPolicy.WIFI_ONLY -> isNetworkAvailable(requireUnmetered = true)
        }
    }

    private fun isNetworkAvailable(requireUnmetered: Boolean): Boolean {
        val cm =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return !requireUnmetered || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun webViewCacheDirs(): List<File> =
        listOf(
            File(appContext.cacheDir, "WebView"),
            File(appContext.cacheDir, "org.chromium.android_webview"),
            File(appContext.dataDir, "app_webview/Default/Cache"),
            File(appContext.dataDir, "app_webview/Default/Code Cache"),
        )

    companion object {
        const val DIR_ATTACHMENTS = "attachments"
        const val DIR_IMAGE_CACHE = "image_cache"
        const val DIR_AVATARS = "avatars"
        const val DIR_EML = "eml"
        const val DIR_SHARED_INTENTS = "shared_intents"
        const val COIL_DISK_CACHE_MAX_BYTES = 50L * 1024L * 1024L // 50 MiB
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val TRANSIENT_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val ORPHANED_COMPOSE_STAGING_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

        internal fun trimAttachmentCache(
            dir: File,
            maxBytes: Long,
        ): Long {
            if (!dir.exists() || !dir.isDirectory || maxBytes == Long.MAX_VALUE) return 0L
            val children = dir.listFiles()?.toList().orEmpty()
            if (children.isEmpty()) return 0L

            data class Entry(
                val file: File,
                val size: Long,
                val lastModified: Long,
            )

            val entries =
                children
                    .map { child ->
                        val (size, _) = directorySizeAndCount(child)
                        val latestMtime = latestModified(child)
                        Entry(child, size, latestMtime)
                    }.sortedBy { it.lastModified } // Oldest first (LRU)

            var totalBytes = entries.sumOf { it.size }
            var freed = 0L
            for (entry in entries) {
                if (totalBytes <= maxBytes) break
                if (entry.file.deleteRecursively()) {
                    totalBytes -= entry.size
                    freed += entry.size
                }
            }
            return freed
        }

        internal fun directorySizeAndCount(root: File): Pair<Long, Int> {
            if (!root.exists()) return 0L to 0
            if (root.isFile) return root.length() to 1
            var totalBytes = 0L
            var count = 0
            root.walkTopDown().forEach { file ->
                if (file.isFile) {
                    totalBytes += file.length()
                    count += 1
                }
            }
            return totalBytes to count
        }

        private fun latestModified(root: File): Long {
            if (!root.exists()) return 0L
            if (root.isFile) return root.lastModified()
            var latest = root.lastModified()
            root.walkTopDown().forEach { file ->
                val m = file.lastModified()
                if (m > latest) latest = m
            }
            return latest
        }

        private fun deleteDirectoryContents(dir: File): Long {
            if (!dir.exists() || !dir.isDirectory) return 0L
            var freed = 0L
            dir.listFiles()?.forEach { child ->
                val (size, _) = directorySizeAndCount(child)
                if (child.deleteRecursively()) {
                    freed += size
                }
            }
            return freed
        }

        private fun pruneStaleFiles(
            dir: File,
            cutoffMillis: Long,
        ) {
            if (!dir.exists() || !dir.isDirectory) return
            dir.listFiles()?.forEach { child ->
                if (latestModified(child) < cutoffMillis) {
                    child.deleteRecursively()
                }
            }
        }
    }
}
