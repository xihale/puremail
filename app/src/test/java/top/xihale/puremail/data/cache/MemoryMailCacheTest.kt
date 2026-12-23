package top.xihale.puremail.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import java.io.File
import java.nio.file.Files

class MemoryMailCacheTest {

    @Test
    fun threadPageCacheEvictsScopedMailboxesAndUnifiedWhenInboxChanges() {
        val cache = MemoryMailCache(maxThreadPages = 8)
        val unifiedKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY)
        val inboxKey = ThreadPageCacheKey(ThreadScope.Mailbox("mb-inbox"), ThreadFilter(), Category.PRIMARY)
        val sentKey = ThreadPageCacheKey(ThreadScope.Mailbox("mb-sent"), ThreadFilter(), null)

        val emptyPage = ThreadPage(threads = emptyList(), nextCursor = null)
        cache.putThreadPage(unifiedKey, emptyPage)
        cache.putThreadPage(inboxKey, emptyPage)
        cache.putThreadPage(sentKey, emptyPage)

        // Changing Sent should leave Unified and Inbox cached.
        cache.invalidateThreadPages(
            changedMailboxIds = setOf("mb-sent"),
            unifiedMailboxIds = setOf("mb-inbox"),
        )
        assertNotNull(cache.getThreadPage(unifiedKey))
        assertNotNull(cache.getThreadPage(inboxKey))
        assertNull(cache.getThreadPage(sentKey))

        // Changing Inbox should invalidate both Inbox and Unified.
        cache.invalidateThreadPages(
            changedMailboxIds = setOf("mb-inbox"),
            unifiedMailboxIds = setOf("mb-inbox"),
        )
        assertNull(cache.getThreadPage(unifiedKey))
        assertNull(cache.getThreadPage(inboxKey))
    }

    @Test
    fun bodyCacheEnforcesByteBudgetInLruOrder() {
        val cache = MemoryMailCache(
            maxBodies = 10,
            maxBodyBytes = 4_000L,
        )
        val body1 = RenderedBody(text = "a".repeat(600)) // ~1456 bytes
        val body2 = RenderedBody(text = "b".repeat(600)) // ~1456 bytes
        val body3 = RenderedBody(text = "c".repeat(600)) // ~1456 bytes

        cache.putBody("1", body1)
        cache.putBody("2", body2)
        // Touch body 1 so body 2 becomes the least-recently-used entry.
        assertNotNull(cache.getBody("1"))
        cache.putBody("3", body3)

        assertNotNull(cache.getBody("1"))
        assertNull(cache.getBody("2"))
        assertNotNull(cache.getBody("3"))
        assertTrue(cache.stats().estimatedBodyBytes <= 4_000L)
    }

    @Test
    fun trimAttachmentCacheEvictsOldestSubdirsFirst() {
        val tempRoot = Files.createTempDirectory("puremail-attach-cache-test").toFile()
        try {
            val oldDir = File(tempRoot, "1-0").apply { mkdirs() }
            val oldFile = File(oldDir, "old.bin").apply {
                writeBytes(ByteArray(2_000))
                setLastModified(1_000L)
            }
            oldDir.setLastModified(1_000L)

            val newDir = File(tempRoot, "2-0").apply { mkdirs() }
            val newFile = File(newDir, "new.bin").apply {
                writeBytes(ByteArray(2_000))
                setLastModified(9_000L)
            }
            newDir.setLastModified(9_000L)

            val freed = CacheManager.trimAttachmentCache(tempRoot, maxBytes = 2_500L)
            assertEquals(2_000L, freed)
            assertTrue(!oldFile.exists())
            assertTrue(newFile.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun inboxPageCacheKeysOnBurstConfigFingerprintAndInvalidatesIndependently() {
        val cache = MemoryMailCache(maxThreadPages = 8)
        val defaultConfig = BurstBundleConfig()
        val unbundledConfig = BurstBundleConfig(
            unbundledBundleIds = listOf("burst:acc-1:1:list:ci.example.org"),
        )
        val reorderedConfig = BurstBundleConfig(
            unbundledBundleIds = listOf("burst:acc-1:1:list:b", "burst:acc-1:1:list:a"),
        )
        val sameOrderInsensitive = BurstBundleConfig(
            unbundledBundleIds = listOf("burst:acc-1:1:list:a", "burst:acc-1:1:list:b"),
        )
        assertEquals(reorderedConfig.cacheFingerprint(), sameOrderInsensitive.cacheFingerprint())

        val keyDefault = ThreadPageCacheKey(
            scope = ThreadScope.Unified,
            filter = ThreadFilter(),
            category = Category.UPDATES,
            burstConfigFingerprint = defaultConfig.cacheFingerprint(),
        )
        val keyUnbundled = ThreadPageCacheKey(
            scope = ThreadScope.Unified,
            filter = ThreadFilter(),
            category = Category.UPDATES,
            burstConfigFingerprint = unbundledConfig.cacheFingerprint(),
        )
        val threadKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), Category.UPDATES)
        val inboxPage = InboxListPage(items = emptyList(), nextCursor = null, rawThreadCount = 0)
        val threadPage = ThreadPage(threads = emptyList(), nextCursor = null)

        cache.putInboxListPage(keyDefault, inboxPage)
        cache.putThreadPage(threadKey, threadPage)

        assertNotNull(cache.getInboxListPage(keyDefault))
        assertNull(cache.getInboxListPage(keyUnbundled))

        cache.invalidateInboxPages()
        assertNull(cache.getInboxListPage(keyDefault))
        assertNotNull(cache.getThreadPage(threadKey))
    }
}
