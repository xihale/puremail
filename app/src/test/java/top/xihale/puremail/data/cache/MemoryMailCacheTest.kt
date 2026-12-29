package top.xihale.puremail.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.InstantStreamRule
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadScope
import java.io.File
import java.nio.file.Files

class MemoryMailCacheTest {
    @Test
    fun inboxPageCacheEvictsScopedMailboxesAndUnifiedWhenInboxChanges() {
        val cache = MemoryMailCache(maxThreadPages = 8)
        val unifiedKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY)
        val inboxKey = ThreadPageCacheKey(ThreadScope.Mailbox("mb-inbox"), ThreadFilter(), Category.PRIMARY)
        val sentKey = ThreadPageCacheKey(ThreadScope.Mailbox("mb-sent"), ThreadFilter(), null)

        val emptyPage = InboxListPage(items = emptyList(), nextCursor = null)
        cache.putInboxListPage(unifiedKey, emptyPage)
        cache.putInboxListPage(inboxKey, emptyPage)
        cache.putInboxListPage(sentKey, emptyPage)
        assertEquals(3, cache.stats().threadPageCount)

        // Changing Sent should leave Unified and Inbox cached.
        cache.invalidateThreadPages(
            changedMailboxIds = setOf("mb-sent"),
            unifiedMailboxIds = setOf("mb-inbox"),
        )
        assertNotNull(cache.getInboxListPage(unifiedKey))
        assertNotNull(cache.getInboxListPage(inboxKey))
        assertNull(cache.getInboxListPage(sentKey))
        assertEquals(2, cache.stats().threadPageCount)

        // Changing Inbox should invalidate both Inbox and Unified.
        cache.invalidateThreadPages(
            changedMailboxIds = setOf("mb-inbox"),
            unifiedMailboxIds = setOf("mb-inbox"),
        )
        assertNull(cache.getInboxListPage(unifiedKey))
        assertNull(cache.getInboxListPage(inboxKey))
        assertEquals(0, cache.stats().threadPageCount)

        // clearAll() clears inboxPages as well as bodies.
        cache.putInboxListPage(unifiedKey, emptyPage)
        assertEquals(1, cache.stats().threadPageCount)
        cache.clearAll()
        assertNull(cache.getInboxListPage(unifiedKey))
        assertEquals(0, cache.stats().threadPageCount)
    }

    @Test
    fun bodyCacheEnforcesByteBudgetInLruOrder() {
        val cache =
            MemoryMailCache(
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
            val oldFile =
                File(oldDir, "old.bin").apply {
                    writeBytes(ByteArray(2_000))
                    setLastModified(1_000L)
                }
            oldDir.setLastModified(1_000L)

            val newDir = File(tempRoot, "2-0").apply { mkdirs() }
            val newFile =
                File(newDir, "new.bin").apply {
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
        val unbundledConfig =
            BurstBundleConfig(
                unbundledBundleIds = listOf("burst:acc-1:1:list:ci.example.org"),
            )
        val reorderedConfig =
            BurstBundleConfig(
                unbundledBundleIds = listOf("burst:acc-1:1:list:b", "burst:acc-1:1:list:a"),
            )
        val sameOrderInsensitive =
            BurstBundleConfig(
                unbundledBundleIds = listOf("burst:acc-1:1:list:a", "burst:acc-1:1:list:b"),
            )
        assertEquals(reorderedConfig.cacheFingerprint(), sameOrderInsensitive.cacheFingerprint())

        val accAInstant =
            BurstBundleConfig(
                instantStreamRules = listOf(InstantStreamRule(accountId = "acc-a", streamKey = "list:ci")),
            )
        val accBInstant =
            BurstBundleConfig(
                instantStreamRules = listOf(InstantStreamRule(accountId = "acc-b", streamKey = "list:ci")),
            )
        val globalInstant =
            BurstBundleConfig(
                instantStreamRules = listOf(InstantStreamRule(accountId = null, streamKey = "list:ci")),
            )
        val reorderedInstantA =
            BurstBundleConfig(
                instantStreamRules =
                    listOf(
                        InstantStreamRule(accountId = "acc-b", streamKey = "list:ci"),
                        InstantStreamRule(accountId = "acc-a", streamKey = "list:ci"),
                    ),
            )
        val reorderedInstantB =
            BurstBundleConfig(
                instantStreamRules =
                    listOf(
                        InstantStreamRule(accountId = "acc-a", streamKey = "list:ci"),
                        InstantStreamRule(accountId = "acc-b", streamKey = "list:ci"),
                    ),
            )
        assertTrue(accAInstant.cacheFingerprint() != accBInstant.cacheFingerprint())
        assertTrue(accAInstant.cacheFingerprint() != globalInstant.cacheFingerprint())
        assertEquals(reorderedInstantA.cacheFingerprint(), reorderedInstantB.cacheFingerprint())

        val keyDefault =
            ThreadPageCacheKey(
                scope = ThreadScope.Unified,
                filter = ThreadFilter(),
                category = Category.UPDATES,
                burstConfigFingerprint = defaultConfig.cacheFingerprint(),
            )
        val keyUnbundled =
            ThreadPageCacheKey(
                scope = ThreadScope.Unified,
                filter = ThreadFilter(),
                category = Category.UPDATES,
                burstConfigFingerprint = unbundledConfig.cacheFingerprint(),
            )
        val inboxPage = InboxListPage(items = emptyList(), nextCursor = null, rawThreadCount = 0)
        val body = RenderedBody(text = "hello")

        cache.putInboxListPage(keyDefault, inboxPage)
        cache.putBody("email-1", body)

        assertNotNull(cache.getInboxListPage(keyDefault))
        assertNull(cache.getInboxListPage(keyUnbundled))

        cache.invalidateInboxPages()
        assertNull(cache.getInboxListPage(keyDefault))
        assertNotNull(cache.getBody("email-1"))
    }

    @Test
    fun inboxPageCacheEvictsUnifiedSmartScopesOnMailboxChanges() {
        val cache = MemoryMailCache(maxThreadPages = 16)
        val emptyPage = InboxListPage(items = emptyList(), nextCursor = null)
        val unifiedInboxKey = ThreadPageCacheKey(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY)
        val smartKeys =
            listOf(
                ThreadPageCacheKey(ThreadScope.UnifiedStarred, ThreadFilter(), null),
                ThreadPageCacheKey(ThreadScope.UnifiedSent, ThreadFilter(), null),
                ThreadPageCacheKey(ThreadScope.UnifiedDrafts, ThreadFilter(), null),
                ThreadPageCacheKey(ThreadScope.UnifiedAllMail, ThreadFilter(), null),
            )

        cache.putInboxListPage(unifiedInboxKey, emptyPage)
        smartKeys.forEach { cache.putInboxListPage(it, emptyPage) }

        // Changing a non-inbox mailbox evicts all four cross-account smart scopes while leaving Unified Inbox cached.
        cache.invalidateThreadPages(
            changedMailboxIds = setOf("mb-sent"),
            unifiedMailboxIds = setOf("mb-inbox"),
        )
        assertNotNull(cache.getInboxListPage(unifiedInboxKey))
        smartKeys.forEach { key ->
            assertNull("Expected $key to be evicted", cache.getInboxListPage(key))
        }
    }
}
