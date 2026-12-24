package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.AutoAdvanceBehavior

class ThreadNavQueueTest {
    private val itemA = ThreadQueueItem(threadId = "t-1", mailboxId = "mb-1")
    private val itemB = ThreadQueueItem(threadId = "t-2", mailboxId = "mb-1")
    private val itemC = ThreadQueueItem(threadId = "t-3", mailboxId = "mb-1")

    private fun threadSummary(
        threadId: String,
        mailboxId: String = "mb-1",
    ): ThreadSummary =
        ThreadSummary(
            key = "$mailboxId:$threadId",
            threadId = threadId,
            mailboxId = mailboxId,
            accountId = "acc-1",
            latest =
                EmailSummary(
                    id = "e-$threadId",
                    accountId = "acc-1",
                    threadId = threadId,
                    subject = "Subject $threadId",
                    receivedAt = 1_000.0,
                ),
            messageCount = 1,
            unreadCount = 0,
            isFlagged = false,
            hasAttachment = false,
            lastReceivedAt = 1_000.0,
            category = Category.PRIMARY,
        )

    @Test
    fun fromItems_deduplicatesPreservingOrderAndResolvesSelectedIndex() {
        val queue =
            ThreadNavQueue.fromItems(
                items = listOf(itemA, itemB, itemA, itemC, itemB),
                selectedThreadId = "t-3",
                selectedMailboxId = "mb-1",
            )
        assertEquals(listOf(itemA, itemB, itemC), queue.items)
        assertEquals(2, queue.initialIndex)
    }

    @Test
    fun fromItems_fallsBackToSingleItemQueueWhenSelectedMissingOrListEmpty() {
        val fromEmpty = ThreadNavQueue.fromItems(emptyList(), "t-9", "mb-2")
        assertEquals(ThreadNavQueue.single("t-9", "mb-2"), fromEmpty)

        val missing = ThreadNavQueue.fromItems(listOf(itemA, itemB), "t-9", "mb-2")
        assertEquals(ThreadNavQueue.single("t-9", "mb-2"), missing)
    }

    @Test
    fun resolveAutoAdvance_backToListAlwaysNavigatesBack() {
        val result =
            resolveAutoAdvance(
                items = listOf(itemA, itemB, itemC),
                removedIndex = 1,
                behavior = AutoAdvanceBehavior.BACK_TO_LIST,
            )
        assertEquals(AutoAdvanceResolution.NavigateBack, result)
    }

    @Test
    fun resolveAutoAdvance_olderAdvancesThroughQueueAndNavigatesBackAtEnd() {
        // Middle item B removed -> advances to older item C (index 1 in remaining, animate to 2 first)
        val fromMiddle =
            resolveAutoAdvance(
                items = listOf(itemA, itemB, itemC),
                removedIndex = 1,
                behavior = AutoAdvanceBehavior.OLDER,
            )
        assertEquals(
            AutoAdvanceResolution.Advance(
                remainingItems = listOf(itemA, itemC),
                targetIndex = 1,
                animateToIndexBeforeRemoval = 2,
            ),
            fromMiddle,
        )

        // Oldest item C removed -> no older thread remains -> NavigateBack
        val fromEnd =
            resolveAutoAdvance(
                items = listOf(itemA, itemB, itemC),
                removedIndex = 2,
                behavior = AutoAdvanceBehavior.OLDER,
            )
        assertEquals(AutoAdvanceResolution.NavigateBack, fromEnd)

        // Single-item queue -> NavigateBack
        val fromSingle =
            resolveAutoAdvance(
                items = listOf(itemA),
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            )
        assertEquals(AutoAdvanceResolution.NavigateBack, fromSingle)
    }

    @Test
    fun resolveAutoAdvance_newerAdvancesTowardZeroAndNavigatesBackAtStart() {
        // Middle item B removed -> advances to newer item A (index 0)
        val fromMiddle =
            resolveAutoAdvance(
                items = listOf(itemA, itemB, itemC),
                removedIndex = 1,
                behavior = AutoAdvanceBehavior.NEWER,
            )
        assertEquals(
            AutoAdvanceResolution.Advance(
                remainingItems = listOf(itemA, itemC),
                targetIndex = 0,
                animateToIndexBeforeRemoval = 0,
            ),
            fromMiddle,
        )

        // Newest item A removed -> no newer thread remains -> NavigateBack
        val fromStart =
            resolveAutoAdvance(
                items = listOf(itemA, itemB, itemC),
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.NEWER,
            )
        assertEquals(AutoAdvanceResolution.NavigateBack, fromStart)
    }

    @Test
    fun restoreRemovedItem_reinsertsAtOriginalIndexAndAvoidsDuplicates() {
        val (restored, index) =
            restoreRemovedItem(
                items = listOf(itemA, itemC),
                item = itemB,
                originalIndex = 1,
            )
        assertEquals(listOf(itemA, itemB, itemC), restored)
        assertEquals(1, index)

        val (clamped, clampedIndex) =
            restoreRemovedItem(
                items = listOf(itemA),
                item = itemC,
                originalIndex = 10,
            )
        assertEquals(listOf(itemA, itemC), clamped)
        assertEquals(1, clampedIndex)

        val (deduped, existingIndex) =
            restoreRemovedItem(
                items = listOf(itemA, itemB, itemC),
                item = itemB,
                originalIndex = 0,
            )
        assertEquals(listOf(itemA, itemB, itemC), deduped)
        assertEquals(1, existingIndex)
    }

    @Test
    fun resolveTwoPaneAutoAdvance_handlesBothLiveAndAlreadyRefreshedLists() {
        val fullList = listOf(threadSummary("t-1"), threadSummary("t-2"), threadSummary("t-3"))
        assertEquals(
            itemC,
            resolveTwoPaneAutoAdvance(fullList, itemB, lastKnownIndex = 1, behavior = AutoAdvanceBehavior.OLDER),
        )
        assertEquals(
            itemA,
            resolveTwoPaneAutoAdvance(fullList, itemB, lastKnownIndex = 1, behavior = AutoAdvanceBehavior.NEWER),
        )
        assertNull(
            resolveTwoPaneAutoAdvance(fullList, itemB, lastKnownIndex = 1, behavior = AutoAdvanceBehavior.BACK_TO_LIST),
        )

        // Already refreshed list where t-2 was removed
        val refreshedList = listOf(threadSummary("t-1"), threadSummary("t-3"))
        assertEquals(
            itemC,
            resolveTwoPaneAutoAdvance(refreshedList, itemB, lastKnownIndex = 1, behavior = AutoAdvanceBehavior.OLDER),
        )
        assertEquals(
            itemA,
            resolveTwoPaneAutoAdvance(refreshedList, itemB, lastKnownIndex = 1, behavior = AutoAdvanceBehavior.NEWER),
        )
        assertNull(
            resolveTwoPaneAutoAdvance(refreshedList, itemA, lastKnownIndex = 0, behavior = AutoAdvanceBehavior.NEWER),
        )
    }
}
