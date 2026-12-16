package com.soluce.openmailbox.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

data class UndoEntry(
    val id: Long,
    val message: String,
    val actionLabel: String = "Undo",
    val holdMs: Long = UndoManager.DEFAULT_HOLD_MS,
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

    private val _activeEntry = MutableStateFlow<UndoEntry?>(null)
    val activeEntry: StateFlow<UndoEntry?> = _activeEntry.asStateFlow()

    private var pendingUndo: (suspend () -> Unit)? = null
    private var pendingCommit: (suspend () -> Unit)? = null
    private var timerJob: Job? = null

    fun enqueue(
        message: String,
        actionLabel: String = "Undo",
        holdMs: Long = defaultHoldMs,
        onCommit: (suspend () -> Unit)? = null,
        onUndo: suspend () -> Unit,
    ): UndoEntry {
        // Commit any previously active entry before replacing it.
        val previousCommit = pendingCommit
        timerJob?.cancel()
        if (previousCommit != null) {
            scope.launch { runCatching { previousCommit() } }
        }

        val entry = UndoEntry(
            id = idGenerator.getAndIncrement(),
            message = message,
            actionLabel = actionLabel,
            holdMs = holdMs,
        )
        pendingUndo = onUndo
        pendingCommit = onCommit
        _activeEntry.value = entry

        timerJob = scope.launch {
            delay(holdMs)
            if (_activeEntry.value?.id == entry.id) {
                val commitAction = pendingCommit
                clearInternal()
                if (commitAction != null) {
                    runCatching { commitAction() }
                }
            }
        }
        return entry
    }

    suspend fun undo(): Boolean {
        val undoAction = pendingUndo ?: return false
        timerJob?.cancel()
        clearInternal()
        undoAction()
        return true
    }

    suspend fun commitNow() {
        val commitAction = pendingCommit
        timerJob?.cancel()
        clearInternal()
        if (commitAction != null) {
            commitAction()
        }
    }

    fun dismiss() {
        val commitAction = pendingCommit
        timerJob?.cancel()
        clearInternal()
        if (commitAction != null) {
            scope.launch { runCatching { commitAction() } }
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
    }
}
