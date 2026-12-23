package top.xihale.puremail.data.cache

import top.xihale.puremail.core.Category
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope

data class ThreadPageCacheKey(
    val scope: ThreadScope,
    val filter: ThreadFilter,
    val category: Category?,
)

data class MemoryCacheStats(
    val threadPageCount: Int = 0,
    val bodyCount: Int = 0,
    val estimatedBodyBytes: Long = 0L,
)

/**
 * Thread-safe L1 in-memory LRU cache for first-page thread lists and rendered email bodies.
 *
 * Designed for instant folder/category switching (stale-while-revalidate) and zero-latency
 * re-entry into recently opened conversations, with scoped invalidation on mailbox mutations.
 */
class MemoryMailCache(
    private val maxThreadPages: Int = DEFAULT_MAX_THREAD_PAGES,
    private val maxBodies: Int = DEFAULT_MAX_BODIES,
    private val maxBodyBytes: Long = DEFAULT_MAX_BODY_BYTES,
) {
    private val lock = Any()

    private val threadPages = object : LinkedHashMap<ThreadPageCacheKey, ThreadPage>(
        maxThreadPages + 1,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ThreadPageCacheKey, ThreadPage>?): Boolean =
            size > maxThreadPages
    }

    private val inboxPages = object : LinkedHashMap<ThreadPageCacheKey, InboxListPage>(
        maxThreadPages + 1,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ThreadPageCacheKey, InboxListPage>?): Boolean =
            size > maxThreadPages
    }

    private data class BodyEntry(
        val body: RenderedBody,
        val estimatedBytes: Long,
    )

    private val bodies = LinkedHashMap<String, BodyEntry>(32, 0.75f, true)
    private var currentBodyBytes: Long = 0L

    fun getThreadPage(key: ThreadPageCacheKey): ThreadPage? = synchronized(lock) {
        threadPages[key]
    }

    fun putThreadPage(key: ThreadPageCacheKey, page: ThreadPage) = synchronized(lock) {
        threadPages[key] = page
    }

    fun getInboxListPage(key: ThreadPageCacheKey): InboxListPage? = synchronized(lock) {
        inboxPages[key]
    }

    fun putInboxListPage(key: ThreadPageCacheKey, page: InboxListPage) = synchronized(lock) {
        inboxPages[key] = page
    }

    fun findThreadCategory(mailboxId: String, threadId: String): Category? = synchronized(lock) {
        threadPages.values.forEach { page ->
            page.threads.firstOrNull { it.mailboxId == mailboxId && it.threadId == threadId }
                ?.category
                ?.let { return@synchronized it }
        }
        inboxPages.values.forEach { page ->
            page.items.forEach { item ->
                item.memberThreads.firstOrNull { it.mailboxId == mailboxId && it.threadId == threadId }
                    ?.category
                    ?.let { return@synchronized it }
            }
        }
        null
    }

    /**
     * Invalidates cached thread pages affected by [changedMailboxIds].
     * An empty [changedMailboxIds] set invalidates every cached page.
     */
    fun invalidateThreadPages(
        changedMailboxIds: Set<String>,
        unifiedMailboxIds: Set<String> = emptySet(),
    ) = synchronized(lock) {
        if (changedMailboxIds.isEmpty()) {
            threadPages.clear()
            inboxPages.clear()
            return@synchronized
        }
        val affectsUnified = unifiedMailboxIds.isEmpty() ||
            changedMailboxIds.any { it in unifiedMailboxIds }
        val iterator = threadPages.entries.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next().key
            val shouldEvict = when (val scope = key.scope) {
                is ThreadScope.Unified -> affectsUnified
                is ThreadScope.Mailbox -> scope.mailboxId in changedMailboxIds
                is ThreadScope.Snoozed -> true
            }
            if (shouldEvict) {
                iterator.remove()
            }
        }
        val inboxIterator = inboxPages.entries.iterator()
        while (inboxIterator.hasNext()) {
            val key = inboxIterator.next().key
            val shouldEvict = when (val scope = key.scope) {
                is ThreadScope.Unified -> affectsUnified
                is ThreadScope.Mailbox -> scope.mailboxId in changedMailboxIds
                is ThreadScope.Snoozed -> true
            }
            if (shouldEvict) {
                inboxIterator.remove()
            }
        }
    }

    fun getBody(emailId: String): RenderedBody? = synchronized(lock) {
        bodies[emailId]?.body
    }

    fun putBody(emailId: String, body: RenderedBody) = synchronized(lock) {
        val bytes = estimateBodyBytes(body)
        // Skip caching single pathological bodies larger than half the total L1 budget
        if (bytes > maxBodyBytes / 2L && maxBodyBytes > 0L) {
            bodies.remove(emailId)?.let { removed ->
                currentBodyBytes = (currentBodyBytes - removed.estimatedBytes).coerceAtLeast(0L)
            }
            return@synchronized
        }
        bodies.remove(emailId)?.let { existing ->
            currentBodyBytes = (currentBodyBytes - existing.estimatedBytes).coerceAtLeast(0L)
        }
        bodies[emailId] = BodyEntry(body = body, estimatedBytes = bytes)
        currentBodyBytes += bytes
        trimBodiesLocked()
    }

    fun clearBodies() = synchronized(lock) {
        bodies.clear()
        currentBodyBytes = 0L
    }

    fun clearAll() = synchronized(lock) {
        threadPages.clear()
        inboxPages.clear()
        bodies.clear()
        currentBodyBytes = 0L
    }

    fun stats(): MemoryCacheStats = synchronized(lock) {
        MemoryCacheStats(
            threadPageCount = threadPages.size,
            bodyCount = bodies.size,
            estimatedBodyBytes = currentBodyBytes,
        )
    }

    private fun trimBodiesLocked() {
        val iterator = bodies.entries.iterator()
        while (iterator.hasNext() && (bodies.size > maxBodies || currentBodyBytes > maxBodyBytes)) {
            val eldest = iterator.next().value
            iterator.remove()
            currentBodyBytes = (currentBodyBytes - eldest.estimatedBytes).coerceAtLeast(0L)
        }
    }

    companion object {
        const val DEFAULT_MAX_THREAD_PAGES = 24
        const val DEFAULT_MAX_BODIES = 60
        const val DEFAULT_MAX_BODY_BYTES = 12L * 1024L * 1024L // 12 MiB

        internal fun estimateBodyBytes(body: RenderedBody): Long {
            val htmlBytes = (body.html?.length ?: 0).toLong() * 2L
            val textBytes = body.text.length.toLong() * 2L
            val calendarBytes = (body.calendar?.length ?: 0).toLong() * 2L
            val attachmentMetaBytes = body.attachments.size.toLong() * 128L
            return (htmlBytes + textBytes + calendarBytes + attachmentMetaBytes + 256L)
                .coerceAtLeast(256L)
        }
    }
}
