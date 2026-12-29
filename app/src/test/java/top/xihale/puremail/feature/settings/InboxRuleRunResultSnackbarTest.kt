package top.xihale.puremail.feature.settings

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.core.MailCoreException

@OptIn(ExperimentalCoroutinesApi::class)
class InboxRuleRunResultSnackbarTest {
    private val strings =
        mapOf(
            R.string.inbox_rules_run_skipped_missing_folder to "Skipped rule with missing target folder",
            R.string.inbox_rules_run_none_matched to "No messages matched",
            R.string.inbox_rules_undo to "Undo",
            R.string.inbox_rules_run_undone to "Rule run undone",
            R.string.inbox_rules_undo_failed to "Failed to undo rule changes",
            R.string.error_storage to "Storage error",
        )

    private fun resolveString(resId: Int): String = strings.getValue(resId)

    private fun resolveQuantityString(
        resId: Int,
        count: Int,
    ): String {
        assertEquals(R.plurals.inbox_rules_run_matched_count, resId)
        return if (count == 1) "1 message matched" else "$count messages matched"
    }

    private fun sampleUndoEntry(emailId: String = "email-1"): InboxRuleUndoEntry =
        InboxRuleUndoEntry(
            accountId = "acc-1",
            emailId = emailId,
            originalMailboxId = "inbox",
            movedToMailboxId = "archive",
        )

    @Test
    fun `resolveInboxRuleRunResultMessage returns missing-folder message when skipped with zero matches`() {
        val result = InboxRuleRunResult(matchedCount = 0, skippedMissingFolder = true)

        assertEquals(
            "Skipped rule with missing target folder",
            resolveInboxRuleRunResultMessage(result, ::resolveString, ::resolveQuantityString),
        )
    }

    @Test
    fun `resolveInboxRuleRunResultMessage returns zero-matches message when no messages matched`() {
        val result = InboxRuleRunResult(matchedCount = 0, skippedMissingFolder = false)

        assertEquals(
            "No messages matched",
            resolveInboxRuleRunResultMessage(result, ::resolveString, ::resolveQuantityString),
        )
    }

    @Test
    fun `resolveInboxRuleRunResultMessage returns plural matched count when messages matched`() {
        val singleMatch = InboxRuleRunResult(matchedCount = 1, skippedMissingFolder = false)
        val multipleMatches = InboxRuleRunResult(matchedCount = 3, skippedMissingFolder = true)

        assertEquals(
            "1 message matched",
            resolveInboxRuleRunResultMessage(singleMatch, ::resolveString, ::resolveQuantityString),
        )
        assertEquals(
            "3 messages matched",
            resolveInboxRuleRunResultMessage(multipleMatches, ::resolveString, ::resolveQuantityString),
        )
    }

    @Test
    fun `showInboxRuleRunResultSnackbar dismisses active snackbar and omits undo action when no undo entries`() =
        runTest {
            val snackbarHostState = SnackbarHostState()
            val previousJob = launch { snackbarHostState.showSnackbar("Previous message") }
            advanceUntilIdle()
            assertEquals("Previous message", snackbarHostState.currentSnackbarData?.visuals?.message)

            var undoCalls = 0
            showInboxRuleRunResultSnackbar(
                scope = this,
                snackbarHostState = snackbarHostState,
                result = InboxRuleRunResult(matchedCount = 0, undoEntries = emptyList()),
                resolveString = ::resolveString,
                resolveQuantityString = ::resolveQuantityString,
                onUndo = {
                    undoCalls++
                    Result.success(0)
                },
            )
            advanceUntilIdle()

            val current = snackbarHostState.currentSnackbarData
            assertNotNull(current)
            assertEquals("No messages matched", current?.visuals?.message)
            assertNull(current?.visuals?.actionLabel)
            assertEquals(SnackbarDuration.Long, current?.visuals?.duration)

            current?.dismiss()
            advanceUntilIdle()
            previousJob.join()
            assertEquals(0, undoCalls)
        }

    @Test
    fun `showInboxRuleRunResultSnackbar attaches undo action and shows confirmation on undo success`() =
        runTest {
            val snackbarHostState = SnackbarHostState()
            val undoEntries = listOf(sampleUndoEntry("email-1"), sampleUndoEntry("email-2"))
            var receivedEntries: List<InboxRuleUndoEntry>? = null

            showInboxRuleRunResultSnackbar(
                scope = this,
                snackbarHostState = snackbarHostState,
                result = InboxRuleRunResult(matchedCount = 2, undoEntries = undoEntries),
                resolveString = ::resolveString,
                resolveQuantityString = ::resolveQuantityString,
                onUndo = { entries ->
                    receivedEntries = entries
                    Result.success(entries.size)
                },
            )
            advanceUntilIdle()

            val initial = snackbarHostState.currentSnackbarData
            assertNotNull(initial)
            assertEquals("2 messages matched", initial?.visuals?.message)
            assertEquals("Undo", initial?.visuals?.actionLabel)
            assertEquals(SnackbarDuration.Long, initial?.visuals?.duration)

            initial?.performAction()
            advanceUntilIdle()

            assertEquals(undoEntries, receivedEntries)
            val confirmation = snackbarHostState.currentSnackbarData
            assertNotNull(confirmation)
            assertEquals("Rule run undone", confirmation?.visuals?.message)
            assertNull(confirmation?.visuals?.actionLabel)
            assertEquals(SnackbarDuration.Short, confirmation?.visuals?.duration)

            confirmation?.dismiss()
            advanceUntilIdle()
        }

    @Test
    fun `showInboxRuleRunResultSnackbar shows mapped error snackbar when undo fails`() =
        runTest {
            val snackbarHostState = SnackbarHostState()
            val undoEntries = listOf(sampleUndoEntry())
            var undoCalled = false

            showInboxRuleRunResultSnackbar(
                scope = this,
                snackbarHostState = snackbarHostState,
                result = InboxRuleRunResult(matchedCount = 1, undoEntries = undoEntries),
                resolveString = ::resolveString,
                resolveQuantityString = ::resolveQuantityString,
                onUndo = {
                    undoCalled = true
                    Result.failure(MailCoreException.Storage("storage: sqlite busy"))
                },
            )
            advanceUntilIdle()

            val initial = snackbarHostState.currentSnackbarData
            assertNotNull(initial)
            assertEquals("Undo", initial?.visuals?.actionLabel)

            initial?.performAction()
            advanceUntilIdle()

            assertEquals(true, undoCalled)
            val errorSnackbar = snackbarHostState.currentSnackbarData
            assertNotNull(errorSnackbar)
            assertEquals("Storage error", errorSnackbar?.visuals?.message)
            assertNull(errorSnackbar?.visuals?.actionLabel)
            assertEquals(SnackbarDuration.Short, errorSnackbar?.visuals?.duration)

            errorSnackbar?.dismiss()
            advanceUntilIdle()
        }

    @Test
    fun `showInboxRuleRunResultSnackbar uses fallback undo error for unknown failure`() =
        runTest {
            val snackbarHostState = SnackbarHostState()
            val undoEntries = listOf(sampleUndoEntry())

            showInboxRuleRunResultSnackbar(
                scope = this,
                snackbarHostState = snackbarHostState,
                result = InboxRuleRunResult(matchedCount = 1, undoEntries = undoEntries),
                resolveString = ::resolveString,
                resolveQuantityString = ::resolveQuantityString,
                onUndo = { Result.failure(IllegalStateException("raw internal failure")) },
            )
            advanceUntilIdle()

            snackbarHostState.currentSnackbarData?.performAction()
            advanceUntilIdle()

            val errorSnackbar = snackbarHostState.currentSnackbarData
            assertNotNull(errorSnackbar)
            assertEquals("Failed to undo rule changes", errorSnackbar?.visuals?.message)
            assertEquals(SnackbarDuration.Short, errorSnackbar?.visuals?.duration)

            errorSnackbar?.dismiss()
            advanceUntilIdle()
        }
}
