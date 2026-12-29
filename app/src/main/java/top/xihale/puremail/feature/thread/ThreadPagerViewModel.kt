package top.xihale.puremail.feature.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@Immutable
data class RemovedThreadSnapshot(
    val item: ThreadQueueItem,
    val index: Int,
    val undoEntryId: Long?,
)

@Immutable
data class ThreadPagerUiState(
    val queueItems: List<ThreadQueueItem>,
    val currentThreadKey: String?,
    val lastRemovedForUndo: RemovedThreadSnapshot? = null,
) {
    val currentPageIndex: Int
        get() {
            if (queueItems.isEmpty()) return 0
            val key = currentThreadKey ?: return 0
            val index = queueItems.indexOfFirst { it.key == key }
            return if (index >= 0) index else 0
        }
}

/**
 * Route-scoped [ViewModel] holding the mutable thread pager queue, active conversation key,
 * and pending Undo snapshot so configuration changes and theme toggles preserve triage state.
 *
 * Only lightweight thread/mailbox identifiers are persisted to [SavedStateHandle] (never full
 * email bodies or attachments) to stay well within Android Binder limits.
 */
class ThreadPagerViewModel(
    private val savedStateHandle: SavedStateHandle,
    initialQueue: ThreadNavQueue,
) : ViewModel() {
    private val removedThreadKeys = LinkedHashSet<String>()
    private val _uiState: MutableStateFlow<ThreadPagerUiState>
    val uiState: StateFlow<ThreadPagerUiState>

    init {
        val persistedRemoved =
            savedStateHandle.get<List<String>>(KEY_REMOVED_THREAD_KEYS).orEmpty()
        removedThreadKeys.addAll(persistedRemoved)

        val persistedKey = savedStateHandle.get<String>(KEY_CURRENT_THREAD_KEY)
        val persistedThreadId = savedStateHandle.get<String>(KEY_CURRENT_THREAD_ID)
        val persistedMailboxId = savedStateHandle.get<String>(KEY_CURRENT_MAILBOX_ID)
        val persistedFocusedEmailId = savedStateHandle.get<String>(KEY_CURRENT_FOCUSED_EMAIL_ID)

        val filteredItems =
            initialQueue.items.filterNot { it.key in removedThreadKeys }

        val resolvedItems: List<ThreadQueueItem>
        val resolvedCurrentItem: ThreadQueueItem?
        if (persistedKey != null) {
            val matchingItem = filteredItems.firstOrNull { it.key == persistedKey }
            if (matchingItem != null) {
                resolvedItems = filteredItems
                resolvedCurrentItem = matchingItem
            } else if (persistedThreadId != null && persistedMailboxId != null) {
                val fallbackItem =
                    ThreadQueueItem(
                        threadId = persistedThreadId,
                        mailboxId = persistedMailboxId,
                        focusedEmailId = persistedFocusedEmailId,
                    )
                resolvedItems = listOf(fallbackItem)
                resolvedCurrentItem = fallbackItem
            } else {
                resolvedItems = filteredItems
                resolvedCurrentItem =
                    filteredItems.getOrNull(
                        initialQueue.initialIndex.coerceIn(0, (filteredItems.size - 1).coerceAtLeast(0)),
                    )
            }
        } else {
            resolvedItems = filteredItems
            resolvedCurrentItem =
                filteredItems.getOrNull(
                    initialQueue.initialIndex.coerceIn(0, (filteredItems.size - 1).coerceAtLeast(0)),
                )
        }

        _uiState =
            MutableStateFlow(
                ThreadPagerUiState(
                    queueItems = resolvedItems,
                    currentThreadKey = resolvedCurrentItem?.key,
                    lastRemovedForUndo = null,
                ),
            )
        uiState = _uiState.asStateFlow()
        persistState(resolvedCurrentItem)
    }

    fun onCurrentThreadChanged(item: ThreadQueueItem) {
        if (_uiState.value.currentThreadKey == item.key) return
        _uiState.update { it.copy(currentThreadKey = item.key) }
        persistCurrentThread(item)
    }

    fun commitAutoAdvance(
        removedItem: ThreadQueueItem,
        removedIndex: Int,
        resolution: AutoAdvanceResolution.Advance,
        undoEntryId: Long?,
    ) {
        val targetItem = resolution.remainingItems.getOrNull(resolution.targetIndex)
        removedThreadKeys.add(removedItem.key)
        _uiState.value =
            ThreadPagerUiState(
                queueItems = resolution.remainingItems,
                currentThreadKey = targetItem?.key,
                lastRemovedForUndo =
                    RemovedThreadSnapshot(
                        item = removedItem,
                        index = removedIndex,
                        undoEntryId = undoEntryId,
                    ),
            )
        persistState(targetItem)
    }

    fun restoreLastRemoved(activeUndoId: Long?): Int? {
        val state = _uiState.value
        val removed = state.lastRemovedForUndo ?: return null
        val undoMatches =
            removed.undoEntryId == null || activeUndoId == null || removed.undoEntryId == activeUndoId
        if (!undoMatches) return null

        val (restoredItems, restoredIndex) =
            restoreRemovedItem(
                items = state.queueItems,
                item = removed.item,
                originalIndex = removed.index,
            )
        removedThreadKeys.remove(removed.item.key)
        _uiState.value =
            ThreadPagerUiState(
                queueItems = restoredItems,
                currentThreadKey = removed.item.key,
                lastRemovedForUndo = null,
            )
        persistState(removed.item)
        return restoredIndex
    }

    fun clearLastRemovedForUndo() {
        if (_uiState.value.lastRemovedForUndo == null) return
        _uiState.update { it.copy(lastRemovedForUndo = null) }
    }

    private fun persistState(currentItem: ThreadQueueItem?) {
        persistCurrentThread(currentItem)
        savedStateHandle[KEY_REMOVED_THREAD_KEYS] = ArrayList(removedThreadKeys)
    }

    private fun persistCurrentThread(currentItem: ThreadQueueItem?) {
        savedStateHandle[KEY_CURRENT_THREAD_KEY] = currentItem?.key
        savedStateHandle[KEY_CURRENT_THREAD_ID] = currentItem?.threadId
        savedStateHandle[KEY_CURRENT_MAILBOX_ID] = currentItem?.mailboxId
        savedStateHandle[KEY_CURRENT_FOCUSED_EMAIL_ID] = currentItem?.focusedEmailId
    }

    companion object {
        internal const val KEY_CURRENT_THREAD_KEY = "thread_pager_current_key"
        internal const val KEY_CURRENT_THREAD_ID = "thread_pager_current_thread_id"
        internal const val KEY_CURRENT_MAILBOX_ID = "thread_pager_current_mailbox_id"
        internal const val KEY_CURRENT_FOCUSED_EMAIL_ID = "thread_pager_current_focused_email_id"
        internal const val KEY_REMOVED_THREAD_KEYS = "thread_pager_removed_keys"

        fun factory(initialQueueProvider: () -> ThreadNavQueue): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    ThreadPagerViewModel(
                        savedStateHandle = createSavedStateHandle(),
                        initialQueue = initialQueueProvider(),
                    )
                }
            }
    }
}

@Composable
internal fun threadPagerViewModelExtras(): CreationExtras {
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val savedStateRegistryOwner = LocalSavedStateRegistryOwner.current
    return remember(viewModelStoreOwner, savedStateRegistryOwner) {
        MutableCreationExtras().apply {
            set(SAVED_STATE_REGISTRY_OWNER_KEY, savedStateRegistryOwner)
            if (viewModelStoreOwner != null) {
                set(VIEW_MODEL_STORE_OWNER_KEY, viewModelStoreOwner)
            }
        }
    }
}
