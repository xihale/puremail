package top.xihale.puremail.feature.inbox

import androidx.compose.foundation.lazy.LazyListItemInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.ThreadSummary

class DragSelectTest {
    private fun thread(key: String): ThreadSummary =
        ThreadSummary(
            key = key,
            threadId = key,
            mailboxId = "inbox",
            accountId = "acc-1",
            latest =
                EmailSummary(
                    id = "e-$key",
                    accountId = "acc-1",
                    threadId = key,
                    subject = "Subject $key",
                    receivedAt = 1_700_000_000_000.0,
                ),
            messageCount = 1,
            unreadCount = 0,
            isFlagged = false,
            hasAttachment = false,
            lastReceivedAt = 1_700_000_000_000.0,
            category = Category.PRIMARY,
        )

    private fun single(key: String): InboxListItem.SingleThread = InboxListItem.SingleThread(thread(key))

    private fun bundle(
        id: String,
        keys: List<String>,
    ): InboxListItem.BurstBundle =
        InboxListItem.BurstBundle(
            bundleId = id,
            streamKey = "stream-$id",
            streamLabel = "Stream $id",
            accountId = "acc-1",
            mailboxId = "inbox",
            windowStart = 0.0,
            windowEnd = 0.0,
            unreadCount = 0,
            totalCount = keys.size,
            summaryRollup = "",
            threads = keys.map(::thread),
        )

    private class FakeLazyListItemInfo(
        override val index: Int,
        override val offset: Int,
        override val size: Int,
        override val key: Any = index,
    ) : LazyListItemInfo

    @Test
    fun selectRangeDownwardAndShrinkBack() {
        val items = listOf(single("t0"), single("t1"), single("t2"), single("t3"), single("t4"))
        val initial = setOf("t0")

        val expanded =
            computeDragSelectionKeys(
                initialSelected = initial,
                items = items,
                startIndex = 1,
                endIndex = 3,
                selectMode = true,
            )
        assertEquals(setOf("t0", "t1", "t2", "t3"), expanded)

        val shrunk =
            computeDragSelectionKeys(
                initialSelected = initial,
                items = items,
                startIndex = 1,
                endIndex = 2,
                selectMode = true,
            )
        assertEquals(setOf("t0", "t1", "t2"), shrunk)
    }

    @Test
    fun selectRangeUpward() {
        val items = listOf(single("t0"), single("t1"), single("t2"), single("t3"))
        val result =
            computeDragSelectionKeys(
                initialSelected = setOf("t3"),
                items = items,
                startIndex = 2,
                endIndex = 0,
                selectMode = true,
            )
        assertEquals(setOf("t0", "t1", "t2", "t3"), result)
    }

    @Test
    fun deselectRangeLeavesOutsideItemsIntact() {
        val items = listOf(single("t0"), single("t1"), single("t2"), single("t3"))
        val result =
            computeDragSelectionKeys(
                initialSelected = setOf("t0", "t1", "t2", "t3"),
                items = items,
                startIndex = 1,
                endIndex = 2,
                selectMode = false,
            )
        assertEquals(setOf("t0", "t3"), result)
    }

    @Test
    fun burstBundleSelectsAndDeselectsAllMemberThreads() {
        val b = bundle("b1", listOf("b1-a", "b1-b", "b1-c"))
        val items = listOf(single("t0"), b, single("t2"))

        assertFalse(isItemFullySelected(b, setOf("b1-a")))
        assertTrue(isItemFullySelected(b, setOf("b1-a", "b1-b", "b1-c")))

        val selected =
            computeDragSelectionKeys(
                initialSelected = emptySet(),
                items = items,
                startIndex = 0,
                endIndex = 1,
                selectMode = true,
            )
        assertEquals(setOf("t0", "b1-a", "b1-b", "b1-c"), selected)

        val deselected =
            computeDragSelectionKeys(
                initialSelected = selected,
                items = items,
                startIndex = 1,
                endIndex = 1,
                selectMode = false,
            )
        assertEquals(setOf("t0"), deselected)
    }

    @Test
    fun findContentItemIndexAtYHandlesHitsClampingGapsAndFooter() {
        val visible =
            listOf(
                FakeLazyListItemInfo(index = 0, offset = 0, size = 100),
                FakeLazyListItemInfo(index = 1, offset = 110, size = 100),
                FakeLazyListItemInfo(index = 2, offset = 220, size = 100),
                FakeLazyListItemInfo(index = 3, offset = 330, size = 60), // footer / loading_more
            )

        assertNull(findContentItemIndexAtY(emptyList(), itemCount = 3, pointerY = 50f))
        assertNull(findContentItemIndexAtY(visible, itemCount = 0, pointerY = 50f))
        assertEquals(0, findContentItemIndexAtY(visible, itemCount = 3, pointerY = 0f))
        assertEquals(1, findContentItemIndexAtY(visible, itemCount = 3, pointerY = 150f))
        // Gap between 0 [0,100) and 1 [110,210): center(0)=50, center(1)=160
        assertEquals(0, findContentItemIndexAtY(visible, itemCount = 3, pointerY = 102f))
        assertEquals(1, findContentItemIndexAtY(visible, itemCount = 3, pointerY = 108f))
        // Above first clamps to first
        assertEquals(0, findContentItemIndexAtY(visible, itemCount = 3, pointerY = -40f))
        // Over footer (index 3 >= itemCount 3) clamps to last content item (index 2)
        assertEquals(2, findContentItemIndexAtY(visible, itemCount = 3, pointerY = 350f))
    }

    @Test
    fun computeAutoScrollSpeedPxScalesAtEdgesAndZeroInMiddle() {
        assertEquals(0f, computeAutoScrollSpeedPx(pointerY = 500f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
        assertEquals(-20f, computeAutoScrollSpeedPx(pointerY = 0f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
        assertEquals(-10f, computeAutoScrollSpeedPx(pointerY = 50f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
        assertEquals(10f, computeAutoScrollSpeedPx(pointerY = 950f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
        assertEquals(20f, computeAutoScrollSpeedPx(pointerY = 1000f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
        assertEquals(20f, computeAutoScrollSpeedPx(pointerY = 1200f, viewportHeight = 1000f, edgeThresholdPx = 100f, maxSpeedPx = 20f))
    }
}
