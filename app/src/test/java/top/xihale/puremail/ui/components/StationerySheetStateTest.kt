package top.xihale.puremail.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
class StationerySheetStateTest {
    @Test
    fun `hide invokes performHide and completion callback when sheet becomes hidden`() =
        runTest {
            var visible = true
            var hideInvocations = 0
            var hiddenCallbacks = 0

            val state =
                StationerySheetState(
                    sheetState = null,
                    scope = this,
                    performHide = {
                        hideInvocations++
                        visible = false
                    },
                    isSheetVisible = { visible },
                )

            assertFalse(state.isDismissing)
            state.hide { hiddenCallbacks++ }
            assertTrue(state.isDismissing)

            advanceUntilIdle()

            assertEquals(1, hideInvocations)
            assertEquals(1, hiddenCallbacks)
            assertTrue(state.isDismissing)
        }

    @Test
    fun `hide ignores re-entrant calls while dismissal is already in flight`() =
        runTest {
            var visible = true
            var hideInvocations = 0
            val gate = CompletableDeferred<Unit>()
            val callbacks = mutableListOf<String>()

            val state =
                StationerySheetState(
                    sheetState = null,
                    scope = this,
                    performHide = {
                        hideInvocations++
                        gate.await()
                        visible = false
                    },
                    isSheetVisible = { visible },
                )

            state.hide { callbacks += "first" }
            state.hide { callbacks += "second" }
            state.hide { callbacks += "third" }

            assertTrue(state.isDismissing)
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, hideInvocations)
            assertEquals(listOf("first"), callbacks)
        }

    @Test
    fun `hide resets isDismissing and skips callback if sheet remains visible`() =
        runTest {
            var visible = true
            var hideInvocations = 0
            var hiddenCallbacks = 0

            val state =
                StationerySheetState(
                    sheetState = null,
                    scope = this,
                    performHide = {
                        hideInvocations++
                        // First attempt leaves sheet visible; second hides it.
                        if (hideInvocations >= 2) {
                            visible = false
                        }
                    },
                    isSheetVisible = { visible },
                )

            state.hide { hiddenCallbacks++ }
            advanceUntilIdle()

            assertEquals(1, hideInvocations)
            assertEquals(0, hiddenCallbacks)
            assertFalse(state.isDismissing)

            // Subsequent hide attempt should proceed now that isDismissing reset to false.
            state.hide { hiddenCallbacks++ }
            advanceUntilIdle()

            assertEquals(2, hideInvocations)
            assertEquals(1, hiddenCallbacks)
            assertTrue(state.isDismissing)
        }

    @Test
    fun `hide resets isDismissing if hide coroutine is cancelled while still visible`() =
        runTest {
            var visible = true
            var hiddenCallbacks = 0
            val gate = CompletableDeferred<Unit>()

            val state =
                StationerySheetState(
                    sheetState = null,
                    scope = this,
                    performHide = {
                        gate.await()
                        visible = false
                    },
                    isSheetVisible = { visible },
                )

            state.hide { hiddenCallbacks++ }
            assertTrue(state.isDismissing)

            gate.cancel("interrupted")
            advanceUntilIdle()

            assertEquals(0, hiddenCallbacks)
            assertFalse(state.isDismissing)
        }
}
