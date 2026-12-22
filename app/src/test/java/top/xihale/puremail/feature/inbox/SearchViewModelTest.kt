package top.xihale.puremail.feature.inbox

import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.search.SearchDatePreset
import top.xihale.puremail.feature.search.SearchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun instantSearchFindsMatchingMessagesAndTracksRecentQueries() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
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
        assertTrue(vm.uiState.value.results.any { it.email.id == "101" })

        vm.submitQuery("flight")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.results.any { it.email.id == "103" })
        assertEquals(listOf("flight"), vm.uiState.value.recentQueries)

        vm.clearQuery()
        assertEquals("", vm.uiState.value.query)
        assertTrue(vm.uiState.value.results.isEmpty())
    }

    @Test
    fun mailboxScopeRestrictsSearchResults() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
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

        assertTrue(vm.uiState.value.results.isNotEmpty())
        assertTrue(vm.uiState.value.results.all { it.mailboxId == "11" })

        vm.submitQuery("Cerulean")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.results.isEmpty())
    }

    @Test
    fun filterChipsStaySyncedWithStructuredOperatorsAndFilterResults() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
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
        assertTrue(vm.uiState.value.query.contains("has:attachment"))
        assertTrue(vm.uiState.value.results.isNotEmpty())
        assertTrue(vm.uiState.value.results.all { it.email.hasAttachment })

        vm.toggleUnread()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.filters.isUnread)
        assertTrue(vm.uiState.value.results.all { it.email.hasAttachment && !it.email.isSeen })

        vm.setFromFilter("swiss")
        advanceUntilIdle()
        assertEquals("swiss", vm.uiState.value.filters.from)
        assertEquals(listOf("103"), vm.uiState.value.results.map { it.email.id })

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
        assertFalse(vm.uiState.value.filters.hasAnyFilter)
        assertEquals("", vm.uiState.value.query)
    }

    @Test
    fun searchOnServerMergesRemoteMatchesReportsPartialFailuresAndPreservesLocalOnError() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = settings,
            undoManager = UndoManager(scope = backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()

        val remoteEmail = EmailSummary(
            id = "901",
            accountId = "1",
            threadId = "901",
            subject = "Older flight invoice archive",
            from = listOf(Address("Swiss Air", "receipts@swiss.example")),
            to = listOf(Address("Alex Mercer", "alex@openmailbox.dev")),
            preview = "Archived flight receipt from last year.",
            receivedAt = System.currentTimeMillis().toDouble() - 86_400_000.0 * 90,
            isSeen = true,
            hasAttachment = true,
        )
        gateway.seedRemoteOnlyEmail(remoteEmail, mailboxId = "1")
        gateway.remoteSearchFailedAccounts = listOf("work@soluce.io")

        val vm = SearchViewModel(repo, settings)
        vm.submitQuery("flight")
        advanceUntilIdle()
        assertEquals(listOf("103"), vm.uiState.value.results.map { it.email.id })

        vm.searchOnServer()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.remoteSearchDone)
        assertEquals(1, vm.uiState.value.remoteFetchedCount)
        assertEquals(listOf("work@soluce.io"), vm.uiState.value.remoteFailedAccounts)
        assertEquals(listOf("103", "901"), vm.uiState.value.results.map { it.email.id })

        // Offline / transport error should preserve already-displayed local results.
        gateway.remoteSearchError = IllegalStateException("Network unavailable")
        vm.onQueryChange("Cerulean")
        advanceTimeBy(250L)
        advanceUntilIdle()
        val localIdsBeforeRemoteError = vm.uiState.value.results.map { it.email.id }
        assertTrue(localIdsBeforeRemoteError.isNotEmpty())

        vm.searchOnServer()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isSearchingRemote)
        assertFalse(vm.uiState.value.remoteSearchDone)
        assertEquals("Network unavailable", vm.uiState.value.remoteErrorMessage)
        assertEquals(localIdsBeforeRemoteError, vm.uiState.value.results.map { it.email.id })
    }

    @Test
    fun recentSearchHistoryPersistsAcrossViewModelInstancesAndSupportsRemoveAndClear() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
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
        assertTrue(secondVm.uiState.value.recentQueries.isEmpty())
        assertTrue(settings.settings.value.recentSearchQueries.isEmpty())
    }

    @Test
    fun searchFailureSetsErrorPreservesPriorResultsAndRetryRecovers() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        var shouldFail = true
        var failWithBlankMessage = false
        val flakyGateway = object : MailCoreGateway by delegate {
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
        val repo = MailRepository(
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
        assertFalse(vm.uiState.value.isSearching)
        assertTrue(vm.uiState.value.results.isEmpty())
        assertEquals("FTS index unavailable", vm.uiState.value.errorMessage)
        assertNull(vm.uiState.value.errorMessageResId)

        // Retry succeeds and clears error
        shouldFail = false
        vm.submitQuery()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.results.isNotEmpty())
        assertNull(vm.uiState.value.errorMessage)
        assertNull(vm.uiState.value.errorMessageResId)

        // Failure with stale results preserves results and uses localized fallback for blank message
        shouldFail = true
        failWithBlankMessage = true
        vm.submitQuery("flight")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.results.isNotEmpty())
        assertNull(vm.uiState.value.errorMessage)
        assertEquals(R.string.search_failed, vm.uiState.value.errorMessageResId)

        // Dismissing error clears error fields without wiping results
        vm.clearError()
        assertNull(vm.uiState.value.errorMessage)
        assertNull(vm.uiState.value.errorMessageResId)
        assertTrue(vm.uiState.value.results.isNotEmpty())
    }
}
