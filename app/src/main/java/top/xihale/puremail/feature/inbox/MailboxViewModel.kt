package top.xihale.puremail.feature.inbox

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxListPage
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.InboxSortOrder
import top.xihale.puremail.data.LocalFallbackDraft
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.PermanentDeleteReason
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoEntry
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

@Immutable
sealed interface PaginationState {
    data object Idle : PaginationState

    data object LoadingLocalPage : PaginationState

    data object LoadingOlderFromServer : PaginationState

    data object ReachedServerEnd : PaginationState
}

@Immutable
sealed interface MailboxSheet {
    data object Filters : MailboxSheet

    data object AccountSwitcher : MailboxSheet

    data class Remind(
        val thread: ThreadSummary,
    ) : MailboxSheet

    data class Move(
        val threads: List<ThreadSummary>,
    ) : MailboxSheet
}

@Immutable
sealed interface InboxSyncBannerState {
    data object None : InboxSyncBannerState

    data class AuthRequired(
        val accountId: String,
    ) : InboxSyncBannerState

    data class SyncError(
        val accountId: String,
        @param:StringRes val messageRes: Int,
    ) : InboxSyncBannerState

    data object Offline : InboxSyncBannerState
}

@Immutable
data class PendingPermanentDelete(
    val threads: List<ThreadSummary>,
    val reason: PermanentDeleteReason,
    val clearSelectionOnConfirm: Boolean = false,
)

@Immutable
data class MailboxUiState(
    val scope: ThreadScope = ThreadScope.Unified,
    val selectedCategory: Category = Category.PRIMARY,
    val displayItems: List<InboxListItem> = emptyList(),
    val pinnedThreads: List<ThreadSummary> = emptyList(),
    val threads: List<ThreadSummary> = emptyList(),
    val rawThreadCount: Int = 0,
    val nextCursor: String? = null,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val pagination: PaginationState = PaginationState.Idle,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val selectedThreadKeys: Set<String> = emptySet(),
    val unreadCategories: Set<Category> = emptySet(),
    val activeSheet: MailboxSheet? = null,
    val showEmptyMailboxDialog: Boolean = false,
    val isEmptyingMailbox: Boolean = false,
    val pendingPermanentDelete: PendingPermanentDelete? = null,
) {
    val isSelectionMode: Boolean get() = selectedThreadKeys.isNotEmpty()
    val isLoadingMore: Boolean
        get() =
            pagination is PaginationState.LoadingLocalPage ||
                pagination is PaginationState.LoadingOlderFromServer
    val isLoadingOlderFromServer: Boolean
        get() = pagination is PaginationState.LoadingOlderFromServer
    val hasReachedServerEnd: Boolean
        get() = pagination is PaginationState.ReachedServerEnd
    val allVisibleThreads: List<ThreadSummary>
        get() = if (pinnedThreads.isEmpty()) threads else pinnedThreads + threads
}

@OptIn(FlowPreview::class)
class MailboxViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    initialScope: ThreadScope = ThreadScope.Unified,
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
    private val cacheManager: CacheManager? = null,
) : ViewModel() {
    private data class UnreadCategoriesCacheKey(
        val scope: ThreadScope,
        val filter: ThreadFilter,
        val unreadFingerprint: List<Pair<String, Int>>,
        val generation: Long,
    )

    private data class LoadedListSnapshotKey(
        val scope: ThreadScope,
        val category: Category?,
        val filter: ThreadFilter,
        val burstConfig: BurstBundleConfig,
        val conversationView: Boolean,
    )

    private val _uiState = MutableStateFlow(MailboxUiState(scope = initialScope))
    val uiState: StateFlow<MailboxUiState> = _uiState.asStateFlow()

    val accounts: StateFlow<List<Account>> = mailRepository.accounts
    val accountAvatars: StateFlow<Map<String, String>> = mailRepository.accountAvatars
    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val starredCount: StateFlow<Int> = mailRepository.starredCount
    val snoozedCount: StateFlow<Int> = mailRepository.snoozedCount
    val mutedCount: StateFlow<Int> = mailRepository.mutedCount
    val syncStates: StateFlow<Map<String, SyncStatus>> = mailRepository.syncStates
    val authRequiredAccountIds: StateFlow<Set<String>> = mailRepository.authRequiredAccountIds
    val settings: StateFlow<UserSettings> = settingsRepository.settings
    val activeUndo: StateFlow<UndoEntry?> = mailRepository.undoManager.activeEntry
    val localFallbackDrafts: StateFlow<List<LocalFallbackDraft>> = mailRepository.localFallbackDrafts

    val showCategories: StateFlow<Boolean> =
        combine(
            _uiState.map { it.scope }.distinctUntilChanged(),
            mailRepository.mailboxes
                .map { list -> list.associate { it.id to it.role } }
                .distinctUntilChanged(),
            settingsRepository.settings.map { it.categoriesEnabled }.distinctUntilChanged(),
        ) { scope, mailboxRoles, categoriesEnabled ->
            if (!categoriesEnabled) return@combine false
            when (scope) {
                is ThreadScope.Unified -> true

                is ThreadScope.Mailbox -> mailboxRoles[scope.mailboxId] == MailboxRole.INBOX

                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedSent,
                is ThreadScope.UnifiedDrafts,
                is ThreadScope.UnifiedAllMail,
                is ThreadScope.Snoozed,
                is ThreadScope.Muted,
                -> false
            }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val inboxSyncBannerState: StateFlow<InboxSyncBannerState> =
        combine(
            _uiState.map { it.scope }.distinctUntilChanged(),
            mailRepository.mailboxes
                .map { list -> list.associate { it.id to it.accountId } }
                .distinctUntilChanged(),
            mailRepository.accounts
                .map { list -> list.map { it.id } }
                .distinctUntilChanged(),
            mailRepository.syncStates,
            mailRepository.authRequiredAccountIds,
        ) { scope, mailboxAccounts, accountIds, states, authRequiredIds ->
            val scopedAccountIds =
                when (scope) {
                    is ThreadScope.Mailbox -> {
                        mailboxAccounts[scope.mailboxId]?.let { listOf(it) }.orEmpty()
                    }

                    is ThreadScope.Unified,
                    is ThreadScope.UnifiedStarred,
                    is ThreadScope.UnifiedSent,
                    is ThreadScope.UnifiedDrafts,
                    is ThreadScope.UnifiedAllMail,
                    is ThreadScope.Snoozed,
                    is ThreadScope.Muted,
                    -> {
                        if (accountIds.isNotEmpty()) {
                            accountIds
                        } else {
                            (authRequiredIds + states.keys).toList()
                        }
                    }
                }
            val authAccountId = scopedAccountIds.firstOrNull { it in authRequiredIds }
            if (authAccountId != null) {
                return@combine InboxSyncBannerState.AuthRequired(authAccountId)
            }
            val failedEntry =
                scopedAccountIds.firstNotNullOfOrNull { id ->
                    val failed = states[id] as? SyncStatus.Failed ?: return@firstNotNullOfOrNull null
                    id to UserFacingErrorMapper.mapSyncFailure(failed).messageRes
                }
            if (failedEntry != null) {
                return@combine InboxSyncBannerState.SyncError(
                    accountId = failedEntry.first,
                    messageRes = failedEntry.second,
                )
            }
            if (scopedAccountIds.isNotEmpty() && scopedAccountIds.all { states[it] is SyncStatus.Offline }) {
                return@combine InboxSyncBannerState.Offline
            }
            InboxSyncBannerState.None
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxSyncBannerState.None)

    private data class BannerUiSnapshot(
        val scope: ThreadScope,
        val isLoading: Boolean,
        val hasVisibleThreads: Boolean,
        val hasThreads: Boolean,
        val errorMessage: String?,
        @param:StringRes val errorMessageRes: Int?,
    )

    val mailboxBannerState: StateFlow<MailboxBannerState> =
        combine(
            inboxSyncBannerState,
            mailRepository.failedSendCount,
            _uiState
                .map { state ->
                    BannerUiSnapshot(
                        scope = state.scope,
                        isLoading = state.isLoading,
                        hasVisibleThreads = state.allVisibleThreads.isNotEmpty(),
                        hasThreads = state.threads.isNotEmpty(),
                        errorMessage = state.errorMessage,
                        errorMessageRes = state.errorMessageRes,
                    )
                }.distinctUntilChanged(),
            mailRepository.mailboxes,
            settingsRepository.settings
                .map { it.filterEnabled to it.filterCriteria }
                .distinctUntilChanged(),
        ) { syncBannerState, failedSendCount, uiSnapshot, mailboxList, filterPair ->
            val (filterEnabled, filterCriteria) = filterPair
            val isFilterActive = filterEnabled && !filterCriteria.scopedFor(uiSnapshot.scope).isEmpty()
            val currentMailbox =
                (uiSnapshot.scope as? ThreadScope.Mailbox)?.let { scope ->
                    mailboxList.firstOrNull { it.id == scope.mailboxId }
                }
            val emptyableRole =
                currentMailbox?.role?.takeIf {
                    it == MailboxRole.TRASH || it == MailboxRole.JUNK
                }
            val hasEmptyableContent =
                currentMailbox != null && (uiSnapshot.hasThreads || currentMailbox.totalCount > 0)
            val scopedUnfetchedUnread =
                when (val scope = uiSnapshot.scope) {
                    is ThreadScope.Unified -> {
                        mailboxList.filter { it.role == MailboxRole.INBOX }.sumOf { it.remoteUnfetchedUnread }
                    }

                    is ThreadScope.Mailbox -> {
                        mailboxList
                            .firstOrNull { it.id == scope.mailboxId && it.role == MailboxRole.INBOX }
                            ?.remoteUnfetchedUnread ?: 0
                    }

                    is ThreadScope.UnifiedStarred,
                    is ThreadScope.UnifiedSent,
                    is ThreadScope.UnifiedDrafts,
                    is ThreadScope.UnifiedAllMail,
                    is ThreadScope.Snoozed,
                    is ThreadScope.Muted,
                    -> {
                        0
                    }
                }
            resolveMailboxBannerState(
                syncBannerState = syncBannerState,
                failedSendCount = failedSendCount,
                inlineErrorMessage = uiSnapshot.errorMessage,
                inlineErrorMessageRes = uiSnapshot.errorMessageRes,
                hasVisibleThreads = uiSnapshot.hasVisibleThreads,
                isLoading = uiSnapshot.isLoading,
                isFilterActive = isFilterActive,
                emptyableMailboxRole = emptyableRole,
                hasEmptyableMailboxContent = hasEmptyableContent,
                scopedUnfetchedUnread = scopedUnfetchedUnread,
            )
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MailboxBannerState.None)

    val hasDrawerAttention: StateFlow<Boolean> =
        combine(
            mailRepository.syncStates,
            mailRepository.authRequiredAccountIds,
        ) { states, authRequiredIds ->
            authRequiredIds.isNotEmpty() || states.values.any { it is SyncStatus.Failed }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private var loadJob: Job? = null
    private var unreadCategoriesJob: Job? = null
    private var loadMoreJob: Job? = null
    private var refreshJob: Job? = null
    private var prefetchJob: Job? = null
    private var scopeGeneration: Long = 0L
    private var consecutiveEmptyOlderFetches: Int = 0
    private val softReloadRequests =
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private var unreadCacheGeneration: Long = 0L
    private var cachedUnreadKey: UnreadCategoriesCacheKey? = null
    private var cachedUnreadCategories: Set<Category> = emptySet()
    private var lastLoadedSnapshotKey: LoadedListSnapshotKey? = null
    private var lastObservedCursor: String? = null
    private var hasLoadedAdditionalPages: Boolean = false

    init {
        viewModelScope.launch {
            merge(
                mailRepository.mailboxChanges
                    .filter { changedIds -> affectsCurrentScope(changedIds) }
                    .onEach { invalidateUnreadCategoriesCache() }
                    .map { Unit },
                softReloadRequests,
            ).debounce(RELOAD_DEBOUNCE_MS)
                .collect {
                    if (_uiState.value.pagination !is PaginationState.LoadingOlderFromServer) {
                        loadThreads(showLoading = false)
                    }
                }
        }
        viewModelScope.launch {
            settingsRepository.settings
                .map {
                    listOf<Any>(
                        it.filterEnabled,
                        it.filterCriteria,
                        it.inboxSortOrder,
                        it.categoriesEnabled,
                        it.unbundledStreams,
                        it.conversationView,
                    )
                }.distinctUntilChanged()
                .drop(1)
                .collect {
                    loadThreads(showLoading = false, resetToHead = true)
                }
        }
        viewModelScope.launch {
            mailRepository.streamRules
                .drop(1)
                .collect {
                    loadThreads(showLoading = false, resetToHead = true)
                }
        }
        val initialFilter = currentThreadFilter()
        val initialCategory = activeCategoryOrNull()
        val initialBurstConfig = currentBurstConfig()
        val initialConversationView = isConversationView()
        val cachedInitial =
            mailRepository.getCachedInboxListPage(
                scope = initialScope,
                filter = initialFilter,
                category = initialCategory,
                burstConfig = initialBurstConfig,
                groupByThread = initialConversationView,
            )
        if (cachedInitial != null) {
            val flattened = flattenDisplayItems(cachedInitial.items)
            lastLoadedSnapshotKey =
                LoadedListSnapshotKey(
                    scope = initialScope,
                    category = initialCategory,
                    filter = initialFilter,
                    burstConfig = initialBurstConfig,
                    conversationView = initialConversationView,
                )
            lastObservedCursor = cachedInitial.nextCursor
            hasLoadedAdditionalPages = false
            _uiState.update { current ->
                current.copy(
                    displayItems = cachedInitial.items,
                    threads = flattened,
                    rawThreadCount = cachedInitial.rawThreadCount,
                    nextCursor = cachedInitial.nextCursor,
                    isLoading = false,
                    errorMessage = null,
                    errorMessageRes = null,
                )
            }
            if (initialCategory != null) {
                refreshUnreadCategoriesAsync(
                    scope = initialScope,
                    filter = initialFilter,
                    expectedGeneration = scopeGeneration,
                )
            }
            if (isInboxScope(initialScope)) {
                refreshPinnedThreadsAsync(
                    scope = initialScope,
                    filter = initialFilter,
                    category = initialCategory,
                    expectedGeneration = scopeGeneration,
                    groupByThread = initialConversationView,
                )
            }
        } else {
            loadThreads(showLoading = true)
        }
    }

    private fun refreshPinnedThreadsAsync(
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Category?,
        expectedGeneration: Long,
        groupByThread: Boolean = isConversationView(),
    ) {
        viewModelScope.launch {
            val pinned =
                runSuspendCatching {
                    mailRepository.listPinnedThreads(
                        scope = scope,
                        filter = filter,
                        category = category,
                        groupByThread = groupByThread,
                    )
                }.getOrNull() ?: return@launch
            if (scopeGeneration != expectedGeneration) return@launch
            _uiState.update { current ->
                if (scopeGeneration != expectedGeneration || current.scope != scope) {
                    return@update current
                }
                current.copy(pinnedThreads = pinned)
            }
        }
    }

    private fun affectsCurrentScope(changedIds: Set<String>): Boolean {
        if (changedIds.isEmpty()) return true
        return when (val scope = _uiState.value.scope) {
            is ThreadScope.Mailbox -> {
                scope.mailboxId in changedIds
            }

            is ThreadScope.Snoozed,
            is ThreadScope.Muted,
            is ThreadScope.UnifiedStarred,
            is ThreadScope.UnifiedAllMail,
            -> {
                true
            }

            is ThreadScope.UnifiedSent -> {
                val knownMailboxes = mailboxes.value
                if (knownMailboxes.isEmpty()) return true
                val sentIds =
                    knownMailboxes
                        .asSequence()
                        .filter { it.role == MailboxRole.SENT }
                        .mapTo(HashSet()) { it.id }
                val knownIds = knownMailboxes.mapTo(HashSet()) { it.id }
                changedIds.any { id -> id in sentIds || id !in knownIds }
            }

            is ThreadScope.UnifiedDrafts -> {
                val knownMailboxes = mailboxes.value
                if (knownMailboxes.isEmpty()) return true
                val draftIds =
                    knownMailboxes
                        .asSequence()
                        .filter { it.role == MailboxRole.DRAFTS }
                        .mapTo(HashSet()) { it.id }
                val knownIds = knownMailboxes.mapTo(HashSet()) { it.id }
                changedIds.any { id -> id in draftIds || id !in knownIds }
            }

            is ThreadScope.Unified -> {
                val knownMailboxes = mailboxes.value
                if (knownMailboxes.isEmpty()) return true
                val inboxIds =
                    knownMailboxes
                        .asSequence()
                        .filter { it.role == MailboxRole.INBOX }
                        .mapTo(HashSet()) { it.id }
                val knownIds = knownMailboxes.mapTo(HashSet()) { it.id }
                changedIds.any { id -> id in inboxIds || id !in knownIds }
            }
        }
    }

    private fun invalidateUnreadCategoriesCache() {
        unreadCacheGeneration += 1L
        cachedUnreadKey = null
    }

    private fun requestSoftReload() {
        invalidateUnreadCategoriesCache()
        softReloadRequests.tryEmit(Unit)
    }

    fun selectScope(scope: ThreadScope) {
        val current = _uiState.value
        if (current.scope == scope) return
        switchView(scope = scope, category = current.selectedCategory, clearError = true)
        if (scope is ThreadScope.Mailbox) {
            viewModelScope.launch {
                runSuspendCatching { mailRepository.openMailbox(scope.mailboxId) }
            }
        }
    }

    fun selectCategory(category: Category) {
        val current = _uiState.value
        if (current.selectedCategory == category) return
        switchView(scope = current.scope, category = category, clearError = false)
    }

    private fun switchView(
        scope: ThreadScope,
        category: Category,
        clearError: Boolean,
    ) {
        scopeGeneration += 1L
        consecutiveEmptyOlderFetches = 0
        unreadCategoriesJob?.cancel()
        unreadCategoriesJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        refreshJob?.cancel()
        refreshJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        val nextCategory = activeCategoryFor(scope, category)
        val nextFilter = currentThreadFilter(scope)
        val conversationView = isConversationView()
        val cached =
            mailRepository.getCachedInboxListPage(
                scope = scope,
                filter = nextFilter,
                category = nextCategory,
                burstConfig = currentBurstConfig(),
                groupByThread = conversationView,
            )
        val cachedThreads = cached?.let { flattenDisplayItems(it.items) }
        lastLoadedSnapshotKey =
            if (cached != null) {
                LoadedListSnapshotKey(
                    scope = scope,
                    category = nextCategory,
                    filter = nextFilter,
                    burstConfig = currentBurstConfig(),
                    conversationView = conversationView,
                )
            } else {
                null
            }
        lastObservedCursor = cached?.nextCursor
        hasLoadedAdditionalPages = false
        _uiState.update {
            it.copy(
                scope = scope,
                selectedCategory = category,
                showEmptyMailboxDialog = false,
                pendingPermanentDelete = null,
                displayItems = cached?.items ?: it.displayItems,
                pinnedThreads = if (scope == it.scope && category == it.selectedCategory) it.pinnedThreads else emptyList(),
                threads = cachedThreads ?: it.threads,
                rawThreadCount = cached?.rawThreadCount ?: it.rawThreadCount,
                nextCursor = cached?.nextCursor,
                isLoading = cached == null,
                pagination = PaginationState.Idle,
                isRefreshing = false,
                selectedThreadKeys = emptySet(),
                errorMessage = if (clearError) null else it.errorMessage,
                errorMessageRes = if (clearError) null else it.errorMessageRes,
            )
        }
        loadThreads(showLoading = cached == null, resetToHead = true)
    }

    fun refresh() {
        val targetScope = _uiState.value.scope
        val accountId =
            when (targetScope) {
                is ThreadScope.Unified,
                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedSent,
                is ThreadScope.UnifiedDrafts,
                is ThreadScope.UnifiedAllMail,
                is ThreadScope.Snoozed,
                is ThreadScope.Muted,
                -> null

                is ThreadScope.Mailbox -> mailboxes.value.firstOrNull { it.id == targetScope.mailboxId }?.accountId
            }
        performRefresh(accountId)
    }

    fun syncAll() {
        performRefresh(accountId = null)
    }

    private fun performRefresh(accountId: String?) {
        val expectedGeneration = scopeGeneration
        consecutiveEmptyOlderFetches = 0
        loadJob?.cancel()
        loadJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        refreshJob?.cancel()
        refreshJob =
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        isRefreshing = true,
                        pagination = PaginationState.Idle,
                        errorMessage = null,
                        errorMessageRes = null,
                    )
                }
                val startMs = System.currentTimeMillis()
                try {
                    val targetAccountIds =
                        if (accountId != null) {
                            listOf(accountId)
                        } else {
                            accounts.value.map { it.id }
                        }
                    invalidateUnreadCategoriesCache()
                    runSuspendCatching { mailRepository.surfaceDueReminders() }
                    val syncResult = runSuspendCatching { mailRepository.syncNowOrThrow(accountId) }
                    if (syncResult.isFailure) {
                        val err = syncResult.exceptionOrNull()
                        val mapped =
                            err?.let {
                                UserFacingErrorMapper.map(it, fallbackRes = R.string.inbox_error_sync_failed)
                            }
                        Log.w(
                            TAG,
                            "Manual refresh failed: ${mapped?.diagnosticDetail ?: UserFacingErrorMapper.sanitizeDiagnostic(err?.message)}",
                        )
                        if (scopeGeneration == expectedGeneration) {
                            _uiState.update {
                                it.copy(
                                    errorMessage = null,
                                    errorMessageRes = mapped?.messageRes ?: R.string.inbox_error_sync_failed,
                                )
                            }
                        }
                        return@launch
                    }
                    awaitSyncCycle(
                        targetAccountIds = targetAccountIds,
                        startTimeoutMs = REFRESH_SYNC_START_TIMEOUT_MS,
                        finishTimeoutMs = REFRESH_SYNC_FINISH_TIMEOUT_MS,
                        expectedGeneration = expectedGeneration,
                    )
                    if (scopeGeneration == expectedGeneration) {
                        loadThreadsSuspend(
                            showLoading = false,
                            expectedGeneration = expectedGeneration,
                            resetToHead = true,
                        )
                        val failedStatus =
                            targetAccountIds
                                .mapNotNull { id -> syncStates.value[id] as? SyncStatus.Failed }
                                .firstOrNull()
                        if (failedStatus != null) {
                            val mapped = UserFacingErrorMapper.mapSyncFailure(failedStatus)
                            Log.w(
                                TAG,
                                "Manual refresh sync failed (${failedStatus.kind}): ${mapped.diagnosticDetail ?: UserFacingErrorMapper.sanitizeDiagnostic(failedStatus.message)}",
                            )
                            _uiState.update {
                                it.copy(
                                    errorMessage = null,
                                    errorMessageRes = mapped.messageRes,
                                )
                            }
                        }
                    }
                    val remainingMs = MIN_REFRESH_INDICATOR_MS - (System.currentTimeMillis() - startMs)
                    if (remainingMs > 0L && scopeGeneration == expectedGeneration) {
                        delay(remainingMs)
                    }
                } finally {
                    if (scopeGeneration == expectedGeneration) {
                        _uiState.update { it.copy(isRefreshing = false) }
                    }
                }
            }
    }

    private suspend fun awaitSyncCycle(
        targetAccountIds: Collection<String>,
        startTimeoutMs: Long,
        finishTimeoutMs: Long,
        expectedGeneration: Long,
    ) {
        if (targetAccountIds.isEmpty()) return
        val enteredSyncing =
            withTimeoutOrNull(startTimeoutMs) {
                syncStates.first { states ->
                    targetAccountIds.any { id -> states[id] is SyncStatus.Syncing }
                }
                true
            } ?: false
        if (enteredSyncing && scopeGeneration == expectedGeneration) {
            withTimeoutOrNull(finishTimeoutMs) {
                syncStates.first { states ->
                    targetAccountIds.none { id -> states[id] is SyncStatus.Syncing }
                }
            }
        }
    }

    fun loadOlderExplicitly() {
        consecutiveEmptyOlderFetches = 0
        _uiState.update { it.copy(pagination = PaginationState.Idle) }
        loadMore()
    }

    fun loadMore() {
        val current = _uiState.value
        if (current.isLoading || current.isLoadingMore) return
        val cursor = current.nextCursor
        if (cursor == null) {
            if (!current.hasReachedServerEnd) {
                loadOlderFromServer()
            }
            return
        }
        val expectedGeneration = scopeGeneration
        val targetScope = current.scope
        val targetCategory = current.selectedCategory
        loadMoreJob?.cancel()
        loadMoreJob =
            viewModelScope.launch {
                _uiState.update { it.copy(pagination = PaginationState.LoadingLocalPage) }
                try {
                    val filter = currentThreadFilter()
                    val category = activeCategoryOrNull()
                    val burstConfig = currentBurstConfig()
                    val conversationView = isConversationView()
                    val result =
                        runSuspendCatching {
                            mailRepository.listInboxItems(
                                scope = targetScope,
                                filter = filter,
                                category = category,
                                cursor = cursor,
                                limit = DEFAULT_PAGE_SIZE,
                                burstConfig = burstConfig,
                                groupByThread = conversationView,
                            )
                        }
                    if (scopeGeneration != expectedGeneration) return@launch
                    result
                        .onSuccess { page ->
                            if (page.nextCursor != null) {
                                lastObservedCursor = page.nextCursor
                            }
                            _uiState.update { state ->
                                if (scopeGeneration != expectedGeneration ||
                                    state.scope != targetScope ||
                                    state.selectedCategory != targetCategory
                                ) {
                                    return@update state
                                }
                                val mergedItems =
                                    mergeCursorPageItems(
                                        existingItems = state.displayItems,
                                        incomingItems = page.items,
                                        burstConfig = burstConfig,
                                        sortOrder = currentEffectiveSortOrder(targetScope),
                                    )
                                val mergedThreads = flattenDisplayItems(mergedItems)
                                if (mergedThreads.size > state.threads.size) {
                                    hasLoadedAdditionalPages = true
                                }
                                state.copy(
                                    displayItems = mergedItems,
                                    threads = mergedThreads,
                                    rawThreadCount = mergedThreads.size,
                                    nextCursor = page.nextCursor,
                                    pagination = PaginationState.Idle,
                                )
                            }
                        }.onFailure { err ->
                            Log.w(TAG, "Failed to load local page: ${err.message}", err)
                            val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.inbox_error_load_conversations)
                            _uiState.update { state ->
                                if (scopeGeneration != expectedGeneration) return@update state
                                state.copy(
                                    pagination = PaginationState.Idle,
                                    errorMessage = null,
                                    errorMessageRes = mapped.messageRes,
                                )
                            }
                        }
                } finally {
                    if (scopeGeneration == expectedGeneration) {
                        _uiState.update { state ->
                            if (state.pagination is PaginationState.LoadingLocalPage) {
                                state.copy(pagination = PaginationState.Idle)
                            } else {
                                state
                            }
                        }
                    }
                }
            }
    }

    private fun loadOlderFromServer() {
        val current = _uiState.value
        if (current.isLoading || current.isLoadingMore) return
        val targetScope = current.scope
        val targetMailboxes =
            when (targetScope) {
                is ThreadScope.Mailbox -> mailboxes.value.filter { it.id == targetScope.mailboxId }

                is ThreadScope.Unified -> mailboxes.value.filter { it.role == MailboxRole.INBOX }

                is ThreadScope.UnifiedSent -> mailboxes.value.filter { it.role == MailboxRole.SENT }

                is ThreadScope.UnifiedDrafts -> mailboxes.value.filter { it.role == MailboxRole.DRAFTS }

                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedAllMail,
                -> mailboxes.value.filter { it.role != MailboxRole.TRASH && it.role != MailboxRole.JUNK }

                is ThreadScope.Snoozed,
                is ThreadScope.Muted,
                -> emptyList()
            }
        val targetMailboxIds =
            when (targetScope) {
                is ThreadScope.Mailbox -> listOf(targetScope.mailboxId)

                is ThreadScope.Unified,
                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedSent,
                is ThreadScope.UnifiedDrafts,
                is ThreadScope.UnifiedAllMail,
                -> targetMailboxes.map { it.id }

                is ThreadScope.Snoozed,
                is ThreadScope.Muted,
                -> emptyList()
            }
        if (targetMailboxIds.isEmpty()) {
            _uiState.update { it.copy(pagination = PaginationState.ReachedServerEnd) }
            return
        }
        if (targetMailboxes.isNotEmpty() && targetMailboxes.all { it.totalCount == 0 }) {
            _uiState.update { it.copy(pagination = PaginationState.ReachedServerEnd) }
            return
        }

        val expectedGeneration = scopeGeneration
        val targetAccountIds = targetMailboxes.mapTo(HashSet()) { it.accountId }
        val beforeCount = current.rawThreadCount
        loadMoreJob?.cancel()
        loadMoreJob =
            viewModelScope.launch {
                _uiState.update { it.copy(pagination = PaginationState.LoadingOlderFromServer) }
                try {
                    val dispatchResult =
                        runSuspendCatching {
                            coroutineScope {
                                targetMailboxIds
                                    .map { mailboxId ->
                                        async { mailRepository.loadOlder(mailboxId) }
                                    }.awaitAll()
                            }
                        }
                    if (scopeGeneration != expectedGeneration) return@launch
                    if (dispatchResult.isFailure) {
                        val err = dispatchResult.exceptionOrNull()
                        if (err != null) {
                            Log.w(TAG, "Failed to load older messages: ${err.message}", err)
                        }
                        val mapped =
                            err?.let {
                                UserFacingErrorMapper.map(it, fallbackRes = R.string.inbox_error_load_conversations)
                            }
                        _uiState.update { state ->
                            if (scopeGeneration != expectedGeneration) return@update state
                            state.copy(
                                pagination = PaginationState.ReachedServerEnd,
                                errorMessage = null,
                                errorMessageRes = mapped?.messageRes,
                            )
                        }
                        return@launch
                    }

                    // Wait briefly for the Rust sync worker to enter Syncing (or emit mailboxChanges),
                    // then wait for it to finish syncing the older time window.
                    awaitSyncCycle(
                        targetAccountIds = targetAccountIds,
                        startTimeoutMs = OLDER_SYNC_START_TIMEOUT_MS,
                        finishTimeoutMs = OLDER_SYNC_FINISH_TIMEOUT_MS,
                        expectedGeneration = expectedGeneration,
                    )
                    if (scopeGeneration != expectedGeneration) return@launch

                    val failedStatus =
                        targetAccountIds
                            .mapNotNull { id -> syncStates.value[id] as? SyncStatus.Failed }
                            .firstOrNull()
                    if (failedStatus != null) {
                        Log.w(TAG, "Sync failed while loading older messages (${failedStatus.kind}): ${failedStatus.message}")
                        val mapped = UserFacingErrorMapper.mapSyncFailure(failedStatus)
                        _uiState.update {
                            it.copy(
                                pagination = PaginationState.Idle,
                                errorMessage = null,
                                errorMessageRes = mapped.messageRes,
                            )
                        }
                        return@launch
                    }

                    val beforeAppendState = _uiState.value
                    val targetCategory = beforeAppendState.selectedCategory
                    val tailCursor = deriveTailCursor(beforeAppendState)
                    val filter = currentThreadFilter()
                    val category = activeCategoryOrNull()
                    val burstConfig = currentBurstConfig()
                    val conversationView = isConversationView()
                    val pageResult =
                        runSuspendCatching {
                            mailRepository.listInboxItems(
                                scope = targetScope,
                                filter = filter,
                                category = category,
                                cursor = tailCursor,
                                limit = DEFAULT_PAGE_SIZE,
                                burstConfig = burstConfig,
                                groupByThread = conversationView,
                            )
                        }
                    if (scopeGeneration != expectedGeneration) return@launch
                    var fetchFailed = false
                    pageResult
                        .onSuccess { page ->
                            if (page.nextCursor != null) {
                                lastObservedCursor = page.nextCursor
                            }
                            _uiState.update { state ->
                                if (scopeGeneration != expectedGeneration ||
                                    state.scope != targetScope ||
                                    state.selectedCategory != targetCategory
                                ) {
                                    return@update state
                                }
                                val existingItemKeys = state.displayItems.mapTo(HashSet()) { it.listKey }
                                val existingThreadKeys = state.threads.mapTo(HashSet()) { it.key }
                                val appendedItems =
                                    page.items.filter { item ->
                                        item.listKey !in existingItemKeys &&
                                            item.memberThreads.none { it.key in existingThreadKeys }
                                    }
                                val appendedThreads = flattenDisplayItems(appendedItems)
                                if (appendedItems.isNotEmpty() && state.displayItems.isNotEmpty()) {
                                    hasLoadedAdditionalPages = true
                                }
                                val mergedItems =
                                    if (appendedItems.isEmpty()) {
                                        state.displayItems
                                    } else {
                                        state.displayItems + appendedItems
                                    }
                                val mergedThreads =
                                    if (appendedThreads.isEmpty()) {
                                        state.threads
                                    } else {
                                        state.threads + appendedThreads
                                    }
                                state.copy(
                                    displayItems = mergedItems,
                                    threads = mergedThreads,
                                    rawThreadCount = mergedThreads.size,
                                    nextCursor = page.nextCursor,
                                    errorMessage = null,
                                    errorMessageRes = null,
                                )
                            }
                        }.onFailure { err ->
                            fetchFailed = true
                            Log.w(TAG, "Failed to load newly synced older page: ${err.message}", err)
                            val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.inbox_error_load_conversations)
                            _uiState.update { state ->
                                if (scopeGeneration != expectedGeneration) return@update state
                                state.copy(
                                    pagination = PaginationState.Idle,
                                    errorMessage = null,
                                    errorMessageRes = mapped.messageRes,
                                )
                            }
                        }
                    if (fetchFailed || scopeGeneration != expectedGeneration) return@launch

                    val afterState = _uiState.value
                    val grew = afterState.rawThreadCount > beforeCount || afterState.nextCursor != null
                    if (grew) {
                        consecutiveEmptyOlderFetches = 0
                        _uiState.update { it.copy(pagination = PaginationState.Idle) }
                    } else {
                        consecutiveEmptyOlderFetches += 1
                        val nextPagination =
                            if (consecutiveEmptyOlderFetches >= MAX_EMPTY_OLDER_WINDOWS) {
                                PaginationState.ReachedServerEnd
                            } else {
                                PaginationState.Idle
                            }
                        _uiState.update { it.copy(pagination = nextPagination) }
                    }
                } finally {
                    if (scopeGeneration == expectedGeneration) {
                        _uiState.update { state ->
                            if (state.pagination is PaginationState.LoadingOlderFromServer) {
                                state.copy(pagination = PaginationState.Idle)
                            } else {
                                state
                            }
                        }
                    }
                }
            }
    }

    fun loadThreads(
        showLoading: Boolean = false,
        resetToHead: Boolean = showLoading,
    ) {
        val expectedGeneration = scopeGeneration
        if (_uiState.value.pagination !is PaginationState.LoadingOlderFromServer) {
            loadMoreJob?.cancel()
            loadMoreJob = null
        }
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                loadThreadsSuspend(
                    showLoading = showLoading,
                    expectedGeneration = expectedGeneration,
                    resetToHead = resetToHead,
                )
            }
    }

    private suspend fun loadThreadsSuspend(
        showLoading: Boolean,
        expectedGeneration: Long = scopeGeneration,
        resetToHead: Boolean = showLoading,
    ) {
        if (showLoading) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, errorMessageRes = null) }
        }
        val state = _uiState.value
        val targetScope = state.scope
        val targetCategory = state.selectedCategory
        val filter = currentThreadFilter()
        val category = activeCategoryOrNull()
        val burstConfig = currentBurstConfig()
        val conversationView = isConversationView()
        val snapshotKey =
            LoadedListSnapshotKey(
                scope = targetScope,
                category = category,
                filter = filter,
                burstConfig = burstConfig,
                conversationView = conversationView,
            )
        val shouldReset = resetToHead || lastLoadedSnapshotKey != snapshotKey
        try {
            val isInbox = isInboxScope(targetScope)
            val result =
                runSuspendCatching {
                    coroutineScope {
                        val pinnedDeferred =
                            async {
                                if (isInbox) {
                                    mailRepository.listPinnedThreads(
                                        scope = targetScope,
                                        filter = filter,
                                        category = category,
                                        groupByThread = conversationView,
                                    )
                                } else {
                                    emptyList()
                                }
                            }
                        val pageDeferred =
                            async {
                                if (isInbox && filter.pinned) {
                                    InboxListPage(
                                        items = emptyList(),
                                        rawThreadCount = 0,
                                        nextCursor = null,
                                    )
                                } else {
                                    mailRepository.listInboxItems(
                                        scope = targetScope,
                                        filter = filter,
                                        category = category,
                                        cursor = null,
                                        limit = DEFAULT_PAGE_SIZE,
                                        burstConfig = burstConfig,
                                        groupByThread = conversationView,
                                    )
                                }
                            }
                        Pair(pinnedDeferred.await(), pageDeferred.await())
                    }
                }
            if (scopeGeneration != expectedGeneration) return
            result
                .onSuccess { (pinnedThreads, page) ->
                    if (scopeGeneration != expectedGeneration) return
                    val headThreads = flattenDisplayItems(page.items)
                    _uiState.update { current ->
                        if (scopeGeneration != expectedGeneration ||
                            current.scope != targetScope ||
                            current.selectedCategory != targetCategory
                        ) {
                            return@update current
                        }
                        val canSplice =
                            !shouldReset &&
                                hasLoadedAdditionalPages &&
                                page.nextCursor != null &&
                                headThreads.isNotEmpty() &&
                                current.displayItems.isNotEmpty()
                        if (!canSplice) {
                            lastLoadedSnapshotKey = snapshotKey
                            lastObservedCursor = page.nextCursor
                            hasLoadedAdditionalPages = false
                            val validKeys =
                                (pinnedThreads.asSequence() + headThreads.asSequence())
                                    .mapTo(HashSet()) { it.key }
                            return@update current.copy(
                                displayItems = page.items,
                                pinnedThreads = pinnedThreads,
                                threads = headThreads,
                                rawThreadCount = page.rawThreadCount,
                                nextCursor = page.nextCursor,
                                selectedThreadKeys = current.selectedThreadKeys.intersect(validKeys),
                                isLoading = false,
                                errorMessage = null,
                                errorMessageRes = null,
                            )
                        }

                        val activeSortOrder = currentEffectiveSortOrder(targetScope)
                        val headBoundaryThread = headBoundarySortKey(headThreads, targetScope, activeSortOrder)
                        val headItemKeys = page.items.mapTo(HashSet()) { it.listKey }
                        val headThreadKeys = headThreads.mapTo(HashSet()) { it.key }
                        val pinnedThreadKeys = pinnedThreads.mapTo(HashSet()) { it.key }
                        val retainedTailItems =
                            current.displayItems.filter { item ->
                                item.listKey !in headItemKeys &&
                                    item.memberThreads.none { it.key in headThreadKeys || it.key in pinnedThreadKeys } &&
                                    isOlderThanOrAtHeadBoundary(item, targetScope, activeSortOrder, headBoundaryThread)
                            }
                        val mergedItems =
                            if (retainedTailItems.isEmpty()) {
                                page.items
                            } else {
                                page.items + retainedTailItems
                            }
                        val mergedThreads =
                            if (retainedTailItems.isEmpty()) {
                                headThreads
                            } else {
                                headThreads + flattenDisplayItems(retainedTailItems)
                            }
                        val mergedNextCursor =
                            if (retainedTailItems.isEmpty()) {
                                page.nextCursor
                            } else {
                                current.nextCursor
                            }
                        lastLoadedSnapshotKey = snapshotKey
                        if (retainedTailItems.isEmpty()) {
                            hasLoadedAdditionalPages = false
                            lastObservedCursor = page.nextCursor
                        }
                        val validKeys =
                            (pinnedThreads.asSequence() + mergedThreads.asSequence())
                                .mapTo(HashSet()) { it.key }
                        current.copy(
                            displayItems = mergedItems,
                            pinnedThreads = pinnedThreads,
                            threads = mergedThreads,
                            rawThreadCount = mergedThreads.size,
                            nextCursor = mergedNextCursor,
                            selectedThreadKeys = current.selectedThreadKeys.intersect(validKeys),
                            isLoading = false,
                            errorMessage = null,
                            errorMessageRes = null,
                        )
                    }
                    if (category != null) {
                        refreshUnreadCategoriesAsync(
                            scope = targetScope,
                            filter = filter,
                            expectedGeneration = expectedGeneration,
                        )
                    } else {
                        unreadCategoriesJob?.cancel()
                        unreadCategoriesJob = null
                        _uiState.update { current ->
                            if (scopeGeneration != expectedGeneration || current.unreadCategories.isEmpty()) {
                                current
                            } else {
                                current.copy(unreadCategories = emptySet())
                            }
                        }
                    }
                    scheduleBodyPrefetch(headThreads, expectedGeneration)
                }.onFailure { err ->
                    Log.w(TAG, "Failed to load conversations: ${err.message}", err)
                    val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.inbox_error_load_conversations)
                    _uiState.update { current ->
                        if (scopeGeneration != expectedGeneration) return@update current
                        current.copy(
                            isLoading = false,
                            errorMessage = null,
                            errorMessageRes = mapped.messageRes,
                        )
                    }
                }
        } finally {
            if (scopeGeneration == expectedGeneration) {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun refreshUnreadCategoriesAsync(
        scope: ThreadScope,
        filter: ThreadFilter,
        expectedGeneration: Long,
    ) {
        unreadCategoriesJob?.cancel()
        unreadCategoriesJob =
            viewModelScope.launch {
                val unreadCats =
                    runSuspendCatching {
                        computeUnreadCategories(
                            scope = scope,
                            filter = filter,
                        )
                    }.getOrNull() ?: return@launch
                if (scopeGeneration != expectedGeneration) return@launch
                _uiState.update { current ->
                    if (scopeGeneration != expectedGeneration ||
                        current.scope != scope ||
                        current.unreadCategories == unreadCats
                    ) {
                        return@update current
                    }
                    current.copy(unreadCategories = unreadCats)
                }
            }
    }

    private suspend fun computeUnreadCategories(
        scope: ThreadScope,
        filter: ThreadFilter,
    ): Set<Category> {
        if (!isInboxScope(scope)) return emptySet()

        val cacheKey =
            UnreadCategoriesCacheKey(
                scope = scope,
                filter = filter,
                unreadFingerprint = unreadFingerprintFor(scope),
                generation = unreadCacheGeneration,
            )
        if (cacheKey == cachedUnreadKey) {
            return cachedUnreadCategories
        }

        val result =
            mailRepository.unreadCategories(
                scope = scope,
                filter = filter,
            )
        cachedUnreadKey = cacheKey
        cachedUnreadCategories = result
        return result
    }

    private fun unreadFingerprintFor(scope: ThreadScope): List<Pair<String, Int>> =
        when (scope) {
            is ThreadScope.Unified -> {
                mailboxes.value
                    .asSequence()
                    .filter { it.role == MailboxRole.INBOX }
                    .map { it.id to it.unreadCount }
                    .toList()
            }

            is ThreadScope.Mailbox -> {
                mailboxes.value
                    .firstOrNull { it.id == scope.mailboxId }
                    ?.let { listOf(it.id to it.unreadCount) }
                    ?: emptyList()
            }

            is ThreadScope.UnifiedStarred,
            is ThreadScope.UnifiedSent,
            is ThreadScope.UnifiedDrafts,
            is ThreadScope.UnifiedAllMail,
            is ThreadScope.Snoozed,
            is ThreadScope.Muted,
            -> {
                emptyList()
            }
        }

    private fun isInboxScope(scope: ThreadScope): Boolean =
        when (scope) {
            is ThreadScope.Unified -> {
                true
            }

            is ThreadScope.Mailbox -> {
                mailboxes.value.firstOrNull { it.id == scope.mailboxId }?.role == MailboxRole.INBOX
            }

            is ThreadScope.UnifiedStarred,
            is ThreadScope.UnifiedSent,
            is ThreadScope.UnifiedDrafts,
            is ThreadScope.UnifiedAllMail,
            is ThreadScope.Snoozed,
            is ThreadScope.Muted,
            -> {
                false
            }
        }

    private fun currentEffectiveSortOrder(scope: ThreadScope = _uiState.value.scope): InboxSortOrder =
        if (scope is ThreadScope.Snoozed) {
            InboxSortOrder.NEWEST_FIRST
        } else {
            settingsRepository.settings.value.inboxSortOrder
        }

    private fun currentThreadFilter(scope: ThreadScope = _uiState.value.scope): ThreadFilter {
        val sortOrder = currentEffectiveSortOrder(scope).toThreadSortOrder()
        return if (settingsRepository.settings.value.filterEnabled) {
            settingsRepository.settings.value.filterCriteria
                .scopedFor(scope)
                .toThreadFilter(sortOrder = sortOrder)
        } else {
            ThreadFilter(sortOrder = sortOrder)
        }
    }

    internal fun activeCategoryOrNull(): Category? = activeCategoryFor(_uiState.value.scope, _uiState.value.selectedCategory)

    private fun currentBurstConfig(): BurstBundleConfig {
        val scopedAccountId =
            when (val scope = _uiState.value.scope) {
                is ThreadScope.Mailbox -> mailboxes.value.firstOrNull { it.id == scope.mailboxId }?.accountId

                is ThreadScope.Unified,
                is ThreadScope.UnifiedStarred,
                is ThreadScope.UnifiedSent,
                is ThreadScope.UnifiedDrafts,
                is ThreadScope.UnifiedAllMail,
                is ThreadScope.Snoozed,
                is ThreadScope.Muted,
                -> null
            }
        return mailRepository.defaultBurstBundleConfig(scopedAccountId)
    }

    private fun deriveTailCursor(state: MailboxUiState): String? {
        state.nextCursor?.let { return it }
        val lastThread = state.threads.lastOrNull() ?: return null
        if (lastObservedCursor?.toIntOrNull() != null) {
            return state.rawThreadCount.toString()
        }
        return when (state.scope) {
            is ThreadScope.Snoozed -> {
                val key = (lastThread.remindAt ?: lastThread.lastReceivedAt).toLong()
                "$key:0"
            }

            is ThreadScope.Unified,
            is ThreadScope.UnifiedStarred,
            is ThreadScope.UnifiedSent,
            is ThreadScope.UnifiedDrafts,
            is ThreadScope.UnifiedAllMail,
            is ThreadScope.Muted,
            is ThreadScope.Mailbox,
            -> {
                val key = lastThread.lastReceivedAt.toLong()
                when (currentEffectiveSortOrder(state.scope)) {
                    InboxSortOrder.NEWEST_FIRST -> {
                        "$key:${Long.MAX_VALUE}"
                    }

                    InboxSortOrder.OLDEST_FIRST -> {
                        "o:$key:${Long.MIN_VALUE}"
                    }

                    InboxSortOrder.UNREAD_FIRST -> {
                        val bucket = if (lastThread.unreadCount > 0) 1 else 0
                        "u:$bucket:$key:${Long.MAX_VALUE}"
                    }

                    InboxSortOrder.STARRED_FIRST -> {
                        val bucket = if (lastThread.isFlagged) 1 else 0
                        "s:$bucket:$key:${Long.MAX_VALUE}"
                    }

                    InboxSortOrder.SENDER_ASC -> {
                        val sender = senderSortKey(lastThread)
                        "a:$key:${Long.MAX_VALUE}:$sender"
                    }
                }
            }
        }
    }

    private fun headBoundarySortKey(
        headThreads: List<ThreadSummary>,
        scope: ThreadScope,
        sortOrder: InboxSortOrder = currentEffectiveSortOrder(scope),
    ): ThreadSummary = headThreads.maxWith(threadSortComparator(scope, sortOrder))

    private fun isOlderThanOrAtHeadBoundary(
        item: InboxListItem,
        scope: ThreadScope,
        sortOrder: InboxSortOrder,
        headBoundaryThread: ThreadSummary,
    ): Boolean =
        when (item) {
            is InboxListItem.SingleThread -> {
                threadSortComparator(scope, sortOrder).compare(item.thread, headBoundaryThread) >= 0
            }

            is InboxListItem.BurstBundle -> {
                if (scope is ThreadScope.Snoozed) {
                    item.windowEnd >= (headBoundaryThread.remindAt ?: headBoundaryThread.lastReceivedAt)
                } else {
                    item.windowEnd <= headBoundaryThread.lastReceivedAt
                }
            }
        }

    private fun removeThreadsLocally(threadKeys: Set<String>) {
        if (threadKeys.isEmpty()) return
        _uiState.update { current ->
            val updatedItems = ArrayList<InboxListItem>(current.displayItems.size)
            for (item in current.displayItems) {
                when (item) {
                    is InboxListItem.SingleThread -> {
                        if (item.thread.key !in threadKeys) {
                            updatedItems.add(item)
                        }
                    }

                    is InboxListItem.BurstBundle -> {
                        val remaining = item.threads.filter { it.key !in threadKeys }
                        when {
                            remaining.isEmpty() -> {
                                Unit
                            }

                            remaining.size == item.threads.size -> {
                                updatedItems.add(item)
                            }

                            remaining.size < BurstBundleConfig.DEFAULT_MIN_THREADS -> {
                                remaining.forEach { updatedItems.add(InboxListItem.SingleThread(it)) }
                            }

                            else -> {
                                updatedItems.add(
                                    item.copy(
                                        threads = remaining,
                                        totalCount = remaining.size,
                                        unreadCount = remaining.count { it.unreadCount > 0 },
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            val updatedPinned = current.pinnedThreads.filter { it.key !in threadKeys }
            val updatedThreads = flattenDisplayItems(updatedItems)
            current.copy(
                displayItems = updatedItems,
                pinnedThreads = updatedPinned,
                threads = updatedThreads,
                rawThreadCount = updatedThreads.size,
                selectedThreadKeys = current.selectedThreadKeys - threadKeys,
            )
        }
    }

    private fun updateThreadsLocally(
        threadKeys: Set<String>,
        transform: (ThreadSummary) -> ThreadSummary,
    ) {
        if (threadKeys.isEmpty()) return
        _uiState.update { current ->
            var changed = false
            val updatedItems =
                current.displayItems.map { item ->
                    when (item) {
                        is InboxListItem.SingleThread -> {
                            if (item.thread.key in threadKeys) {
                                changed = true
                                InboxListItem.SingleThread(transform(item.thread))
                            } else {
                                item
                            }
                        }

                        is InboxListItem.BurstBundle -> {
                            if (item.threads.any { it.key in threadKeys }) {
                                changed = true
                                val updatedMembers =
                                    item.threads.map { member ->
                                        if (member.key in threadKeys) transform(member) else member
                                    }
                                item.copy(
                                    threads = updatedMembers,
                                    unreadCount = updatedMembers.count { it.unreadCount > 0 },
                                )
                            } else {
                                item
                            }
                        }
                    }
                }
            val updatedPinned =
                current.pinnedThreads.map { pinned ->
                    if (pinned.key in threadKeys) {
                        changed = true
                        transform(pinned)
                    } else {
                        pinned
                    }
                }
            if (!changed) return@update current
            current.copy(
                displayItems = updatedItems,
                pinnedThreads = updatedPinned,
                threads = flattenDisplayItems(updatedItems),
            )
        }
    }

    private fun flattenDisplayItems(items: List<InboxListItem>): List<ThreadSummary> {
        if (items.isEmpty()) return emptyList()
        val result = ArrayList<ThreadSummary>(items.size)
        for (item in items) {
            when (item) {
                is InboxListItem.SingleThread -> result.add(item.thread)
                is InboxListItem.BurstBundle -> result.addAll(item.threads)
            }
        }
        return result
    }

    // --- Burst Bundle Actions ---

    fun toggleBundleSelection(bundle: InboxListItem.BurstBundle) {
        val memberKeys = bundle.threads.map { it.key }
        if (memberKeys.isEmpty()) return
        _uiState.update { current ->
            val updated = current.selectedThreadKeys.toMutableSet()
            val allSelected = memberKeys.all { it in updated }
            if (allSelected) {
                updated.removeAll(memberKeys.toSet())
            } else {
                updated.addAll(memberKeys)
            }
            current.copy(selectedThreadKeys = updated)
        }
    }

    fun performBundleSwipeAction(
        bundle: InboxListItem.BurstBundle,
        action: SwipeAction,
        archiveUndoMessage: String = "${bundle.threadCount} archived",
        deleteUndoMessage: String = "${bundle.threadCount} moved to Trash",
        reportSpamUndoMessage: String = "${bundle.threadCount} reported as spam",
        notSpamUndoMessage: String = "${bundle.threadCount} moved to Inbox",
        markReadUndoMessage: ((Boolean, Int) -> String)? = null,
        flagUndoMessage: ((Boolean, Int) -> String)? = null,
        pinUndoMessage: ((Boolean, Int) -> String)? = null,
        muteUndoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        when (action) {
            SwipeAction.ARCHIVE -> {
                archiveBundle(bundle, undoMessage = archiveUndoMessage)
            }

            SwipeAction.DELETE -> {
                deleteBundle(bundle, undoMessage = deleteUndoMessage)
            }

            SwipeAction.REPORT_SPAM -> {
                if (isMailboxJunk(bundle.mailboxId)) {
                    markNotSpamBundle(bundle, undoMessage = notSpamUndoMessage)
                } else {
                    reportSpamBundle(bundle, undoMessage = reportSpamUndoMessage)
                }
            }

            SwipeAction.MARK_READ -> {
                val markRead = bundle.unreadCount > 0
                markBundleRead(
                    bundle = bundle,
                    markRead = markRead,
                    undoMessage = markReadUndoMessage?.invoke(markRead, bundle.threads.size),
                )
            }

            SwipeAction.FLAG -> {
                toggleBundleFlag(
                    bundle = bundle,
                    undoMessage = flagUndoMessage,
                )
            }

            SwipeAction.PIN -> {
                toggleBundlePin(
                    bundle = bundle,
                    undoMessage = pinUndoMessage,
                )
            }

            SwipeAction.REMIND -> {
                bundle.threads.firstOrNull()?.let(::openRemindSheet)
            }

            SwipeAction.MUTE -> {
                toggleBundleMute(
                    bundle = bundle,
                    undoMessage = muteUndoMessage,
                )
            }

            SwipeAction.NONE -> {
                Unit
            }
        }
    }

    fun archiveBundle(
        bundle: InboxListItem.BurstBundle,
        undoMessage: String = "${bundle.threadCount} archived",
    ) {
        if (bundle.threads.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = bundle.threads,
                    destination = Destination.Archive,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_archive) }
        }
    }

    fun deleteBundle(
        bundle: InboxListItem.BurstBundle,
        undoMessage: String = "${bundle.threadCount} moved to Trash",
    ) {
        if (bundle.threads.isEmpty()) return
        val permanentReason = permanentDeleteReasonForThreads(bundle.threads)
        if (permanentReason != null) {
            _uiState.update {
                it.copy(
                    pendingPermanentDelete =
                        PendingPermanentDelete(
                            threads = bundle.threads,
                            reason = permanentReason,
                            clearSelectionOnConfirm = false,
                        ),
                )
            }
            return
        }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = bundle.threads,
                    destination = Destination.Trash,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_delete) }
        }
    }

    fun reportSpamBundle(
        bundle: InboxListItem.BurstBundle,
        undoMessage: String = "${bundle.threadCount} reported as spam",
    ) {
        if (bundle.threads.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = bundle.threads,
                    destination = Destination.Junk,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_report_spam) }
        }
    }

    fun markNotSpamBundle(
        bundle: InboxListItem.BurstBundle,
        undoMessage: String = "${bundle.threadCount} moved to Inbox",
    ) {
        if (bundle.threads.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = bundle.threads,
                    destination = Destination.Inbox,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_not_spam) }
        }
    }

    fun markBundleRead(
        bundle: InboxListItem.BurstBundle,
        markRead: Boolean = true,
        undoMessage: String? = null,
    ) {
        if (bundle.threads.isEmpty()) return
        val resolvedUndoMessage =
            undoMessage ?: when {
                markRead && bundle.threads.size == 1 -> "Marked as read"
                markRead -> "${bundle.threads.size} marked as read"
                bundle.threads.size == 1 -> "Marked as unread"
                else -> "${bundle.threads.size} marked as unread"
            }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setThreadsKeywordsWithUndo(
                    threads = bundle.threads,
                    add = if (markRead) listOf(Keyword.SEEN) else emptyList(),
                    remove = if (markRead) emptyList() else listOf(Keyword.SEEN),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                updateThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key }) { t ->
                    t.copy(unreadCount = if (markRead) 0 else maxOf(1, t.unreadCount))
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.error_action_failed) }
        }
    }

    fun toggleBundleFlag(
        bundle: InboxListItem.BurstBundle,
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        if (bundle.threads.isEmpty()) return
        val shouldFlag = bundle.threads.any { !it.isFlagged }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldFlag, bundle.threads.size)
                ?: if (shouldFlag) "Flagged ${bundle.threads.size}" else "Unflagged ${bundle.threads.size}"
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setThreadsKeywordsWithUndo(
                    threads = bundle.threads,
                    add = if (shouldFlag) listOf(Keyword.FLAGGED) else emptyList(),
                    remove = if (shouldFlag) emptyList() else listOf(Keyword.FLAGGED),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                updateThreadsLocally(bundle.threads.mapTo(HashSet()) { it.key }) { t ->
                    t.copy(isFlagged = shouldFlag)
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_update_flag) }
        }
    }

    fun toggleBundlePin(
        bundle: InboxListItem.BurstBundle,
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        if (bundle.threads.isEmpty()) return
        val shouldPin = bundle.threads.any { !it.isPinned }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldPin, bundle.threads.size)
                ?: if (shouldPin) "Pinned ${bundle.threads.size}" else "Unpinned ${bundle.threads.size}"
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setThreadsKeywordsWithUndo(
                    threads = bundle.threads,
                    add = if (shouldPin) listOf(Keyword.PINNED) else emptyList(),
                    remove = if (shouldPin) emptyList() else listOf(Keyword.PINNED),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_update_pin) }
        }
    }

    fun unbundleBurst(
        bundle: InboxListItem.BurstBundle,
        undoMessage: String = DEFAULT_UNBUNDLE_UNDO_MESSAGE,
    ) {
        unbundleBurst(
            accountId = bundle.accountId,
            mailboxId = bundle.mailboxId,
            streamKey = bundle.streamKey,
            undoMessage = undoMessage,
        )
    }

    fun unbundleBurst(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        undoMessage: String = DEFAULT_UNBUNDLE_UNDO_MESSAGE,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                settingsRepository.unbundleBurst(
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                )
                mailRepository.undoManager.enqueue(
                    message = undoMessage,
                    onUndo = {
                        settingsRepository.rebundleBurst(
                            accountId = accountId,
                            mailboxId = mailboxId,
                            streamKey = streamKey,
                        )
                    },
                )
            }.onFailure { err ->
                reportError(err, R.string.burst_error_unbundle)
            }
        }
    }

    // --- Single-Thread Actions ---

    fun performSwipeAction(
        thread: ThreadSummary,
        action: SwipeAction,
        archiveUndoMessage: String = "Conversation archived",
        deleteUndoMessage: String = "Moved to Trash",
        reportSpamUndoMessage: String = "Reported as spam",
        notSpamUndoMessage: String = "Moved to Inbox",
        pinnedUndoMessage: String = "Pinned to top",
        unpinnedUndoMessage: String = "Unpinned",
        mutedUndoMessage: String = "Conversation muted",
        unmutedUndoMessage: String = "Conversation unmuted",
    ) {
        when (action) {
            SwipeAction.ARCHIVE -> {
                archiveThread(thread, undoMessage = archiveUndoMessage)
            }

            SwipeAction.DELETE -> {
                deleteThread(thread, undoMessage = deleteUndoMessage)
            }

            SwipeAction.REPORT_SPAM -> {
                if (isMailboxJunk(thread.mailboxId)) {
                    markNotSpamThread(thread, undoMessage = notSpamUndoMessage)
                } else {
                    reportSpamThread(thread, undoMessage = reportSpamUndoMessage)
                }
            }

            SwipeAction.MARK_READ -> {
                markThreadRead(thread, markRead = thread.unreadCount > 0)
            }

            SwipeAction.FLAG -> {
                toggleFlag(thread)
            }

            SwipeAction.PIN -> {
                togglePin(
                    thread = thread,
                    pinnedUndoMessage = pinnedUndoMessage,
                    unpinnedUndoMessage = unpinnedUndoMessage,
                )
            }

            SwipeAction.REMIND -> {
                openRemindSheet(thread)
            }

            SwipeAction.MUTE -> {
                toggleMute(
                    thread = thread,
                    mutedUndoMessage = mutedUndoMessage,
                    unmutedUndoMessage = unmutedUndoMessage,
                )
            }

            SwipeAction.NONE -> {
                Unit
            }
        }
    }

    private fun isConversationView(): Boolean = settingsRepository.settings.value.conversationView

    private suspend fun moveRowTargetsWithUndo(
        targets: List<ThreadSummary>,
        destination: Destination,
        undoMessage: String? = null,
        holdMs: Int = UndoManager.DEFAULT_HOLD_MS.toInt(),
    ) {
        if (targets.isEmpty()) return
        if (isConversationView()) {
            if (targets.size == 1) {
                val single = targets.first()
                if (undoMessage != null) {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = single.mailboxId,
                        threadId = single.threadId,
                        destination = destination,
                        undoMessage = undoMessage,
                        holdMs = holdMs,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = single.mailboxId,
                        threadId = single.threadId,
                        destination = destination,
                        holdMs = holdMs,
                    )
                }
            } else {
                if (undoMessage != null) {
                    mailRepository.moveThreadsWithUndo(
                        threads = targets,
                        destination = destination,
                        undoMessage = undoMessage,
                        holdMs = holdMs,
                    )
                } else {
                    mailRepository.moveThreadsWithUndo(
                        threads = targets,
                        destination = destination,
                        holdMs = holdMs,
                    )
                }
            }
        } else {
            if (targets.size == 1) {
                val single = targets.first()
                if (undoMessage != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(single.latest.id),
                        fromMailboxId = single.mailboxId,
                        destination = destination,
                        undoMessage = undoMessage,
                        holdMs = holdMs,
                    )
                } else {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(single.latest.id),
                        fromMailboxId = single.mailboxId,
                        destination = destination,
                        holdMs = holdMs,
                    )
                }
            } else {
                val grouped =
                    targets
                        .groupBy { it.mailboxId }
                        .mapValues { (_, list) -> list.map { it.latest.id }.distinct() }
                if (undoMessage != null) {
                    mailRepository.moveEmailGroupsWithUndo(
                        emailIdsByMailbox = grouped,
                        destination = destination,
                        undoMessage = undoMessage,
                        holdMs = holdMs,
                    )
                } else {
                    mailRepository.moveEmailGroupsWithUndo(
                        emailIdsByMailbox = grouped,
                        destination = destination,
                        holdMs = holdMs,
                    )
                }
            }
        }
    }

    private suspend fun setRowTargetsKeywordsWithUndo(
        targets: List<ThreadSummary>,
        add: List<Keyword> = emptyList(),
        remove: List<Keyword> = emptyList(),
        undoMessage: String,
    ) {
        if (targets.isEmpty()) return
        if (isConversationView()) {
            mailRepository.setThreadsKeywordsWithUndo(
                threads = targets,
                add = add,
                remove = remove,
                undoMessage = undoMessage,
            )
        } else {
            mailRepository.setEmailsKeywordsWithUndo(
                emailIds = targets.map { it.latest.id }.distinct(),
                add = add,
                remove = remove,
                undoMessage = undoMessage,
            )
        }
    }

    private fun isMailboxJunk(mailboxId: String): Boolean = mailboxes.value.firstOrNull { it.id == mailboxId }?.role == MailboxRole.JUNK

    fun archiveThread(
        thread: ThreadSummary,
        undoMessage: String = "Conversation archived",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = listOf(thread),
                    destination = Destination.Archive,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(setOf(thread.key))
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_archive) }
        }
    }

    fun permanentDeleteReason(
        mailboxId: String,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): PermanentDeleteReason? = mailRepository.permanentDeleteReason(mailboxId, mailboxesSnapshot)

    fun willDeletePermanently(
        mailboxId: String,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): Boolean = mailRepository.willDeletePermanently(mailboxId, mailboxesSnapshot)

    fun permanentDeleteReasonForThreads(
        threads: Collection<ThreadSummary>,
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): PermanentDeleteReason? =
        mailRepository.permanentDeleteReasonForMailboxes(
            mailboxIds = threads.map { it.mailboxId },
            mailboxesSnapshot = mailboxesSnapshot,
        )

    fun dismissPermanentDeleteDialog() {
        _uiState.update { it.copy(pendingPermanentDelete = null) }
    }

    fun confirmPermanentDelete(
        deletedMessage: ((Int) -> String)? = null,
    ) {
        val pending = _uiState.value.pendingPermanentDelete ?: return
        val targets = pending.threads
        _uiState.update {
            it.copy(
                pendingPermanentDelete = null,
                selectedThreadKeys = if (pending.clearSelectionOnConfirm) emptySet() else it.selectedThreadKeys,
            )
        }
        if (targets.isEmpty()) return
        val resolvedMessage =
            deletedMessage?.invoke(targets.size)
                ?: if (targets.size == 1) "Deleted forever" else "${targets.size} conversations deleted forever"
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = targets,
                    destination = Destination.PermanentDelete,
                    undoMessage = resolvedMessage,
                    holdMs = 0,
                )
            }.onSuccess {
                removeThreadsLocally(targets.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_delete) }
        }
    }

    fun deleteThread(
        thread: ThreadSummary,
        undoMessage: String = "Moved to Trash",
    ) {
        val permanentReason = permanentDeleteReason(thread.mailboxId)
        if (permanentReason != null) {
            _uiState.update {
                it.copy(
                    pendingPermanentDelete =
                        PendingPermanentDelete(
                            threads = listOf(thread),
                            reason = permanentReason,
                            clearSelectionOnConfirm = false,
                        ),
                )
            }
            return
        }
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = listOf(thread),
                    destination = Destination.Trash,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(setOf(thread.key))
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_delete) }
        }
    }

    fun reportSpamThread(
        thread: ThreadSummary,
        undoMessage: String = "Reported as spam",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = listOf(thread),
                    destination = Destination.Junk,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(setOf(thread.key))
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_report_spam) }
        }
    }

    fun markNotSpamThread(
        thread: ThreadSummary,
        undoMessage: String = "Moved to Inbox",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = listOf(thread),
                    destination = Destination.Inbox,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(setOf(thread.key))
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_not_spam) }
        }
    }

    fun markThreadRead(
        thread: ThreadSummary,
        markRead: Boolean,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                if (isConversationView()) {
                    if (markRead) {
                        mailRepository.setThreadKeywords(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            add = listOf(Keyword.SEEN),
                        )
                    } else {
                        mailRepository.markThreadUnreadWithUndo(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                        )
                    }
                } else {
                    if (markRead) {
                        mailRepository.setKeywords(
                            emailIds = listOf(thread.latest.id),
                            add = listOf(Keyword.SEEN),
                        )
                    } else {
                        mailRepository.setEmailsKeywordsWithUndo(
                            emailIds = listOf(thread.latest.id),
                            remove = listOf(Keyword.SEEN),
                            undoMessage = "Marked as unread",
                        )
                    }
                }
            }.onSuccess {
                updateThreadsLocally(setOf(thread.key)) { t ->
                    t.copy(unreadCount = if (markRead) 0 else maxOf(1, t.unreadCount))
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.error_action_failed) }
        }
    }

    fun toggleFlag(thread: ThreadSummary) {
        viewModelScope.launch {
            runSuspendCatching {
                val add = if (thread.isFlagged) emptyList() else listOf(Keyword.FLAGGED)
                val remove = if (thread.isFlagged) listOf(Keyword.FLAGGED) else emptyList()
                if (isConversationView()) {
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = add,
                        remove = remove,
                    )
                } else {
                    mailRepository.setKeywords(
                        emailIds = listOf(thread.latest.id),
                        add = add,
                        remove = remove,
                    )
                }
            }.onSuccess {
                updateThreadsLocally(setOf(thread.key)) { t ->
                    t.copy(isFlagged = !thread.isFlagged)
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_update_flag) }
        }
    }

    fun togglePinnedSectionCollapsed() {
        val next = !settingsRepository.settings.value.pinnedSectionCollapsed
        viewModelScope.launch {
            settingsRepository.setPinnedSectionCollapsed(next)
        }
    }

    private data class PinStateSnapshot(
        val pinnedThreads: List<ThreadSummary>,
        val displayItems: List<InboxListItem>,
        val threads: List<ThreadSummary>,
        val rawThreadCount: Int,
    )

    private fun applyOptimisticPinChange(
        targets: List<ThreadSummary>,
        shouldPin: Boolean,
    ): PinStateSnapshot {
        val snapshot =
            _uiState.value.let { current ->
                PinStateSnapshot(
                    pinnedThreads = current.pinnedThreads,
                    displayItems = current.displayItems,
                    threads = current.threads,
                    rawThreadCount = current.rawThreadCount,
                )
            }
        if (targets.isEmpty()) return snapshot
        val targetKeys = targets.mapTo(HashSet()) { it.key }
        val nowMs = System.currentTimeMillis().toDouble()
        val isInbox = isInboxScope(_uiState.value.scope)
        val isPinnedFilterActive = currentThreadFilter().pinned

        if (!isInbox) {
            updateThreadsLocally(targetKeys) { t ->
                t.copy(
                    isPinned = shouldPin,
                    pinnedAt = if (shouldPin) nowMs else null,
                )
            }
            return snapshot
        }

        _uiState.update { current ->
            if (shouldPin) {
                val updatedItems = ArrayList<InboxListItem>(current.displayItems.size)
                for (item in current.displayItems) {
                    when (item) {
                        is InboxListItem.SingleThread -> {
                            if (item.thread.key !in targetKeys) {
                                updatedItems.add(item)
                            }
                        }

                        is InboxListItem.BurstBundle -> {
                            val remaining = item.threads.filter { it.key !in targetKeys }
                            when {
                                remaining.isEmpty() -> {
                                    // Drop empty bundle after pinning all members
                                }

                                remaining.size == item.threads.size -> {
                                    updatedItems.add(item)
                                }

                                else -> {
                                    updatedItems.add(
                                        item.copy(
                                            threads = remaining,
                                            totalCount = remaining.size,
                                            unreadCount = remaining.count { it.unreadCount > 0 },
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
                val existingPinnedKeys = current.pinnedThreads.mapTo(HashSet()) { it.key }
                val newlyPinned =
                    targets
                        .filter { it.key !in existingPinnedKeys }
                        .map { it.copy(isPinned = true, pinnedAt = nowMs) }
                val updatedExistingPinned =
                    current.pinnedThreads.map { pinned ->
                        if (pinned.key in targetKeys) {
                            pinned.copy(isPinned = true, pinnedAt = pinned.pinnedAt ?: nowMs)
                        } else {
                            pinned
                        }
                    }
                val updatedThreads = flattenDisplayItems(updatedItems)
                current.copy(
                    displayItems = updatedItems,
                    pinnedThreads = newlyPinned + updatedExistingPinned,
                    threads = updatedThreads,
                    rawThreadCount = updatedThreads.size,
                )
            } else {
                val updatedPinned = current.pinnedThreads.filter { it.key !in targetKeys }
                val updatedItems =
                    if (isPinnedFilterActive) {
                        current.displayItems
                    } else {
                        val existingDisplayKeys =
                            current.displayItems
                                .asSequence()
                                .flatMap { it.memberThreads.asSequence() }
                                .mapTo(HashSet()) { it.key }
                        val restoredItems =
                            targets
                                .filter { it.key !in existingDisplayKeys }
                                .map {
                                    InboxListItem.SingleThread(
                                        it.copy(isPinned = false, pinnedAt = null),
                                    )
                                }
                        val activeSortOrder = currentEffectiveSortOrder(current.scope)
                        (current.displayItems + restoredItems).sortedWith(
                            displayItemSortComparator(current.scope, activeSortOrder),
                        )
                    }
                val updatedThreads = flattenDisplayItems(updatedItems)
                current.copy(
                    displayItems = updatedItems,
                    pinnedThreads = updatedPinned,
                    threads = updatedThreads,
                    rawThreadCount = updatedThreads.size,
                )
            }
        }
        return snapshot
    }

    private fun restorePinStateSnapshot(
        expectedGeneration: Long,
        snapshot: PinStateSnapshot,
    ) {
        if (scopeGeneration != expectedGeneration) return
        _uiState.update { current ->
            current.copy(
                pinnedThreads = snapshot.pinnedThreads,
                displayItems = snapshot.displayItems,
                threads = snapshot.threads,
                rawThreadCount = snapshot.rawThreadCount,
            )
        }
    }

    fun togglePin(
        thread: ThreadSummary,
        pinnedUndoMessage: String = "Pinned to top",
        unpinnedUndoMessage: String = "Unpinned",
    ) {
        val shouldPin = !thread.isPinned
        val undoMessage = if (shouldPin) pinnedUndoMessage else unpinnedUndoMessage
        val expectedGeneration = scopeGeneration
        val snapshot = applyOptimisticPinChange(listOf(thread), shouldPin)
        viewModelScope.launch {
            runSuspendCatching {
                setRowTargetsKeywordsWithUndo(
                    targets = listOf(thread),
                    add = if (shouldPin) listOf(Keyword.PINNED) else emptyList(),
                    remove = if (shouldPin) emptyList() else listOf(Keyword.PINNED),
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                requestSoftReload()
            }.onFailure { err ->
                restorePinStateSnapshot(expectedGeneration, snapshot)
                reportError(err, R.string.thread_error_update_pin)
            }
        }
    }

    // --- Multi-Select Mode ---

    fun toggleSelection(threadKey: String) {
        _uiState.update { current ->
            val updated = current.selectedThreadKeys.toMutableSet()
            if (!updated.add(threadKey)) updated.remove(threadKey)
            current.copy(selectedThreadKeys = updated)
        }
    }

    fun setSelection(threadKeys: Set<String>) {
        _uiState.update { current ->
            if (current.selectedThreadKeys == threadKeys) {
                current
            } else {
                current.copy(selectedThreadKeys = threadKeys)
            }
        }
    }

    fun selectAll() {
        _uiState.update { current ->
            val allKeys =
                (current.pinnedThreads.asSequence() + current.threads.asSequence())
                    .mapTo(LinkedHashSet()) { it.key }
            current.copy(selectedThreadKeys = allKeys)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedThreadKeys = emptySet()) }
    }

    fun openEmptyMailboxDialog() {
        val current = _uiState.value
        if (current.isEmptyingMailbox) return
        val mailbox = currentEmptyableMailbox() ?: return
        if (current.threads.isEmpty() && mailbox.totalCount == 0) return
        _uiState.update { it.copy(showEmptyMailboxDialog = true) }
    }

    fun dismissEmptyMailboxDialog() {
        _uiState.update { it.copy(showEmptyMailboxDialog = false) }
    }

    fun emptyCurrentMailbox() {
        if (_uiState.value.isEmptyingMailbox) return
        val mailbox =
            currentEmptyableMailbox() ?: run {
                _uiState.update { it.copy(showEmptyMailboxDialog = false) }
                return
            }
        _uiState.update {
            it.copy(
                showEmptyMailboxDialog = false,
                isEmptyingMailbox = true,
                selectedThreadKeys = emptySet(),
            )
        }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.emptyMailbox(mailbox.id)
            }.onSuccess {
                _uiState.update { it.copy(isEmptyingMailbox = false) }
                requestSoftReload()
            }.onFailure { err ->
                _uiState.update { it.copy(isEmptyingMailbox = false) }
                reportError(err, R.string.mailbox_error_empty)
            }
        }
    }

    private fun currentEmptyableMailbox(): Mailbox? {
        val scope = _uiState.value.scope as? ThreadScope.Mailbox ?: return null
        val mailbox = mailboxes.value.firstOrNull { it.id == scope.mailboxId } ?: return null
        return mailbox.takeIf { it.role == MailboxRole.TRASH || it.role == MailboxRole.JUNK }
    }

    fun batchArchive(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage =
            undoMessage?.invoke(selected.size)
                ?: if (selected.size == 1) "Conversation archived" else "${selected.size} archived"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = selected,
                    destination = Destination.Archive,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(selected.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_archive) }
        }
    }

    fun batchDelete(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val permanentReason = permanentDeleteReasonForThreads(selected)
        if (permanentReason != null) {
            _uiState.update {
                it.copy(
                    pendingPermanentDelete =
                        PendingPermanentDelete(
                            threads = selected,
                            reason = permanentReason,
                            clearSelectionOnConfirm = true,
                        ),
                )
            }
            return
        }
        val resolvedUndoMessage =
            undoMessage?.invoke(selected.size)
                ?: if (selected.size == 1) "Moved to Trash" else "${selected.size} moved to Trash"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = selected,
                    destination = Destination.Trash,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(selected.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_delete) }
        }
    }

    fun batchReportSpam(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage =
            undoMessage?.invoke(selected.size)
                ?: if (selected.size == 1) "Reported as spam" else "${selected.size} reported as spam"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = selected,
                    destination = Destination.Junk,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(selected.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_report_spam) }
        }
    }

    fun batchMarkNotSpam(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage =
            undoMessage?.invoke(selected.size)
                ?: if (selected.size == 1) "Moved to Inbox" else "${selected.size} moved to Inbox"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = selected,
                    destination = Destination.Inbox,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(selected.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_not_spam) }
        }
    }

    fun batchMarkRead(
        markRead: Boolean,
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage =
            undoMessage?.invoke(selected.size) ?: when {
                markRead && selected.size == 1 -> "Marked as read"
                markRead -> "${selected.size} marked as read"
                selected.size == 1 -> "Marked as unread"
                else -> "${selected.size} marked as unread"
            }
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                setRowTargetsKeywordsWithUndo(
                    targets = selected,
                    add = if (markRead) listOf(Keyword.SEEN) else emptyList(),
                    remove = if (markRead) emptyList() else listOf(Keyword.SEEN),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                updateThreadsLocally(selected.mapTo(HashSet()) { it.key }) { t ->
                    t.copy(unreadCount = if (markRead) 0 else maxOf(1, t.unreadCount))
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.error_action_failed) }
        }
    }

    fun batchToggleFlag(
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val shouldFlag = selected.any { !it.isFlagged }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldFlag, selected.size) ?: when {
                shouldFlag && selected.size == 1 -> "Flagged"
                shouldFlag -> "Flagged ${selected.size}"
                selected.size == 1 -> "Unflagged"
                else -> "Unflagged ${selected.size}"
            }
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                setRowTargetsKeywordsWithUndo(
                    targets = selected,
                    add = if (shouldFlag) listOf(Keyword.FLAGGED) else emptyList(),
                    remove = if (shouldFlag) emptyList() else listOf(Keyword.FLAGGED),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                updateThreadsLocally(selected.mapTo(HashSet()) { it.key }) { t ->
                    t.copy(isFlagged = shouldFlag)
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_update_flag) }
        }
    }

    fun batchTogglePin(
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val shouldPin = selected.any { !it.isPinned }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldPin, selected.size) ?: when {
                shouldPin && selected.size == 1 -> "Pinned to top"
                shouldPin -> "Pinned ${selected.size}"
                selected.size == 1 -> "Unpinned"
                else -> "Unpinned ${selected.size}"
            }
        val expectedGeneration = scopeGeneration
        val snapshot = applyOptimisticPinChange(selected, shouldPin)
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                setRowTargetsKeywordsWithUndo(
                    targets = selected,
                    add = if (shouldPin) listOf(Keyword.PINNED) else emptyList(),
                    remove = if (shouldPin) emptyList() else listOf(Keyword.PINNED),
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                requestSoftReload()
            }.onFailure { err ->
                restorePinStateSnapshot(expectedGeneration, snapshot)
                reportError(err, R.string.thread_error_update_pin)
            }
        }
    }

    fun toggleMute(
        thread: ThreadSummary,
        mutedUndoMessage: String = "Conversation muted",
        unmutedUndoMessage: String = "Conversation unmuted",
    ) {
        val shouldMute = !thread.isMuted
        viewModelScope.launch {
            runSuspendCatching {
                if (shouldMute) {
                    mailRepository.muteThread(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        undoMessage = mutedUndoMessage,
                    )
                } else {
                    mailRepository.unmuteThread(thread.threadId)
                }
            }.onSuccess {
                val scope = _uiState.value.scope
                if (shouldMute && isInboxScope(scope)) {
                    removeThreadsLocally(setOf(thread.key))
                } else if (!shouldMute && scope is ThreadScope.Muted) {
                    removeThreadsLocally(setOf(thread.key))
                } else {
                    updateThreadsLocally(setOf(thread.key)) { it.copy(isMuted = shouldMute) }
                }
                requestSoftReload()
            }.onFailure { err ->
                reportError(err, if (shouldMute) R.string.thread_error_mute else R.string.thread_error_unmute)
            }
        }
    }

    fun toggleBundleMute(
        bundle: InboxListItem.BurstBundle,
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        val targets = bundle.threads
        if (targets.isEmpty()) return
        val shouldMute = targets.any { !it.isMuted }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldMute, targets.size) ?: when {
                shouldMute && targets.size == 1 -> "Conversation muted"
                shouldMute -> "${targets.size} muted"
                targets.size == 1 -> "Conversation unmuted"
                else -> "${targets.size} unmuted"
            }
        val threadIds = targets.map { it.threadId }.distinct()
        val targetKeys = targets.mapTo(HashSet()) { it.key }
        viewModelScope.launch {
            runSuspendCatching {
                if (shouldMute) {
                    mailRepository.muteThreads(threads = targets, undoMessage = resolvedUndoMessage)
                } else {
                    mailRepository.unmuteThreads(threadIds = threadIds)
                }
            }.onSuccess {
                val scope = _uiState.value.scope
                if (shouldMute && isInboxScope(scope)) {
                    removeThreadsLocally(targetKeys)
                } else if (!shouldMute && scope is ThreadScope.Muted) {
                    removeThreadsLocally(targetKeys)
                } else {
                    updateThreadsLocally(targetKeys) { it.copy(isMuted = shouldMute) }
                }
                requestSoftReload()
            }.onFailure { err ->
                reportError(err, if (shouldMute) R.string.thread_error_mute else R.string.thread_error_unmute)
            }
        }
    }

    fun batchToggleMute(
        undoMessage: ((Boolean, Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val shouldMute = selected.any { !it.isMuted }
        val resolvedUndoMessage =
            undoMessage?.invoke(shouldMute, selected.size) ?: when {
                shouldMute && selected.size == 1 -> "Conversation muted"
                shouldMute -> "${selected.size} muted"
                selected.size == 1 -> "Conversation unmuted"
                else -> "${selected.size} unmuted"
            }
        val threadIds = selected.map { it.threadId }.distinct()
        val selectedKeys = selected.mapTo(HashSet()) { it.key }
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                if (shouldMute) {
                    mailRepository.muteThreads(threads = selected, undoMessage = resolvedUndoMessage)
                } else {
                    mailRepository.unmuteThreads(threadIds = threadIds)
                }
            }.onSuccess {
                val scope = _uiState.value.scope
                if (shouldMute && isInboxScope(scope)) {
                    removeThreadsLocally(selectedKeys)
                } else if (!shouldMute && scope is ThreadScope.Muted) {
                    removeThreadsLocally(selectedKeys)
                } else {
                    updateThreadsLocally(selectedKeys) { it.copy(isMuted = shouldMute) }
                }
                requestSoftReload()
            }.onFailure { err ->
                reportError(err, if (shouldMute) R.string.thread_error_mute else R.string.thread_error_unmute)
            }
        }
    }

    fun openMoveSheetForSelection() {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        _uiState.update { it.copy(activeSheet = MailboxSheet.Move(selected)) }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(activeSheet = null) }
    }

    fun moveTargetsTo(
        destination: Destination,
        undoMessage: ((Int) -> String)? = null,
    ) {
        val targets = (_uiState.value.activeSheet as? MailboxSheet.Move)?.threads.orEmpty()
        _uiState.update { it.copy(activeSheet = null, selectedThreadKeys = emptySet()) }
        if (targets.isEmpty()) return
        if (destination is Destination.Mailbox) {
            val destinationMailbox = mailboxes.value.firstOrNull { it.id == destination.mailboxId }
            val hasMismatchedAccount =
                destinationMailbox == null ||
                    targets.any { it.accountId != destinationMailbox.accountId }
            if (hasMismatchedAccount) {
                _uiState.update {
                    it.copy(
                        errorMessage = null,
                        errorMessageRes = R.string.inbox_error_cross_account_move,
                    )
                }
                return
            }
        }
        val resolvedUndoMessage = undoMessage?.invoke(targets.size)
        viewModelScope.launch {
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = targets,
                    destination = destination,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(targets.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_move) }
        }
    }

    suspend fun createMailbox(
        accountId: String,
        name: String,
        parentMailboxId: String? = null,
    ): Result<Mailbox> =
        runSuspendCatching {
            mailRepository.createMailbox(
                accountId = accountId,
                name = name,
                parentMailboxId = parentMailboxId,
            )
        }

    suspend fun renameMailbox(
        mailboxId: String,
        newName: String,
    ): Result<Mailbox> =
        runSuspendCatching {
            mailRepository.renameMailbox(
                mailboxId = mailboxId,
                newName = newName,
            )
        }

    suspend fun deleteMailbox(mailboxId: String): Result<Unit> {
        val result =
            runSuspendCatching {
                mailRepository.deleteMailbox(mailboxId)
            }
        if (result.isSuccess) {
            val currentScope = _uiState.value.scope
            val remainingIds = mailboxes.value.mapTo(HashSet()) { it.id }
            if (currentScope is ThreadScope.Mailbox &&
                (currentScope.mailboxId == mailboxId || currentScope.mailboxId !in remainingIds)
            ) {
                selectScope(ThreadScope.Unified)
            } else {
                requestSoftReload()
            }
        }
        return result
    }

    suspend fun createMailboxAndMoveTargets(
        accountId: String,
        name: String,
        parentMailboxId: String? = null,
        undoMessage: ((Mailbox, Int) -> String)? = null,
    ): Result<Mailbox> {
        val targets = (_uiState.value.activeSheet as? MailboxSheet.Move)?.threads.orEmpty()
        val createdResult =
            createMailbox(
                accountId = accountId,
                name = name,
                parentMailboxId = parentMailboxId,
            )
        val created = createdResult.getOrElse { return Result.failure(it) }
        _uiState.update { it.copy(activeSheet = null, selectedThreadKeys = emptySet()) }
        if (targets.isNotEmpty()) {
            val destination = Destination.Mailbox(created.id)
            val resolvedUndoMessage = undoMessage?.invoke(created, targets.size)
            runSuspendCatching {
                moveRowTargetsWithUndo(
                    targets = targets,
                    destination = destination,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess {
                removeThreadsLocally(targets.mapTo(HashSet()) { it.key })
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_move) }
        }
        return Result.success(created)
    }

    // --- Filters, Reminders, Drawer, Undo ---

    fun openFiltersSheet() = _uiState.update { it.copy(activeSheet = MailboxSheet.Filters) }

    fun openAccountSwitcherSheet() = _uiState.update { it.copy(activeSheet = MailboxSheet.AccountSwitcher) }

    fun applyFilter(
        criteria: FilterCriteria,
        sortOrder: InboxSortOrder = settingsRepository.settings.value.inboxSortOrder,
    ) {
        viewModelScope.launch {
            settingsRepository.setFilterAndSort(criteria, sortOrder)
            _uiState.update { it.copy(activeSheet = null) }
        }
    }

    fun applySortOrder(sortOrder: InboxSortOrder) {
        viewModelScope.launch {
            settingsRepository.setInboxSortOrder(sortOrder)
        }
    }

    fun clearFilter() {
        viewModelScope.launch {
            settingsRepository.clearFilter()
            _uiState.update { it.copy(activeSheet = null) }
        }
    }

    fun openRemindSheet(thread: ThreadSummary) {
        _uiState.update { it.copy(activeSheet = MailboxSheet.Remind(thread)) }
    }

    fun setReminder(
        remindAtEpochMillis: Double,
        undoMessage: String? = null,
    ) {
        val target = (_uiState.value.activeSheet as? MailboxSheet.Remind)?.thread ?: return
        val previousRemindAt = target.remindAt
        val reminderKind = target.reminderKind ?: ReminderKind.SNOOZE
        _uiState.update { it.copy(activeSheet = null) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setReminder(target.latest.id, remindAtEpochMillis, kind = reminderKind)
                if (undoMessage != null) {
                    mailRepository.undoManager.enqueue(
                        message = undoMessage,
                        onUndo = {
                            if (previousRemindAt != null) {
                                mailRepository.setReminder(
                                    target.latest.id,
                                    previousRemindAt,
                                    kind = reminderKind,
                                )
                            } else {
                                mailRepository.clearThreadReminders(target.threadId)
                            }
                        },
                    )
                }
            }.onSuccess {
                if (_uiState.value.scope !is ThreadScope.Snoozed) {
                    removeThreadsLocally(setOf(target.key))
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_set_reminder) }
        }
    }

    fun clearReminder() {
        val target = (_uiState.value.activeSheet as? MailboxSheet.Remind)?.thread ?: return
        _uiState.update { it.copy(activeSheet = null) }
        unsnoozeThread(target)
    }

    fun unsnoozeThread(
        thread: ThreadSummary,
        undoMessage: String? = null,
    ) {
        val previousRemindAt = thread.remindAt
        val previousKind = thread.reminderKind ?: ReminderKind.SNOOZE
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.clearThreadReminders(thread.threadId)
                if (undoMessage != null && previousRemindAt != null) {
                    mailRepository.undoManager.enqueue(
                        message = undoMessage,
                        onUndo = {
                            mailRepository.setReminder(
                                thread.latest.id,
                                previousRemindAt,
                                kind = previousKind,
                            )
                        },
                    )
                }
            }.onSuccess {
                if (_uiState.value.scope is ThreadScope.Snoozed) {
                    removeThreadsLocally(setOf(thread.key))
                }
                requestSoftReload()
            }.onFailure { err -> reportError(err, R.string.thread_error_clear_reminder) }
        }
    }

    private fun reportError(
        err: Throwable,
        @StringRes fallbackRes: Int,
    ) {
        val mapped = UserFacingErrorMapper.map(err, fallbackRes = fallbackRes)
        Log.w(
            TAG,
            "Mailbox action failed: ${mapped.diagnosticDetail ?: UserFacingErrorMapper.sanitizeDiagnostic(err.message)}",
        )
        _uiState.update { it.copy(errorMessage = null, errorMessageRes = mapped.messageRes) }
    }

    fun toggleAccountCollapsed(accountId: String) {
        viewModelScope.launch {
            settingsRepository.toggleCollapsed(accountId)
        }
    }

    fun undoLastAction() {
        viewModelScope.launch {
            runSuspendCatching {
                withContext(ioDispatcher) { mailRepository.undoManager.undo() }
            }.onSuccess {
                requestSoftReload()
            }.onFailure { err ->
                reportError(err, R.string.error_unknown)
            }
        }
    }

    fun dismissUndo() {
        mailRepository.undoManager.dismiss()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
    }

    fun discardLocalFallbackDraft(localDraftId: String) {
        val entry = mailRepository.localFallbackDrafts.value.firstOrNull { it.id == localDraftId }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.deleteLocalFallbackDraft(
                    localDraftId = localDraftId,
                    accountId = entry?.accountId,
                    draftEmailId = entry?.draftEmailId,
                )
            }
        }
    }

    private fun selectedThreads(): List<ThreadSummary> {
        val keys = _uiState.value.selectedThreadKeys
        return _uiState.value.allVisibleThreads
            .filter { it.key in keys }
            .distinctBy { it.key }
    }

    private fun activeCategoryFor(
        scope: ThreadScope,
        selectedCategory: Category,
    ): Category? {
        if (!settingsRepository.settings.value.categoriesEnabled) return null
        return if (isInboxScope(scope)) selectedCategory else null
    }

    private fun scheduleBodyPrefetch(
        threads: List<ThreadSummary>,
        expectedGeneration: Long,
    ) {
        val manager = cacheManager ?: return
        if (threads.isEmpty() || !manager.canPrefetchBodies()) return
        val emailIds =
            threads
                .asSequence()
                .take(PREFETCH_TOP_THREADS)
                .map { it.latest.id }
                .filter { it.isNotBlank() }
                .toList()
        if (emailIds.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob =
            viewModelScope.launch {
                if (scopeGeneration != expectedGeneration) return@launch
                runSuspendCatching { mailRepository.prefetchBodies(emailIds) }
            }
    }

    companion object {
        private const val TAG = "MailboxViewModel"
        private const val RELOAD_DEBOUNCE_MS = 80L
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_SOFT_RELOAD_LIMIT = 500
        const val MAX_EMPTY_OLDER_WINDOWS = 2
        const val OLDER_SYNC_START_TIMEOUT_MS = 600L
        const val OLDER_SYNC_FINISH_TIMEOUT_MS = 15_000L
        const val REFRESH_SYNC_START_TIMEOUT_MS = 1_500L
        const val REFRESH_SYNC_FINISH_TIMEOUT_MS = 30_000L
        const val MIN_REFRESH_INDICATOR_MS = 350L
        const val PREFETCH_TOP_THREADS = 6
        const val DEFAULT_UNBUNDLE_UNDO_MESSAGE = "Bundle unbundled"

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            initialScope: ThreadScope = ThreadScope.Unified,
            cacheManager: CacheManager? = null,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    MailboxViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        initialScope = initialScope,
                        cacheManager = cacheManager,
                    )
                }
            }

        /**
         * Merges an appended cursor page into [existingItems], preserving contiguous burst
         * clusters that straddle the page boundary (bundle+bundle, bundle+single,
         * single+bundle, single+single).
         */
        internal fun senderSortKey(thread: ThreadSummary): String {
            val first = thread.latest.from.firstOrNull()
            val name = first?.name?.trim { it == ' ' }?.takeIf { it.isNotEmpty() }
            return (name ?: first?.email?.trim { it == ' ' }.orEmpty()).lowercase()
        }

        internal fun threadSortComparator(
            scope: ThreadScope,
            sortOrder: InboxSortOrder,
        ): Comparator<ThreadSummary> {
            if (scope is ThreadScope.Snoozed) {
                return compareBy<ThreadSummary> { it.remindAt ?: it.lastReceivedAt }
            }
            return when (sortOrder) {
                InboxSortOrder.NEWEST_FIRST -> {
                    compareByDescending { it.lastReceivedAt }
                }

                InboxSortOrder.OLDEST_FIRST -> {
                    compareBy { it.lastReceivedAt }
                }

                InboxSortOrder.UNREAD_FIRST -> {
                    compareByDescending<ThreadSummary> { it.unreadCount > 0 }
                        .thenByDescending { it.lastReceivedAt }
                }

                InboxSortOrder.STARRED_FIRST -> {
                    compareByDescending<ThreadSummary> { it.isFlagged }
                        .thenByDescending { it.lastReceivedAt }
                }

                InboxSortOrder.SENDER_ASC -> {
                    compareBy<ThreadSummary> { senderSortKey(it) }
                        .thenByDescending { it.lastReceivedAt }
                }
            }
        }

        internal fun displayItemSortComparator(
            scope: ThreadScope,
            sortOrder: InboxSortOrder,
        ): Comparator<InboxListItem> {
            val threadComparator = threadSortComparator(scope, sortOrder)
            return Comparator { a, b ->
                val threadA =
                    when (a) {
                        is InboxListItem.SingleThread -> a.thread
                        is InboxListItem.BurstBundle -> a.threads.firstOrNull()
                    }
                val threadB =
                    when (b) {
                        is InboxListItem.SingleThread -> b.thread
                        is InboxListItem.BurstBundle -> b.threads.firstOrNull()
                    }
                if (threadA != null && threadB != null) {
                    threadComparator.compare(threadA, threadB)
                } else {
                    itemNewestTimestamp(b).compareTo(itemNewestTimestamp(a))
                }
            }
        }

        internal fun mergeCursorPageItems(
            existingItems: List<InboxListItem>,
            incomingItems: List<InboxListItem>,
            burstConfig: BurstBundleConfig,
            sortOrder: InboxSortOrder = InboxSortOrder.NEWEST_FIRST,
        ): List<InboxListItem> {
            if (incomingItems.isEmpty()) return existingItems
            if (existingItems.isEmpty()) return incomingItems

            val windowMs = burstConfig.windowMs.coerceAtLeast(60_000.0)
            val minThreads = burstConfig.minThreads.coerceAtLeast(2)
            val unbundled = burstConfig.unbundledBundleIds.toSet()
            val globalInstant = HashSet<String>()
            val accountInstant = HashSet<Pair<String, String>>()
            for (rule in burstConfig.instantStreamRules) {
                val ruleAccountId = rule.accountId
                if (ruleAccountId == null) {
                    globalInstant.add(rule.streamKey)
                } else {
                    accountInstant.add(ruleAccountId to rule.streamKey)
                }
            }

            val existingThreadKeys = HashSet<String>(existingItems.size * 2)
            for (item in existingItems) {
                when (item) {
                    is InboxListItem.SingleThread -> existingThreadKeys.add(item.thread.key)
                    is InboxListItem.BurstBundle -> item.threads.forEach { existingThreadKeys.add(it.key) }
                }
            }

            // Deduplicate incoming threads against already-loaded threads before boundary merging.
            val dedupIncoming = ArrayList<InboxListItem>(incomingItems.size)
            for (item in incomingItems) {
                when (item) {
                    is InboxListItem.SingleThread -> {
                        if (existingThreadKeys.add(item.thread.key)) {
                            dedupIncoming.add(item)
                        }
                    }

                    is InboxListItem.BurstBundle -> {
                        val uniqueThreads = item.threads.filter { existingThreadKeys.add(it.key) }
                        when {
                            uniqueThreads.size >= minThreads -> {
                                dedupIncoming.add(
                                    rebuildBundle(item, uniqueThreads),
                                )
                            }

                            uniqueThreads.isNotEmpty() -> {
                                uniqueThreads.forEach {
                                    dedupIncoming.add(InboxListItem.SingleThread(it))
                                }
                            }
                        }
                    }
                }
            }
            if (dedupIncoming.isEmpty()) return existingItems
            if (sortOrder != InboxSortOrder.NEWEST_FIRST) {
                return existingItems + dedupIncoming
            }

            val incomingMaxTs = dedupIncoming.maxOf { itemNewestTimestamp(it) }
            val result = existingItems.toMutableList()
            val removedIndices = HashSet<Int>()

            val activeBundles = HashMap<Triple<String, String, String>, Int>()
            val trailingSingles = HashMap<Triple<String, String, String>, MutableList<Int>>()
            val singleLabels = HashMap<Triple<String, String, String>, String>()

            fun isStreamSuppressed(
                accountId: String,
                mailboxId: String,
                streamKey: String,
            ): Boolean {
                if (streamKey in globalInstant || (accountId to streamKey) in accountInstant) return true
                val unbundleKey = BurstBundleConfig.streamUnbundleKey(accountId, mailboxId, streamKey)
                return unbundleKey in unbundled
            }

            for (idx in result.indices) {
                when (val item = result[idx]) {
                    is InboxListItem.BurstBundle -> {
                        if (item.windowEnd - incomingMaxTs <= windowMs &&
                            !isStreamSuppressed(item.accountId, item.mailboxId, item.streamKey)
                        ) {
                            val groupKey = Triple(item.accountId, item.mailboxId, item.streamKey)
                            activeBundles[groupKey] = idx
                        }
                    }

                    is InboxListItem.SingleThread -> {
                        val thread = item.thread
                        if (thread.lastReceivedAt - incomingMaxTs <= windowMs) {
                            val identity = deriveEligibleStreamIdentity(thread) ?: continue
                            val (streamKey, streamLabel) = identity
                            if (isStreamSuppressed(thread.accountId, thread.mailboxId, streamKey)) continue
                            val groupKey = Triple(thread.accountId, thread.mailboxId, streamKey)
                            trailingSingles.getOrPut(groupKey) { mutableListOf() }.add(idx)
                            singleLabels.putIfAbsent(groupKey, streamLabel)
                        }
                    }
                }
            }

            fun appendRemainingThreads(
                template: InboxListItem.BurstBundle,
                remaining: List<ThreadSummary>,
                groupKey: Triple<String, String, String>,
            ) {
                if (remaining.isEmpty()) return
                if (remaining.size >= minThreads) {
                    val newBundle =
                        rebuildBundle(
                            template = template,
                            threads = remaining,
                        )
                    val newIdx = result.size
                    result.add(newBundle)
                    activeBundles[groupKey] = newIdx
                } else {
                    for (thread in remaining) {
                        val newIdx = result.size
                        result.add(InboxListItem.SingleThread(thread))
                        trailingSingles.getOrPut(groupKey) { mutableListOf() }.add(newIdx)
                        singleLabels.putIfAbsent(groupKey, template.streamLabel)
                    }
                }
            }

            for (item in dedupIncoming) {
                when (item) {
                    is InboxListItem.BurstBundle -> {
                        val groupKey = Triple(item.accountId, item.mailboxId, item.streamKey)
                        if (isStreamSuppressed(item.accountId, item.mailboxId, item.streamKey)) {
                            item.threads.forEach { result.add(InboxListItem.SingleThread(it)) }
                            continue
                        }
                        val existingBundleIdx = activeBundles[groupKey]
                        val existingBundle = existingBundleIdx?.let { result[it] as? InboxListItem.BurstBundle }
                        if (existingBundle != null && existingBundle.windowEnd - item.windowEnd <= windowMs) {
                            val (fitting, remaining) =
                                item.threads.partition {
                                    existingBundle.windowEnd - it.lastReceivedAt <= windowMs
                                }
                            if (fitting.isNotEmpty()) {
                                val combined =
                                    (existingBundle.threads + fitting)
                                        .sortedByDescending { it.lastReceivedAt }
                                result[existingBundleIdx] = rebuildBundle(existingBundle, combined)
                                appendRemainingThreads(item, remaining, groupKey)
                                continue
                            }
                        }

                        val singleIndices =
                            trailingSingles[groupKey]
                                ?.filter { it !in removedIndices }
                                .orEmpty()
                        if (singleIndices.isNotEmpty()) {
                            val anchorIdx = singleIndices.first()
                            val anchorThread = (result[anchorIdx] as InboxListItem.SingleThread).thread
                            if (anchorThread.lastReceivedAt - item.windowEnd <= windowMs) {
                                val matchingSingleIndices =
                                    singleIndices.filter { idx ->
                                        val t = (result[idx] as InboxListItem.SingleThread).thread
                                        anchorThread.lastReceivedAt - t.lastReceivedAt <= windowMs
                                    }
                                val (fitting, remaining) =
                                    item.threads.partition {
                                        anchorThread.lastReceivedAt - it.lastReceivedAt <= windowMs
                                    }
                                if (fitting.isNotEmpty()) {
                                    val singleThreads =
                                        matchingSingleIndices.map {
                                            (result[it] as InboxListItem.SingleThread).thread
                                        }
                                    val combined =
                                        (singleThreads + fitting)
                                            .sortedByDescending { it.lastReceivedAt }
                                    result[anchorIdx] =
                                        rebuildBundle(
                                            template = item,
                                            threads = combined,
                                        )
                                    matchingSingleIndices.drop(1).forEach { removedIndices.add(it) }
                                    trailingSingles.remove(groupKey)
                                    activeBundles[groupKey] = anchorIdx
                                    appendRemainingThreads(item, remaining, groupKey)
                                    continue
                                }
                            }
                        }

                        val newIdx = result.size
                        result.add(item)
                        activeBundles[groupKey] = newIdx
                    }

                    is InboxListItem.SingleThread -> {
                        val thread = item.thread
                        val identity = deriveEligibleStreamIdentity(thread)
                        if (identity == null) {
                            result.add(item)
                            continue
                        }
                        val (streamKey, streamLabel) = identity
                        if (isStreamSuppressed(thread.accountId, thread.mailboxId, streamKey)) {
                            result.add(item)
                            continue
                        }
                        val groupKey = Triple(thread.accountId, thread.mailboxId, streamKey)
                        val existingBundleIdx = activeBundles[groupKey]
                        val existingBundle = existingBundleIdx?.let { result[it] as? InboxListItem.BurstBundle }
                        if (existingBundle != null &&
                            existingBundle.windowEnd - thread.lastReceivedAt <= windowMs
                        ) {
                            val combined =
                                (existingBundle.threads + thread)
                                    .sortedByDescending { it.lastReceivedAt }
                            result[existingBundleIdx] = rebuildBundle(existingBundle, combined)
                            continue
                        }

                        val existingSingles =
                            trailingSingles[groupKey]
                                ?.filter { it !in removedIndices }
                                .orEmpty()
                        val matchingSingles =
                            if (existingSingles.isNotEmpty()) {
                                val anchorThread = (result[existingSingles.first()] as InboxListItem.SingleThread).thread
                                if (anchorThread.lastReceivedAt - thread.lastReceivedAt <= windowMs) {
                                    existingSingles.filter { idx ->
                                        val t = (result[idx] as InboxListItem.SingleThread).thread
                                        anchorThread.lastReceivedAt - t.lastReceivedAt <= windowMs
                                    }
                                } else {
                                    emptyList()
                                }
                            } else {
                                emptyList()
                            }

                        if (matchingSingles.size + 1 >= minThreads) {
                            val anchorIdx = matchingSingles.first()
                            val combined =
                                (
                                    matchingSingles.map {
                                        (result[it] as InboxListItem.SingleThread).thread
                                    } + thread
                                ).sortedByDescending { it.lastReceivedAt }
                            val windowStart = combined.minOf { it.lastReceivedAt }
                            val windowEnd = combined.maxOf { it.lastReceivedAt }
                            val label = singleLabels[groupKey] ?: streamLabel
                            val unbundleKey =
                                BurstBundleConfig.streamUnbundleKey(
                                    accountId = thread.accountId,
                                    mailboxId = thread.mailboxId,
                                    streamKey = streamKey,
                                )
                            result[anchorIdx] =
                                InboxListItem.BurstBundle(
                                    bundleId = "$unbundleKey:${windowStart.toLong()}",
                                    streamKey = streamKey,
                                    streamLabel = label,
                                    accountId = thread.accountId,
                                    mailboxId = thread.mailboxId,
                                    windowStart = windowStart,
                                    windowEnd = windowEnd,
                                    unreadCount = combined.count { it.unreadCount > 0 },
                                    totalCount = combined.size,
                                    summaryRollup = buildBurstSummaryRollup(combined),
                                    threads = combined,
                                )
                            matchingSingles.drop(1).forEach { removedIndices.add(it) }
                            trailingSingles.remove(groupKey)
                            activeBundles[groupKey] = anchorIdx
                        } else {
                            val newIdx = result.size
                            result.add(item)
                            trailingSingles.getOrPut(groupKey) { mutableListOf() }.add(newIdx)
                            singleLabels.putIfAbsent(groupKey, streamLabel)
                        }
                    }
                }
            }

            if (removedIndices.isEmpty()) return result
            return result.filterIndexed { index, _ -> index !in removedIndices }
        }

        private fun itemNewestTimestamp(item: InboxListItem): Double =
            when (item) {
                is InboxListItem.SingleThread -> item.thread.lastReceivedAt
                is InboxListItem.BurstBundle -> item.windowEnd
            }

        private fun rebuildBundle(
            template: InboxListItem.BurstBundle,
            threads: List<ThreadSummary>,
        ): InboxListItem.BurstBundle {
            val windowStart = threads.minOf { it.lastReceivedAt }
            val windowEnd = threads.maxOf { it.lastReceivedAt }
            val prefix =
                BurstBundleConfig.streamUnbundleKey(
                    accountId = template.accountId,
                    mailboxId = template.mailboxId,
                    streamKey = template.streamKey,
                )
            val bundleId = "$prefix:${windowStart.toLong()}"
            return template.copy(
                bundleId = bundleId,
                windowStart = windowStart,
                windowEnd = windowEnd,
                unreadCount = threads.count { it.unreadCount > 0 },
                totalCount = threads.size,
                summaryRollup = buildBurstSummaryRollup(threads),
                threads = threads,
            )
        }

        private fun buildBurstSummaryRollup(threads: List<ThreadSummary>): String {
            val seen = HashSet<String>()
            val parts = ArrayList<String>(3)
            for (thread in threads) {
                val candidate =
                    thread.latest.subject
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: thread.latest.preview
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        ?: continue
                if (seen.add(candidate.lowercase())) {
                    parts.add(candidate)
                    if (parts.size >= 3) break
                }
            }
            return parts.joinToString(" · ")
        }

        private fun deriveEligibleStreamIdentity(thread: ThreadSummary): Pair<String, String>? {
            val hasCalendarAttachment =
                thread.attachments.any { att ->
                    att.mimeType.equals("text/calendar", ignoreCase = true) ||
                        att.mimeType.equals("application/ics", ignoreCase = true) ||
                        att.filename.endsWith(".ics", ignoreCase = true)
                }
            val subjLower = (thread.latest.subject.orEmpty() + " " + thread.latest.preview.orEmpty()).lowercase()
            val isOtpOrAlert =
                subjLower.contains("verification code") ||
                    subjLower.contains("security alert") ||
                    subjLower.contains("one-time") ||
                    subjLower.contains("otp") ||
                    subjLower.contains("2fa")
            if (thread.category == Category.PRIMARY ||
                thread.bypassSignals.any() ||
                thread.isFlagged ||
                thread.remindAt != null ||
                thread.reminded ||
                thread.latest.isAnswered ||
                hasCalendarAttachment ||
                isOtpOrAlert
            ) {
                return null
            }

            val primaryFrom = thread.latest.from.firstOrNull()
            val explicitKey =
                thread.latest.streamKey
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (explicitKey != null) {
                val label =
                    primaryFrom?.name?.takeIf { it.isNotBlank() }
                        ?: explicitKey.substringAfter(':').substringBefore('.')
                return explicitKey to label
            }
            val listHeader =
                thread.latest.listId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (listHeader != null) {
                val start = listHeader.indexOf('<')
                val id =
                    if (start >= 0) {
                        listHeader
                            .substring(start + 1)
                            .substringBefore('>')
                            .trim()
                            .lowercase()
                    } else {
                        listHeader.lowercase()
                    }
                val display = if (start > 0) listHeader.substring(0, start).trim().trim('"') else ""
                val label = display.ifBlank { primaryFrom?.name?.takeIf { it.isNotBlank() } ?: id }
                return "list:$id" to label
            }
            val senderEmail = (thread.latest.originalSender ?: primaryFrom?.email)?.lowercase().orEmpty()
            if (senderEmail.contains('@')) {
                val local = senderEmail.substringBefore('@').substringBefore('+')
                val domain = senderEmail.substringAfter('@')
                val label = primaryFrom?.name?.takeIf { it.isNotBlank() } ?: domain.substringBefore('.')
                return "stream:$local@$domain" to label
            }
            return null
        }
    }
}
