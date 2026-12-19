package top.xihale.puremail.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoEntry
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.util.runSuspendCatching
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
    data class Remind(val thread: ThreadSummary) : MailboxSheet
    data class Move(val threads: List<ThreadSummary>) : MailboxSheet
}

@Immutable
data class MailboxUiState(
    val scope: ThreadScope = ThreadScope.Unified,
    val selectedCategory: Category = Category.PRIMARY,
    val threads: List<ThreadSummary> = emptyList(),
    val nextCursor: String? = null,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val pagination: PaginationState = PaginationState.Idle,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val selectedThreadKeys: Set<String> = emptySet(),
    val unreadCategories: Set<Category> = emptySet(),
    val activeSheet: MailboxSheet? = null,
) {
    val isSelectionMode: Boolean get() = selectedThreadKeys.isNotEmpty()
    val isLoadingMore: Boolean
        get() = pagination is PaginationState.LoadingLocalPage ||
            pagination is PaginationState.LoadingOlderFromServer
    val isLoadingOlderFromServer: Boolean
        get() = pagination is PaginationState.LoadingOlderFromServer
    val hasReachedServerEnd: Boolean
        get() = pagination is PaginationState.ReachedServerEnd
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

    private val _uiState = MutableStateFlow(MailboxUiState(scope = initialScope))
    val uiState: StateFlow<MailboxUiState> = _uiState.asStateFlow()

    val accounts: StateFlow<List<Account>> = mailRepository.accounts
    val accountAvatars: StateFlow<Map<String, String>> = mailRepository.accountAvatars
    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val syncStates: StateFlow<Map<String, SyncStatus>> = mailRepository.syncStates
    val authRequiredAccountIds: StateFlow<Set<String>> = mailRepository.authRequiredAccountIds
    val settings: StateFlow<UserSettings> = settingsRepository.settings
    val activeUndo: StateFlow<UndoEntry?> = mailRepository.undoManager.activeEntry

    val showCategories: StateFlow<Boolean> = combine(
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
        }
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    private var loadJob: Job? = null
    private var unreadCategoriesJob: Job? = null
    private var loadMoreJob: Job? = null
    private var refreshJob: Job? = null
    private var prefetchJob: Job? = null
    private var scopeGeneration: Long = 0L
    private var consecutiveEmptyOlderFetches: Int = 0
    private val softReloadRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var unreadCacheGeneration: Long = 0L
    private var cachedUnreadKey: UnreadCategoriesCacheKey? = null
    private var cachedUnreadCategories: Set<Category> = emptySet()

    init {
        viewModelScope.launch {
            merge(
                mailRepository.mailboxChanges
                    .filter { changedIds -> affectsCurrentScope(changedIds) }
                    .onEach { invalidateUnreadCategoriesCache() }
                    .map { Unit },
                softReloadRequests,
            )
                .debounce(RELOAD_DEBOUNCE_MS)
                .collect {
                    if (_uiState.value.pagination !is PaginationState.LoadingOlderFromServer) {
                        loadThreads(showLoading = false)
                    }
                }
        }
        viewModelScope.launch {
            settingsRepository.settings
                .map { Triple(it.filterEnabled, it.filterCriteria, it.categoriesEnabled) }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    loadThreads(showLoading = false)
                }
        }
        val initialFilter = currentThreadFilter()
        val initialCategory = activeCategoryOrNull()
        val cachedInitial = mailRepository.getCachedThreadPage(
            scope = initialScope,
            filter = initialFilter,
            category = initialCategory,
        )
        if (cachedInitial != null) {
            _uiState.update { current ->
                current.copy(
                    threads = cachedInitial.threads,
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
                    currentCategory = initialCategory,
                    currentPage = cachedInitial,
                    expectedGeneration = scopeGeneration,
                )
            }
        } else {
            loadThreads(showLoading = true)
        }
    }

    private fun affectsCurrentScope(changedIds: Set<String>): Boolean {
        if (changedIds.isEmpty()) return true
        return when (val scope = _uiState.value.scope) {
            is ThreadScope.Mailbox -> scope.mailboxId in changedIds
            is ThreadScope.Unified -> {
                val knownMailboxes = mailboxes.value
                if (knownMailboxes.isEmpty()) return true
                val inboxIds = knownMailboxes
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

    private fun switchView(scope: ThreadScope, category: Category, clearError: Boolean) {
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
        val cached = mailRepository.getCachedThreadPage(
            scope = scope,
            filter = currentThreadFilter(),
            category = nextCategory,
        )
        _uiState.update {
            it.copy(
                scope = scope,
                selectedCategory = category,
                threads = cached?.threads ?: it.threads,
                nextCursor = cached?.nextCursor,
                isLoading = cached == null,
                pagination = PaginationState.Idle,
                isRefreshing = false,
                selectedThreadKeys = emptySet(),
                errorMessage = if (clearError) null else it.errorMessage,
                errorMessageRes = if (clearError) null else it.errorMessageRes,
            )
        }
        loadThreads(showLoading = cached == null)
    }

    fun refresh() {
        val targetScope = _uiState.value.scope
        val accountId = when (targetScope) {
            is ThreadScope.Unified -> null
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
        refreshJob = viewModelScope.launch {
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
                val targetAccountIds = if (accountId != null) {
                    listOf(accountId)
                } else {
                    accounts.value.map { it.id }
                }
                invalidateUnreadCategoriesCache()
                runSuspendCatching { mailRepository.syncNow(accountId) }
                awaitSyncCycle(
                    targetAccountIds = targetAccountIds,
                    startTimeoutMs = REFRESH_SYNC_START_TIMEOUT_MS,
                    finishTimeoutMs = REFRESH_SYNC_FINISH_TIMEOUT_MS,
                    expectedGeneration = expectedGeneration,
                )
                if (scopeGeneration == expectedGeneration) {
                    loadThreadsSuspend(showLoading = false, expectedGeneration = expectedGeneration)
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
        val enteredSyncing = withTimeoutOrNull(startTimeoutMs) {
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
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(pagination = PaginationState.LoadingLocalPage) }
            try {
                val filter = currentThreadFilter()
                val category = activeCategoryOrNull()
                val result = runSuspendCatching {
                    mailRepository.listThreads(
                        scope = targetScope,
                        filter = filter,
                        category = category,
                        cursor = cursor,
                    )
                }
                if (scopeGeneration != expectedGeneration) return@launch
                result.onSuccess { page ->
                    _uiState.update { state ->
                        if (scopeGeneration != expectedGeneration ||
                            state.scope != targetScope ||
                            state.selectedCategory != targetCategory
                        ) {
                            return@update state
                        }
                        val existingKeys = state.threads.mapTo(HashSet()) { it.key }
                        val appended = page.threads.filter { it.key !in existingKeys }
                        state.copy(
                            threads = state.threads + appended,
                            nextCursor = page.nextCursor,
                            pagination = PaginationState.Idle,
                        )
                    }
                }.onFailure { err ->
                    _uiState.update { state ->
                        if (scopeGeneration != expectedGeneration) return@update state
                        state.copy(pagination = PaginationState.Idle, errorMessage = err.message)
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
        val targetMailboxes = when (targetScope) {
            is ThreadScope.Mailbox -> mailboxes.value.filter { it.id == targetScope.mailboxId }
            is ThreadScope.Unified -> mailboxes.value.filter { it.role == MailboxRole.INBOX }
        }
        val targetMailboxIds = when (targetScope) {
            is ThreadScope.Mailbox -> listOf(targetScope.mailboxId)
            is ThreadScope.Unified -> targetMailboxes.map { it.id }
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
        val beforeCount = current.threads.size
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(pagination = PaginationState.LoadingOlderFromServer) }
            try {
                val dispatchResult = runSuspendCatching {
                    coroutineScope {
                        targetMailboxIds.map { mailboxId ->
                            async { mailRepository.loadOlder(mailboxId) }
                        }.awaitAll()
                    }
                }
                if (scopeGeneration != expectedGeneration) return@launch
                if (dispatchResult.isFailure) {
                    _uiState.update { state ->
                        if (scopeGeneration != expectedGeneration) return@update state
                        state.copy(
                            pagination = PaginationState.ReachedServerEnd,
                            errorMessage = dispatchResult.exceptionOrNull()?.message,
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

                val failedStatus = targetAccountIds
                    .mapNotNull { id -> syncStates.value[id] as? SyncStatus.Failed }
                    .firstOrNull()
                if (failedStatus != null) {
                    _uiState.update {
                        it.copy(
                            pagination = PaginationState.Idle,
                            errorMessage = failedStatus.message,
                        )
                    }
                    return@launch
                }

                loadThreadsSuspend(
                    showLoading = false,
                    expectedGeneration = expectedGeneration,
                    minLimit = beforeCount + DEFAULT_PAGE_SIZE,
                )
                if (scopeGeneration != expectedGeneration) return@launch

                val afterState = _uiState.value
                val grew = afterState.threads.size > beforeCount || afterState.nextCursor != null
                if (grew) {
                    consecutiveEmptyOlderFetches = 0
                    _uiState.update { it.copy(pagination = PaginationState.Idle) }
                } else {
                    consecutiveEmptyOlderFetches += 1
                    val nextPagination = if (consecutiveEmptyOlderFetches >= MAX_EMPTY_OLDER_WINDOWS) {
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

    fun loadThreads(showLoading: Boolean = false) {
        val expectedGeneration = scopeGeneration
        if (_uiState.value.pagination !is PaginationState.LoadingOlderFromServer) {
            loadMoreJob?.cancel()
            loadMoreJob = null
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            loadThreadsSuspend(showLoading, expectedGeneration)
        }
    }

    private suspend fun loadThreadsSuspend(
        showLoading: Boolean,
        expectedGeneration: Long = scopeGeneration,
        minLimit: Int = DEFAULT_PAGE_SIZE,
    ) {
        if (showLoading) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, errorMessageRes = null) }
        }
        val state = _uiState.value
        val targetScope = state.scope
        val targetCategory = state.selectedCategory
        val filter = currentThreadFilter()
        val category = activeCategoryOrNull()
        val effectiveLimit = if (showLoading) {
            DEFAULT_PAGE_SIZE
        } else {
            maxOf(DEFAULT_PAGE_SIZE, state.threads.size, minLimit).coerceAtMost(MAX_SOFT_RELOAD_LIMIT)
        }
        try {
            val result = runSuspendCatching {
                mailRepository.listThreads(
                    scope = targetScope,
                    filter = filter,
                    category = category,
                    cursor = null,
                    limit = effectiveLimit,
                )
            }
            if (scopeGeneration != expectedGeneration) return
            result.onSuccess { page ->
                val mergedThreads = if (isInboxScope(targetScope) && !filter.unread) {
                    val scopedUnreadCount = when (targetScope) {
                        is ThreadScope.Unified -> mailboxes.value
                            .filter { it.role == MailboxRole.INBOX }
                            .sumOf { it.unreadCount }
                        is ThreadScope.Mailbox -> mailboxes.value
                            .firstOrNull { it.id == targetScope.mailboxId }
                            ?.unreadCount ?: 0
                    }
                    val pageUnreadCount = page.threads.sumOf { it.unreadCount }
                    val unreadThreads = if (page.nextCursor != null && scopedUnreadCount > pageUnreadCount) {
                        runSuspendCatching {
                            mailRepository.listThreads(
                                scope = targetScope,
                                filter = filter.copy(unread = true),
                                category = category,
                                cursor = null,
                                limit = DEFAULT_PAGE_SIZE,
                            )
                        }.getOrNull()?.threads.orEmpty()
                    } else {
                        page.threads.filter { it.unreadCount > 0 }
                    }
                    if (unreadThreads.isNotEmpty()) {
                        val unreadKeys = unreadThreads.mapTo(HashSet()) { it.key }
                        unreadThreads + page.threads.filter { it.key !in unreadKeys }
                    } else {
                        page.threads
                    }
                } else {
                    page.threads
                }
                if (scopeGeneration != expectedGeneration) return
                _uiState.update { current ->
                    if (scopeGeneration != expectedGeneration ||
                        current.scope != targetScope ||
                        current.selectedCategory != targetCategory
                    ) {
                        return@update current
                    }
                    val validKeys = mergedThreads.mapTo(HashSet()) { it.key }
                    current.copy(
                        threads = mergedThreads,
                        nextCursor = page.nextCursor,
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
                        currentCategory = category,
                        currentPage = page,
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
                scheduleBodyPrefetch(page.threads, expectedGeneration)
            }.onFailure { err ->
                _uiState.update { current ->
                    if (scopeGeneration != expectedGeneration) return@update current
                    current.copy(
                        isLoading = false,
                        errorMessage = err.message,
                        errorMessageRes = if (err.message == null) R.string.inbox_error_load_conversations else null,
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
        currentCategory: Category,
        currentPage: ThreadPage,
        expectedGeneration: Long,
    ) {
        unreadCategoriesJob?.cancel()
        unreadCategoriesJob = viewModelScope.launch {
            val unreadCats = runSuspendCatching {
                computeUnreadCategories(scope, filter, currentCategory, currentPage)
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
        currentCategory: Category,
        currentPage: ThreadPage,
    ): Set<Category> {
        if (!isInboxScope(scope)) return emptySet()

        val cacheKey = UnreadCategoriesCacheKey(
            scope = scope,
            filter = filter,
            unreadFingerprint = unreadFingerprintFor(scope),
            generation = unreadCacheGeneration,
        )
        if (cacheKey == cachedUnreadKey) {
            return cachedUnreadCategories
        }

        val unread = mutableSetOf<Category>()
        val categoriesToCheck = mutableListOf<Category>()

        // Reuse the already-fetched page for the active category whenever conclusive.
        val currentHasUnread = if (filter.unread) {
            currentPage.threads.isNotEmpty()
        } else {
            currentPage.threads.any { it.unreadCount > 0 }
        }
        val currentConclusive = currentHasUnread || filter.unread || currentPage.nextCursor == null
        if (currentHasUnread) {
            unread.add(currentCategory)
        }

        for (cat in Category.entries) {
            if (cat == currentCategory && currentConclusive) continue
            categoriesToCheck.add(cat)
        }

        if (categoriesToCheck.isNotEmpty()) {
            val unreadFilter = filter.copy(unread = true)
            coroutineScope {
                categoriesToCheck.map { cat ->
                    async {
                        val page = runSuspendCatching {
                            mailRepository.listThreads(
                                scope = scope,
                                filter = unreadFilter,
                                category = cat,
                                limit = 1,
                            )
                        }.getOrNull()
                        if (page != null && page.threads.isNotEmpty()) cat else null
                    }
                }.awaitAll().filterNotNullTo(unread)
            }
        }

        val result = unread.toSet()
        cachedUnreadKey = cacheKey
        cachedUnreadCategories = result
        return result
    }

    private fun unreadFingerprintFor(scope: ThreadScope): List<Pair<String, Int>> = when (scope) {
        is ThreadScope.Unified -> mailboxes.value
            .asSequence()
            .filter { it.role == MailboxRole.INBOX }
            .map { it.id to it.unreadCount }
            .toList()
        is ThreadScope.Mailbox -> mailboxes.value
            .firstOrNull { it.id == scope.mailboxId }
            ?.let { listOf(it.id to it.unreadCount) }
            ?: emptyList()
    }

    private fun isInboxScope(scope: ThreadScope): Boolean = when (scope) {
        is ThreadScope.Unified -> true
        is ThreadScope.Mailbox -> {
            mailboxes.value.firstOrNull { it.id == scope.mailboxId }?.role == MailboxRole.INBOX
        }
    }

    private fun currentThreadFilter() =
        if (settingsRepository.settings.value.filterEnabled) {
            settingsRepository.settings.value.filterCriteria.toThreadFilter()
        } else {
            ThreadFilter()
        }

    private fun activeCategoryOrNull(): Category? =
        activeCategoryFor(_uiState.value.scope, _uiState.value.selectedCategory)

    // --- Single-Thread Actions ---

    fun performSwipeAction(
        thread: ThreadSummary,
        action: SwipeAction,
        archiveUndoMessage: String = "Conversation archived",
        deleteUndoMessage: String = "Moved to Trash",
    ) {
        when (action) {
            SwipeAction.ARCHIVE -> archiveThread(thread, undoMessage = archiveUndoMessage)
            SwipeAction.DELETE -> deleteThread(thread, undoMessage = deleteUndoMessage)
            SwipeAction.MARK_READ -> markThreadRead(thread, markRead = thread.unreadCount > 0)
            SwipeAction.FLAG -> toggleFlag(thread)
            SwipeAction.REMIND -> openRemindSheet(thread)
            SwipeAction.NONE -> Unit
        }
    }

    fun archiveThread(
        thread: ThreadSummary,
        undoMessage: String = "Conversation archived",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadWithUndo(
                    mailboxId = thread.mailboxId,
                    threadId = thread.threadId,
                    destination = Destination.Archive,
                    undoMessage = undoMessage,
                )
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun deleteThread(
        thread: ThreadSummary,
        undoMessage: String = "Moved to Trash",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadWithUndo(
                    mailboxId = thread.mailboxId,
                    threadId = thread.threadId,
                    destination = Destination.Trash,
                    undoMessage = undoMessage,
                )
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun markThreadRead(thread: ThreadSummary, markRead: Boolean) {
        viewModelScope.launch {
            runSuspendCatching {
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
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun toggleFlag(thread: ThreadSummary) {
        viewModelScope.launch {
            runSuspendCatching {
                if (thread.isFlagged) {
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        remove = listOf(Keyword.FLAGGED),
                    )
                } else {
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = listOf(Keyword.FLAGGED),
                    )
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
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

    fun selectAll() {
        _uiState.update { current ->
            current.copy(selectedThreadKeys = current.threads.mapTo(LinkedHashSet()) { it.key })
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedThreadKeys = emptySet()) }
    }

    fun batchArchive(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage = undoMessage?.invoke(selected.size)
            ?: if (selected.size == 1) "Conversation archived" else "${selected.size} archived"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = selected,
                    destination = Destination.Archive,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchDelete(
        undoMessage: ((Int) -> String)? = null,
    ) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val resolvedUndoMessage = undoMessage?.invoke(selected.size)
            ?: if (selected.size == 1) "Moved to Trash" else "${selected.size} moved to Trash"
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = selected,
                    destination = Destination.Trash,
                    undoMessage = resolvedUndoMessage,
                )
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchMarkRead(markRead: Boolean) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                selected.forEach { thread ->
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = if (markRead) listOf(Keyword.SEEN) else emptyList(),
                        remove = if (markRead) emptyList() else listOf(Keyword.SEEN),
                    )
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchToggleFlag() {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        val shouldFlag = selected.any { !it.isFlagged }
        clearSelection()
        viewModelScope.launch {
            runSuspendCatching {
                selected.forEach { thread ->
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = if (shouldFlag) listOf(Keyword.FLAGGED) else emptyList(),
                        remove = if (shouldFlag) emptyList() else listOf(Keyword.FLAGGED),
                    )
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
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

    fun moveTargetsTo(destination: Destination) {
        val targets = (_uiState.value.activeSheet as? MailboxSheet.Move)?.threads.orEmpty()
        _uiState.update { it.copy(activeSheet = null, selectedThreadKeys = emptySet()) }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadsWithUndo(
                    threads = targets,
                    destination = destination,
                )
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    // --- Filters, Reminders, Drawer, Undo ---

    fun openFiltersSheet() = _uiState.update { it.copy(activeSheet = MailboxSheet.Filters) }

    fun applyFilter(criteria: FilterCriteria) {
        viewModelScope.launch {
            settingsRepository.setFilter(criteria)
            _uiState.update { it.copy(activeSheet = null) }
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

    fun setReminder(remindAtEpochMillis: Double) {
        val target = (_uiState.value.activeSheet as? MailboxSheet.Remind)?.thread ?: return
        _uiState.update { it.copy(activeSheet = null) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setReminder(target.latest.id, remindAtEpochMillis)
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun clearReminder() {
        val target = (_uiState.value.activeSheet as? MailboxSheet.Remind)?.thread ?: return
        _uiState.update { it.copy(activeSheet = null) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.clearThreadReminders(target.threadId)
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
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
            }
            requestSoftReload()
        }
    }

    fun dismissUndo() {
        mailRepository.undoManager.dismiss()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
    }

    private fun selectedThreads(): List<ThreadSummary> {
        val keys = _uiState.value.selectedThreadKeys
        return _uiState.value.threads.filter { it.key in keys }
    }

    private fun activeCategoryFor(scope: ThreadScope, selectedCategory: Category): Category? {
        if (!settingsRepository.settings.value.categoriesEnabled) return null
        return if (isInboxScope(scope)) selectedCategory else null
    }

    private fun scheduleBodyPrefetch(threads: List<ThreadSummary>, expectedGeneration: Long) {
        val manager = cacheManager ?: return
        if (threads.isEmpty() || !manager.canPrefetchBodies()) return
        val emailIds = threads
            .asSequence()
            .take(PREFETCH_TOP_THREADS)
            .map { it.latest.id }
            .filter { it.isNotBlank() }
            .toList()
        if (emailIds.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            if (scopeGeneration != expectedGeneration) return@launch
            runSuspendCatching { mailRepository.prefetchBodies(emailIds) }
        }
    }

    class Factory(
        private val mailRepository: MailRepository,
        private val settingsRepository: SettingsRepository,
        private val initialScope: ThreadScope = ThreadScope.Unified,
        private val cacheManager: CacheManager? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MailboxViewModel(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                initialScope = initialScope,
                cacheManager = cacheManager,
            ) as T
    }

    private companion object {
        const val RELOAD_DEBOUNCE_MS = 80L
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_SOFT_RELOAD_LIMIT = 500
        const val MAX_EMPTY_OLDER_WINDOWS = 2
        const val OLDER_SYNC_START_TIMEOUT_MS = 600L
        const val OLDER_SYNC_FINISH_TIMEOUT_MS = 15_000L
        const val REFRESH_SYNC_START_TIMEOUT_MS = 1_500L
        const val REFRESH_SYNC_FINISH_TIMEOUT_MS = 30_000L
        const val MIN_REFRESH_INDICATOR_MS = 350L
        const val PREFETCH_TOP_THREADS = 6
    }
}
