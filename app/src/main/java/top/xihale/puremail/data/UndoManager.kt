package top.xihale.puremail.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.xihale.puremail.util.runSuspendCatching
import java.util.concurrent.atomic.AtomicLong

data class UndoEntry(
    val id: Long,
    val message: String,
    val actionLabel: String? = "Undo",
    val holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
    val showProgress: Boolean = false,
)

/**
 * Manages reversible destructive actions (archive, delete, junk, mark unread)
 * with a timed undo window so UI Snackbars can offer instant rollback.
 */
class UndoManager(
    private val scope: CoroutineScope,
    private val defaultHoldMs: Long = DEFAULT_HOLD_MS,
) {
    private val idGenerator = AtomicLong(1L)
    private val mutex = Mutex()

    private val _activeEntry = MutableStateFlow<UndoEntry?>(null)
    val activeEntry: StateFlow<UndoEntry?> = _activeEntry.asStateFlow()

    private var pendingUndo: (suspend () -> Unit)? = null
    private var pendingCommit: (suspend () -> Unit)? = null
    private var timerJob: Job? = null

    suspend fun enqueue(
        message: String,
        actionLabel: String = "Undo",
        holdMs: Long = defaultHoldMs,
        showProgress: Boolean = false,
        onCommit: (suspend () -> Unit)? = null,
        onUndo: suspend () -> Unit,
    ): UndoEntry {
        val entry =
            UndoEntry(
                id = idGenerator.getAndIncrement(),
                message = message,
                actionLabel = actionLabel,
                holdMs = holdMs,
                showProgress = showProgress,
            )

        val previousCommit =
            mutex.withLock {
                // Commit any previously active entry before replacing it.
                val prev = pendingCommit
                timerJob?.cancel()
                pendingUndo = onUndo
                pendingCommit = onCommit
                _activeEntry.value = entry

                timerJob =
                    scope.launch {
                        delay(holdMs)
                        val commitAction =
                            mutex.withLock {
                                if (_activeEntry.value?.id == entry.id) {
                                    val action = pendingCommit
                                    clearInternal()
                                    action
                                } else {
                                    null
                                }
                            }
                        if (commitAction != null) {
                            runSuspendCatching { commitAction() }
                        }
                    }
                prev
            }

        if (previousCommit != null) {
            scope.launch { runSuspendCatching { previousCommit() } }
        }
        return entry
    }

    suspend fun enqueueMessage(
        message: String,
        holdMs: Long = BRIEF_MESSAGE_MS,
    ): UndoEntry {
        val entry =
            UndoEntry(
                id = idGenerator.getAndIncrement(),
                message = message,
                actionLabel = null,
                holdMs = holdMs,
                showProgress = false,
            )

        val previousCommit =
            mutex.withLock {
                val prev = pendingCommit
                timerJob?.cancel()
                pendingUndo = null
                pendingCommit = null
                _activeEntry.value = entry

                timerJob =
                    scope.launch {
                        delay(holdMs)
                        mutex.withLock {
                            if (_activeEntry.value?.id == entry.id) {
                                clearInternal()
                            }
                        }
                    }
                prev
            }

        if (previousCommit != null) {
            scope.launch { runSuspendCatching { previousCommit() } }
        }
        return entry
    }

    suspend fun undo(): Boolean {
        val undoAction =
            mutex.withLock {
                val action = pendingUndo ?: return false
                timerJob?.cancel()
                clearInternal()
                action
            }
        undoAction()
        return true
    }

    suspend fun commitNow() {
        val commitAction =
            mutex.withLock {
                val action = pendingCommit
                timerJob?.cancel()
                clearInternal()
                action
            }
        if (commitAction != null) {
            commitAction()
        }
    }

    fun dismiss() {
        scope.launch {
            val commitAction =
                mutex.withLock {
                    val action = pendingCommit
                    timerJob?.cancel()
                    clearInternal()
                    action
                }
            if (commitAction != null) {
                runSuspendCatching { commitAction() }
            }
        }
    }

    private fun clearInternal() {
        pendingUndo = null
        pendingCommit = null
        timerJob = null
        _activeEntry.value = null
    }

    companion object {
        const val DEFAULT_HOLD_MS: Long = 5_000L
        const val BRIEF_MESSAGE_MS: Long = 2_500L
    }
}
