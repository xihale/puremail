package com.soluce.openmailbox.feature.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.Keyword
import com.soluce.openmailbox.core.Mailbox
import com.soluce.openmailbox.core.MailboxRole
import com.soluce.openmailbox.core.SyncStatus
import com.soluce.openmailbox.core.ThreadScope
import com.soluce.openmailbox.core.ThreadSummary
import com.soluce.openmailbox.data.FilterCriteria
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.data.SwipeAction
import com.soluce.openmailbox.data.UndoEntry
import com.soluce.openmailbox.data.UserSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MailboxUiState(
    val scope: ThreadScope = ThreadScope.Unified,
    val selectedCategory: Category = Category.PRIMARY,
    val threads: List<ThreadSummary> = emptyList(),
    val nextCursor: String? = null,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val selectedThreadKeys: Set<String> = emptySet(),
    val unreadCategories: Set<Category> = emptySet(),
    val showFiltersSheet: Boolean = false,
    val remindTargetThread: ThreadSummary? = null,
    val moveTargetThreads: List<ThreadSummary>? = null,
) {
    val isSelectionMode: Boolean get() = selectedThreadKeys.isNotEmpty()
}

class MailboxViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    initialScope: ThreadScope = ThreadScope.Unified,
) : ViewModel() {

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
        mailRepository.mailboxes,
        settingsRepository.settings.map { it.categoriesEnabled }.distinctUntilChanged(),
    ) { scope, allMailboxes, categoriesEnabled ->
        if (!categoriesEnabled) return@combine false
        when (scope) {
            is ThreadScope.Unified -> true
            is ThreadScope.Mailbox -> {
                val mb = allMailboxes.firstOrNull { it.id == scope.mailboxId }
                mb?.role == MailboxRole.INBOX
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            mailRepository.mailboxChangeTick.collect {
                loadThreads(showLoading = false)
            }
        }
        viewModelScope.launch {
            settingsRepository.settings
                .map { Triple(it.filterEnabled, it.filterCriteria, it.categoriesEnabled) }
                .distinctUntilChanged()
                .collect {
                    loadThreads(showLoading = false)
                }
        }
        loadThreads(showLoading = true)
    }

    fun selectScope(scope: ThreadScope) {
        if (_uiState.value.scope == scope) return
        _uiState.update {
            it.copy(
                scope = scope,
                selectedThreadKeys = emptySet(),
                errorMessage = null,
            )
        }
        if (scope is ThreadScope.Mailbox) {
            viewModelScope.launch { runCatching { mailRepository.openMailbox(scope.mailboxId) } }
        }
        loadThreads(showLoading = true)
    }

    fun selectCategory(category: Category) {
        if (_uiState.value.selectedCategory == category) return
        _uiState.update {
            it.copy(
                selectedCategory = category,
                selectedThreadKeys = emptySet(),
            )
        }
        loadThreads(showLoading = true)
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val accountId = when (val scope = _uiState.value.scope) {
                is ThreadScope.Unified -> null
                is ThreadScope.Mailbox -> mailboxes.value.firstOrNull { it.id == scope.mailboxId }?.accountId
            }
            runCatching { mailRepository.syncNow(accountId) }
            loadThreadsSuspend(showLoading = false)
            _uiState.update { it.copy(isRefreshing = false) }
        }
    }

    fun loadMore() {
        val current = _uiState.value
        val cursor = current.nextCursor ?: return
        if (current.isLoadingMore || current.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            runCatching {
                val filter = currentThreadFilter()
                val category = activeCategoryOrNull()
                mailRepository.listThreads(
                    scope = current.scope,
                    filter = filter,
                    category = category,
                    cursor = cursor,
                )
            }.onSuccess { page ->
                _uiState.update { state ->
                    val existingKeys = state.threads.mapTo(HashSet()) { it.key }
                    val appended = page.threads.filter { it.key !in existingKeys }
                    state.copy(
                        threads = state.threads + appended,
                        nextCursor = page.nextCursor,
                        isLoadingMore = false,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoadingMore = false, errorMessage = err.message)
                }
            }
        }
    }

    fun loadThreads(showLoading: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            loadThreadsSuspend(showLoading)
        }
    }

    private suspend fun loadThreadsSuspend(showLoading: Boolean) {
        if (showLoading) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        }
        val state = _uiState.value
        val filter = currentThreadFilter()
        val category = activeCategoryOrNull()
        runCatching {
            val page = mailRepository.listThreads(
                scope = state.scope,
                filter = filter,
                category = category,
                cursor = null,
            )
            val unreadCats = if (category != null) {
                computeUnreadCategories(state.scope, filter)
            } else {
                emptySet()
            }
            page to unreadCats
        }.onSuccess { (page, unreadCats) ->
            _uiState.update { current ->
                val validKeys = page.threads.mapTo(HashSet()) { it.key }
                current.copy(
                    threads = page.threads,
                    nextCursor = page.nextCursor,
                    unreadCategories = unreadCats,
                    selectedThreadKeys = current.selectedThreadKeys.intersect(validKeys),
                    isLoading = false,
                    errorMessage = null,
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = err.message ?: "Failed to load conversations",
                )
            }
        }
    }

    private suspend fun computeUnreadCategories(
        scope: ThreadScope,
        filter: com.soluce.openmailbox.core.ThreadFilter,
    ): Set<Category> {
        val unread = mutableSetOf<Category>()
        val unreadFilter = filter.copy(unread = true)
        for (cat in Category.entries) {
            val page = runCatching {
                mailRepository.listThreads(
                    scope = scope,
                    filter = unreadFilter,
                    category = cat,
                    limit = 1,
                )
            }.getOrNull()
            if (page != null && page.threads.isNotEmpty()) {
                unread.add(cat)
            }
        }
        return unread
    }

    private fun currentThreadFilter() =
        if (settingsRepository.settings.value.filterEnabled) {
            settingsRepository.settings.value.filterCriteria.toThreadFilter()
        } else {
            com.soluce.openmailbox.core.ThreadFilter()
        }

    private fun activeCategoryOrNull(): Category? {
        if (!settingsRepository.settings.value.categoriesEnabled) return null
        val scope = _uiState.value.scope
        val isInboxScope = when (scope) {
            is ThreadScope.Unified -> true
            is ThreadScope.Mailbox -> {
                mailboxes.value.firstOrNull { it.id == scope.mailboxId }?.role == MailboxRole.INBOX
            }
        }
        return if (isInboxScope) _uiState.value.selectedCategory else null
    }

    // --- Single-Thread Actions ---

    fun performSwipeAction(thread: ThreadSummary, action: SwipeAction) {
        when (action) {
            SwipeAction.ARCHIVE -> archiveThread(thread)
            SwipeAction.DELETE -> deleteThread(thread)
            SwipeAction.MARK_READ -> markThreadRead(thread, markRead = thread.unreadCount > 0)
            SwipeAction.FLAG -> toggleFlag(thread)
            SwipeAction.REMIND -> openRemindSheet(thread)
            SwipeAction.NONE -> Unit
        }
    }

    fun archiveThread(thread: ThreadSummary) {
        viewModelScope.launch {
            runCatching {
                mailRepository.moveThreadWithUndo(
                    mailboxId = thread.mailboxId,
                    threadId = thread.threadId,
                    destination = Destination.Archive,
                    undoMessage = "Conversation archived",
                )
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun deleteThread(thread: ThreadSummary) {
        viewModelScope.launch {
            runCatching {
                mailRepository.moveThreadWithUndo(
                    mailboxId = thread.mailboxId,
                    threadId = thread.threadId,
                    destination = Destination.Trash,
                    undoMessage = "Moved to Trash",
                )
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun markThreadRead(thread: ThreadSummary, markRead: Boolean) {
        viewModelScope.launch {
            runCatching {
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
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun toggleFlag(thread: ThreadSummary) {
        viewModelScope.launch {
            runCatching {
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
            }.onSuccess { loadThreads(showLoading = false) }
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

    fun batchArchive() {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            runCatching {
                selected.forEach { thread ->
                    mailRepository.moveThreadWithUndo(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        destination = Destination.Archive,
                        undoMessage = if (selected.size == 1) "Conversation archived" else "${selected.size} archived",
                    )
                }
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchDelete() {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            runCatching {
                selected.forEach { thread ->
                    mailRepository.moveThreadWithUndo(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        destination = Destination.Trash,
                        undoMessage = if (selected.size == 1) "Moved to Trash" else "${selected.size} moved to Trash",
                    )
                }
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun batchMarkRead(markRead: Boolean) {
        val selected = selectedThreads()
        if (selected.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            runCatching {
                selected.forEach { thread ->
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = if (markRead) listOf(Keyword.SEEN) else emptyList(),
                        remove = if (markRead) emptyList() else listOf(Keyword.SEEN),
                    )
                }
            }.onSuccess { loadThreads(showLoading = false) }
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
                selected.forEach { thread ->
                    mailRepository.setThreadKeywords(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        add = if (shouldFlag) listOf(Keyword.FLAGGED) else emptyList(),
                        remove = if (shouldFlag) emptyList() else listOf(Keyword.FLAGGED),
                    )
                }
            }.onSuccess { loadThreads(showLoading = false) }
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
                targets.forEach { thread ->
                    mailRepository.moveThreadWithUndo(
                        mailboxId = thread.mailboxId,
                        threadId = thread.threadId,
                        destination = destination,
                    )
                }
            }.onSuccess { loadThreads(showLoading = false) }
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
                mailRepository.setReminder(target.latest.id, remindAtEpochMillis)
            }.onSuccess { loadThreads(showLoading = false) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun clearReminder() {
        val target = _uiState.value.remindTargetThread ?: return
        _uiState.update { it.copy(remindTargetThread = null) }
        viewModelScope.launch {
            runCatching {
                mailRepository.clearThreadReminders(target.threadId)
            }.onSuccess { loadThreads(showLoading = false) }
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
            runCatching { mailRepository.undoManager.undo() }
            loadThreads(showLoading = false)
        }
    }

    fun dismissUndo() {
        mailRepository.undoManager.dismiss()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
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
}
