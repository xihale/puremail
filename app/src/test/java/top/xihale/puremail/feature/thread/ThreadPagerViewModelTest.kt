package top.xihale.puremail.feature.thread

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.AutoAdvanceBehavior

class ThreadPagerViewModelTest {
    private val itemA = ThreadQueueItem(threadId = "t-1", mailboxId = "mb-1")
    private val itemB = ThreadQueueItem(threadId = "t-2", mailboxId = "mb-1")
    private val itemC = ThreadQueueItem(threadId = "t-3", mailboxId = "mb-1")
    private val itemD = ThreadQueueItem(threadId = "t-4", mailboxId = "mb-1")

    @Test
    fun initializesFromMultiItemAndSingleItemQueues() {
        val multiQueue =
            ThreadNavQueue(
                items = listOf(itemA, itemB, itemC),
                initialIndex = 1,
            )
        val multiHandle = SavedStateHandle()
        val multiVm = ThreadPagerViewModel(savedStateHandle = multiHandle, initialQueue = multiQueue)

        assertEquals(listOf(itemA, itemB, itemC), multiVm.uiState.value.queueItems)
        assertEquals(itemB.key, multiVm.uiState.value.currentThreadKey)
        assertEquals(1, multiVm.uiState.value.currentPageIndex)
        assertNull(multiVm.uiState.value.lastRemovedForUndo)
        assertEquals(itemB.key, multiHandle.get<String>(ThreadPagerViewModel.KEY_CURRENT_THREAD_KEY))

        val singleVm =
            ThreadPagerViewModel(
                savedStateHandle = SavedStateHandle(),
                initialQueue = ThreadNavQueue.single(threadId = "t-9", mailboxId = "mb-2"),
            )
        assertEquals(listOf(ThreadQueueItem(threadId = "t-9", mailboxId = "mb-2")), singleVm.uiState.value.queueItems)
        assertEquals("mb-2:t-9", singleVm.uiState.value.currentThreadKey)
        assertEquals(0, singleVm.uiState.value.currentPageIndex)
    }

    @Test
    fun commitAutoAdvanceUpdatesQueueActiveKeyAndPersistsRemovedKeys() {
        val handle = SavedStateHandle()
        val initialQueue =
            ThreadNavQueue(
                items = listOf(itemA, itemB, itemC, itemD),
                initialIndex = 0,
            )
        val vm = ThreadPagerViewModel(savedStateHandle = handle, initialQueue = initialQueue)

        // Archive itemA with OLDER auto-advance -> moves to itemB at index 0
        val firstResolution =
            resolveAutoAdvance(
                items = vm.uiState.value.queueItems,
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        vm.commitAutoAdvance(
            removedItem = itemA,
            removedIndex = 0,
            resolution = firstResolution,
            undoEntryId = 101L,
        )

        assertEquals(listOf(itemB, itemC, itemD), vm.uiState.value.queueItems)
        assertEquals(itemB.key, vm.uiState.value.currentThreadKey)
        assertEquals(0, vm.uiState.value.currentPageIndex)
        assertEquals(RemovedThreadSnapshot(item = itemA, index = 0, undoEntryId = 101L), vm.uiState.value.lastRemovedForUndo)

        // Archive itemB with OLDER auto-advance -> moves to itemC at index 0
        val secondResolution =
            resolveAutoAdvance(
                items = vm.uiState.value.queueItems,
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        vm.commitAutoAdvance(
            removedItem = itemB,
            removedIndex = 0,
            resolution = secondResolution,
            undoEntryId = 102L,
        )

        assertEquals(listOf(itemC, itemD), vm.uiState.value.queueItems)
        assertEquals(itemC.key, vm.uiState.value.currentThreadKey)
        assertEquals(0, vm.uiState.value.currentPageIndex)
        assertEquals(RemovedThreadSnapshot(item = itemB, index = 0, undoEntryId = 102L), vm.uiState.value.lastRemovedForUndo)
        assertEquals(itemC.key, handle.get<String>(ThreadPagerViewModel.KEY_CURRENT_THREAD_KEY))
        assertEquals(listOf(itemA.key, itemB.key), handle.get<List<String>>(ThreadPagerViewModel.KEY_REMOVED_THREAD_KEYS))
    }

    @Test
    fun savedStateHandleRestoresActiveKeyAndFiltersRemovedThreadsAfterRecreation() {
        val handle = SavedStateHandle()
        val initialQueue =
            ThreadNavQueue(
                items = listOf(itemA, itemB, itemC, itemD),
                initialIndex = 0,
            )
        val firstVm = ThreadPagerViewModel(savedStateHandle = handle, initialQueue = initialQueue)

        // Archive itemA, then swipe to itemD
        val resolution =
            resolveAutoAdvance(
                items = firstVm.uiState.value.queueItems,
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        firstVm.commitAutoAdvance(
            removedItem = itemA,
            removedIndex = 0,
            resolution = resolution,
            undoEntryId = 1L,
        )
        firstVm.onCurrentThreadChanged(itemD)

        // Simulate recreation with the original unmodified initialQueue and persisted SavedStateHandle
        val restoredVm = ThreadPagerViewModel(savedStateHandle = handle, initialQueue = initialQueue)

        assertEquals(listOf(itemB, itemC, itemD), restoredVm.uiState.value.queueItems)
        assertEquals(itemD.key, restoredVm.uiState.value.currentThreadKey)
        assertEquals(2, restoredVm.uiState.value.currentPageIndex)
    }

    @Test
    fun savedStateHandleFallsBackToPersistedThreadWhenProcessDeathClearsQueueCache() {
        val handle = SavedStateHandle()
        val initialQueue =
            ThreadNavQueue(
                items = listOf(itemA, itemB, itemC),
                initialIndex = 0,
            )
        val firstVm = ThreadPagerViewModel(savedStateHandle = handle, initialQueue = initialQueue)
        val resolution =
            resolveAutoAdvance(
                items = firstVm.uiState.value.queueItems,
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        firstVm.commitAutoAdvance(
            removedItem = itemA,
            removedIndex = 0,
            resolution = resolution,
            undoEntryId = 7L,
        )

        // After process death, RouteLaunchState returns null so Route.Thread falls back to single(itemA)
        val restoredVm =
            ThreadPagerViewModel(
                savedStateHandle = handle,
                initialQueue = ThreadNavQueue.single(threadId = itemA.threadId, mailboxId = itemA.mailboxId),
            )

        assertEquals(listOf(itemB), restoredVm.uiState.value.queueItems)
        assertEquals(itemB.key, restoredVm.uiState.value.currentThreadKey)
        assertEquals(0, restoredVm.uiState.value.currentPageIndex)
    }

    @Test
    fun restoreLastRemovedReinsertsItemAtOriginalIndexAndClearsRemovedKey() {
        val handle = SavedStateHandle()
        val initialQueue =
            ThreadNavQueue(
                items = listOf(itemA, itemB, itemC),
                initialIndex = 1,
            )
        val vm = ThreadPagerViewModel(savedStateHandle = handle, initialQueue = initialQueue)

        val resolution =
            resolveAutoAdvance(
                items = vm.uiState.value.queueItems,
                removedIndex = 1,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        vm.commitAutoAdvance(
            removedItem = itemB,
            removedIndex = 1,
            resolution = resolution,
            undoEntryId = 42L,
        )

        // Mismatched undo ID is ignored and preserves snapshot
        assertNull(vm.restoreLastRemoved(activeUndoId = 99L))
        assertEquals(listOf(itemA, itemC), vm.uiState.value.queueItems)

        // Matching undo ID restores itemB at index 1 and clears lastRemovedForUndo
        val restoredIndex = vm.restoreLastRemoved(activeUndoId = 42L)
        assertEquals(1, restoredIndex)
        assertEquals(listOf(itemA, itemB, itemC), vm.uiState.value.queueItems)
        assertEquals(itemB.key, vm.uiState.value.currentThreadKey)
        assertEquals(1, vm.uiState.value.currentPageIndex)
        assertNull(vm.uiState.value.lastRemovedForUndo)
        assertTrue(
            handle
                .get<List<String>>(ThreadPagerViewModel.KEY_REMOVED_THREAD_KEYS)
                .orEmpty()
                .isEmpty(),
        )
    }

    @Test
    fun clearLastRemovedForUndoClearsPendingUndoWithoutModifyingQueue() {
        val vm =
            ThreadPagerViewModel(
                savedStateHandle = SavedStateHandle(),
                initialQueue = ThreadNavQueue(items = listOf(itemA, itemB), initialIndex = 0),
            )
        val resolution =
            resolveAutoAdvance(
                items = vm.uiState.value.queueItems,
                removedIndex = 0,
                behavior = AutoAdvanceBehavior.OLDER,
            ) as AutoAdvanceResolution.Advance
        vm.commitAutoAdvance(
            removedItem = itemA,
            removedIndex = 0,
            resolution = resolution,
            undoEntryId = 55L,
        )

        vm.clearLastRemovedForUndo()

        assertNull(vm.uiState.value.lastRemovedForUndo)
        assertNull(vm.restoreLastRemoved(activeUndoId = 55L))
        assertEquals(listOf(itemB), vm.uiState.value.queueItems)
    }
}
