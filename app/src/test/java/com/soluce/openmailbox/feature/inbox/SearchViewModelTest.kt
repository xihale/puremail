package com.soluce.openmailbox.feature.inbox

import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.data.InMemorySecretStore
import com.soluce.openmailbox.data.InMemorySettingsRepository
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.UndoManager
import com.soluce.openmailbox.feature.search.SearchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
}
