package com.soluce.openmailbox.feature.inbox

import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.core.ThreadScope
import com.soluce.openmailbox.data.FilterCriteria
import com.soluce.openmailbox.data.InMemorySecretStore
import com.soluce.openmailbox.data.InMemorySettingsRepository
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SwipeAction
import com.soluce.openmailbox.data.UndoManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createEnv(testScope: kotlinx.coroutines.CoroutineScope): Triple<FakeMailCoreGateway, InMemorySettingsRepository, MailRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val undoManager = UndoManager(scope = testScope, defaultHoldMs = 5_000L)
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = settings,
            undoManager = undoManager,
            scope = testScope,
        )
        return Triple(gateway, settings, repo)
    }

    @Test
    fun loadsPrimaryUnifiedThreadsAndSwitchesCategories() = runTest {
        val (_, settings, repo) = createEnv(backgroundScope)
        repo.boot()

        val vm = MailboxViewModel(repo, settings)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertTrue(vm.uiState.value.threads.isNotEmpty())
        assertTrue(vm.uiState.value.threads.all { it.category == Category.PRIMARY })

        vm.selectCategory(Category.TRANSACTIONS)
        advanceUntilIdle()
        assertEquals(Category.TRANSACTIONS, vm.uiState.value.selectedCategory)
        assertTrue(vm.uiState.value.threads.any { it.latest.subject?.contains("flight", ignoreCase = true) == true })
    }

    @Test
    fun archiveSwipeEnqueuesUndoAndCanBeReverted() = runTest {
        val (_, settings, repo) = createEnv(backgroundScope)
        repo.boot()

        val vm = MailboxViewModel(repo, settings)
        advanceUntilIdle()

        val initialCount = vm.uiState.value.threads.size
        val target = vm.uiState.value.threads.first()

        vm.performSwipeAction(target, SwipeAction.ARCHIVE)
        advanceUntilIdle()

        assertEquals(initialCount - 1, vm.uiState.value.threads.size)
        assertNotNull(vm.activeUndo.value)

        vm.undoLastAction()
        advanceUntilIdle()

        assertEquals(initialCount, vm.uiState.value.threads.size)
    }

    @Test
    fun multiSelectAndFilterCriteriaWork() = runTest {
        val (_, settings, repo) = createEnv(backgroundScope)
        repo.boot()

        val vm = MailboxViewModel(repo, settings)
        advanceUntilIdle()

        val first = vm.uiState.value.threads.first()
        vm.toggleSelection(first.key)
        assertTrue(vm.uiState.value.isSelectionMode)
        assertEquals(setOf(first.key), vm.uiState.value.selectedThreadKeys)

        vm.clearSelection()
        assertFalse(vm.uiState.value.isSelectionMode)

        vm.applyFilter(FilterCriteria(flagged = true))
        advanceUntilIdle()
        assertTrue(settings.settings.value.filterEnabled)
        assertTrue(vm.uiState.value.threads.all { it.isFlagged })

        vm.clearFilter()
        advanceUntilIdle()
        assertFalse(settings.settings.value.filterEnabled)
    }

    @Test
    fun switchingToMailboxScopeLoadsOnlyThatMailbox() = runTest {
        val (_, settings, repo) = createEnv(backgroundScope)
        repo.boot()

        val vm = MailboxViewModel(repo, settings)
        advanceUntilIdle()

        vm.selectScope(ThreadScope.Mailbox("11"))
        advanceUntilIdle()

        assertEquals(ThreadScope.Mailbox("11"), vm.uiState.value.scope)
        assertTrue(vm.uiState.value.threads.all { it.mailboxId == "11" })
    }
}
