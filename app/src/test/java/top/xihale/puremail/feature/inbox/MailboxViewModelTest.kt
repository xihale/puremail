package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailMove
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.core.Relocation
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadKey
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadRelocation
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSortOrder
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.InboxSortOrder
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createEnv(testScope: kotlinx.coroutines.CoroutineScope): Triple<FakeMailCoreGateway, InMemorySettingsRepository, MailRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val undoManager = UndoManager(scope = testScope, defaultHoldMs = 5_000L)
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = undoManager,
                scope = testScope,
            )
        return Triple(gateway, settings, repo)
    }

    @Test
    fun loadsPrimaryUnifiedThreadsAndSwitchesCategories() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.category == Category.PRIMARY },
            )

            vm.selectCategory(Category.TRANSACTIONS)
            advanceUntilIdle()
            assertEquals(Category.TRANSACTIONS, vm.uiState.value.selectedCategory)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.latest.subject?.contains("flight", ignoreCase = true) == true },
            )
        }

    @Test
    fun archiveSwipeEnqueuesUndoAndCanBeReverted() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val initialCount = vm.uiState.value.threads.size
            val target =
                vm.uiState.value.threads
                    .first()

            vm.performSwipeAction(target, SwipeAction.ARCHIVE)
            advanceUntilIdle()

            assertEquals(initialCount - 1, vm.uiState.value.threads.size)
            assertNotNull(vm.activeUndo.value)

            vm.undoLastAction()
            advanceUntilIdle()

            assertEquals(initialCount, vm.uiState.value.threads.size)
        }

    @Test
    fun multiSelectAndFilterCriteriaWork() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val first =
                vm.uiState.value.threads
                    .first()
            vm.toggleSelection(first.key)
            assertTrue(vm.uiState.value.isSelectionMode)
            assertEquals(setOf(first.key), vm.uiState.value.selectedThreadKeys)

            vm.clearSelection()
            assertFalse(vm.uiState.value.isSelectionMode)

            vm.applyFilter(FilterCriteria(flagged = true))
            advanceUntilIdle()
            assertTrue(settings.settings.value.filterEnabled)
            assertTrue(
                vm.uiState.value.threads
                    .all { it.isFlagged },
            )

            vm.clearFilter()
            advanceUntilIdle()
            assertFalse(settings.settings.value.filterEnabled)
        }

    @Test
    fun switchingToMailboxScopeLoadsOnlyThatMailbox() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.selectScope(ThreadScope.Mailbox("11"))
            advanceUntilIdle()

            assertEquals(ThreadScope.Mailbox("11"), vm.uiState.value.scope)
            assertTrue(
                vm.uiState.value.threads
                    .all { it.mailboxId == "11" },
            )
        }

    @Test
    fun switchingFromUnifiedWithAccountFilterToOtherAccountMailboxIgnoresAccountFilter() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Filter Unified Inbox to Personal account ("acc-1") only.
            vm.applyFilter(FilterCriteria(accountIds = listOf("acc-1")))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.accountId == "acc-1" },
            )

            // Switch to Work Inbox ("11", belonging to "acc-2"); accountIds filter must be ignored.
            vm.selectScope(ThreadScope.Mailbox("11"))
            advanceUntilIdle()
            assertEquals(ThreadScope.Mailbox("11"), vm.uiState.value.scope)
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.mailboxId == "11" && it.accountId == "acc-2" },
            )

            // Switching back to Unified Inbox re-applies the saved account filter.
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.accountId == "acc-1" },
            )
        }

    @Test
    fun initLoadsOnceCachesUnreadCategoriesAndIgnoresUnrelatedMailboxChanges() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val pageCalls = AtomicInteger(0)
            val listThreadsCalls = AtomicInteger(0)
            val unreadCategoriesCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls.incrementAndGet()
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun unreadCategories(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                    ): List<Category> {
                        unreadCategoriesCalls.incrementAndGet()
                        return delegate.unreadCategories(scope, filter)
                    }

                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: top.xihale.puremail.core.BurstBundleConfig,
                        groupByThread: Boolean,
                    ): top.xihale.puremail.core.InboxListPage {
                        pageCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config, groupByThread)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()
            pageCalls.set(0)
            listThreadsCalls.set(0)
            unreadCategoriesCalls.set(0)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Init reuses the prefetched head page without another listInboxItems call and uses a single unreadCategories call with zero listThreads probes.
            assertEquals(0, pageCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(1, unreadCategoriesCalls.get())
            assertEquals(setOf(Category.PRIMARY, Category.TRANSACTIONS), vm.uiState.value.unreadCategories)

            // Switching tabs reuses cached unread categories (0 extra unread calls).
            vm.selectCategory(Category.TRANSACTIONS)
            advanceUntilIdle()
            assertEquals(1, pageCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(1, unreadCategoriesCalls.get())

            // Unrelated non-Inbox folder change (Sent = "2") must not reload Unified Inbox.
            // runCurrent() flushes the backgroundScope event collector before advanceUntilIdle()
            // advances past the debounce window.
            val observedChanges = mutableListOf<Set<String>>()
            val changeCollector =
                backgroundScope.launch {
                    repo.mailboxChanges.collect { observedChanges += it }
                }
            runCurrent()
            delegate.emitEvent(CoreEvent.MailboxesChanged(listOf("2")))
            runCurrent()
            advanceUntilIdle()
            changeCollector.cancel()
            assertEquals(listOf(setOf("2")), observedChanges)
            assertEquals(1, pageCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(1, unreadCategoriesCalls.get())

            // Switching to non-Inbox folder (Sent = "2") skips unread category checks completely.
            vm.selectScope(ThreadScope.Mailbox("2"))
            advanceUntilIdle()
            assertEquals(2, pageCalls.get())
            assertEquals(0, listThreadsCalls.get())
            assertEquals(1, unreadCategoriesCalls.get())
        }

    @Test
    fun unreadCategoriesCacheMissUsesSingleDedicatedQueryWithoutListThreadsFanOut() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val listThreadsCalls = AtomicInteger(0)
            val unreadCategoriesCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls.incrementAndGet()
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun unreadCategories(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                    ): List<Category> {
                        unreadCategoriesCalls.incrementAndGet()
                        return delegate.unreadCategories(scope, filter)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            advanceUntilIdle()
            listThreadsCalls.set(0)
            unreadCategoriesCalls.set(0)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertEquals(0, listThreadsCalls.get())
            assertEquals(1, unreadCategoriesCalls.get())
            assertEquals(setOf(Category.PRIMARY, Category.TRANSACTIONS), vm.uiState.value.unreadCategories)

            // Switching to a per-mailbox inbox scope invalidates the cache key and triggers exactly one unreadCategories call.
            vm.selectScope(ThreadScope.Mailbox("11"))
            advanceUntilIdle()
            assertEquals(0, listThreadsCalls.get())
            assertEquals(2, unreadCategoriesCalls.get())
            assertEquals(setOf(Category.PRIMARY), vm.uiState.value.unreadCategories)

            // Applying a filter invalidates the cache key and triggers exactly one more unreadCategories call.
            vm.applyFilter(FilterCriteria(withAttachment = true))
            advanceUntilIdle()
            assertEquals(0, listThreadsCalls.get())
            assertEquals(3, unreadCategoriesCalls.get())
            assertEquals(emptySet<Category>(), vm.uiState.value.unreadCategories)
        }

    @Test
    fun performRefreshPropagatesSyncNowFailureAndSyncStatusFailed() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldThrowOnSync = true
            var accountIdsProvider: () -> List<String> = { emptyList() }
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override fun syncNow(accountId: String?) {
                        if (shouldThrowOnSync) {
                            throw IllegalStateException("Could not reach mail server")
                        }
                        val targets = if (accountId != null) listOf(accountId) else accountIdsProvider()
                        targets.forEach { id ->
                            delegate.emitEvent(CoreEvent.SyncState(id, SyncStatus.Syncing))
                            delegate.emitEvent(
                                CoreEvent.SyncState(
                                    id,
                                    SyncStatus.Failed(SyncErrorKind.NETWORK, "IMAP connection timed out"),
                                ),
                            )
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()
            accountIdsProvider = { repo.accounts.value.map { it.id } }

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // 1. Direct exception from syncNow surfaces as mapped errorMessageRes without raw text.
            vm.refresh()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isRefreshing)
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.inbox_error_sync_failed, vm.uiState.value.errorMessageRes)

            vm.clearError()

            // 2. SyncStatus.Failed emitted after sync cycle surfaces as mapped errorMessageRes.
            shouldThrowOnSync = false
            vm.refresh()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isRefreshing)
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.error_network, vm.uiState.value.errorMessageRes)
        }

    @Test
    fun inboxSyncBannerStatePrioritizesAuthOverSyncErrorOverOffline() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()
            val accounts = repo.accounts.value
            assertTrue(accounts.size >= 2)
            // Clear initial missing-secret authRequired flags from empty InMemorySecretStore.
            accounts.forEach { acc ->
                gateway.emitEvent(CoreEvent.SecretChanged(acc.id, "token-${acc.id}"))
            }
            runCurrent()
            val firstAccountId = accounts[0].id
            val secondAccountId = accounts[1].id
            val firstAccountMailboxId =
                repo.mailboxes.value
                    .first { it.accountId == firstAccountId }
                    .id

            val vm = MailboxViewModel(repo, settings)
            val bannerCollector = backgroundScope.launch { vm.inboxSyncBannerState.collect {} }
            val attentionCollector = backgroundScope.launch { vm.hasDrawerAttention.collect {} }
            advanceUntilIdle()

            assertEquals(InboxSyncBannerState.None, vm.inboxSyncBannerState.value)
            assertFalse(vm.hasDrawerAttention.value)

            // Background Syncing ticks keep banner None and attention false.
            gateway.emitEvent(CoreEvent.SyncState(firstAccountId, SyncStatus.Syncing))
            runCurrent()
            assertEquals(InboxSyncBannerState.None, vm.inboxSyncBannerState.value)
            assertFalse(vm.hasDrawerAttention.value)

            // All accounts offline -> Offline banner, no error attention dot.
            accounts.forEach { acc ->
                gateway.emitEvent(CoreEvent.SyncState(acc.id, SyncStatus.Offline))
            }
            runCurrent()
            assertEquals(InboxSyncBannerState.Offline, vm.inboxSyncBannerState.value)
            assertFalse(vm.hasDrawerAttention.value)

            // Sync error overrides offline and activates drawer attention dot.
            gateway.emitEvent(
                CoreEvent.SyncState(
                    firstAccountId,
                    SyncStatus.Failed(SyncErrorKind.NETWORK, "Server unreachable"),
                ),
            )
            runCurrent()
            assertEquals(
                InboxSyncBannerState.SyncError(firstAccountId, R.string.error_network),
                vm.inboxSyncBannerState.value,
            )
            assertTrue(vm.hasDrawerAttention.value)

            // AuthRequired on another account takes highest priority in unified scope.
            gateway.emitEvent(CoreEvent.AuthRequired(secondAccountId))
            runCurrent()
            assertEquals(
                InboxSyncBannerState.AuthRequired(secondAccountId),
                vm.inboxSyncBannerState.value,
            )
            assertTrue(vm.hasDrawerAttention.value)

            // Switching to firstAccount's mailbox scopes banner to firstAccount's SyncError,
            // while drawer attention remains true for the app as a whole.
            vm.selectScope(ThreadScope.Mailbox(firstAccountMailboxId))
            advanceUntilIdle()
            assertEquals(
                InboxSyncBannerState.SyncError(firstAccountId, R.string.error_network),
                vm.inboxSyncBannerState.value,
            )
            assertTrue(vm.hasDrawerAttention.value)

            bannerCollector.cancel()
            attentionCollector.cancel()
        }

    @Test
    fun moveTargetsToRejectsCrossAccountCustomFolderWithoutMovingThreads() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val personalThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-1" }
            val workThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-2" }
            val initialCount = vm.uiState.value.threads.size

            vm.toggleSelection(personalThread.key)
            vm.toggleSelection(workThread.key)
            vm.openMoveSheetForSelection()

            // Attempt to move both accounts' threads into acc-1's Archive folder by mailbox ID ("4").
            vm.moveTargetsTo(Destination.Mailbox("4")) { count -> "Moved $count" }
            advanceUntilIdle()

            assertEquals(R.string.inbox_error_cross_account_move, vm.uiState.value.errorMessageRes)
            assertNull(vm.activeUndo.value)
            assertEquals(initialCount, vm.uiState.value.threads.size)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == personalThread.key },
            )
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == workThread.key },
            )
        }

    @Test
    fun moveTargetsToAllowsRoleDestinationAcrossAccountsWithLocalizedUndoMessage() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val personalThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-1" }
            val workThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-2" }
            val initialCount = vm.uiState.value.threads.size

            vm.toggleSelection(personalThread.key)
            vm.toggleSelection(workThread.key)
            vm.openMoveSheetForSelection()

            vm.moveTargetsTo(Destination.Archive) { count -> "已归档 $count 封会话" }
            advanceUntilIdle()

            assertNull(vm.uiState.value.errorMessageRes)
            assertEquals("已归档 2 封会话", vm.activeUndo.value?.message)
            assertEquals(initialCount - 2, vm.uiState.value.threads.size)
        }

    @Test
    fun moveTargetsToSameAccountMailboxUsesLocalizedUndoMessage() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val personalThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-1" }
            vm.toggleSelection(personalThread.key)
            vm.openMoveSheetForSelection()

            vm.moveTargetsTo(Destination.Mailbox("4")) { count ->
                if (count == 1) "已移动会话" else "已移动 $count 封会话"
            }
            advanceUntilIdle()

            assertNull(vm.uiState.value.errorMessageRes)
            assertEquals("已移动会话", vm.activeUndo.value?.message)
            assertFalse(
                vm.uiState.value.threads
                    .any { it.key == personalThread.key },
            )
        }

    @Test
    fun batchActionsInvokeBatchGatewayMethodsOnceWithoutPerThreadLoops() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val setThreadsKeywordsCalls = AtomicInteger(0)
            val setThreadKeywordsCalls = AtomicInteger(0)
            val moveThreadsCalls = AtomicInteger(0)
            val moveThreadCalls = AtomicInteger(0)
            val moveEmailsBatchCalls = AtomicInteger(0)
            val moveEmailsCalls = AtomicInteger(0)

            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadKeywords(
                        mailboxId: String,
                        threadId: String,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        setThreadKeywordsCalls.incrementAndGet()
                        delegate.setThreadKeywords(mailboxId, threadId, add, remove)
                    }

                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        setThreadsKeywordsCalls.incrementAndGet()
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }

                    override suspend fun moveThread(
                        mailboxId: String,
                        threadId: String,
                        destination: Destination,
                        holdMs: Int,
                    ): Relocation {
                        moveThreadCalls.incrementAndGet()
                        return delegate.moveThread(mailboxId, threadId, destination, holdMs)
                    }

                    override suspend fun moveThreads(
                        threads: List<ThreadKey>,
                        destination: Destination,
                        holdMs: Int,
                    ): List<ThreadRelocation> {
                        moveThreadsCalls.incrementAndGet()
                        return delegate.moveThreads(threads, destination, holdMs)
                    }

                    override suspend fun moveEmails(
                        emailIds: List<String>,
                        fromMailboxId: String,
                        destination: Destination,
                        holdMs: Int,
                    ): Relocation {
                        moveEmailsCalls.incrementAndGet()
                        return delegate.moveEmails(emailIds, fromMailboxId, destination, holdMs)
                    }

                    override suspend fun moveEmailsBatch(
                        moves: List<EmailMove>,
                        holdMs: Int,
                    ): List<Relocation> {
                        moveEmailsBatchCalls.incrementAndGet()
                        return delegate.moveEmailsBatch(moves, holdMs)
                    }
                }

            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.threads.size >= 2)

            vm.selectAll()
            vm.batchMarkRead(markRead = true)
            advanceUntilIdle()
            assertEquals(1, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())

            vm.selectAll()
            vm.batchToggleFlag()
            advanceUntilIdle()
            assertEquals(2, setThreadsKeywordsCalls.get())
            assertEquals(0, setThreadKeywordsCalls.get())

            vm.selectAll()
            vm.batchArchive()
            advanceUntilIdle()
            assertEquals(1, moveThreadsCalls.get())
            assertEquals(0, moveThreadCalls.get())
            vm.undoLastAction()
            advanceUntilIdle()
            assertEquals(1, moveEmailsBatchCalls.get())
            assertEquals(0, moveEmailsCalls.get())

            vm.selectAll()
            vm.batchDelete()
            advanceUntilIdle()
            assertEquals(2, moveThreadsCalls.get())
            assertEquals(0, moveThreadCalls.get())
            vm.undoLastAction()
            advanceUntilIdle()
            assertEquals(2, moveEmailsBatchCalls.get())
            assertEquals(0, moveEmailsCalls.get())

            vm.selectAll()
            vm.openMoveSheetForSelection()
            vm.moveTargetsTo(Destination.Archive)
            advanceUntilIdle()
            assertEquals(3, moveThreadsCalls.get())
            assertEquals(0, moveThreadCalls.get())
        }

    @Test
    fun refreshPropagatesSyncNowFailureAndRetainsErrorUntilDismissOrRetry() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var failSync = true
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override fun syncNow(accountId: String?) {
                        if (failSync) throw RuntimeException("IMAP connection timed out")
                        delegate.syncNow(accountId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )

            vm.refresh()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isRefreshing)
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.inbox_error_sync_failed, vm.uiState.value.errorMessageRes)
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )

            // Error remains until explicitly dismissed or retried successfully
            vm.clearError()
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageRes)

            // Domain exception from syncNow maps to its localized domain error resource
            val networkFailGateway =
                object : MailCoreGateway by delegate {
                    override fun syncNow(accountId: String?): Unit = throw MailCoreException.Network("tcp reset")
                }
            val networkRepo =
                MailRepository(
                    gateway = networkFailGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            networkRepo.boot()
            val networkVm = MailboxViewModel(networkRepo, settings)
            advanceUntilIdle()
            networkVm.refresh()
            advanceUntilIdle()
            assertNull(networkVm.uiState.value.errorMessage)
            assertEquals(R.string.error_network, networkVm.uiState.value.errorMessageRes)

            // Subsequent successful retry clears error
            failSync = false
            vm.refresh()
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageRes)
        }

    @Test
    fun refreshPropagatesSyncStatusFailedToUiState() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var failSync = true
            val statusFailingGateway =
                object : MailCoreGateway by delegate {
                    override fun syncNow(accountId: String?) {
                        val targetId = accountId ?: "acc-1"
                        delegate.emitEvent(CoreEvent.SyncState(targetId, SyncStatus.Syncing))
                        if (failSync) {
                            delegate.emitEvent(CoreEvent.SyncState(targetId, SyncStatus.Failed(SyncErrorKind.AUTH, "Server rejected login")))
                        } else {
                            delegate.emitEvent(CoreEvent.SyncState(targetId, SyncStatus.Idle()))
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = statusFailingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.refresh()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isRefreshing)
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.error_auth, vm.uiState.value.errorMessageRes)

            failSync = false
            vm.refresh()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isRefreshing)
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageRes)
        }

    @Test
    fun emptyMailboxDialogOpensAndPurgesTrashWithoutUndo() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val trashMailbox = repo.mailboxes.value.first { it.role == MailboxRole.TRASH }
            val inboxMailbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val inboxThreads = gateway.listThreads(ThreadScope.Mailbox(inboxMailbox.id)).threads
            assertTrue(inboxThreads.isNotEmpty())
            gateway.moveThread(inboxMailbox.id, inboxThreads.first().threadId, Destination.Trash, 0)

            val vm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(trashMailbox.id))
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertFalse(vm.uiState.value.showEmptyMailboxDialog)

            vm.openEmptyMailboxDialog()
            assertTrue(vm.uiState.value.showEmptyMailboxDialog)

            vm.dismissEmptyMailboxDialog()
            assertFalse(vm.uiState.value.showEmptyMailboxDialog)

            vm.openEmptyMailboxDialog()
            assertTrue(vm.uiState.value.showEmptyMailboxDialog)

            vm.emptyCurrentMailbox()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showEmptyMailboxDialog)
            assertFalse(vm.uiState.value.isEmptyingMailbox)
            assertTrue(
                vm.uiState.value.threads
                    .isEmpty(),
            )
            assertNull(vm.activeUndo.value)

            // Opening the dialog on an already-empty Trash folder is a no-op.
            vm.openEmptyMailboxDialog()
            assertFalse(vm.uiState.value.showEmptyMailboxDialog)
        }

    @Test
    fun emptyMailboxWorksForJunkAndIgnoresNonTrashOrJunkScopes() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Unified)
            advanceUntilIdle()
            vm.openEmptyMailboxDialog()
            assertFalse(vm.uiState.value.showEmptyMailboxDialog)

            val inboxMailbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junkMailbox = repo.mailboxes.value.first { it.role == MailboxRole.JUNK }
            val inboxThread = gateway.listThreads(ThreadScope.Mailbox(inboxMailbox.id)).threads.first()
            gateway.moveThread(inboxMailbox.id, inboxThread.threadId, Destination.Junk, 0)

            vm.selectScope(ThreadScope.Mailbox(inboxMailbox.id))
            advanceUntilIdle()
            vm.openEmptyMailboxDialog()
            assertFalse(vm.uiState.value.showEmptyMailboxDialog)

            vm.selectScope(ThreadScope.Mailbox(junkMailbox.id))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )

            vm.openEmptyMailboxDialog()
            assertTrue(vm.uiState.value.showEmptyMailboxDialog)

            vm.emptyCurrentMailbox()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showEmptyMailboxDialog)
            assertFalse(vm.uiState.value.isEmptyingMailbox)
            assertTrue(
                vm.uiState.value.threads
                    .isEmpty(),
            )
            assertNull(vm.activeUndo.value)
        }

    @Test
    fun emptyMailboxFailureReportsErrorAndResetsInFlightState() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun emptyMailbox(mailboxId: String): Unit = throw IllegalStateException("Server refused expunge")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val trashMailbox = repo.mailboxes.value.first { it.role == MailboxRole.TRASH }
            val inboxMailbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val inboxThread = delegate.listThreads(ThreadScope.Mailbox(inboxMailbox.id)).threads.first()
            delegate.moveThread(inboxMailbox.id, inboxThread.threadId, Destination.Trash, 0)

            val vm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(trashMailbox.id))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )

            vm.openEmptyMailboxDialog()
            assertTrue(vm.uiState.value.showEmptyMailboxDialog)

            vm.emptyCurrentMailbox()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showEmptyMailboxDialog)
            assertFalse(vm.uiState.value.isEmptyingMailbox)
            assertEquals(R.string.mailbox_error_empty, vm.uiState.value.errorMessageRes)
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
        }

    @Test
    fun snoozingHidesThreadFromInboxEnqueuesUndoAndCanBeReverted() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val initialCount = vm.uiState.value.threads.size
            val target =
                vm.uiState.value.threads
                    .first()
            val wakeAt = (System.currentTimeMillis() + 3_600_000L).toDouble()

            vm.openRemindSheet(target)
            vm.setReminder(wakeAt, undoMessage = "Snoozed until Today, 18:00")
            advanceUntilIdle()

            assertEquals(initialCount - 1, vm.uiState.value.threads.size)
            assertFalse(
                vm.uiState.value.threads
                    .any { it.threadId == target.threadId },
            )
            assertEquals(1, vm.snoozedCount.value)
            assertEquals("Snoozed until Today, 18:00", vm.activeUndo.value?.message)

            vm.undoLastAction()
            advanceUntilIdle()

            assertEquals(initialCount, vm.uiState.value.threads.size)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.threadId == target.threadId },
            )
            assertEquals(0, vm.snoozedCount.value)
        }

    @Test
    fun snoozedScopeListsSoonestWakeFirstAndSupportsOneTapUnsnooze() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.threads.size >= 2)
            val first = vm.uiState.value.threads[0]
            val second = vm.uiState.value.threads[1]
            val now = System.currentTimeMillis()
            val laterWake = (now + 7_200_000L).toDouble()
            val soonerWake = (now + 1_800_000L).toDouble()

            vm.openRemindSheet(first)
            vm.setReminder(laterWake)
            advanceUntilIdle()

            vm.openRemindSheet(second)
            vm.setReminder(soonerWake)
            advanceUntilIdle()

            assertEquals(2, vm.snoozedCount.value)

            vm.selectScope(ThreadScope.Snoozed)
            advanceUntilIdle()

            val snoozed = vm.uiState.value.threads
            assertEquals(2, snoozed.size)
            assertEquals(second.threadId, snoozed[0].threadId)
            assertEquals(first.threadId, snoozed[1].threadId)
            assertEquals(soonerWake, snoozed[0].remindAt)
            assertEquals(laterWake, snoozed[1].remindAt)

            vm.unsnoozeThread(snoozed[0], undoMessage = "Moved back to Inbox")
            advanceUntilIdle()

            assertEquals(1, vm.snoozedCount.value)
            assertEquals(1, vm.uiState.value.threads.size)
            assertEquals(
                first.threadId,
                vm.uiState.value.threads
                    .first()
                    .threadId,
            )
            assertEquals("Moved back to Inbox", vm.activeUndo.value?.message)

            // Switching back to Unified Inbox shows the unsnoozed thread again
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .any { it.threadId == second.threadId },
            )
            assertFalse(
                vm.uiState.value.threads
                    .any { it.threadId == first.threadId },
            )
        }

    @Test
    fun reschedulingAndUndoingFollowUpPreservesFollowUpKind() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val target =
                vm.uiState.value.threads
                    .first()
            val initialRemindAt = (System.currentTimeMillis() + 3_600_000L).toDouble()
            gateway.setReminder(
                emailId = target.latest.id,
                remindAt = initialRemindAt,
                kind = ReminderKind.FOLLOW_UP,
            )

            vm.selectScope(ThreadScope.Snoozed)
            advanceUntilIdle()

            val followUpThread =
                vm.uiState.value.threads
                    .single { it.threadId == target.threadId }
            assertEquals(ReminderKind.FOLLOW_UP, followUpThread.reminderKind)

            // Reschedule from MailboxViewModel and verify FOLLOW_UP kind is preserved.
            val rescheduledAt = (System.currentTimeMillis() + 7_200_000L).toDouble()
            vm.openRemindSheet(followUpThread)
            vm.setReminder(rescheduledAt, undoMessage = "Rescheduled")
            advanceUntilIdle()

            val afterReschedule = gateway.threadReminder(target.mailboxId, target.threadId)
            assertEquals(rescheduledAt, afterReschedule.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, afterReschedule.reminderKind)

            // Undo reschedule -> restores initialRemindAt with FOLLOW_UP kind.
            vm.undoLastAction()
            advanceUntilIdle()
            val afterUndoReschedule = gateway.threadReminder(target.mailboxId, target.threadId)
            assertEquals(initialRemindAt, afterUndoReschedule.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, afterUndoReschedule.reminderKind)

            // Clear and undo -> restores FOLLOW_UP kind.
            val reloaded =
                vm.uiState.value.threads
                    .single { it.threadId == target.threadId }
            vm.unsnoozeThread(reloaded, undoMessage = "Cleared")
            advanceUntilIdle()
            assertNull(gateway.threadReminder(target.mailboxId, target.threadId).remindAt)

            vm.undoLastAction()
            advanceUntilIdle()
            val afterUndoClear = gateway.threadReminder(target.mailboxId, target.threadId)
            assertEquals(initialRemindAt, afterUndoClear.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, afterUndoClear.reminderKind)
        }

    @Test
    fun folderCrudCreateNestedRenameDeleteAndRedirectFromOpenFolder() =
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
            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Create top-level custom folder
            val work = vm.createMailbox("acc-1", "Work", parentMailboxId = null).getOrThrow()
            assertEquals("Work", work.name)
            assertEquals(0, work.depth)
            assertNull(work.parentId)
            assertTrue(vm.mailboxes.value.any { it.id == work.id && it.name == "Work" })

            // Create nested subfolder under Work
            val q4 = vm.createMailbox("acc-1", "Q4", parentMailboxId = work.id).getOrThrow()
            assertEquals("Q4", q4.name)
            assertEquals(1, q4.depth)
            assertEquals(work.id, q4.parentId)

            // Duplicate name fails without corrupting state
            val duplicate = vm.createMailbox("acc-1", "Work", parentMailboxId = null)
            assertTrue(duplicate.isFailure)

            // Rename custom folder preserves ID
            val renamed = vm.renameMailbox(work.id, "Projects").getOrThrow()
            assertEquals(work.id, renamed.id)
            assertEquals("Projects", renamed.name)
            assertTrue(vm.mailboxes.value.any { it.id == work.id && it.name == "Projects" })

            // System folders cannot be renamed or deleted
            val inboxId =
                vm.mailboxes.value
                    .first { it.accountId == "acc-1" && it.role == MailboxRole.INBOX }
                    .id
            assertTrue(vm.renameMailbox(inboxId, "MyInbox").isFailure)
            assertTrue(vm.deleteMailbox(inboxId).isFailure)

            // Open Q4, then delete it -> redirects to Unified Inbox
            vm.selectScope(ThreadScope.Mailbox(q4.id))
            advanceUntilIdle()
            assertEquals(ThreadScope.Mailbox(q4.id), vm.uiState.value.scope)

            val deleteResult = vm.deleteMailbox(q4.id)
            advanceUntilIdle()
            assertTrue(deleteResult.isSuccess)
            assertEquals(ThreadScope.Unified, vm.uiState.value.scope)
            assertFalse(vm.mailboxes.value.any { it.id == q4.id })
        }

    @Test
    fun createMailboxAndMoveTargetsCreatesFolderAndMovesSelectedThreads() =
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
            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val firstThread =
                vm.uiState.value.threads
                    .first { it.accountId == "acc-1" }
            vm.toggleSelection(firstThread.key)
            vm.openMoveSheetForSelection()
            assertTrue(vm.uiState.value.activeSheet is MailboxSheet.Move)

            val created =
                vm
                    .createMailboxAndMoveTargets(
                        accountId = "acc-1",
                        name = "Receipts",
                        parentMailboxId = null,
                    ).getOrThrow()
            advanceUntilIdle()

            assertEquals("Receipts", created.name)
            assertNull(vm.uiState.value.activeSheet)
            assertTrue(
                vm.uiState.value.selectedThreadKeys
                    .isEmpty(),
            )
            assertTrue(vm.mailboxes.value.any { it.id == created.id && it.name == "Receipts" })
        }

    @Test
    fun burstBundleFailuresEmitMappedResourceIdsWithoutRawErrorMessage() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var failureToThrow: Throwable = IllegalStateException("raw backend failure")
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun moveThreads(
                        threads: List<ThreadKey>,
                        destination: Destination,
                        holdMs: Int,
                    ): List<ThreadRelocation> = throw failureToThrow

                    override suspend fun setThreadKeywords(
                        mailboxId: String,
                        threadId: String,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): Unit = throw failureToThrow

                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> = throw failureToThrow
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            val threads =
                vm.uiState.value.threads
                    .take(2)
            assertTrue(threads.size == 2)
            val bundle =
                InboxListItem.BurstBundle(
                    bundleId = "bundle-1",
                    streamKey = "stream-1",
                    streamLabel = "Build Bot",
                    accountId = threads.first().accountId,
                    mailboxId = threads.first().mailboxId,
                    windowStart = threads.last().latest.receivedAt,
                    windowEnd = threads.first().latest.receivedAt,
                    unreadCount = 1,
                    totalCount = threads.size,
                    summaryRollup = "Build completed",
                    threads = threads,
                )

            // Unknown exceptions map to action-specific fallback resource IDs
            vm.archiveBundle(bundle)
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.thread_error_archive, vm.uiState.value.errorMessageRes)

            vm.deleteBundle(bundle)
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.thread_error_delete, vm.uiState.value.errorMessageRes)

            vm.markBundleRead(bundle, markRead = true)
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.error_action_failed, vm.uiState.value.errorMessageRes)

            vm.toggleBundleFlag(bundle)
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.thread_error_update_flag, vm.uiState.value.errorMessageRes)

            // Domain exceptions map to their domain resource IDs
            failureToThrow = MailCoreException.Network("connection reset")
            vm.archiveBundle(bundle)
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.error_network, vm.uiState.value.errorMessageRes)
        }

    @Test
    fun batchToggleFlagUsesLocalizedUndoFormatterForFlagAndUnflag() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val unflaggedThreads =
                vm.uiState.value.threads
                    .filter { !it.isFlagged }
                    .take(2)
            assertTrue(unflaggedThreads.isNotEmpty())
            unflaggedThreads.forEach { vm.toggleSelection(it.key) }

            vm.batchToggleFlag { shouldFlag, count ->
                if (shouldFlag) "已标星 $count 封会话" else "已取消 $count 封会话的标星"
            }
            advanceUntilIdle()
            assertEquals("已标星 ${unflaggedThreads.size} 封会话", vm.activeUndo.value?.message)

            // Now select the newly flagged threads and unflag them
            unflaggedThreads.forEach { vm.toggleSelection(it.key) }
            vm.batchToggleFlag { shouldFlag, count ->
                if (shouldFlag) "已标星 $count 封会话" else "已取消 $count 封会话的标星"
            }
            advanceUntilIdle()
            assertEquals("已取消 ${unflaggedThreads.size} 封会话的标星", vm.activeUndo.value?.message)
        }

    @Test
    fun coldStartAfterBootHitsPrefetchedInboxPagesWithoutSecondQuery() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val inboxItemCalls = AtomicInteger(0)
            val nonProbeListThreadsCalls = AtomicInteger(0)
            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        if (!(limit == 1 && filter.unread)) {
                            nonProbeListThreadsCalls.incrementAndGet()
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
                        groupByThread: Boolean,
                    ): top.xihale.puremail.core.InboxListPage {
                        inboxItemCalls.incrementAndGet()
                        return delegate.listInboxItems(scope, filter, category, cursor, limit, config, groupByThread)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )

            repo.boot(prefetchUi = true)
            assertEquals(1, inboxItemCalls.get())
            assertEquals(0, nonProbeListThreadsCalls.get())
            assertNotNull(repo.getCachedInboxListPage(ThreadScope.Unified, ThreadFilter(), Category.PRIMARY))

            val vm = MailboxViewModel(repo, settings)
            // Prefetched page is rendered immediately on init before any coroutine resumes.
            assertFalse(vm.uiState.value.isLoading)
            assertTrue(
                vm.uiState.value.displayItems
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )

            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertEquals(1, inboxItemCalls.get())
            assertEquals(0, nonProbeListThreadsCalls.get())
        }

    private data class RecordedInboxCall(
        val cursor: String?,
        val limit: Int,
        val returnedCount: Int,
    )

    private fun syntheticThread(
        index: Int,
        receivedAt: Double,
        subject: String = "Thread #$index",
        unread: Boolean = index % 2 == 0,
    ): ThreadSummary {
        val threadId = "t-$index"
        val email =
            EmailSummary(
                id = "e-$index",
                accountId = "acc-1",
                threadId = threadId,
                subject = subject,
                from = listOf(Address("Sender $index", "sender$index@example.com")),
                to = listOf(Address("Alex", "alex@example.com")),
                preview = "Preview for $subject",
                receivedAt = receivedAt,
                isSeen = !unread,
            )
        return ThreadSummary(
            key = "1:$threadId",
            threadId = threadId,
            mailboxId = "1",
            accountId = "acc-1",
            latest = email,
            messageCount = 1,
            unreadCount = if (unread) 1 else 0,
            isFlagged = false,
            hasAttachment = false,
            lastReceivedAt = receivedAt,
            category = Category.PRIMARY,
        )
    }

    @Test
    fun scrollingTenPagesUsesCursorPaginationWithFixedPageSizeAndFetches500Threads() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val baseTs = 1_765_900_000_000.0
            val allThreads =
                (0 until 550).map { i ->
                    syntheticThread(index = i, receivedAt = baseTs - i * 1_000.0)
                }
            val recordedCalls = mutableListOf<RecordedInboxCall>()

            val pagingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                        groupByThread: Boolean,
                    ): InboxListPage {
                        val startOffset = cursor?.toIntOrNull() ?: 0
                        val slice = allThreads.drop(startOffset).take(limit)
                        val nextCursor =
                            if (startOffset + slice.size < allThreads.size) {
                                (startOffset + slice.size).toString()
                            } else {
                                null
                            }
                        recordedCalls +=
                            RecordedInboxCall(
                                cursor = cursor,
                                limit = limit,
                                returnedCount = slice.size,
                            )
                        return InboxListPage(
                            items = slice.map { InboxListItem.SingleThread(it) },
                            nextCursor = nextCursor,
                            rawThreadCount = slice.size,
                        )
                    }
                }

            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = pagingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Scroll 9 more pages (10 pages total = 500 threads)
            repeat(9) {
                vm.loadMore()
                advanceUntilIdle()
            }

            assertEquals(10, recordedCalls.size)
            assertNull(recordedCalls[0].cursor)
            assertEquals(50, recordedCalls[0].limit)
            // Regression guard: every loadMore() call must use a non-null cursor and fixed limit = 50
            for (pageIndex in 1 until 10) {
                assertNotNull("Page $pageIndex must pass non-null cursor", recordedCalls[pageIndex].cursor)
                assertEquals("Page $pageIndex must request DEFAULT_PAGE_SIZE (50)", 50, recordedCalls[pageIndex].limit)
            }
            val totalFetched = recordedCalls.sumOf { it.returnedCount }
            assertEquals(500, totalFetched)
            assertEquals(500, vm.uiState.value.threads.size)
            assertEquals(500, vm.uiState.value.rawThreadCount)
            assertEquals(
                500,
                vm.uiState.value.threads
                    .map { it.key }
                    .toSet()
                    .size,
            )
            assertEquals("500", vm.uiState.value.nextCursor)
        }

    @Test
    fun debouncedSoftReloadSplicesHeadPageOntoRetainedTailAndDropsDeletedSelections() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val baseTs = 1_765_900_000_000.0
            val backingThreads =
                (0 until 300)
                    .map { i ->
                        syntheticThread(index = i, receivedAt = baseTs - i * 1_000.0)
                    }.toMutableList()
            val recordedCalls = mutableListOf<RecordedInboxCall>()

            val pagingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                        groupByThread: Boolean,
                    ): InboxListPage {
                        val startOffset = cursor?.toIntOrNull() ?: 0
                        val slice = backingThreads.drop(startOffset).take(limit)
                        val nextCursor =
                            if (startOffset + slice.size < backingThreads.size) {
                                (startOffset + slice.size).toString()
                            } else {
                                null
                            }
                        recordedCalls +=
                            RecordedInboxCall(
                                cursor = cursor,
                                limit = limit,
                                returnedCount = slice.size,
                            )
                        return InboxListPage(
                            items = slice.map { InboxListItem.SingleThread(it) },
                            nextCursor = nextCursor,
                            rawThreadCount = slice.size,
                        )
                    }
                }

            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = pagingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Load 4 more pages so 250 threads are loaded
            repeat(4) {
                vm.loadMore()
                advanceUntilIdle()
            }
            assertEquals(250, vm.uiState.value.threads.size)

            val deletedHeadThread = vm.uiState.value.threads[1]
            val retainedTailThread = vm.uiState.value.threads[150]
            vm.toggleSelection(deletedHeadThread.key)
            vm.toggleSelection(retainedTailThread.key)
            assertEquals(setOf(deletedHeadThread.key, retainedTailThread.key), vm.uiState.value.selectedThreadKeys)

            // Mutate head page: update thread #0 and delete thread #1
            val updatedHead0 =
                backingThreads[0].copy(
                    latest = backingThreads[0].latest.copy(subject = "Updated Head Subject"),
                )
            backingThreads[0] = updatedHead0
            backingThreads.removeAt(1)

            val callsBeforeReload = recordedCalls.size
            delegate.emitEvent(CoreEvent.MailboxesChanged(listOf("1")))
            runCurrent()
            advanceUntilIdle()

            assertEquals(callsBeforeReload + 1, recordedCalls.size)
            val reloadCall = recordedCalls.last()
            assertNull(reloadCall.cursor)
            assertEquals(50, reloadCall.limit)

            val afterThreads = vm.uiState.value.threads
            assertEquals("Updated Head Subject", afterThreads.first().latest.subject)
            assertFalse(afterThreads.any { it.key == deletedHeadThread.key })
            assertTrue(afterThreads.any { it.key == retainedTailThread.key })
            assertEquals(249, afterThreads.size)
            assertEquals(afterThreads.size, afterThreads.map { it.key }.toSet().size)
            assertEquals(setOf(retainedTailThread.key), vm.uiState.value.selectedThreadKeys)
            assertEquals("250", vm.uiState.value.nextCursor)
        }

    @Test
    fun loadOlderFromServerAppendsFromTailCursorWithFixedPageSize() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val baseTs = 1_765_900_000_000.0
            val backingThreads =
                (0 until 100)
                    .map { i ->
                        syntheticThread(index = i, receivedAt = baseTs - i * 1_000.0)
                    }.toMutableList()
            val recordedCalls = mutableListOf<RecordedInboxCall>()

            val pagingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                        groupByThread: Boolean,
                    ): InboxListPage {
                        val startOffset = cursor?.toIntOrNull() ?: 0
                        val slice = backingThreads.drop(startOffset).take(limit)
                        val nextCursor =
                            if (startOffset + slice.size < backingThreads.size) {
                                (startOffset + slice.size).toString()
                            } else {
                                null
                            }
                        recordedCalls +=
                            RecordedInboxCall(
                                cursor = cursor,
                                limit = limit,
                                returnedCount = slice.size,
                            )
                        return InboxListPage(
                            items = slice.map { InboxListItem.SingleThread(it) },
                            nextCursor = nextCursor,
                            rawThreadCount = slice.size,
                        )
                    }

                    override suspend fun loadOlder(mailboxId: String) {
                        if (backingThreads.size == 100) {
                            for (i in 100 until 150) {
                                backingThreads += syntheticThread(index = i, receivedAt = baseTs - i * 1_000.0)
                            }
                        }
                        delegate.emitEvent(CoreEvent.SyncState("acc-1", SyncStatus.Syncing))
                        delegate.emitEvent(CoreEvent.SyncState("acc-1", SyncStatus.Idle()))
                    }
                }

            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = pagingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            // Load page 2 -> reaches local end (100 threads, nextCursor == null)
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(100, vm.uiState.value.threads.size)
            assertNull(vm.uiState.value.nextCursor)

            val callsBeforeOlder = recordedCalls.size
            vm.loadMore()
            advanceUntilIdle()

            assertEquals(callsBeforeOlder + 1, recordedCalls.size)
            val appendCall = recordedCalls.last()
            assertEquals("100", appendCall.cursor)
            assertEquals(50, appendCall.limit)
            assertEquals(150, vm.uiState.value.threads.size)
            assertEquals(150, vm.uiState.value.rawThreadCount)
        }

    @Test
    fun softReloadResetsToHeadPageWhenBurstOrFilterSettingsChange() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val baseTs = 1_765_900_000_000.0
            val backingThreads =
                (0 until 150).map { i ->
                    syntheticThread(index = i, receivedAt = baseTs - i * 1_000.0)
                }

            val pagingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                        groupByThread: Boolean,
                    ): InboxListPage {
                        val startOffset = cursor?.toIntOrNull() ?: 0
                        val slice = backingThreads.drop(startOffset).take(limit)
                        val nextCursor =
                            if (startOffset + slice.size < backingThreads.size) {
                                (startOffset + slice.size).toString()
                            } else {
                                null
                            }
                        return InboxListPage(
                            items = slice.map { InboxListItem.SingleThread(it) },
                            nextCursor = nextCursor,
                            rawThreadCount = slice.size,
                        )
                    }
                }

            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = pagingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(100, vm.uiState.value.threads.size)

            // Changing unbundledStreams must reset to a fresh 50-thread head page
            vm.unbundleBurst("acc-1", "1", "list:builds")
            advanceUntilIdle()
            assertEquals(50, vm.uiState.value.threads.size)

            // Scroll again to 100, then change stream rules -> resets to 50
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(100, vm.uiState.value.threads.size)
            repo.setStreamRule(
                accountId = null,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "list:builds",
                deliveryMode = DeliveryMode.INSTANT,
            )
            advanceUntilIdle()
            assertEquals(50, vm.uiState.value.threads.size)

            // Scroll again to 100, then change filterCriteria -> resets to 50
            vm.loadMore()
            advanceUntilIdle()
            assertEquals(100, vm.uiState.value.threads.size)
            vm.applyFilter(FilterCriteria(unread = true))
            advanceUntilIdle()
            assertEquals(50, vm.uiState.value.threads.size)
        }

    @Test
    fun pinSwipeMovesThreadToPinnedSectionOrderedMostRecentlyPinnedAndUndoReverts() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.threads.size >= 2)
            val first = vm.uiState.value.threads[0]
            val second = vm.uiState.value.threads[1]
            val initialChronologicalCount = vm.uiState.value.threads.size

            vm.performSwipeAction(
                thread = first,
                action = SwipeAction.PIN,
                pinnedUndoMessage = "Pinned to top",
                unpinnedUndoMessage = "Unpinned",
            )
            advanceUntilIdle()

            assertEquals(
                listOf(first.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertEquals(initialChronologicalCount - 1, vm.uiState.value.threads.size)
            assertFalse(
                vm.uiState.value.threads
                    .any { it.key == first.key },
            )
            assertEquals("Pinned to top", vm.activeUndo.value?.message)

            vm.togglePin(second, pinnedUndoMessage = "Pinned to top", unpinnedUndoMessage = "Unpinned")
            advanceUntilIdle()

            // Most recently pinned appears first in the Pinned section
            assertEquals(
                listOf(second.key, first.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertEquals(initialChronologicalCount - 2, vm.uiState.value.threads.size)
            assertFalse(
                vm.uiState.value.threads
                    .any { it.key == second.key },
            )

            // Undo reverts pinning of the second thread
            vm.undoLastAction()
            advanceUntilIdle()

            assertEquals(
                listOf(first.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == second.key },
            )
        }

    @Test
    fun pinnedSectionCollapseTogglePersistsInSettings() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertFalse(settings.settings.value.pinnedSectionCollapsed)

            vm.togglePinnedSectionCollapsed()
            advanceUntilIdle()
            assertTrue(settings.settings.value.pinnedSectionCollapsed)

            vm.togglePinnedSectionCollapsed()
            advanceUntilIdle()
            assertFalse(settings.settings.value.pinnedSectionCollapsed)
        }

    @Test
    fun pinnedFilterShowsOnlyPinnedThreadsWithoutDuplicatingChronologicalList() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val target =
                vm.uiState.value.threads
                    .first()
            vm.togglePin(target)
            advanceUntilIdle()

            vm.applyFilter(FilterCriteria(pinned = true))
            advanceUntilIdle()

            assertTrue(settings.settings.value.filterEnabled)
            assertEquals(
                listOf(target.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertTrue(
                vm.uiState.value.threads
                    .isEmpty(),
            )

            vm.clearFilter()
            advanceUntilIdle()

            assertFalse(settings.settings.value.filterEnabled)
            assertEquals(
                listOf(target.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertFalse(
                vm.uiState.value.threads
                    .any { it.key == target.key },
            )
        }

    @Test
    fun batchTogglePinPinsAndUnpinsSelectedThreadsWithUndo() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val targets =
                vm.uiState.value.threads
                    .take(2)
            assertEquals(2, targets.size)
            targets.forEach { vm.toggleSelection(it.key) }

            vm.batchTogglePin { shouldPin, count ->
                if (shouldPin) "Pinned $count conversations" else "Unpinned $count conversations"
            }
            advanceUntilIdle()

            assertEquals("Pinned 2 conversations", vm.activeUndo.value?.message)
            assertEquals(
                targets.map { it.key }.toSet(),
                vm.uiState.value.pinnedThreads
                    .map { it.key }
                    .toSet(),
            )
            assertFalse(vm.uiState.value.isSelectionMode)

            // Select pinned threads and batch unpin
            vm.uiState.value.pinnedThreads
                .forEach { vm.toggleSelection(it.key) }
            vm.batchTogglePin { shouldPin, count ->
                if (shouldPin) "Pinned $count conversations" else "Unpinned $count conversations"
            }
            advanceUntilIdle()

            assertEquals("Unpinned 2 conversations", vm.activeUndo.value?.message)
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .isEmpty(),
            )
            assertTrue(
                targets.all { t ->
                    vm.uiState.value.threads
                        .any { it.key == t.key }
                },
            )
        }

    @Test
    fun togglePinOptimisticallyRepartitionsAndRollsBackOnFailure() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldFailPin = false
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        if (shouldFailPin) {
                            throw IllegalStateException("Simulated pin failure")
                        }
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val target =
                vm.uiState.value.threads
                    .first()
            val initialDisplayKeys =
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .map { it.key }

            // Optimistic pin updates immediately before coroutine completion
            vm.togglePin(target)
            assertEquals(
                listOf(target.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .first()
                    .isPinned,
            )
            assertFalse(
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .any { it.key == target.key },
            )
            advanceUntilIdle()
            assertEquals(
                listOf(target.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )

            // Optimistic unpin fails and rolls back to pinnedThreads
            val pinnedTarget =
                vm.uiState.value.pinnedThreads
                    .first()
            shouldFailPin = true
            vm.togglePin(pinnedTarget)
            // Immediately unpinned optimistically
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .any { it.key == pinnedTarget.key },
            )
            // After failure, local state rolls back
            advanceUntilIdle()
            assertEquals(
                listOf(pinnedTarget.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            assertFalse(
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .any { it.key == pinnedTarget.key },
            )
            assertEquals(R.string.thread_error_update_pin, vm.uiState.value.errorMessageRes)

            // Now allow unpin to succeed and verify optimistic pin failure rollback too
            shouldFailPin = false
            vm.togglePin(pinnedTarget)
            advanceUntilIdle()
            assertEquals(
                initialDisplayKeys,
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .map { it.key },
            )

            shouldFailPin = true
            vm.togglePin(target)
            assertEquals(
                listOf(target.key),
                vm.uiState.value.pinnedThreads
                    .map { it.key },
            )
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .isEmpty(),
            )
            assertEquals(
                initialDisplayKeys,
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .map { it.key },
            )
        }

    @Test
    fun batchTogglePinOptimisticallyRepartitionsAndRollsBackOnFailure() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var shouldFailPin = false
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setThreadsKeywords(
                        threads: List<ThreadKey>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ): List<String> {
                        if (shouldFailPin) {
                            throw IllegalStateException("Simulated batch pin failure")
                        }
                        return delegate.setThreadsKeywords(threads, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val targets =
                vm.uiState.value.threads
                    .take(2)
            assertEquals(2, targets.size)
            val targetKeys = targets.map { it.key }.toSet()

            // Optimistic batch pin succeeds
            targets.forEach { vm.toggleSelection(it.key) }
            vm.batchTogglePin()
            assertEquals(
                targetKeys,
                vm.uiState.value.pinnedThreads
                    .map { it.key }
                    .toSet(),
            )
            assertTrue(
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .none { it.key in targetKeys },
            )
            assertFalse(vm.uiState.value.isSelectionMode)
            advanceUntilIdle()
            assertEquals(
                targetKeys,
                vm.uiState.value.pinnedThreads
                    .map { it.key }
                    .toSet(),
            )

            // Optimistic batch unpin fails and rolls back
            shouldFailPin = true
            vm.uiState.value.pinnedThreads
                .forEach { vm.toggleSelection(it.key) }
            vm.batchTogglePin()
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .isEmpty(),
            )
            assertTrue(
                targetKeys.all { key ->
                    vm.uiState.value.displayItems
                        .flatMap { it.memberThreads }
                        .any { it.key == key }
                },
            )
            advanceUntilIdle()
            assertEquals(
                targetKeys,
                vm.uiState.value.pinnedThreads
                    .map { it.key }
                    .toSet(),
            )
            assertTrue(
                vm.uiState.value.displayItems
                    .flatMap { it.memberThreads }
                    .none { it.key in targetKeys },
            )
            assertEquals(R.string.thread_error_update_pin, vm.uiState.value.errorMessageRes)
        }

    @Test
    fun `swipe delete in Trash requires confirmation and cancel keeps thread intact`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val trash = repo.mailboxes.value.first { it.accountId == inbox.accountId && it.role == MailboxRole.TRASH }
            val inboxThread = gateway.listThreads(ThreadScope.Mailbox(inbox.id)).threads.first()
            gateway.moveThread(inbox.id, inboxThread.threadId, Destination.Trash, 0)

            val vm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(trash.id))
            advanceUntilIdle()
            val trashThread =
                vm.uiState.value.threads
                    .first()

            vm.performSwipeAction(trashThread, SwipeAction.DELETE)
            advanceUntilIdle()

            val pending = vm.uiState.value.pendingPermanentDelete
            assertNotNull(pending)
            assertEquals(listOf(trashThread), pending!!.threads)
            assertEquals(top.xihale.puremail.data.PermanentDeleteReason.TRASH_OR_JUNK, pending.reason)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == trashThread.key },
            )

            // Dismissing keeps the thread untouched.
            vm.dismissPermanentDeleteDialog()
            assertNull(vm.uiState.value.pendingPermanentDelete)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == trashThread.key },
            )
            assertTrue(gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads.any { it.key == trashThread.key })

            // Re-trigger and confirm expunges permanently and emits non-undoable snackbar.
            vm.performSwipeAction(trashThread, SwipeAction.DELETE)
            vm.confirmPermanentDelete { "Deleted forever" }
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPermanentDelete)
            assertTrue(
                vm.uiState.value.threads
                    .none { it.key == trashThread.key },
            )
            assertTrue(gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads.none { it.key == trashThread.key })
            assertEquals("Deleted forever", undo.activeEntry.value?.message)
            assertNull(undo.activeEntry.value?.actionLabel)
        }

    @Test
    fun `batchDelete in Spam requires confirmation and normal Inbox delete skips dialog`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junk = repo.mailboxes.value.first { it.accountId == inbox.accountId && it.role == MailboxRole.JUNK }

            // Normal Inbox delete moves to Trash immediately with Undo snackbar and no dialog.
            val inboxVm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(inbox.id))
            advanceUntilIdle()
            val normalThread =
                inboxVm.uiState.value.threads
                    .first()
            inboxVm.performSwipeAction(normalThread, SwipeAction.DELETE, deleteUndoMessage = "Moved to Trash")
            advanceUntilIdle()
            assertNull(inboxVm.uiState.value.pendingPermanentDelete)
            assertEquals("Moved to Trash", undo.activeEntry.value?.message)
            assertEquals("Undo", undo.activeEntry.value?.actionLabel)

            val remainingInboxThreads = gateway.listThreads(ThreadScope.Mailbox(inbox.id)).threads
            gateway.moveThread(inbox.id, remainingInboxThreads[0].threadId, Destination.Junk, 0)
            gateway.moveThread(inbox.id, remainingInboxThreads[1].threadId, Destination.Junk, 0)

            // Batch delete in Spam opens confirmation dialog with exact count and keeps selection on cancel.
            val junkVm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(junk.id))
            advanceUntilIdle()
            val spamThreads =
                junkVm.uiState.value.threads
                    .take(2)
            spamThreads.forEach { junkVm.toggleSelection(it.key) }

            junkVm.batchDelete()
            advanceUntilIdle()

            val pending = junkVm.uiState.value.pendingPermanentDelete
            assertNotNull(pending)
            assertEquals(2, pending!!.threads.size)
            assertEquals(top.xihale.puremail.data.PermanentDeleteReason.TRASH_OR_JUNK, pending.reason)
            assertEquals(2, junkVm.uiState.value.selectedThreadKeys.size)

            junkVm.confirmPermanentDelete { count -> "$count conversations deleted forever" }
            advanceUntilIdle()

            assertNull(junkVm.uiState.value.pendingPermanentDelete)
            assertTrue(
                junkVm.uiState.value.selectedThreadKeys
                    .isEmpty(),
            )
            assertTrue(
                junkVm.uiState.value.threads
                    .isEmpty(),
            )
            assertEquals("2 conversations deleted forever", undo.activeEntry.value?.message)
            assertNull(undo.activeEntry.value?.actionLabel)
        }

    @Test
    fun `deleteThread in Trash-less account prompts with NO_TRASH_MAILBOX reason`() =
        runTest {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val trashlessGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> = baseGateway.listMailboxes(accountId).filterNot { it.role == MailboxRole.TRASH }
                }
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = trashlessGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val vm = MailboxViewModel(repo, settings, initialScope = ThreadScope.Mailbox(inbox.id))
            advanceUntilIdle()
            val target =
                vm.uiState.value.threads
                    .first()

            assertTrue(vm.willDeletePermanently(inbox.id))
            vm.deleteThread(target)
            advanceUntilIdle()

            val pending = vm.uiState.value.pendingPermanentDelete
            assertNotNull(pending)
            assertEquals(top.xihale.puremail.data.PermanentDeleteReason.NO_TRASH_MAILBOX, pending!!.reason)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == target.key },
            )

            vm.confirmPermanentDelete { "Deleted forever" }
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPermanentDelete)
            assertTrue(
                vm.uiState.value.threads
                    .none { it.key == target.key },
            )
            assertEquals("Deleted forever", undo.activeEntry.value?.message)
            assertNull(undo.activeEntry.value?.actionLabel)
        }

    @Test
    fun mailboxBannerStatePrioritizesAllSevenStatesAndSuppressesDuplicateInlineError() =
        runTest {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            var failSyncNow = false
            val injectRemoteUnfetchedUnread = 3
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override fun syncNow(accountId: String?) {
                        if (failSyncNow) {
                            throw MailCoreException.Network("Temporary refresh failure")
                        }
                        baseGateway.syncNow(accountId)
                    }

                    override suspend fun listMailboxes(accountId: String?) =
                        baseGateway.listMailboxes(accountId).map { mailbox ->
                            if (mailbox.role == MailboxRole.INBOX) {
                                mailbox.copy(remoteUnfetchedUnread = injectRemoteUnfetchedUnread)
                            } else {
                                mailbox
                            }
                        }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                    ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                )
            repo.boot()
            val accounts = repo.accounts.value
            assertTrue(accounts.size >= 2)
            accounts.forEach { acc ->
                baseGateway.emitEvent(CoreEvent.SecretChanged(acc.id, "token-${acc.id}"))
            }
            runCurrent()
            val firstAccountId = accounts[0].id
            val secondAccountId = accounts[1].id

            val vm = MailboxViewModel(repo, settings)
            val bannerCollector = backgroundScope.launch { vm.mailboxBannerState.collect {} }
            advanceUntilIdle()

            // 7. RemoteUnread appears when no higher-priority condition is active.
            assertEquals(
                MailboxBannerState.RemoteUnread(count = 3 * accounts.size),
                vm.mailboxBannerState.value,
            )

            // 6. EmptyMailboxAction appears in a non-empty Trash folder.
            val trashMailbox =
                repo.mailboxes.value.first { it.accountId == firstAccountId && it.role == MailboxRole.TRASH }
            val inboxThread =
                vm.uiState.value.threads
                    .first { it.accountId == firstAccountId }
            vm.performSwipeAction(inboxThread, SwipeAction.DELETE)
            advanceUntilIdle()
            vm.selectScope(ThreadScope.Mailbox(trashMailbox.id))
            advanceUntilIdle()
            assertEquals(
                MailboxBannerState.EmptyMailboxAction(MailboxRole.TRASH),
                vm.mailboxBannerState.value,
            )

            // 5. Offline overrides EmptyMailboxAction.
            baseGateway.emitEvent(CoreEvent.SyncState(firstAccountId, SyncStatus.Offline))
            runCurrent()
            assertEquals(MailboxBannerState.Offline, vm.mailboxBannerState.value)

            // 4. InlineError (from a failed manual refresh with visible threads) overrides Offline.
            failSyncNow = true
            vm.refresh()
            advanceUntilIdle()
            assertEquals(
                MailboxBannerState.InlineError(message = null, messageRes = R.string.error_network),
                vm.mailboxBannerState.value,
            )

            // 3. SyncError suppresses duplicate InlineError (only SyncError is emitted).
            baseGateway.emitEvent(
                CoreEvent.SyncState(
                    firstAccountId,
                    SyncStatus.Failed(SyncErrorKind.NETWORK, "Server unreachable"),
                ),
            )
            runCurrent()
            assertEquals(
                MailboxBannerState.SyncError(firstAccountId, R.string.error_network),
                vm.mailboxBannerState.value,
            )

            // 2. FailedSend overrides SyncError and InlineError.
            val failedOutbox =
                baseGateway.enqueueFakeOutbox(
                    draft =
                        Draft(
                            accountId = firstAccountId,
                            to = listOf(Address(email = "bob@example.com")),
                            subject = "Failed send",
                        ),
                    status = OutboxStatus.FAILED,
                    lastError = "SMTP rejected",
                )
            repo.refreshOutbox()
            advanceUntilIdle()
            assertEquals(
                MailboxBannerState.FailedSend(count = 1),
                vm.mailboxBannerState.value,
            )

            // 1. AuthRequired takes highest priority over FailedSend, SyncError, and InlineError.
            baseGateway.emitEvent(CoreEvent.AuthRequired(firstAccountId))
            runCurrent()
            assertEquals(
                MailboxBannerState.AuthRequired(firstAccountId),
                vm.mailboxBannerState.value,
            )

            // Clearing FailedSend while AuthRequired and InlineError remain still suppresses InlineError.
            repo.cancelOutboxMessage(failedOutbox.id)
            advanceUntilIdle()
            assertEquals(
                MailboxBannerState.AuthRequired(firstAccountId),
                vm.mailboxBannerState.value,
            )

            // Switching to Unified where secondAccountId is healthy still prioritizes firstAccountId AuthRequired.
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertEquals(
                MailboxBannerState.AuthRequired(firstAccountId),
                vm.mailboxBannerState.value,
            )
            assertTrue(secondAccountId != firstAccountId)

            bannerCollector.cancel()
        }

    @Test
    fun unifiedSmartFolderScopesDisableCategoriesAndSupportCrossAccountFiltering() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            val categoriesCollector = backgroundScope.launch { vm.showCategories.collect {} }
            advanceUntilIdle()

            assertTrue(vm.showCategories.value)
            assertTrue(vm.starredCount.value > 0)

            // UnifiedStarred: categories hidden, only flagged threads across accounts.
            vm.selectScope(ThreadScope.UnifiedStarred)
            advanceUntilIdle()
            assertEquals(ThreadScope.UnifiedStarred, vm.uiState.value.scope)
            assertFalse(vm.showCategories.value)
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.isFlagged },
            )
            assertEquals(vm.uiState.value.threads.size, vm.starredCount.value)

            // UnifiedSent: categories hidden, cross-account sent threads.
            vm.selectScope(ThreadScope.UnifiedSent)
            advanceUntilIdle()
            assertEquals(ThreadScope.UnifiedSent, vm.uiState.value.scope)
            assertFalse(vm.showCategories.value)

            // UnifiedDrafts: categories hidden, cross-account drafts threads.
            vm.selectScope(ThreadScope.UnifiedDrafts)
            advanceUntilIdle()
            assertEquals(ThreadScope.UnifiedDrafts, vm.uiState.value.scope)
            assertFalse(vm.showCategories.value)

            // UnifiedAllMail: categories hidden, merges non-Trash/Junk threads across accounts, supports account filter.
            vm.selectScope(ThreadScope.UnifiedAllMail)
            advanceUntilIdle()
            assertEquals(ThreadScope.UnifiedAllMail, vm.uiState.value.scope)
            assertFalse(vm.showCategories.value)
            val allAccountIds =
                vm.uiState.value.threads
                    .map { it.accountId }
                    .toSet()
            assertTrue("Expected multi-account threads in UnifiedAllMail", allAccountIds.size >= 2)

            val firstAccountId =
                repo.accounts.value
                    .first()
                    .id
            vm.applyFilter(FilterCriteria(accountIds = listOf(firstAccountId)))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.threads
                    .isNotEmpty(),
            )
            assertTrue(
                vm.uiState.value.threads
                    .all { it.accountId == firstAccountId },
            )

            // Returning to Unified Inbox re-enables category tabs.
            vm.clearFilter()
            vm.selectScope(ThreadScope.Unified)
            advanceUntilIdle()
            assertTrue(vm.showCategories.value)

            categoriesCollector.cancel()
        }

    @Test
    fun swipeMuteAndBulkToggleMuteUpdateMutedScopeAndUndo() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                    ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                )
            repo.boot()
            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val firstThread =
                vm.uiState.value.threads
                    .first()
            vm.performSwipeAction(firstThread, SwipeAction.MUTE, mutedUndoMessage = "Conversation muted")
            advanceUntilIdle()

            assertTrue(repo.threadIsMuted(firstThread.threadId))
            assertEquals("Conversation muted", undoManager.activeEntry.value?.message)
            assertEquals(1, repo.mutedCount.value)

            // Switch to Muted scope -> shows the muted thread
            vm.selectScope(ThreadScope.Muted)
            advanceUntilIdle()
            assertEquals(ThreadScope.Muted, vm.uiState.value.scope)
            assertTrue(
                vm.uiState.value.threads
                    .any { it.threadId == firstThread.threadId },
            )

            // Bulk unmute from Muted scope removes it
            val mutedRow =
                vm.uiState.value.threads
                    .first { it.threadId == firstThread.threadId }
            vm.toggleSelection(mutedRow.key)
            vm.batchToggleMute()
            advanceUntilIdle()

            assertFalse(repo.threadIsMuted(firstThread.threadId))
            assertEquals(0, repo.mutedCount.value)
            assertTrue(
                vm.uiState.value.threads
                    .none { it.threadId == firstThread.threadId },
            )
        }

    @Test
    fun applySortOrderPersistsInSettingsAndReloadsThreadsInRequestedOrder() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val newestOrder =
                vm.uiState.value.threads
                    .map { it.latest.receivedAt }
            assertTrue(newestOrder.size >= 2)
            assertEquals(newestOrder.sortedDescending(), newestOrder)

            vm.applySortOrder(InboxSortOrder.OLDEST_FIRST)
            advanceUntilIdle()

            assertEquals(InboxSortOrder.OLDEST_FIRST, settings.settings.value.inboxSortOrder)
            val oldestOrder =
                vm.uiState.value.threads
                    .map { it.latest.receivedAt }
            assertEquals(oldestOrder.sorted(), oldestOrder)

            vm.applySortOrder(InboxSortOrder.UNREAD_FIRST)
            advanceUntilIdle()

            assertEquals(InboxSortOrder.UNREAD_FIRST, settings.settings.value.inboxSortOrder)
            val unreadFlags =
                vm.uiState.value.threads
                    .map { it.unreadCount > 0 }
            assertEquals(unreadFlags.sortedByDescending { it }, unreadFlags)

            vm.applySortOrder(InboxSortOrder.SENDER_ASC)
            advanceUntilIdle()

            assertEquals(InboxSortOrder.SENDER_ASC, settings.settings.value.inboxSortOrder)
            val senderKeys =
                vm.uiState.value.threads.map { thread ->
                    val sender = thread.latest.from.firstOrNull()
                    (sender?.name?.takeIf { it.isNotBlank() } ?: sender?.email.orEmpty()).lowercase()
                }
            assertEquals(senderKeys.sorted(), senderKeys)

            // Resetting via clearFilter restores NEWEST_FIRST
            vm.clearFilter()
            advanceUntilIdle()

            assertEquals(InboxSortOrder.NEWEST_FIRST, settings.settings.value.inboxSortOrder)
            val resetOrder =
                vm.uiState.value.threads
                    .map { it.latest.receivedAt }
            assertEquals(resetOrder.sortedDescending(), resetOrder)
        }

    @Test
    fun applyFilterWithSortOrderUpdatesBothAndSnoozedIgnoresCustomSort() =
        runTest {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val observedFilters = mutableListOf<Pair<ThreadScope, ThreadFilter>>()
            val recordingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun listInboxItems(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        config: BurstBundleConfig,
                        groupByThread: Boolean,
                    ): InboxListPage {
                        observedFilters.add(scope to filter)
                        return baseGateway.listInboxItems(
                            scope = scope,
                            filter = filter,
                            category = category,
                            cursor = cursor,
                            limit = limit,
                            config = config,
                            groupByThread = groupByThread,
                        )
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = recordingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.applyFilter(FilterCriteria(unread = true), InboxSortOrder.STARRED_FIRST)
            advanceUntilIdle()

            assertTrue(settings.settings.value.filterEnabled)
            assertTrue(settings.settings.value.filterCriteria.unread)
            assertEquals(InboxSortOrder.STARRED_FIRST, settings.settings.value.inboxSortOrder)
            assertEquals(
                ThreadSortOrder.STARRED_FIRST,
                observedFilters.last { it.first is ThreadScope.Unified }.second.sortOrder,
            )

            // Switching to Snoozed keeps sortOrder locked to NEWEST_FIRST (backend locks to remind_at asc)
            vm.selectScope(ThreadScope.Snoozed)
            advanceUntilIdle()

            assertEquals(
                ThreadSortOrder.NEWEST_FIRST,
                observedFilters.last { it.first is ThreadScope.Snoozed }.second.sortOrder,
            )
        }

    @Test
    fun unpinningThreadRestoresPositionUsingActiveSortOrder() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val target =
                vm.uiState.value.threads
                    .first()
            vm.togglePin(target)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .any { it.key == target.key },
            )

            vm.applySortOrder(InboxSortOrder.OLDEST_FIRST)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.pinnedThreads
                    .any { it.key == target.key },
            )

            val pinnedTarget =
                vm.uiState.value.pinnedThreads
                    .first { it.key == target.key }
            vm.togglePin(pinnedTarget)
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.pinnedThreads
                    .none { it.key == target.key },
            )
            assertTrue(
                vm.uiState.value.threads
                    .any { it.key == target.key },
            )
            val timestamps =
                vm.uiState.value.threads
                    .map { it.latest.receivedAt }
            assertEquals(timestamps.sorted(), timestamps)
        }
}
