package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.RemoteSearchResult
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.search.SearchDatePreset
import top.xihale.puremail.feature.search.SearchPhase
import top.xihale.puremail.feature.search.SearchScope
import top.xihale.puremail.feature.search.SearchViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun instantSearchFindsMatchingMessagesAndTracksRecentQueries() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)

            vm.onQueryChange("Cerulean")
            advanceTimeBy(250L)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.results
                    .any { it.email.id == "101" },
            )

            vm.submitQuery("flight")
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.results
                    .any { it.email.id == "103" },
            )
            assertEquals(listOf("flight"), vm.uiState.value.recentQueries)

            vm.clearQuery()
            assertEquals("", vm.uiState.value.query)
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )
        }

    @Test
    fun mailboxScopeRestrictsSearchResults() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings, initialMailboxId = "11")
            vm.submitQuery("Architecture")
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.results
                    .all { it.mailboxId == "11" },
            )

            vm.submitQuery("Cerulean")
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )
        }

    @Test
    fun filterChipsStaySyncedWithStructuredOperatorsAndFilterResults() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)

            vm.toggleHasAttachment()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.filters.hasAttachment)
            assertTrue(
                vm.uiState.value.query
                    .contains("has:attachment"),
            )
            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.results
                    .all { it.email.hasAttachment },
            )

            vm.toggleUnread()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.filters.isUnread)
            assertTrue(
                vm.uiState.value.results
                    .all { it.email.hasAttachment && !it.email.isSeen },
            )

            vm.setFromFilter("swiss")
            advanceUntilIdle()
            assertEquals("swiss", vm.uiState.value.filters.from)
            assertEquals(
                listOf("103"),
                vm.uiState.value.results
                    .map { it.email.id },
            )

            vm.applyDatePreset(SearchDatePreset.LAST_7_DAYS)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.filters.hasDateFilter)
            assertNotNull(vm.uiState.value.filters.afterDate)

            // Removing filters via toggles keeps query and chip state synchronized.
            vm.applyDatePreset(null)
            vm.setFromFilter(null)
            vm.toggleUnread()
            vm.toggleHasAttachment()
            advanceUntilIdle()
            val clearedFilters = vm.uiState.value.filters
            assertNull(clearedFilters.from)
            assertNull(clearedFilters.to)
            assertFalse(clearedFilters.hasAttachment)
            assertFalse(clearedFilters.isUnread)
            assertFalse(clearedFilters.hasDateFilter)
            assertEquals("", vm.uiState.value.query)
        }

    @Test
    fun searchOnServerMergesRemoteMatchesReportsPartialFailuresAndPreservesLocalOnError() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val remoteEmail =
                EmailSummary(
                    id = "901",
                    accountId = "1",
                    threadId = "901",
                    subject = "Older flight invoice archive",
                    from = listOf(Address("Swiss Air", "receipts@swiss.example")),
                    to = listOf(Address("Alex Mercer", "alex@openmailbox.dev")),
                    preview = "Archived flight receipt from last year.",
                    receivedAt = 1_765_850_000_000.0 - 86_400_000.0 * 90,
                    isSeen = true,
                    hasAttachment = true,
                )
            gateway.seedRemoteOnlyEmail(remoteEmail, mailboxId = "1")
            gateway.remoteSearchFailedAccounts = listOf("work@soluce.io")

            val vm = SearchViewModel(repo, settings)
            vm.submitQuery("flight")
            advanceUntilIdle()
            assertEquals(
                listOf("103"),
                vm.uiState.value.results
                    .map { it.email.id },
            )

            vm.searchOnServer()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.remoteSearchDone)
            assertEquals(1, vm.uiState.value.remoteFetchedCount)
            assertEquals(listOf("work@soluce.io"), vm.uiState.value.remoteFailedAccounts)
            assertEquals(
                listOf("103", "901"),
                vm.uiState.value.results
                    .map { it.email.id },
            )

            // Offline / transport error should preserve already-displayed local results
            // and map the error through UserFacingErrorMapper instead of exposing raw text.
            gateway.remoteSearchError = IllegalStateException("raw FFI secret=token123")
            vm.onQueryChange("Cerulean")
            advanceTimeBy(250L)
            advanceUntilIdle()
            val localIdsBeforeRemoteError =
                vm.uiState.value.results
                    .map { it.email.id }
            assertTrue(localIdsBeforeRemoteError.isNotEmpty())

            vm.searchOnServer()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isSearchingRemote)
            assertFalse(vm.uiState.value.remoteSearchDone)
            assertEquals(R.string.search_remote_failed, vm.uiState.value.remoteErrorResId)
            assertEquals(
                localIdsBeforeRemoteError,
                vm.uiState.value.results
                    .map { it.email.id },
            )

            // Typed MailCoreException.Network maps to localized R.string.error_network.
            gateway.remoteSearchError = MailCoreException.Network("tcp reset")
            vm.searchOnServer()
            advanceUntilIdle()
            assertEquals(R.string.error_network, vm.uiState.value.remoteErrorResId)
            assertEquals(
                localIdsBeforeRemoteError,
                vm.uiState.value.results
                    .map { it.email.id },
            )
        }

    @Test
    fun recentSearchHistoryPersistsAcrossViewModelInstancesAndSupportsRemoveAndClear() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val firstVm = SearchViewModel(repo, settings)
            firstVm.submitQuery("flight")
            advanceUntilIdle()
            firstVm.submitQuery("from:swiss has:attachment")
            advanceUntilIdle()
            assertEquals(
                listOf("from:swiss has:attachment", "flight"),
                firstVm.uiState.value.recentQueries,
            )

            // A newly created SearchViewModel hydrates the same persisted history.
            val secondVm = SearchViewModel(repo, settings)
            advanceUntilIdle()
            assertEquals(
                listOf("from:swiss has:attachment", "flight"),
                secondVm.uiState.value.recentQueries,
            )

            secondVm.removeRecentQuery("flight")
            advanceUntilIdle()
            assertEquals(listOf("from:swiss has:attachment"), secondVm.uiState.value.recentQueries)

            secondVm.clearRecentQueries()
            advanceUntilIdle()
            assertTrue(
                secondVm.uiState.value.recentQueries
                    .isEmpty(),
            )
            assertTrue(
                settings.settings.value.recentSearchQueries
                    .isEmpty(),
            )
        }

    @Test
    fun searchFailureSetsErrorPreservesPriorResultsAndRetryRecovers() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldFail = true
            var failWithBlankMessage = false
            val flakyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        if (shouldFail) {
                            throw RuntimeException(if (failWithBlankMessage) "" else "FTS index unavailable")
                        }
                        return delegate.search(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)

            // Failure with empty results sets errorMessage
            vm.submitQuery("Cerulean")
            advanceUntilIdle()
            assertEquals(SearchPhase.ERROR, vm.uiState.value.phase)
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.search_failed, vm.uiState.value.errorMessageResId)

            // Retry succeeds and clears error
            shouldFail = false
            vm.submitQuery()
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageResId)

            // Failure with stale results preserves results and uses localized fallback for blank message
            shouldFail = true
            failWithBlankMessage = true
            vm.submitQuery("flight")
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.search_failed, vm.uiState.value.errorMessageResId)

            // Dismissing error clears error fields without wiping results
            vm.clearError()
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageResId)
            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )
        }

    @Test
    fun mailboxChangesSilentlyRefreshActiveSearchWithoutSpinnerOrClearingRemoteMeta() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val remoteEmail =
                EmailSummary(
                    id = "905",
                    accountId = "1",
                    threadId = "905",
                    subject = "Older flight receipt",
                    from = listOf(Address("Swiss Air", "receipts@swiss.example")),
                    to = listOf(Address("Alex Mercer", "alex@openmailbox.dev")),
                    preview = "Flight receipt",
                    receivedAt = System.currentTimeMillis().toDouble() - 86_400_000.0 * 60,
                    isSeen = true,
                    hasAttachment = false,
                )
            gateway.seedRemoteOnlyEmail(remoteEmail, mailboxId = "1")

            val vm = SearchViewModel(repo, settings, initialMailboxId = "1")
            vm.submitQuery("flight")
            advanceUntilIdle()
            val initialHit =
                vm.uiState.value.results
                    .first { it.email.id == "103" }
            assertFalse(initialHit.email.isSeen)

            vm.searchOnServer()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.remoteSearchDone)
            assertEquals(1, vm.uiState.value.remoteFetchedCount)

            // Track SearchPhase transitions during silent refresh.
            val observedPhases = mutableListOf<SearchPhase>()
            val collector =
                backgroundScope.launch {
                    vm.uiState.collect { observedPhases += it.phase }
                }
            advanceUntilIdle()
            observedPhases.clear()

            // Mark thread 103 as read via MailRepository -> emits mailboxChanges.
            repo.setThreadKeywords(
                mailboxId = "1",
                threadId = initialHit.email.threadId,
                add = listOf(Keyword.SEEN),
                remove = emptyList(),
            )
            advanceTimeBy(120L)
            advanceUntilIdle()

            val updatedHit =
                vm.uiState.value.results
                    .first { it.email.id == "103" }
            assertTrue(updatedHit.email.isSeen)
            assertTrue(SearchPhase.LOADING_INITIAL !in observedPhases)
            assertTrue(SearchPhase.REFRESHING !in observedPhases)
            assertTrue(vm.uiState.value.remoteSearchDone)
            assertEquals(1, vm.uiState.value.remoteFetchedCount)

            // Archive thread 103 out of scoped mailbox "1" -> disappears from scoped results.
            repo.moveThreadWithUndo(
                mailboxId = "1",
                threadId = initialHit.email.threadId,
                destination = Destination.Archive,
            )
            advanceTimeBy(120L)
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.results
                    .none { it.email.id == "103" },
            )
            assertTrue(SearchPhase.LOADING_INITIAL !in observedPhases)
            assertTrue(SearchPhase.REFRESHING !in observedPhases)
            assertTrue(vm.uiState.value.remoteSearchDone)
            assertEquals(1, vm.uiState.value.remoteFetchedCount)

            collector.cancel()
        }

    @Test
    fun searchOnServerDeduplicatesAndSortsMergedHitsByReceivedAtDescendingWithIdTieBreaker() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val localEmail =
                EmailSummary(
                    id = "200",
                    accountId = "1",
                    threadId = "200",
                    subject = "Quarterly sync",
                    from = listOf(Address("Alice", "alice@example.com")),
                    to = listOf(Address("Alex", "alex@example.com")),
                    preview = "Local hit",
                    receivedAt = 2_000.0,
                    isSeen = true,
                    hasAttachment = false,
                )
            val newerRemote = localEmail.copy(id = "300", threadId = "300", receivedAt = 3_000.0)
            val tiedRemoteA = localEmail.copy(id = "150", threadId = "150", receivedAt = 2_000.0)
            val olderRemote = localEmail.copy(id = "100", threadId = "100", receivedAt = 1_000.0)
            val duplicateLocal = localEmail.copy(id = "200", threadId = "200", receivedAt = 2_000.0)

            val customGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> = listOf(SearchHit(email = localEmail, mailboxId = "1"))

                    override suspend fun searchRemote(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): RemoteSearchResult =
                        RemoteSearchResult(
                            hits =
                                listOf(
                                    SearchHit(email = olderRemote, mailboxId = "1"),
                                    SearchHit(email = duplicateLocal, mailboxId = "1"),
                                    SearchHit(email = newerRemote, mailboxId = "1"),
                                    SearchHit(email = tiedRemoteA, mailboxId = "1"),
                                ),
                            fetchedCount = 3,
                            failedAccounts = emptyList(),
                        )
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = customGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            vm.submitQuery("Quarterly")
            advanceUntilIdle()
            assertEquals(
                listOf("200"),
                vm.uiState.value.results
                    .map { it.email.id },
            )

            vm.searchOnServer()
            advanceUntilIdle()
            // Expected order: 300 (3000.0), 150 (2000.0, id "150" < "200"), 200 (2000.0), 100 (1000.0)
            assertEquals(
                listOf("300", "150", "200", "100"),
                vm.uiState.value.results
                    .map { it.email.id },
            )
        }

    @Test
    fun mailboxChangesIgnoredWhileRemoteSearchIsInFlight() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val remoteGate = CompletableDeferred<RemoteSearchResult>()
            var localSearchCalls = 0
            val gatedGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localSearchCalls += 1
                        return delegate.search(query, limit, mailboxIds)
                    }

                    override suspend fun searchRemote(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): RemoteSearchResult = remoteGate.await()
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gatedGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            vm.submitQuery("flight")
            advanceUntilIdle()
            val callsAfterSubmit = localSearchCalls

            vm.searchOnServer()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isSearchingRemote)

            // Trigger a mailbox change while remote search is active.
            repo.setThreadKeywords(
                mailboxId = "1",
                threadId = "103",
                add = listOf(Keyword.SEEN),
                remove = emptyList(),
            )
            advanceTimeBy(120L)
            advanceUntilIdle()

            // No silent local search should have run while isSearchingRemote is true.
            assertEquals(callsAfterSubmit, localSearchCalls)

            remoteGate.complete(RemoteSearchResult(hits = emptyList(), fetchedCount = 0, failedAccounts = emptyList()))
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isSearchingRemote)
        }

    @Test
    fun incrementalQueryTransitionsThroughDebouncingLoadingInitialAndRefreshingWithoutClearingPriorResults() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var searchGate: CompletableDeferred<List<SearchHit>>? = null
            val gatedGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> = searchGate?.await() ?: delegate.search(query, limit, mailboxIds)
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gatedGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            assertEquals(SearchPhase.IDLE, vm.uiState.value.phase)
            assertNull(vm.uiState.value.completedQuery)

            // Typing first character enters DEBOUNCING immediately without flashing EMPTY.
            val firstGate = CompletableDeferred<List<SearchHit>>()
            searchGate = firstGate
            vm.onQueryChange("C")
            assertEquals(SearchPhase.DEBOUNCING, vm.uiState.value.phase)
            assertNull(vm.uiState.value.completedQuery)

            // Still DEBOUNCING before 180ms elapses.
            advanceTimeBy(100L)
            assertEquals(SearchPhase.DEBOUNCING, vm.uiState.value.phase)

            // Once debounce fires with empty results, transitions to LOADING_INITIAL.
            advanceTimeBy(100L)
            assertEquals(SearchPhase.LOADING_INITIAL, vm.uiState.value.phase)

            val firstHits = delegate.search(query = "Cerulean", limit = 50, mailboxIds = emptyList())
            assertTrue(firstHits.isNotEmpty())
            firstGate.complete(firstHits)
            advanceUntilIdle()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            assertEquals("C", vm.uiState.value.completedQuery)
            assertEquals(
                firstHits.map { it.email.id },
                vm.uiState.value.results
                    .map { it.email.id },
            )

            // Typing additional characters while results exist enters REFRESHING and keeps prior results.
            val secondGate = CompletableDeferred<List<SearchHit>>()
            searchGate = secondGate
            vm.onQueryChange("Cerulean ")
            assertEquals(SearchPhase.REFRESHING, vm.uiState.value.phase)
            assertEquals(
                firstHits.map { it.email.id },
                vm.uiState.value.results
                    .map { it.email.id },
            )

            advanceTimeBy(200L)
            assertEquals(SearchPhase.REFRESHING, vm.uiState.value.phase)
            assertEquals(
                firstHits.map { it.email.id },
                vm.uiState.value.results
                    .map { it.email.id },
            )

            secondGate.complete(firstHits)
            advanceUntilIdle()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            assertEquals("Cerulean", vm.uiState.value.completedQuery)

            // Clearing query resets to IDLE and clears completedQuery.
            vm.onQueryChange("   ")
            assertEquals(SearchPhase.IDLE, vm.uiState.value.phase)
            assertNull(vm.uiState.value.completedQuery)
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )
        }

    @Test
    fun emptyCompletionSetsPhaseAndCompletedQueryAndRemoteSearchTransitionsToResults() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val remoteOnly =
                EmailSummary(
                    id = "990",
                    accountId = "1",
                    threadId = "990",
                    subject = "Zephyr quarterly report",
                    from = listOf(Address("Ops", "ops@example.com")),
                    to = listOf(Address("Alex Mercer", "alex@openmailbox.dev")),
                    preview = "Remote-only match",
                    receivedAt = 1_765_850_000_000.0,
                    isSeen = true,
                    hasAttachment = false,
                )
            gateway.seedRemoteOnlyEmail(remoteOnly, mailboxId = "1")

            val vm = SearchViewModel(repo, settings)
            vm.onQueryChange("  Zephyr  ")
            assertEquals(SearchPhase.DEBOUNCING, vm.uiState.value.phase)

            advanceTimeBy(200L)
            advanceUntilIdle()
            assertEquals(SearchPhase.EMPTY, vm.uiState.value.phase)
            assertEquals("Zephyr", vm.uiState.value.completedQuery)
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )

            // Searching on server when local was EMPTY transitions to RESULTS if remote hits arrive.
            vm.searchOnServer()
            advanceUntilIdle()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            assertEquals("Zephyr", vm.uiState.value.completedQuery)
            assertEquals(
                listOf("990"),
                vm.uiState.value.results
                    .map { it.email.id },
            )
        }

    @Test
    fun errorPhaseRecoveryAndClearErrorPreserveResultsStateMachine() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldFail = true
            val flakyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        if (shouldFail) throw RuntimeException("search boom")
                        return delegate.search(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            vm.submitQuery("Cerulean")
            advanceUntilIdle()
            assertEquals(SearchPhase.ERROR, vm.uiState.value.phase)
            assertEquals("Cerulean", vm.uiState.value.completedQuery)

            shouldFail = false
            vm.submitQuery()
            advanceUntilIdle()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            assertEquals("Cerulean", vm.uiState.value.completedQuery)

            shouldFail = true
            vm.submitQuery("flight")
            advanceUntilIdle()
            assertEquals(SearchPhase.ERROR, vm.uiState.value.phase)
            assertTrue(
                vm.uiState.value.results
                    .isNotEmpty(),
            )

            vm.clearError()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            assertNull(vm.uiState.value.errorMessageResId)
        }

    @Test
    fun silentMailboxRefreshNeverEntersLoadingOrRefreshingPhases() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings, initialMailboxId = "1")
            vm.submitQuery("flight")
            advanceUntilIdle()
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)

            val observedPhases = mutableListOf<SearchPhase>()
            val collector =
                backgroundScope.launch {
                    vm.uiState.collect { observedPhases += it.phase }
                }
            advanceUntilIdle()
            observedPhases.clear()

            val hit =
                vm.uiState.value.results
                    .first { it.email.id == "103" }
            repo.setThreadKeywords(
                mailboxId = "1",
                threadId = hit.email.threadId,
                add = listOf(Keyword.SEEN),
                remove = emptyList(),
            )
            advanceTimeBy(120L)
            advanceUntilIdle()

            assertTrue(SearchPhase.LOADING_INITIAL !in observedPhases)
            assertTrue(SearchPhase.REFRESHING !in observedPhases)
            assertEquals(SearchPhase.RESULTS, vm.uiState.value.phase)
            collector.cancel()
        }

    @Test
    fun consumeInitialFocusRequestReturnsTrueOnlyOnceWhenQueryIsBlank() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val freshVm = SearchViewModel(repo, settings)
            assertTrue(freshVm.consumeInitialFocusRequest())
            // Subsequent re-entries (e.g. returning from ThreadPagerScreen) must not re-focus.
            assertFalse(freshVm.consumeInitialFocusRequest())

            freshVm.submitQuery("flight")
            advanceUntilIdle()
            assertFalse(freshVm.consumeInitialFocusRequest())

            // A ViewModel that already has a non-blank query must not request initial focus.
            val activeQueryVm = SearchViewModel(repo, settings)
            activeQueryVm.onQueryChange("flight")
            assertFalse(activeQueryVm.consumeInitialFocusRequest())
        }

    @Test
    fun unifiedRoleScopePassesAllMatchingMailboxIdsForLocalAndRemoteSearchAndClearsOnAllMail() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val localCalls = mutableListOf<Pair<String, List<String>>>()
            val remoteCalls = mutableListOf<Pair<String, List<String>>>()
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localCalls += query to mailboxIds
                        return delegate.search(query, limit, mailboxIds)
                    }

                    override suspend fun searchRemote(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): RemoteSearchResult {
                        remoteCalls += query to mailboxIds
                        return delegate.searchRemote(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val expectedSentIds =
                repo.mailboxes.value
                    .filter { it.role == MailboxRole.SENT }
                    .map { it.id }
            assertTrue("Expected seeded SENT mailboxes across accounts", expectedSentIds.isNotEmpty())

            val sentVm =
                SearchViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = SearchScope.UnifiedRole(MailboxRole.SENT),
                )
            sentVm.submitQuery("report")
            advanceUntilIdle()
            assertEquals("report" to expectedSentIds, localCalls.last())

            sentVm.searchOnServer()
            advanceUntilIdle()
            assertEquals("report" to expectedSentIds, remoteCalls.last())

            // Switching to AllMail clears the role mailbox filter.
            sentVm.setSearchScope(SearchScope.AllMail)
            advanceUntilIdle()
            assertEquals(SearchScope.AllMail, sentVm.uiState.value.scope)
            assertEquals("report" to emptyList<String>(), localCalls.last())

            val expectedDraftsIds =
                repo.mailboxes.value
                    .filter { it.role == MailboxRole.DRAFTS }
                    .map { it.id }
            assertTrue("Expected seeded DRAFTS mailboxes", expectedDraftsIds.isNotEmpty())

            val draftsVm =
                SearchViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = SearchScope.UnifiedRole(MailboxRole.DRAFTS),
                )
            draftsVm.submitQuery("draft")
            advanceUntilIdle()
            assertEquals("draft" to expectedDraftsIds, localCalls.last())

            draftsVm.searchOnServer()
            advanceUntilIdle()
            assertEquals("draft" to expectedDraftsIds, remoteCalls.last())
        }

    @Test
    fun unifiedRoleScopeWithNoMatchingMailboxesDoesNotFallbackToUnscopedSearch() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = false)
            var localCallCount = 0
            var remoteCallCount = 0
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localCallCount += 1
                        return delegate.search(query, limit, mailboxIds)
                    }

                    override suspend fun searchRemote(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): RemoteSearchResult {
                        remoteCallCount += 1
                        return delegate.searchRemote(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm =
                SearchViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = SearchScope.UnifiedRole(MailboxRole.DRAFTS),
                )
            vm.submitQuery("invoice")
            advanceUntilIdle()
            assertEquals(0, localCallCount)
            assertEquals(SearchPhase.EMPTY, vm.uiState.value.phase)
            assertTrue(
                vm.uiState.value.results
                    .isEmpty(),
            )

            vm.searchOnServer()
            advanceUntilIdle()
            assertEquals(0, remoteCallCount)
            assertTrue(vm.uiState.value.remoteSearchDone)
        }

    @Test
    fun unifiedStarredScopeAppliesIsStarredToLocalAndRemoteQueriesWithoutDuplicatingTokens() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val localCalls = mutableListOf<Pair<String, List<String>>>()
            val remoteCalls = mutableListOf<Pair<String, List<String>>>()
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localCalls += query to mailboxIds
                        return delegate.search(query, limit, mailboxIds)
                    }

                    override suspend fun searchRemote(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): RemoteSearchResult {
                        remoteCalls += query to mailboxIds
                        return delegate.searchRemote(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm =
                SearchViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialScope = SearchScope.UnifiedStarred,
                )

            vm.submitQuery("Cerulean")
            advanceUntilIdle()
            assertEquals("Cerulean", vm.uiState.value.query)
            assertEquals("Cerulean is:starred" to emptyList<String>(), localCalls.last())
            assertTrue(
                vm.uiState.value.results
                    .all { it.email.isFlagged },
            )

            vm.searchOnServer()
            advanceUntilIdle()
            assertEquals("Cerulean is:starred" to emptyList<String>(), remoteCalls.last())

            // Toggling another filter chip must not inject is:starred into the visible query.
            vm.toggleHasAttachment()
            advanceUntilIdle()
            assertEquals("Cerulean has:attachment", vm.uiState.value.query)
            assertEquals("Cerulean has:attachment is:starred" to emptyList<String>(), localCalls.last())

            // Explicit is:starred in user query is not duplicated.
            vm.submitQuery("Cerulean is:starred")
            advanceUntilIdle()
            assertEquals("Cerulean is:starred" to emptyList<String>(), localCalls.last())

            // Switching to AllMail drops the implicit is:starred filter.
            vm.submitQuery("flight")
            advanceUntilIdle()
            assertEquals("flight is:starred" to emptyList<String>(), localCalls.last())

            vm.setSearchScope(SearchScope.AllMail)
            advanceUntilIdle()
            assertEquals("flight" to emptyList<String>(), localCalls.last())
        }

    @Test
    fun applySearchFiltersRunsSingleSearchPassUpdatesBadgeCountAndResetPreservesFreeText() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val localCalls = mutableListOf<Pair<String, List<String>>>()
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localCalls += query to mailboxIds
                        return delegate.search(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            assertEquals(0, vm.uiState.value.activeFilterCount)

            vm.submitQuery("quarterly \"final draft\"")
            advanceUntilIdle()
            val callsBeforeBatch = localCalls.size

            val afterDate = java.time.LocalDate.of(2026, 3, 1)
            val beforeDate = java.time.LocalDate.of(2026, 3, 14)
            vm.applySearchFilters(
                scope = SearchScope.SingleMailbox("1"),
                accountId = "acc-1",
                from = "Alice Chen",
                to = "bob@acme.com",
                hasAttachment = true,
                isUnread = true,
                isStarred = true,
                afterDate = afterDate,
                beforeDate = beforeDate,
            )
            advanceUntilIdle()

            // Exactly one search pass executed for the entire batch.
            assertEquals(callsBeforeBatch + 1, localCalls.size)
            assertEquals(listOf("1"), localCalls.last().second)

            val state = vm.uiState.value
            assertEquals(SearchScope.SingleMailbox("1"), state.scope)
            assertEquals("acc-1", state.scopeToAccountId)
            assertEquals("Alice Chen", state.filters.from)
            assertEquals("bob@acme.com", state.filters.to)
            assertTrue(state.filters.hasAttachment)
            assertTrue(state.filters.isUnread)
            assertTrue(state.filters.isStarred)
            assertEquals("2026-03-01", state.filters.afterDate)
            assertEquals("2026-03-14", state.filters.beforeDate)
            assertEquals(listOf("quarterly", "final draft"), state.filters.freeTerms)
            // Scope + From + To + Date + Attachment + Unread + Starred = 7
            assertEquals(7, state.activeFilterCount)

            // Reset clears all structured filters & scope while preserving free-text terms.
            vm.resetSearchFilters()
            advanceUntilIdle()

            val resetState = vm.uiState.value
            assertEquals(SearchScope.AllMail, resetState.scope)
            assertNull(resetState.scopeToAccountId)
            assertEquals(0, resetState.activeFilterCount)
            assertEquals("quarterly \"final draft\"", resetState.query)
            assertEquals(listOf("quarterly", "final draft"), resetState.filters.freeTerms)
            assertEquals(emptyList<String>(), localCalls.last().second)
        }

    @Test
    fun accountScopeResolvesAllAccountMailboxesAndManualQueryOperatorsSyncBadgeCount() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val localCalls = mutableListOf<Pair<String, List<String>>>()
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun search(
                        query: String,
                        limit: Int,
                        mailboxIds: List<String>,
                    ): List<SearchHit> {
                        localCalls += query to mailboxIds
                        return delegate.search(query, limit, mailboxIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val account2Id =
                repo.accounts.value
                    .last()
                    .id
            val account2MailboxIds =
                repo.mailboxes.value
                    .filter { it.accountId == account2Id }
                    .map { it.id }
            assertTrue(account2MailboxIds.isNotEmpty())

            val vm = SearchViewModel(repo, settings)
            vm.applySearchFilters(scope = SearchScope.AllMail, accountId = account2Id)
            advanceUntilIdle()
            assertEquals(account2Id, vm.uiState.value.scopeToAccountId)
            assertEquals(1, vm.uiState.value.activeFilterCount)

            vm.onQueryChange("Architecture to:alex@openmailbox.dev is:starred")
            advanceTimeBy(200L)
            advanceUntilIdle()
            // Account scope (1) + to: (1) + is:starred (1) = 3
            assertEquals(3, vm.uiState.value.activeFilterCount)
            assertEquals(account2MailboxIds, localCalls.last().second)

            vm.clearScope()
            advanceUntilIdle()
            assertNull(vm.uiState.value.scopeToAccountId)
            assertEquals(2, vm.uiState.value.activeFilterCount)
            assertEquals(emptyList<String>(), localCalls.last().second)
        }

    @Test
    fun contactSuggestionsDebounceAndClearCleanly() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var suggestCalls = 0
            val recordingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun suggestAddresses(
                        query: String,
                        limit: Int,
                    ): List<Address> {
                        suggestCalls += 1
                        return delegate.suggestAddresses(query, limit)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = SearchViewModel(repo, settings)
            vm.onContactSuggestionQueryChange("s")
            advanceTimeBy(80L)
            vm.onContactSuggestionQueryChange("swi")
            advanceTimeBy(80L)
            // Still debouncing the second query; first was cancelled.
            assertEquals(0, suggestCalls)

            advanceTimeBy(100L)
            advanceUntilIdle()
            assertEquals(1, suggestCalls)
            assertTrue(vm.contactSuggestions.value.any { it.email.contains("swiss", ignoreCase = true) })

            vm.clearContactSuggestions()
            assertTrue(vm.contactSuggestions.value.isEmpty())
        }
}
