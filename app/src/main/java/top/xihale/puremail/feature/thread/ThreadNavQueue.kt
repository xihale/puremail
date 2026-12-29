package top.xihale.puremail.feature.thread

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.AutoAdvanceBehavior

/**
 * Identifies a single conversation entry in a horizontal thread navigation queue.
 */
@Immutable
@Serializable
data class ThreadQueueItem(
    val threadId: String,
    val mailboxId: String,
    val focusedEmailId: String? = null,
) {
    val key: String
        get() = if (focusedEmailId != null) "$mailboxId:$threadId:$focusedEmailId" else "$mailboxId:$threadId"
}

/**
 * Ordered snapshot of threads from a mailbox, search results, or burst digest
 * used to back horizontal swipe navigation and post-action auto-advance.
 *
 * Ordering matches the source list: index `0` is the newest conversation,
 * `index - 1` is newer (swipe right), and `index + 1` is older (swipe left).
 */
@Immutable
@Serializable
data class ThreadNavQueue(
    val items: List<ThreadQueueItem>,
    val initialIndex: Int,
) {
    companion object {
        fun single(
            threadId: String,
            mailboxId: String,
            focusedEmailId: String? = null,
        ): ThreadNavQueue =
            ThreadNavQueue(
                items =
                    listOf(
                        ThreadQueueItem(
                            threadId = threadId,
                            mailboxId = mailboxId,
                            focusedEmailId = focusedEmailId,
                        ),
                    ),
                initialIndex = 0,
            )

        fun fromItems(
            items: List<ThreadQueueItem>,
            selectedThreadId: String,
            selectedMailboxId: String,
            selectedFocusedEmailId: String? = null,
        ): ThreadNavQueue {
            if (items.isEmpty()) {
                return single(selectedThreadId, selectedMailboxId, selectedFocusedEmailId)
            }
            val deduplicated = LinkedHashMap<String, ThreadQueueItem>(items.size)
            for (item in items) {
                deduplicated.putIfAbsent(item.key, item)
            }
            val ordered = deduplicated.values.toList()
            if (selectedFocusedEmailId != null) {
                val focusedExactIndex =
                    ordered.indexOfFirst {
                        it.threadId == selectedThreadId &&
                            it.mailboxId == selectedMailboxId &&
                            it.focusedEmailId == selectedFocusedEmailId
                    }
                if (focusedExactIndex >= 0) {
                    return ThreadNavQueue(items = ordered, initialIndex = focusedExactIndex)
                }
            }
            val exactIndex =
                ordered.indexOfFirst {
                    it.threadId == selectedThreadId && it.mailboxId == selectedMailboxId
                }
            if (exactIndex >= 0) {
                return ThreadNavQueue(items = ordered, initialIndex = exactIndex)
            }
            val threadOnlyIndex = ordered.indexOfFirst { it.threadId == selectedThreadId }
            if (threadOnlyIndex >= 0) {
                return ThreadNavQueue(items = ordered, initialIndex = threadOnlyIndex)
            }
            return single(selectedThreadId, selectedMailboxId, selectedFocusedEmailId)
        }
    }
}

sealed interface AutoAdvanceResolution {
    data object NavigateBack : AutoAdvanceResolution

    data class Advance(
        val remainingItems: List<ThreadQueueItem>,
        val targetIndex: Int,
        val animateToIndexBeforeRemoval: Int,
    ) : AutoAdvanceResolution
}

/**
 * Resolves the post-action target in [items] after the thread at [removedIndex]
 * is archived, deleted, moved, or marked unread.
 */
internal fun resolveAutoAdvance(
    items: List<ThreadQueueItem>,
    removedIndex: Int,
    behavior: AutoAdvanceBehavior,
): AutoAdvanceResolution {
    if (behavior == AutoAdvanceBehavior.BACK_TO_LIST) {
        return AutoAdvanceResolution.NavigateBack
    }
    if (removedIndex !in items.indices) {
        return AutoAdvanceResolution.NavigateBack
    }
    val remaining = items.toMutableList().apply { removeAt(removedIndex) }.toList()
    if (remaining.isEmpty()) {
        return AutoAdvanceResolution.NavigateBack
    }
    return when (behavior) {
        AutoAdvanceBehavior.OLDER -> {
            if (removedIndex < remaining.size) {
                AutoAdvanceResolution.Advance(
                    remainingItems = remaining,
                    targetIndex = removedIndex,
                    animateToIndexBeforeRemoval = removedIndex + 1,
                )
            } else {
                AutoAdvanceResolution.NavigateBack
            }
        }

        AutoAdvanceBehavior.NEWER -> {
            val newerIndex = removedIndex - 1
            if (newerIndex >= 0) {
                AutoAdvanceResolution.Advance(
                    remainingItems = remaining,
                    targetIndex = newerIndex,
                    animateToIndexBeforeRemoval = newerIndex,
                )
            } else {
                AutoAdvanceResolution.NavigateBack
            }
        }

        AutoAdvanceBehavior.BACK_TO_LIST -> {
            AutoAdvanceResolution.NavigateBack
        }
    }
}

/**
 * Restores [item] into [items] at [originalIndex] (clamped to bounds) after an Undo action.
 * Returns the updated list and the restored item's index.
 */
internal fun restoreRemovedItem(
    items: List<ThreadQueueItem>,
    item: ThreadQueueItem,
    originalIndex: Int,
): Pair<List<ThreadQueueItem>, Int> {
    val existingIndex = items.indexOfFirst { it.key == item.key }
    if (existingIndex >= 0) {
        return items to existingIndex
    }
    val insertIndex = originalIndex.coerceIn(0, items.size)
    val updated = items.toMutableList().apply { add(insertIndex, item) }.toList()
    return updated to insertIndex
}

/**
 * Resolves the next thread to display in two-pane tablet mode from the live [liveThreads] list.
 * Handles both cases: when [removedItem] is still present in [liveThreads] and when
 * [liveThreads] has already refreshed to omit [removedItem].
 */
internal fun resolveTwoPaneAutoAdvance(
    liveThreads: List<ThreadSummary>,
    removedItem: ThreadQueueItem,
    lastKnownIndex: Int,
    behavior: AutoAdvanceBehavior,
): ThreadQueueItem? {
    if (behavior == AutoAdvanceBehavior.BACK_TO_LIST) return null
    val includeFocusedEmail = removedItem.focusedEmailId != null
    val queue =
        liveThreads.map {
            ThreadQueueItem(
                threadId = it.threadId,
                mailboxId = it.mailboxId,
                focusedEmailId = if (includeFocusedEmail) it.latest.id else null,
            )
        }
    val currentIndex = queue.indexOfFirst { it.key == removedItem.key }
    if (currentIndex >= 0) {
        return when (val resolution = resolveAutoAdvance(queue, currentIndex, behavior)) {
            is AutoAdvanceResolution.Advance -> resolution.remainingItems[resolution.targetIndex]
            AutoAdvanceResolution.NavigateBack -> null
        }
    }
    if (queue.isEmpty() || lastKnownIndex < 0) return null
    return when (behavior) {
        AutoAdvanceBehavior.OLDER -> queue.getOrNull(lastKnownIndex)
        AutoAdvanceBehavior.NEWER -> queue.getOrNull(lastKnownIndex - 1)
        AutoAdvanceBehavior.BACK_TO_LIST -> null
    }
}
