package top.xihale.puremail.feature.inbox

import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun initLoadsOnceCachesUnreadCategoriesAndIgnoresUnrelatedMailboxChanges() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val pageCalls = AtomicInteger(0)
        val unreadProbeCalls = AtomicInteger(0)
        val countingGateway = object : MailCoreGateway by delegate {
            override suspend fun listThreads(
                scope: ThreadScope,
                filter: ThreadFilter,
                category: Category?,
                cursor: String?,
                limit: Int,
            ): ThreadPage {
                if (limit == 1 && filter.unread) {
                    unreadProbeCalls.incrementAndGet()
                }
                return delegate.listThreads(scope, filter, category, cursor, limit)
            }

            override suspend fun listInboxItems(
                scope: ThreadScope,
                filter: ThreadFilter,
                category: Category?,
                cursor: String?,
                limit: Int,
                config: top.xihale.puremail.core.BurstBundleConfig,
            ): top.xihale.puremail.core.InboxListPage {
                pageCalls.incrementAndGet()
                return delegate.listInboxItems(scope, filter, category, cursor, limit, config)
            }
        }
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(
            gateway = countingGateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = settings,
            undoManager = UndoManager(scope = backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()

        val vm = MailboxViewModel(repo, settings)
        advanceUntilIdle()

        // Init must load threads only once (no 3x churn) and probe at most the remaining 3 categories.
        assertEquals(1, pageCalls.get())
        assertEquals(3, unreadProbeCalls.get())

        // Switching tabs reuses cached unread categories (0 extra unread probes).
        vm.selectCategory(Category.TRANSACTIONS)
        advanceUntilIdle()
        assertEquals(2, pageCalls.get())
        assertEquals(3, unreadProbeCalls.get())

        // Unrelated non-Inbox folder change (Sent = "2") must not reload Unified Inbox.
        // runCurrent() flushes the backgroundScope event collector before advanceUntilIdle()
        // advances past the debounce window.
        val observedChanges = mutableListOf<Set<String>>()
        val changeCollector = backgroundScope.launch {
            repo.mailboxChanges.collect { observedChanges += it }
        }
        runCurrent()
        delegate.emitEvent(CoreEvent.MailboxesChanged(listOf("2")))
        runCurrent()
        advanceUntilIdle()
        changeCollector.cancel()
        assertEquals(listOf(setOf("2")), observedChanges)
        assertEquals(2, pageCalls.get())
        assertEquals(3, unreadProbeCalls.get())

        // Switching to non-Inbox folder (Sent = "2") skips unread category checks completely.
        vm.selectScope(ThreadScope.Mailbox("2"))
        advanceUntilIdle()
        assertEquals(3, pageCalls.get())
        assertEquals(3, unreadProbeCalls.get())
    }
}
