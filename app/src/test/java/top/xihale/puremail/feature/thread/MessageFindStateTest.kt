package top.xihale.puremail.feature.thread

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureNanoTime

class MessageFindStateTest {
    @Test
    fun findMatchRanges_isCaseInsensitiveAndNonOverlapping() {
        val text = "Receipt #1: receipt for RECEIPT items. aaaa"

        val receiptRanges = findMatchRanges(text, "receipt")
        assertEquals(listOf(0 until 7, 12 until 19, 24 until 31), receiptRanges)

        val overlapRanges = findMatchRanges("aaaa", "aa")
        assertEquals(listOf(0 until 2, 2 until 4), overlapRanges)

        assertTrue(findMatchRanges(text, "").isEmpty())
        assertTrue(findMatchRanges(text, "   ").isEmpty())
        assertTrue(findMatchRanges("", "receipt").isEmpty())
    }

    @Test
    fun multiMessageNavigation_wrapsForwardAndBackwardAcrossMessages() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2", "msg-3"))
        state.open()
        state.updateQuery("invoice")

        // msg-1 has 2 matches, msg-2 has 0, msg-3 has 2 -> 4 total matches
        state.updateMatchCount("msg-1", 2)
        state.updateMatchCount("msg-2", 0)
        state.updateMatchCount("msg-3", 2)

        assertEquals(4, state.totalMatches)
        assertTrue(state.hasMatches)
        assertFalse(state.isZeroMatches)
        assertEquals("1/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)
        assertEquals(0, state.activeMatchIndexFor("msg-1"))
        assertEquals(-1, state.activeMatchIndexFor("msg-3"))

        // Step forward through all 4 matches
        state.nextMatch()
        assertEquals("2/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 1), state.activeLocation)
        assertEquals(1, state.activeMatchIndexFor("msg-1"))

        state.nextMatch()
        assertEquals("3/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 0), state.activeLocation)
        assertEquals(-1, state.activeMatchIndexFor("msg-1"))
        assertEquals(0, state.activeMatchIndexFor("msg-3"))

        state.nextMatch()
        assertEquals("4/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 1), state.activeLocation)

        // Wrap around forward to first match
        state.nextMatch()
        assertEquals("1/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)

        // Wrap around backward to last match
        state.previousMatch()
        assertEquals("4/4", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 1), state.activeLocation)
    }

    @Test
    fun zeroMatchesAndQueryClearing_formatCounterAndResetState() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1"))
        state.open()
        assertEquals("", state.counterLabel)
        assertFalse(state.isZeroMatches)
        assertNull(state.activeLocation)

        state.updateQuery("missing")
        state.updateMatchCount("msg-1", 0)
        assertEquals("0/0", state.counterLabel)
        assertTrue(state.isZeroMatches)
        assertFalse(state.hasMatches)
        assertNull(state.activeLocation)

        // Stepping with zero matches stays safe
        state.nextMatch()
        state.previousMatch()
        assertEquals("0/0", state.counterLabel)

        // Clearing query hides counter
        state.updateQuery("")
        assertEquals("", state.counterLabel)
        assertFalse(state.isZeroMatches)

        // Closing resets everything
        state.updateQuery("found")
        state.updateMatchCount("msg-1", 3)
        assertEquals("1/3", state.counterLabel)
        state.close()
        assertFalse(state.isOpen)
        assertEquals("", state.query)
        assertEquals(0, state.totalMatches)
        assertEquals("", state.counterLabel)
        assertNull(state.activeLocation)
    }

    @Test
    fun updateMessageOrder_prunesRemovedMessagesAndClampsActiveIndex() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2"))
        state.open()
        state.updateQuery("order")
        state.updateMatchCount("msg-1", 1)
        state.updateMatchCount("msg-2", 2)
        state.nextMatch()
        state.nextMatch()
        assertEquals("3/3", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-2", 1), state.activeLocation)

        // Removing msg-2 prunes its matches and clamps active index to msg-1's only match
        state.updateMessageOrder(listOf("msg-1"))
        assertEquals(1, state.totalMatches)
        assertEquals("1/1", state.counterLabel)
        assertEquals(ActiveFindMatch("msg-1", 0), state.activeLocation)
    }

    @Test
    fun highlightMatches_preservesLinkAnnotationAndAppliesActiveInactiveStyles() {
        val url = "https://example.com/receipt"
        val source =
            buildAnnotatedString {
                append("View ")
                withLink(LinkAnnotation.Url(url)) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append("Receipt")
                    }
                }
                append(" or download receipt PDF")
            }

        val inactiveBg = Color(0x88FFE082)
        val activeBg = Color(0xFFFFB300)
        val activeFg = Color(0xFF1C1B1F)

        val highlighted =
            highlightMatches(
                source = source,
                query = "receipt",
                activeMatchIndex = 1,
                inactiveHighlightColor = inactiveBg,
                activeHighlightColor = activeBg,
                activeTextColor = activeFg,
            )

        assertEquals(source.text, highlighted.text)

        // LinkAnnotation must remain completely intact
        val links = highlighted.getLinkAnnotations(0, highlighted.length)
        assertEquals(1, links.size)
        assertEquals(url, (links.first().item as LinkAnnotation.Url).url)
        assertEquals(5, links.first().start)
        assertEquals(12, links.first().end)

        // Existing bold span preserved alongside the two highlight spans
        val highlightSpans =
            highlighted.spanStyles.filter {
                it.item.background == inactiveBg || it.item.background == activeBg
            }
        assertEquals(2, highlightSpans.size)

        // First match (index 0) uses inactive highlight
        assertEquals(5, highlightSpans[0].start)
        assertEquals(12, highlightSpans[0].end)
        assertEquals(inactiveBg, highlightSpans[0].item.background)

        // Second match (index 1) uses active highlight + active text color
        assertEquals(25, highlightSpans[1].start)
        assertEquals(32, highlightSpans[1].end)
        assertEquals(activeBg, highlightSpans[1].item.background)
        assertEquals(activeFg, highlightSpans[1].item.color)
    }

    @Test
    fun highlightMatchesWithPrecomputedRanges_matchesQueryOverloadAndPreservesLinks() {
        val url = "https://example.com/invoice"
        val source =
            buildAnnotatedString {
                append("Open ")
                withLink(LinkAnnotation.Url(url)) {
                    append("Invoice")
                }
                append(" #1 and invoice #2")
            }
        val inactiveBg = Color(0x88FFE082)
        val activeBg = Color(0xFFFFB300)
        val activeFg = Color(0xFF1C1B1F)

        val ranges = findMatchRanges(source.text, "invoice")
        assertEquals(listOf(5 until 12, 20 until 27), ranges)

        val fromRanges =
            highlightMatches(
                source = source,
                ranges = ranges,
                activeMatchIndex = 0,
                inactiveHighlightColor = inactiveBg,
                activeHighlightColor = activeBg,
                activeTextColor = activeFg,
            )
        val fromQuery =
            highlightMatches(
                source = source,
                query = "invoice",
                activeMatchIndex = 0,
                inactiveHighlightColor = inactiveBg,
                activeHighlightColor = activeBg,
                activeTextColor = activeFg,
            )

        assertEquals(fromQuery, fromRanges)
        assertEquals(1, fromRanges.getLinkAnnotations(0, fromRanges.length).size)
        assertSame(
            source,
            highlightMatches(
                source = source,
                ranges = emptyList(),
                activeMatchIndex = 0,
                inactiveHighlightColor = inactiveBg,
                activeHighlightColor = activeBg,
                activeTextColor = activeFg,
            ),
        )
    }

    @Test
    fun buildInactiveHighlightsAndApplyActiveHighlight_layersSingleSpanAndPreservesLinks() {
        val url = "https://example.com/receipt"
        val source =
            buildAnnotatedString {
                append("View ")
                withLink(LinkAnnotation.Url(url)) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append("Receipt")
                    }
                }
                append(" or download receipt PDF")
            }
        val inactiveBg = Color(0x88FFE082)
        val activeBg = Color(0xFFFFB300)
        val activeFg = Color(0xFF1C1B1F)

        val ranges = findMatchRanges(source.text, "receipt")
        val base = buildInactiveHighlights(source, ranges, inactiveBg)

        // Base contains existing bold span + 2 inactive highlight spans
        assertEquals(source.spanStyles.size + 2, base.spanStyles.size)

        // Inactive card (-1) returns the exact cached base instance with zero extra allocations
        val noActive = applyActiveHighlight(base, ranges, -1, activeBg, activeFg)
        assertSame(base, noActive)

        // Stepping to match 0 adds exactly one active span on top of base
        val step0 = applyActiveHighlight(base, ranges, 0, activeBg, activeFg)
        assertEquals(base.spanStyles.size + 1, step0.spanStyles.size)
        val step0Active = step0.spanStyles.last()
        assertEquals(5, step0Active.start)
        assertEquals(12, step0Active.end)
        assertEquals(activeBg, step0Active.item.background)
        assertEquals(activeFg, step0Active.item.color)

        // Stepping to match 1 adds exactly one active span on top of the same cached base
        val step1 = applyActiveHighlight(base, ranges, 1, activeBg, activeFg)
        assertEquals(base.spanStyles.size + 1, step1.spanStyles.size)
        val step1Active = step1.spanStyles.last()
        assertEquals(25, step1Active.start)
        assertEquals(32, step1Active.end)
        assertEquals(activeBg, step1Active.item.background)
        assertEquals(activeFg, step1Active.item.color)

        // LinkAnnotation stays completely intact after layering
        val links = step1.getLinkAnnotations(0, step1.length)
        assertEquals(1, links.size)
        assertEquals(url, (links.first().item as LinkAnnotation.Url).url)
        assertEquals(5, links.first().start)
        assertEquals(12, links.first().end)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun collectDebouncedFindQueries_debouncesRapidTypingAndDispatchesClearImmediately() =
        runTest {
            val inputs = MutableSharedFlow<String>(extraBufferCapacity = 16)
            var activeQuery = ""
            val dispatched = mutableListOf<String>()

            val job =
                launch {
                    collectDebouncedFindQueries(
                        textFlow = inputs,
                        currentQuery = { activeQuery },
                        onDispatchQuery = { next ->
                            activeQuery = next
                            dispatched.add(next)
                        },
                        debounceMillis = FIND_QUERY_DEBOUNCE_MS,
                    )
                }
            runCurrent()

            // Rapid keystrokes collapse into a single debounced dispatch after 150 ms
            inputs.emit("r")
            advanceTimeBy(50L)
            inputs.emit("re")
            advanceTimeBy(50L)
            inputs.emit("rec")
            advanceTimeBy(149L)
            runCurrent()
            assertTrue(dispatched.isEmpty())

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf("rec"), dispatched)

            // Clearing dispatches empty query immediately without waiting 150 ms
            inputs.emit("")
            runCurrent()
            assertEquals(listOf("rec", ""), dispatched)

            // Typing then clearing before 150 ms cancels the pending debounced query
            inputs.emit("inv")
            advanceTimeBy(80L)
            inputs.emit("")
            advanceTimeBy(200L)
            runCurrent()
            assertEquals(listOf("rec", ""), dispatched)

            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun flushOrAdvanceFindQuery_flushesPendingQueryImmediatelyAndAdvancesWhenSynced() =
        runTest {
            val inputs = MutableSharedFlow<String>(extraBufferCapacity = 16)
            var activeQuery = ""
            val dispatched = mutableListOf<String>()
            var nextCalls = 0

            val job =
                launch {
                    collectDebouncedFindQueries(
                        textFlow = inputs,
                        currentQuery = { activeQuery },
                        onDispatchQuery = { next ->
                            activeQuery = next
                            dispatched.add(next)
                        },
                        debounceMillis = FIND_QUERY_DEBOUNCE_MS,
                    )
                }
            runCurrent()

            inputs.emit("invoice")
            advanceTimeBy(40L)
            runCurrent()
            assertTrue(dispatched.isEmpty())

            // IME Search flushes pending query immediately without calling onNext
            val flushed =
                flushOrAdvanceFindQuery(
                    inputText = "invoice",
                    currentQuery = activeQuery,
                    hasMatches = true,
                    onDispatchQuery = { next ->
                        activeQuery = next
                        dispatched.add(next)
                    },
                    onNext = { nextCalls += 1 },
                )
            assertTrue(flushed)
            assertEquals(listOf("invoice"), dispatched)
            assertEquals(0, nextCalls)

            // When the 150 ms debounce timer finishes, it must not double-emit
            advanceTimeBy(200L)
            runCurrent()
            assertEquals(listOf("invoice"), dispatched)

            // Pressing IME Search again when synced advances to next match
            val flushedAgain =
                flushOrAdvanceFindQuery(
                    inputText = "invoice",
                    currentQuery = activeQuery,
                    hasMatches = true,
                    onDispatchQuery = { next ->
                        activeQuery = next
                        dispatched.add(next)
                    },
                    onNext = { nextCalls += 1 },
                )
            assertFalse(flushedAgain)
            assertEquals(1, nextCalls)

            job.cancel()
        }

    @Test
    fun benchmark_cachedRangeActiveOverlayBeatsBaselineDoubleScanOnLongBodyAndThread() {
        val paragraph =
            "Quarterly receipt summary for order #48219: please keep this receipt for accounting " +
                "and reimbursement verification across all engineering departments.\n"
        val longBodyText =
            buildString(52_000) {
                while (length < 50_000) {
                    append(paragraph)
                }
            }
        val longSource = AnnotatedString(longBodyText)
        val query = "receipt"
        val inactiveBg = Color(0x88FFE082)
        val activeBg = Color(0xFFFFB300)
        val activeFg = Color(0xFF1C1B1F)
        val steps = 40

        // Warm up JIT
        val warmupRanges = findMatchRanges(longSource.text, query)
        val warmupBase = buildInactiveHighlights(longSource, warmupRanges, inactiveBg)
        repeat(5) { step ->
            highlightMatches(longSource, query, step, inactiveBg, activeBg, activeFg)
            applyActiveHighlight(warmupBase, warmupRanges, step, activeBg, activeFg)
        }

        // Single 50 KB message: baseline double-scan vs cached-base single-span overlay
        var baselineCheckSum = 0
        val baselineSingleMsgNanos =
            measureNanoTime {
                repeat(steps) { step ->
                    val count = findMatchRanges(longSource.text, query).size
                    val highlighted = highlightMatches(longSource, query, step % count, inactiveBg, activeBg, activeFg)
                    baselineCheckSum += highlighted.spanStyles.size
                }
            }

        var optimizedCheckSum = 0
        val precomputedRanges = findMatchRanges(longSource.text, query)
        val cachedBase = buildInactiveHighlights(longSource, precomputedRanges, inactiveBg)
        val optimizedSingleMsgNanos =
            measureNanoTime {
                repeat(steps) { step ->
                    val highlighted =
                        applyActiveHighlight(
                            baseHighlighted = cachedBase,
                            ranges = precomputedRanges,
                            activeMatchIndex = step % precomputedRanges.size,
                            activeHighlightColor = activeBg,
                            activeTextColor = activeFg,
                        )
                    optimizedCheckSum += highlighted.spanStyles.size
                }
            }

        // 10-message thread: baseline re-evaluates all 10 cards per step vs isolated active card only
        val threadBodies =
            List(10) { idx ->
                AnnotatedString(
                    buildString(6_000) {
                        append("Message #$idx header.\n")
                        while (length < 5_000) {
                            append(paragraph)
                        }
                    },
                )
            }
        val threadRanges = threadBodies.map { findMatchRanges(it.text, query) }
        val threadBases =
            threadBodies.mapIndexed { idx, body ->
                buildInactiveHighlights(body, threadRanges[idx], inactiveBg)
            }

        val baselineThreadNanos =
            measureNanoTime {
                repeat(steps) { step ->
                    val activeCard = step % threadBodies.size
                    threadBodies.forEachIndexed { idx, body ->
                        val localIdx = if (idx == activeCard) step % threadRanges[idx].size else -1
                        findMatchRanges(body.text, query).size
                        highlightMatches(body, query, localIdx, inactiveBg, activeBg, activeFg)
                    }
                }
            }

        val optimizedThreadNanos =
            measureNanoTime {
                repeat(steps) { step ->
                    val activeCard = step % threadBodies.size
                    applyActiveHighlight(
                        baseHighlighted = threadBases[activeCard],
                        ranges = threadRanges[activeCard],
                        activeMatchIndex = step % threadRanges[activeCard].size,
                        activeHighlightColor = activeBg,
                        activeTextColor = activeFg,
                    )
                }
            }

        println(
            "ThreadFindBenchmark 50KB ($steps steps, ${precomputedRanges.size} matches): " +
                "baseline=${baselineSingleMsgNanos / 1_000_000.0} ms, " +
                "optimized=${optimizedSingleMsgNanos / 1_000_000.0} ms",
        )
        println(
            "ThreadFindBenchmark 10-msg thread ($steps steps): " +
                "baseline=${baselineThreadNanos / 1_000_000.0} ms, " +
                "optimized=${optimizedThreadNanos / 1_000_000.0} ms",
        )

        assertTrue(precomputedRanges.size > 100)
        assertTrue(baselineCheckSum > 0)
        assertTrue(optimizedCheckSum > 0)
        assertTrue(
            "Expected cached single-span overlay ($optimizedSingleMsgNanos ns) to be faster than baseline ($baselineSingleMsgNanos ns)",
            optimizedSingleMsgNanos < baselineSingleMsgNanos,
        )
        assertTrue(
            "Expected isolated card overlay ($optimizedThreadNanos ns) to be faster than 10-card baseline ($baselineThreadNanos ns)",
            optimizedThreadNanos < baselineThreadNanos,
        )
    }

    @Test
    fun modelAndLiveMatchCounts_reconcileWithLivePrecedenceAndPreserveOffScreenCounts() {
        val state = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2", "msg-3"))
        state.open()
        state.updateQuery("invoice")

        // Model counts index collapsed/folded/off-screen messages immediately.
        state.updateModelMatchCounts(mapOf("msg-1" to 2, "msg-2" to 1, "msg-3" to 3))
        assertEquals(6, state.totalMatches)
        assertEquals(2, state.matchCountFor("msg-1"))
        assertEquals(1, state.matchCountFor("msg-2"))
        assertEquals(3, state.matchCountFor("msg-3"))
        assertEquals("1/6", state.counterLabel)
        assertEquals(1, state.activeMatchNumber)

        // Live renderer count overrides model count for that card while keeping off-screen counts intact.
        state.updateMatchCount("msg-1", 4)
        assertEquals(8, state.totalMatches)
        assertEquals(4, state.matchCountFor("msg-1"))
        assertEquals(1, state.matchCountFor("msg-2"))
        assertEquals(3, state.matchCountFor("msg-3"))

        // Updating model counts again still preserves the live override for msg-1.
        state.updateModelMatchCounts(mapOf("msg-1" to 2, "msg-2" to 2, "msg-3" to 3))
        assertEquals(9, state.totalMatches)
        assertEquals(4, state.matchCountFor("msg-1"))
        assertEquals(2, state.matchCountFor("msg-2"))
    }

    @Test
    fun messageFindStateSaver_roundTripsOpenQueryAndActiveIndexAcrossIncrementalCounts() {
        val original = MessageFindState(initialMessageOrder = listOf("msg-1", "msg-2", "msg-3"))
        original.open()
        original.updateQuery("receipt")
        original.updateModelMatchCounts(mapOf("msg-1" to 2, "msg-2" to 2, "msg-3" to 2))
        // Advance to 5th match (index 4 -> msg-3 localIndex 0)
        repeat(4) { original.nextMatch() }
        assertEquals("5/6", original.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 0), original.activeLocation)

        val saver = messageFindStateSaver(initialMessageOrder = emptyList())
        val saved =
            with(saver) {
                androidx.compose.runtime.saveable
                    .SaverScope { true }
                    .save(original)
            }
        val restored = saver.restore(saved!!)!!

        assertTrue(restored.isOpen)
        assertEquals("receipt", restored.query)

        // Message order arrives first, then partial counts arrive incrementally.
        restored.updateMessageOrder(listOf("msg-1", "msg-2", "msg-3"))
        restored.updateModelMatchCounts(mapOf("msg-1" to 2))
        // Clamped temporarily to available matches, but pending restored index is still tracked.
        assertEquals("2/2", restored.counterLabel)

        // Once remaining messages finish indexing, the saved 5th match is restored.
        restored.updateModelMatchCounts(mapOf("msg-1" to 2, "msg-2" to 2, "msg-3" to 2))
        assertEquals("5/6", restored.counterLabel)
        assertEquals(ActiveFindMatch("msg-3", 0), restored.activeLocation)
    }

    @Test
    fun computeFindMatchScrollOffsetPx_andShouldScrollToFindMatch() {
        assertEquals(0, computeFindMatchScrollOffsetPx(matchOffsetInItemPx = 10, topMarginPx = 48))
        assertEquals(202, computeFindMatchScrollOffsetPx(matchOffsetInItemPx = 250, topMarginPx = 48))
        assertEquals(0, computeFindMatchScrollOffsetPx(matchOffsetInItemPx = -5, topMarginPx = 24))

        // Match already comfortably inside visible band -> no scroll needed.
        assertFalse(
            shouldScrollToFindMatch(
                itemOffsetPx = 20,
                matchOffsetInItemPx = 100,
                viewportHeightPx = 800,
                topMarginPx = 48,
                bottomMarginPx = 96,
            ),
        )
        // Match clipped near top below find bar -> scroll needed.
        assertTrue(
            shouldScrollToFindMatch(
                itemOffsetPx = -80,
                matchOffsetInItemPx = 100,
                viewportHeightPx = 800,
                topMarginPx = 48,
                bottomMarginPx = 96,
            ),
        )
        // Match near bottom edge -> scroll needed.
        assertTrue(
            shouldScrollToFindMatch(
                itemOffsetPx = 640,
                matchOffsetInItemPx = 100,
                viewportHeightPx = 800,
                topMarginPx = 48,
                bottomMarginPx = 96,
            ),
        )
    }
}
