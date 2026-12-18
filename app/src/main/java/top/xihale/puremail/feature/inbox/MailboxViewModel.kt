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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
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
data class MailboxUiState(
    val scope: ThreadScope = ThreadScope.Unified,
    val selectedCategory: Category = Category.PRIMARY,
    val threads: List<ThreadSummary> = emptyList(),
    val nextCursor: String? = null,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isLoadingOlderFromServer: Boolean = false,
    val hasReachedServerEnd: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val selectedThreadKeys: Set<String> = emptySet(),
    val unreadCategories: Set<Category> = emptySet(),
    val showFiltersSheet: Boolean = false,
    val remindTargetThread: ThreadSummary? = null,
    val moveTargetThreads: List<ThreadSummary>? = null,
) {
    val isSelectionMode: Boolean get() = selectedThreadKeys.isNotEmpty()
}

@OptIn(FlowPreview::class)
class MailboxViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    initialScope: ThreadScope = ThreadScope.Unified,
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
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
    private var loadMoreJob: Job? = null
    private var refreshJob: Job? = null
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
                    loadThreads(showLoading = false)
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
        loadThreads(showLoading = true)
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
        if (_uiState.value.scope == scope) return
        scopeGeneration += 1L
        consecutiveEmptyOlderFetches = 0
        loadMoreJob?.cancel()
        loadMoreJob = null
        refreshJob?.cancel()
        refreshJob = null
        _uiState.update {
            it.copy(
                scope = scope,
                nextCursor = null,
                isLoadingMore = false,
                isLoadingOlderFromServer = false,
                hasReachedServerEnd = false,
                isRefreshing = false,
                selectedThreadKeys = emptySet(),
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        if (scope is ThreadScope.Mailbox) {
            viewModelScope.launch(ioDispatcher) {
                runCatching { mailRepository.openMailbox(scope.mailboxId) }
            }
        }
        loadThreads(showLoading = true)
    }

    fun selectCategory(category: Category) {
        if (_uiState.value.selectedCategory == category) return
        scopeGeneration += 1L
        consecutiveEmptyOlderFetches = 0
        loadMoreJob?.cancel()
        loadMoreJob = null
        refreshJob?.cancel()
        refreshJob = null
        _uiState.update {
            it.copy(
                selectedCategory = category,
                nextCursor = null,
                isLoadingMore = false,
                isLoadingOlderFromServer = false,
                hasReachedServerEnd = false,
                isRefreshing = false,
                selectedThreadKeys = emptySet(),
            )
        }
        loadThreads(showLoading = true)
    }

    fun refresh() {
        val expectedGeneration = scopeGeneration
        val targetScope = _uiState.value.scope
        consecutiveEmptyOlderFetches = 0
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    hasReachedServerEnd = false,
                    errorMessage = null,
                    errorMessageRes = null,
                )
            }
            try {
                val accountId = when (targetScope) {
                    is ThreadScope.Unified -> null
                    is ThreadScope.Mailbox -> mailboxes.value.firstOrNull { it.id == targetScope.mailboxId }?.accountId
                }
                invalidateUnreadCategoriesCache()
                runCatching { mailRepository.syncNow(accountId) }
                if (scopeGeneration == expectedGeneration) {
                    loadThreadsSuspend(showLoading = false, expectedGeneration = expectedGeneration)
                }
            } finally {
                if (scopeGeneration == expectedGeneration) {
                    _uiState.update { it.copy(isRefreshing = false) }
                }
            }
        }
    }

    fun loadOlderExplicitly() {
        consecutiveEmptyOlderFetches = 0
        _uiState.update { it.copy(hasReachedServerEnd = false) }
        loadMore()
    }

    fun loadMore() {
        val current = _uiState.value
        if (current.isLoadingMore || current.isLoadingOlderFromServer || current.isLoading) return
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
            _uiState.update { it.copy(isLoadingMore = true) }
            try {
                val filter = currentThreadFilter()
                val category = activeCategoryOrNull()
                val result = runCatching {
                    withContext(ioDispatcher) {
                        mailRepository.listThreads(
                            scope = targetScope,
                            filter = filter,
                            category = category,
                            cursor = cursor,
                        )
                    }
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
                            isLoadingMore = false,
                        )
                    }
                }.onFailure { err ->
                    _uiState.update { state ->
                        if (scopeGeneration != expectedGeneration) return@update state
                        state.copy(isLoadingMore = false, errorMessage = err.message)
                    }
                }
            } finally {
                if (scopeGeneration == expectedGeneration) {
                    _uiState.update { it.copy(isLoadingMore = false) }
                }
            }
        }
    }

    private fun loadOlderFromServer() {
        val current = _uiState.value
        if (current.isLoading || current.isLoadingMore || current.isLoadingOlderFromServer) return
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
            _uiState.update { it.copy(hasReachedServerEnd = true) }
            return
        }
        if (targetMailboxes.isNotEmpty() && targetMailboxes.all { it.totalCount == 0 }) {
            _uiState.update { it.copy(hasReachedServerEnd = true) }
            return
        }

        val expectedGeneration = scopeGeneration
        val targetAccountIds = targetMailboxes.mapTo(HashSet()) { it.accountId }
        val beforeCount = current.threads.size
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true, isLoadingOlderFromServer = true) }
            try {
                val dispatchResult = runCatching {
                    coroutineScope {
                        targetMailboxIds.map { mailboxId ->
                            async(ioDispatcher) { mailRepository.loadOlder(mailboxId) }
                        }.awaitAll()
                    }
                }
                if (scopeGeneration != expectedGeneration) return@launch
                if (dispatchResult.isFailure) {
                    _uiState.update { state ->
                        if (scopeGeneration != expectedGeneration) return@update state
                        state.copy(
                            isLoadingMore = false,
                            isLoadingOlderFromServer = false,
                            hasReachedServerEnd = true,
                            errorMessage = dispatchResult.exceptionOrNull()?.message,
                        )
                    }
                    return@launch
                }

                // Wait briefly for the Rust sync worker to enter Syncing (or emit mailboxChanges),
                // then wait for it to finish syncing the older time window.
                if (targetAccountIds.isNotEmpty()) {
                    val enteredSyncing = withTimeoutOrNull(OLDER_SYNC_START_TIMEOUT_MS) {
                        syncStates.first { states ->
                            targetAccountIds.any { id -> states[id] is SyncStatus.Syncing }
                        }
                        true
                    } ?: false
                    if (enteredSyncing && scopeGeneration == expectedGeneration) {
                        withTimeoutOrNull(OLDER_SYNC_FINISH_TIMEOUT_MS) {
                            syncStates.first { states ->
                                targetAccountIds.none { id -> states[id] is SyncStatus.Syncing }
                            }
                        }
                    }
                }
                if (scopeGeneration != expectedGeneration) return@launch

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
                    _uiState.update { it.copy(hasReachedServerEnd = false) }
                } else {
                    consecutiveEmptyOlderFetches += 1
                    if (consecutiveEmptyOlderFetches >= MAX_EMPTY_OLDER_WINDOWS) {
                        _uiState.update { it.copy(hasReachedServerEnd = true) }
                    }
                }
            } finally {
                if (scopeGeneration == expectedGeneration) {
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            isLoadingOlderFromServer = false,
                        )
                    }
                }
            }
        }
    }

    fun loadThreads(showLoading: Boolean = false) {
        val expectedGeneration = scopeGeneration
        loadMoreJob?.cancel()
        loadMoreJob = null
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
            val result = runCatching {
                val page = withContext(ioDispatcher) {
                    mailRepository.listThreads(
                        scope = targetScope,
                        filter = filter,
                        category = category,
                        cursor = null,
                        limit = effectiveLimit,
                    )
                }
                val unreadCats = if (category != null) {
                    computeUnreadCategories(targetScope, filter, category, page)
                } else {
                    emptySet()
                }
                page to unreadCats
            }
            if (scopeGeneration != expectedGeneration) return
            result.onSuccess { (page, unreadCats) ->
                _uiState.update { current ->
                    if (scopeGeneration != expectedGeneration ||
                        current.scope != targetScope ||
                        current.selectedCategory != targetCategory
                    ) {
                        return@update current
                    }
                    val validKeys = page.threads.mapTo(HashSet()) { it.key }
                    current.copy(
                        threads = page.threads,
                        nextCursor = page.nextCursor,
                        unreadCategories = unreadCats,
                        selectedThreadKeys = current.selectedThreadKeys.intersect(validKeys),
                        isLoading = false,
                        errorMessage = null,
                        errorMessageRes = null,
                    )
                }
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
                    async(ioDispatcher) {
                        val page = runCatching {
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

    private fun activeCategoryOrNull(): Category? {
        if (!settingsRepository.settings.value.categoriesEnabled) return null
        return if (isInboxScope(_uiState.value.scope)) _uiState.value.selectedCategory else null
    }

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
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        destination = Destination.Archive,
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun deleteThread(
        thread: ThreadSummary,
        undoMessage: String = "Moved to Trash",
    ) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        destination = Destination.Trash,
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun markThreadRead(thread: ThreadSummary, markRead: Boolean) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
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
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun toggleFlag(thread: ThreadSummary) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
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
            runCatching {
                withContext(ioDispatcher) {
                    selected.forEach { thread ->
                        mailRepository.moveThreadWithUndo(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            destination = Destination.Archive,
                            undoMessage = resolvedUndoMessage,
                        )
                    }
                }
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
            runCatching {
                withContext(ioDispatcher) {
                    selected.forEach { thread ->
                        mailRepository.moveThreadWithUndo(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            destination = Destination.Trash,
                            undoMessage = resolvedUndoMessage,
                        )
                    }
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchMarkRead(markRead: Boolean) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    selected.forEach { thread ->
                        mailRepository.setThreadKeywords(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            add = if (markRead) listOf(Keyword.SEEN) else emptyList(),
                            remove = if (markRead) emptyList() else listOf(Keyword.SEEN),
                        )
                    }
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
            runCatching {
                withContext(ioDispatcher) {
                    selected.forEach { thread ->
                        mailRepository.setThreadKeywords(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            add = if (shouldFlag) listOf(Keyword.FLAGGED) else emptyList(),
                            remove = if (shouldFlag) emptyList() else listOf(Keyword.FLAGGED),
                        )
                    }
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun openMoveSheetForSelection() {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        _uiState.update { it.copy(moveTargetThreads = selected) }
    }

    fun dismissMoveSheet() {
        _uiState.update { it.copy(moveTargetThreads = null) }
    }

    fun moveTargetsTo(destination: Destination) {
        val targets = _uiState.value.moveTargetThreads.orEmpty()
        _uiState.update { it.copy(moveTargetThreads = null, selectedThreadKeys = emptySet()) }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    targets.forEach { thread ->
                        mailRepository.moveThreadWithUndo(
                            mailboxId = thread.mailboxId,
                            threadId = thread.threadId,
                            destination = destination,
                        )
                    }
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    // --- Filters, Reminders, Drawer, Undo ---

    fun openFiltersSheet() = _uiState.update { it.copy(showFiltersSheet = true) }
    fun dismissFiltersSheet() = _uiState.update { it.copy(showFiltersSheet = false) }

    fun applyFilter(criteria: FilterCriteria) {
        viewModelScope.launch {
            settingsRepository.setFilter(criteria)
            _uiState.update { it.copy(showFiltersSheet = false) }
        }
    }

    fun clearFilter() {
        viewModelScope.launch {
            settingsRepository.clearFilter()
            _uiState.update { it.copy(showFiltersSheet = false) }
        }
    }

    fun openRemindSheet(thread: ThreadSummary) {
        _uiState.update { it.copy(remindTargetThread = thread) }
    }

    fun dismissRemindSheet() {
        _uiState.update { it.copy(remindTargetThread = null) }
    }

    fun setReminder(remindAtEpochMillis: Double) {
        val target = _uiState.value.remindTargetThread ?: return
        _uiState.update { it.copy(remindTargetThread = null) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.setReminder(target.latest.id, remindAtEpochMillis)
                }
            }.onSuccess { requestSoftReload() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun clearReminder() {
        val target = _uiState.value.remindTargetThread ?: return
        _uiState.update { it.copy(remindTargetThread = null) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.clearThreadReminders(target.threadId)
                }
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
            runCatching {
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

    class Factory(
        private val mailRepository: MailRepository,
        private val settingsRepository: SettingsRepository,
        private val initialScope: ThreadScope = ThreadScope.Unified,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MailboxViewModel(mailRepository, settingsRepository, initialScope) as T
    }

    private companion object {
        const val RELOAD_DEBOUNCE_MS = 80L
        const val DEFAULT_PAGE_SIZE = 50
        const val MAX_SOFT_RELOAD_LIMIT = 500
        const val MAX_EMPTY_OLDER_WINDOWS = 2
        const val OLDER_SYNC_START_TIMEOUT_MS = 600L
        const val OLDER_SYNC_FINISH_TIMEOUT_MS = 15_000L
    }
}
