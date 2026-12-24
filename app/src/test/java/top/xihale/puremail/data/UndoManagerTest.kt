package top.xihale.puremail.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UndoManagerTest {
    @Test
    fun `enqueue activates entry and undo invokes rollback before expiry`() =
        runTest {
            val manager = UndoManager(backgroundScope, defaultHoldMs = 5_000L)
            var undone = false
            var committed = false

            val entry =
                manager.enqueue(
                    message = "Archived",
                    onCommit = { committed = true },
                    onUndo = { undone = true },
                )

            assertEquals(entry, manager.activeEntry.value)

            advanceTimeBy(2_000L)
            assertTrue(manager.undo())
            assertTrue(undone)
            assertFalse(committed)
            assertNull(manager.activeEntry.value)

            advanceTimeBy(5_000L)
            assertFalse(committed)
        }

    @Test
    fun `entry auto-commits and clears after holdMs expires`() =
        runTest {
            val manager = UndoManager(backgroundScope, defaultHoldMs = 3_000L)
            var committed = false
            var undone = false

            manager.enqueue(
                message = "Moved to Trash",
                onCommit = { committed = true },
                onUndo = { undone = true },
            )
            assertNotNull(manager.activeEntry.value)

            advanceTimeBy(3_001L)
            runCurrent()

            assertNull(manager.activeEntry.value)
            assertTrue(committed)
            assertFalse(undone)
            assertFalse(manager.undo())
        }

    @Test
    fun `replacing active entry commits previous entry immediately`() =
        runTest {
            val manager = UndoManager(backgroundScope, defaultHoldMs = 5_000L)
            var firstCommitted = false
            var secondUndone = false

            manager.enqueue(
                message = "First",
                onCommit = { firstCommitted = true },
                onUndo = {},
            )
            manager.enqueue(
                message = "Second",
                onUndo = { secondUndone = true },
            )
            runCurrent()

            assertTrue(firstCommitted)
            assertEquals("Second", manager.activeEntry.value?.message)

            assertTrue(manager.undo())
            assertTrue(secondUndone)
            assertNull(manager.activeEntry.value)
        }

    @Test
    fun `commitNow executes pending commit immediately and prevents duplicate commit on timer expiry`() =
        runTest {
            val manager = UndoManager(backgroundScope, defaultHoldMs = 5_000L)
            var commitCount = 0
            var undone = false

            val entry =
                manager.enqueue(
                    message = "Sending...",
                    showProgress = true,
                    onCommit = { commitCount++ },
                    onUndo = { undone = true },
                )

            assertTrue(entry.showProgress)
            assertEquals(0, commitCount)

            manager.commitNow()
            assertEquals(1, commitCount)
            assertNull(manager.activeEntry.value)
            assertFalse(manager.undo())
            assertFalse(undone)

            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(1, commitCount)
        }
}
