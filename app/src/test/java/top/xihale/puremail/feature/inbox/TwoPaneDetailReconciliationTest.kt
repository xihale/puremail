package top.xihale.puremail.feature.inbox

import org.junit.Assert.assertEquals
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.AutoAdvanceBehavior
import top.xihale.puremail.feature.thread.ThreadQueueItem

class TwoPaneDetailReconciliationTest {
    private fun summary(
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
                    id = "msg-$threadId",
                    accountId = "acc-1",
                    threadId = threadId,
                    subject = "Subject $threadId",
                    from = listOf(Address("Alice", "alice@example.com")),
                    receivedAt = 1000.0,
                    preview = "Snippet $threadId",
                ),
            messageCount = 1,
            unreadCount = 0,
            isFlagged = false,
            hasAttachment = false,
            lastReceivedAt = 1000.0,
            category = Category.PRIMARY,
        )

    private fun burstBundle(
        bundleId: String,
        mailboxId: String = "mb-1",
        accountId: String = "acc-1",
        streamKey: String = "promo:news",
    ): InboxListItem.BurstBundle =
        InboxListItem.BurstBundle(
            bundleId = bundleId,
            streamKey = streamKey,
            streamLabel = "News",
            accountId = accountId,
            mailboxId = mailboxId,
            windowStart = 100.0,
            windowEnd = 200.0,
            unreadCount = 0,
            totalCount = 2,
            summaryRollup = "2 updates",
            threads = listOf(summary("thr-b1", mailboxId), summary("thr-b2", mailboxId)),
        )

    @Test
    fun `keeps active thread when still present, not yet observed in list, or loading`() {
        val t1 = summary("t1")
        val t2 = summary("t2")
        val active = DetailPaneTarget.Thread(threadId = "t1", mailboxId = "mb-1")

        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = active,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t1, t2),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )

        // Deep-linked / search-opened thread not in current mailbox list is not prematurely popped
        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = DetailPaneTarget.Thread(threadId = "deep-link", mailboxId = "mb-archive"),
                wasPresentInList = false,
                isLoading = false,
                threads = listOf(t1, t2),
                displayItems = emptyList(),
                lastKnownIndex = -1,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )

        // Transient loading state does not clear detail pane
        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = active,
                wasPresentInList = true,
                isLoading = true,
                threads = emptyList(),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )

        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = null,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t1),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )
    }

    @Test
    fun `advances to older or newer thread when active thread is removed from list`() {
        val t0 = summary("t0")
        val t2 = summary("t2")
        val removed = DetailPaneTarget.Thread(threadId = "t1", mailboxId = "mb-1")

        assertEquals(
            TwoPaneReconciliationAction.AdvanceTo(ThreadQueueItem(threadId = "t2", mailboxId = "mb-1")),
            reconcileTwoPaneDetailTarget(
                activeTarget = removed,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t0, t2),
                displayItems = emptyList(),
                lastKnownIndex = 1,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )

        assertEquals(
            TwoPaneReconciliationAction.AdvanceTo(ThreadQueueItem(threadId = "t0", mailboxId = "mb-1")),
            reconcileTwoPaneDetailTarget(
                activeTarget = removed,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t0, t2),
                displayItems = emptyList(),
                lastKnownIndex = 1,
                autoAdvanceBehavior = AutoAdvanceBehavior.NEWER,
            ),
        )
    }

    @Test
    fun `clears detail pane on BACK_TO_LIST or when mailbox becomes empty`() {
        val t0 = summary("t0")
        val removed = DetailPaneTarget.Thread(threadId = "t1", mailboxId = "mb-1")

        assertEquals(
            TwoPaneReconciliationAction.Clear,
            reconcileTwoPaneDetailTarget(
                activeTarget = removed,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t0),
                displayItems = emptyList(),
                lastKnownIndex = 1,
                autoAdvanceBehavior = AutoAdvanceBehavior.BACK_TO_LIST,
            ),
        )

        // Empty Trash / Empty Spam clears the active thread even with OLDER auto-advance
        assertEquals(
            TwoPaneReconciliationAction.Clear,
            reconcileTwoPaneDetailTarget(
                activeTarget = removed,
                wasPresentInList = true,
                isLoading = false,
                threads = emptyList(),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )
    }

    @Test
    fun `keeps present BurstBundle and clears when BurstBundle is removed`() {
        val bundle = burstBundle("bundle-1")
        val activeBurst =
            DetailPaneTarget.Burst(
                accountId = bundle.accountId,
                mailboxId = bundle.mailboxId,
                streamKey = bundle.streamKey,
                bundleId = bundle.bundleId,
                streamLabel = bundle.streamLabel,
                windowStart = bundle.windowStart,
                windowEnd = bundle.windowEnd,
            )

        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = activeBurst,
                wasPresentInList = true,
                isLoading = false,
                threads = bundle.threads,
                displayItems = listOf(bundle),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )

        assertEquals(
            TwoPaneReconciliationAction.Clear,
            reconcileTwoPaneDetailTarget(
                activeTarget = activeBurst,
                wasPresentInList = true,
                isLoading = false,
                threads = emptyList(),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
            ),
        )
    }

    @Test
    fun `suspends thread and burst reconciliation while a nested detail route owns the detail pane`() {
        val t0 = summary("t0")
        val bundle = burstBundle("bundle-1")
        val activeBurst =
            DetailPaneTarget.Burst(
                accountId = bundle.accountId,
                mailboxId = bundle.mailboxId,
                streamKey = bundle.streamKey,
                bundleId = bundle.bundleId,
                streamLabel = bundle.streamLabel,
                windowStart = bundle.windowStart,
                windowEnd = bundle.windowEnd,
            )

        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = DetailPaneTarget.Thread(threadId = "t1", mailboxId = "mb-1"),
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t0),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
                suspendReconciliation = true,
            ),
        )

        assertEquals(
            TwoPaneReconciliationAction.Keep,
            reconcileTwoPaneDetailTarget(
                activeTarget = activeBurst,
                wasPresentInList = true,
                isLoading = false,
                threads = listOf(t0),
                displayItems = emptyList(),
                lastKnownIndex = 0,
                autoAdvanceBehavior = AutoAdvanceBehavior.OLDER,
                suspendReconciliation = true,
            ),
        )
    }
}
