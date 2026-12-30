package top.xihale.puremail.feature.search

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.RemoteSearchResult
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching
import java.time.LocalDate

enum class SearchPhase {
    IDLE,
    DEBOUNCING,
    LOADING_INITIAL,
    REFRESHING,
    RESULTS,
    EMPTY,
    ERROR,
}

@Immutable
data class SearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val recentQueries: List<String> = emptyList(),
    val phase: SearchPhase = SearchPhase.IDLE,
    val completedQuery: String? = null,
    val scope: SearchScope = SearchScope.AllMail,
    val scopeToAccountId: String? = null,
    val errorMessage: String? = null,
    @StringRes val errorMessageResId: Int? = null,
    val filters: ParsedSearchFilters = ParsedSearchFilters(),
    val isSearchingRemote: Boolean = false,
    val remoteSearchDone: Boolean = false,
    val remoteFetchedCount: Int = 0,
    val remoteFailedAccounts: List<String> = emptyList(),
    @StringRes val remoteErrorResId: Int? = null,
) {
    val scopeToMailboxId: String?
        get() = (scope as? SearchScope.SingleMailbox)?.mailboxId

    val activeFilterCount: Int
        get() {
            var count = 0
            if (scope != SearchScope.AllMail || scopeToAccountId != null) count += 1
            if (!filters.from.isNullOrBlank()) count += 1
            if (!filters.to.isNullOrBlank()) count += 1
            if (filters.hasDateFilter) count += 1
            if (filters.hasAttachment) count += 1
            if (filters.isUnread) count += 1
            if (filters.isStarred && scope != SearchScope.UnifiedStarred) count += 1
            return count
        }
}

@OptIn(FlowPreview::class)
class SearchViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    val initialScope: SearchScope = SearchScope.AllMail,
) : ViewModel() {
    constructor(
        mailRepository: MailRepository,
        settingsRepository: SettingsRepository,
        initialMailboxId: String?,
    ) : this(
        mailRepository = mailRepository,
        settingsRepository = settingsRepository,
        initialScope = initialMailboxId?.let { SearchScope.SingleMailbox(it) } ?: SearchScope.AllMail,
    )

    private val _uiState =
        MutableStateFlow(
            SearchUiState(
                scope = initialScope,
                recentQueries = settingsRepository.settings.value.recentSearchQueries,
            ),
        )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    val accounts: StateFlow<List<Account>> = mailRepository.accounts
    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val settings: StateFlow<UserSettings> = settingsRepository.settings

    private val _contactSuggestions = MutableStateFlow<List<Address>>(emptyList())
    val contactSuggestions: StateFlow<List<Address>> = _contactSuggestions.asStateFlow()

    private var searchJob: Job? = null
    private var remoteSearchJob: Job? = null
    private var contactSuggestionJob: Job? = null
    private var initialFocusConsumed: Boolean = false

    fun consumeInitialFocusRequest(): Boolean {
        if (initialFocusConsumed || _uiState.value.query.isNotBlank()) {
            return false
        }
        initialFocusConsumed = true
        return true
    }

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { userSettings ->
                _uiState.update { state ->
                    if (state.recentQueries == userSettings.recentSearchQueries) {
                        state
                    } else {
                        state.copy(recentQueries = userSettings.recentSearchQueries)
                    }
                }
            }
        }
        viewModelScope.launch {
            mailRepository.mailboxChanges
                .filter { changedIds -> affectsCurrentScope(changedIds) }
                .debounce(MAILBOX_CHANGE_DEBOUNCE_MS)
                .collect {
                    val state = _uiState.value
                    val currentQuery = state.query.trim()
                    if (currentQuery.isNotEmpty() && !state.isSearchingRemote) {
                        searchJob?.cancel()
                        searchJob =
                            viewModelScope.launch {
                                executeSearch(currentQuery, recordRecent = false, showLoading = false)
                            }
                    }
                }
        }
    }

    fun onQueryChange(newQuery: String) {
        updateQueryAndSearch(
            nextQuery = newQuery,
            debounceMs = 180L,
            emptyResultsPhase = SearchPhase.DEBOUNCING,
        )
    }

    fun submitQuery(queryOverride: String? = null) {
        val raw = (queryOverride ?: _uiState.value.query).trim()
        if (raw.isEmpty()) return
        remoteSearchJob?.cancel()
        val parsed = SearchQueryHelper.parse(raw)
        _uiState.update { state ->
            state.clearRemoteSearchState().copy(
                query = raw,
                filters = parsed,
                phase = if (state.results.isEmpty()) SearchPhase.LOADING_INITIAL else SearchPhase.REFRESHING,
                errorMessage = null,
                errorMessageResId = null,
            )
        }
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                executeSearch(raw, recordRecent = true)
            }
    }

    fun setSearchScope(scope: SearchScope) {
        val nextAccountId =
            when (scope) {
                SearchScope.AllMail -> {
                    null
                }

                is SearchScope.SingleMailbox -> {
                    mailRepository.mailboxes.value
                        .firstOrNull { it.id == scope.mailboxId }
                        ?.accountId
                }

                else -> {
                    _uiState.value.scopeToAccountId
                }
            }
        if (_uiState.value.scope == scope && _uiState.value.scopeToAccountId == nextAccountId) return
        remoteSearchJob?.cancel()
        val currentQuery = _uiState.value.query.trim()
        _uiState.update { state ->
            state.clearRemoteSearchState().copy(
                scope = scope,
                scopeToAccountId = nextAccountId,
                phase =
                    if (currentQuery.isNotEmpty()) {
                        if (state.results.isEmpty()) SearchPhase.LOADING_INITIAL else SearchPhase.REFRESHING
                    } else {
                        state.phase
                    },
            )
        }
        if (currentQuery.isNotEmpty()) {
            searchJob?.cancel()
            searchJob =
                viewModelScope.launch {
                    executeSearch(currentQuery, recordRecent = false)
                }
        }
    }

    fun setAccountScope(accountId: String?) {
        val state = _uiState.value
        val nextScope =
            if (accountId != null && state.scope is SearchScope.SingleMailbox) {
                val mailbox = mailRepository.mailboxes.value.firstOrNull { it.id == state.scope.mailboxId }
                if (mailbox?.accountId == accountId) state.scope else SearchScope.AllMail
            } else {
                state.scope
            }
        if (state.scope == nextScope && state.scopeToAccountId == accountId) return
        remoteSearchJob?.cancel()
        val currentQuery = state.query.trim()
        _uiState.update { current ->
            current.clearRemoteSearchState().copy(
                scope = nextScope,
                scopeToAccountId = accountId,
                phase =
                    if (currentQuery.isNotEmpty()) {
                        if (current.results.isEmpty()) SearchPhase.LOADING_INITIAL else SearchPhase.REFRESHING
                    } else {
                        current.phase
                    },
            )
        }
        if (currentQuery.isNotEmpty()) {
            searchJob?.cancel()
            searchJob =
                viewModelScope.launch {
                    executeSearch(currentQuery, recordRecent = false)
                }
        }
    }

    fun clearScope() {
        setSearchScope(SearchScope.AllMail)
    }

    fun setMailboxScope(mailboxId: String?) {
        setSearchScope(mailboxId?.let { SearchScope.SingleMailbox(it) } ?: SearchScope.AllMail)
    }

    fun toggleHasAttachment() {
        applyTransformedQuery(SearchQueryHelper.toggleHasAttachment(_uiState.value.query))
    }

    fun toggleUnread() {
        applyTransformedQuery(SearchQueryHelper.toggleUnread(_uiState.value.query))
    }

    fun toggleStarred() {
        applyTransformedQuery(SearchQueryHelper.toggleStarred(_uiState.value.query))
    }

    fun setFromFilter(sender: String?) {
        applyTransformedQuery(SearchQueryHelper.setFrom(_uiState.value.query, sender))
    }

    fun setToFilter(recipient: String?) {
        applyTransformedQuery(SearchQueryHelper.setTo(_uiState.value.query, recipient))
    }

    fun setDateRange(
        afterDate: LocalDate?,
        beforeDate: LocalDate?,
    ) {
        applyTransformedQuery(SearchQueryHelper.setDateRange(_uiState.value.query, afterDate, beforeDate))
    }

    fun applyDatePreset(preset: SearchDatePreset?) {
        applyTransformedQuery(SearchQueryHelper.applyDatePreset(_uiState.value.query, preset))
    }

    fun applySearchFilters(
        scope: SearchScope = _uiState.value.scope,
        accountId: String? = _uiState.value.scopeToAccountId,
        from: String? = _uiState.value.filters.from,
        to: String? = _uiState.value.filters.to,
        hasAttachment: Boolean = _uiState.value.filters.hasAttachment,
        isUnread: Boolean = _uiState.value.filters.isUnread,
        isStarred: Boolean = _uiState.value.filters.isStarred,
        afterDate: LocalDate? = SearchQueryHelper.parseIsoDate(_uiState.value.filters.afterDate),
        beforeDate: LocalDate? = SearchQueryHelper.parseIsoDate(_uiState.value.filters.beforeDate),
    ) {
        remoteSearchJob?.cancel()
        searchJob?.cancel()
        val normalizedAccountId =
            when (scope) {
                is SearchScope.SingleMailbox -> {
                    mailRepository.mailboxes.value
                        .firstOrNull { it.id == scope.mailboxId }
                        ?.accountId ?: accountId
                }

                else -> {
                    accountId
                }
            }
        val nextQuery =
            SearchQueryHelper.applyFilters(
                raw = _uiState.value.query,
                from = from,
                to = to,
                hasAttachment = hasAttachment,
                isUnread = isUnread,
                isStarred = isStarred,
                afterDate = afterDate,
                beforeDate = beforeDate,
            )
        val parsed = SearchQueryHelper.parse(nextQuery)
        if (nextQuery.isBlank()) {
            _uiState.update { state ->
                state
                    .resetToIdle(query = nextQuery, filters = parsed)
                    .copy(
                        scope = scope,
                        scopeToAccountId = normalizedAccountId,
                    )
            }
            return
        }
        _uiState.update { state ->
            state.clearRemoteSearchState().copy(
                scope = scope,
                scopeToAccountId = normalizedAccountId,
                query = nextQuery,
                filters = parsed,
                phase = if (state.results.isEmpty()) SearchPhase.LOADING_INITIAL else SearchPhase.REFRESHING,
                errorMessage = null,
                errorMessageResId = null,
            )
        }
        searchJob =
            viewModelScope.launch {
                executeSearch(nextQuery.trim(), recordRecent = false)
            }
    }

    fun resetSearchFilters() {
        applySearchFilters(
            scope = SearchScope.AllMail,
            accountId = null,
            from = null,
            to = null,
            hasAttachment = false,
            isUnread = false,
            isStarred = false,
            afterDate = null,
            beforeDate = null,
        )
    }

    fun onContactSuggestionQueryChange(query: String) {
        contactSuggestionJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _contactSuggestions.value = emptyList()
            return
        }
        contactSuggestionJob =
            viewModelScope.launch {
                delay(CONTACT_SUGGESTION_DEBOUNCE_MS)
                runSuspendCatching {
                    mailRepository.suggestAddresses(query = trimmed, limit = CONTACT_SUGGESTION_LIMIT)
                }.onSuccess { suggestions ->
                    _contactSuggestions.value = suggestions
                }.onFailure { err ->
                    Log.w(TAG, "Contact suggestions failed: ${err.message}", err)
                    _contactSuggestions.value = emptyList()
                }
            }
    }

    fun clearContactSuggestions() {
        contactSuggestionJob?.cancel()
        _contactSuggestions.value = emptyList()
    }

    fun searchOnServer() {
        val raw = _uiState.value.query.trim()
        if (raw.isEmpty() || _uiState.value.isSearchingRemote) return
        remoteSearchJob?.cancel()
        val scope = _uiState.value.scope
        val accountId = _uiState.value.scopeToAccountId
        val mailboxIds = resolveMailboxIds(scope, accountId)
        val effectiveQuery = effectiveQueryForScope(raw, scope)
        _uiState.update {
            it.copy(
                isSearchingRemote = true,
                remoteErrorResId = null,
            )
        }
        remoteSearchJob =
            viewModelScope.launch {
                runSuspendCatching {
                    if (isExplicitlyEmptyScope(scope, accountId, mailboxIds)) {
                        RemoteSearchResult(hits = emptyList(), fetchedCount = 0, failedAccounts = emptyList())
                    } else {
                        mailRepository.searchRemote(query = effectiveQuery, limit = 50, mailboxIds = mailboxIds)
                    }
                }.onSuccess { remote ->
                    recordRecentQuery(raw)
                    _uiState.update { state ->
                        val byId = LinkedHashMap<String, SearchHit>(state.results.size + remote.hits.size)
                        for (hit in state.results) {
                            byId.putIfAbsent(hit.email.id, hit)
                        }
                        for (hit in remote.hits) {
                            byId.putIfAbsent(hit.email.id, hit)
                        }
                        val merged =
                            byId.values.sortedWith(
                                compareByDescending<SearchHit> { it.email.receivedAt }
                                    .thenBy { it.email.id },
                            )
                        state.copy(
                            results = merged,
                            phase = if (merged.isEmpty()) SearchPhase.EMPTY else SearchPhase.RESULTS,
                            completedQuery = raw,
                            isSearchingRemote = false,
                            remoteSearchDone = true,
                            remoteFetchedCount = remote.fetchedCount,
                            remoteFailedAccounts = remote.failedAccounts,
                            remoteErrorResId = null,
                        )
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Remote search failed: ${err.message}", err)
                    val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.search_remote_failed)
                    _uiState.update { state ->
                        state.copy(
                            isSearchingRemote = false,
                            remoteSearchDone = false,
                            remoteErrorResId = mapped.messageRes,
                        )
                    }
                }
            }
    }

    fun recordRecentQuery(query: String) {
        val raw = query.trim()
        if (raw.isEmpty()) return
        _uiState.update { state ->
            state.copy(recentQueries = prependRecentQuery(state.recentQueries, raw))
        }
        viewModelScope.launch {
            settingsRepository.recordSearchQuery(raw)
        }
    }

    fun removeRecentQuery(query: String) {
        _uiState.update { state ->
            state.copy(recentQueries = state.recentQueries.filterNot { it == query })
        }
        viewModelScope.launch {
            settingsRepository.removeSearchQuery(query)
        }
    }

    fun clearRecentQueries() {
        _uiState.update { it.copy(recentQueries = emptyList()) }
        viewModelScope.launch {
            settingsRepository.clearSearchHistory()
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        remoteSearchJob?.cancel()
        _uiState.update { it.resetToIdle(query = "", filters = ParsedSearchFilters()) }
    }

    private fun applyTransformedQuery(nextQuery: String) {
        updateQueryAndSearch(
            nextQuery = nextQuery,
            debounceMs = 0L,
            emptyResultsPhase = SearchPhase.LOADING_INITIAL,
        )
    }

    private fun updateQueryAndSearch(
        nextQuery: String,
        debounceMs: Long,
        emptyResultsPhase: SearchPhase,
    ) {
        remoteSearchJob?.cancel()
        searchJob?.cancel()
        val parsed = SearchQueryHelper.parse(nextQuery)
        if (nextQuery.isBlank()) {
            _uiState.update { it.resetToIdle(query = nextQuery, filters = parsed) }
            return
        }
        _uiState.update { state ->
            state.clearRemoteSearchState().copy(
                query = nextQuery,
                filters = parsed,
                phase = if (state.results.isEmpty()) emptyResultsPhase else SearchPhase.REFRESHING,
                errorMessage = null,
                errorMessageResId = null,
            )
        }
        searchJob =
            viewModelScope.launch {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                executeSearch(nextQuery.trim(), recordRecent = false)
            }
    }

    private fun SearchUiState.clearRemoteSearchState(): SearchUiState =
        copy(
            isSearchingRemote = false,
            remoteSearchDone = false,
            remoteFetchedCount = 0,
            remoteFailedAccounts = emptyList(),
            remoteErrorResId = null,
        )

    private fun SearchUiState.resetToIdle(
        query: String,
        filters: ParsedSearchFilters,
    ): SearchUiState =
        clearRemoteSearchState().copy(
            query = query,
            filters = filters,
            results = emptyList(),
            phase = SearchPhase.IDLE,
            completedQuery = null,
            errorMessage = null,
            errorMessageResId = null,
        )

    fun clearError() {
        _uiState.update { state ->
            val nextPhase =
                if (state.phase == SearchPhase.ERROR) {
                    when {
                        state.results.isNotEmpty() -> SearchPhase.RESULTS
                        state.query.isBlank() -> SearchPhase.IDLE
                        else -> SearchPhase.ERROR
                    }
                } else {
                    state.phase
                }
            state.copy(
                phase = nextPhase,
                errorMessage = null,
                errorMessageResId = null,
            )
        }
    }

    private fun resolveMailboxIds(
        scope: SearchScope,
        accountId: String?,
    ): List<String> =
        when (scope) {
            SearchScope.AllMail,
            SearchScope.UnifiedStarred,
            -> {
                if (accountId == null) {
                    emptyList()
                } else {
                    mailRepository.mailboxes.value
                        .filter { it.accountId == accountId }
                        .map { it.id }
                }
            }

            is SearchScope.SingleMailbox -> {
                listOf(scope.mailboxId)
            }

            is SearchScope.UnifiedRole -> {
                mailRepository.mailboxes.value
                    .filter { it.role == scope.role && (accountId == null || it.accountId == accountId) }
                    .map { it.id }
            }
        }

    private fun isExplicitlyEmptyScope(
        scope: SearchScope,
        accountId: String?,
        mailboxIds: List<String>,
    ): Boolean {
        if (mailboxIds.isNotEmpty()) return false
        return scope is SearchScope.UnifiedRole || (scope !is SearchScope.SingleMailbox && accountId != null)
    }

    private fun effectiveQueryForScope(
        rawQuery: String,
        scope: SearchScope,
    ): String {
        if (scope !is SearchScope.UnifiedStarred) return rawQuery
        val parsed = SearchQueryHelper.parse(rawQuery)
        return if (parsed.isStarred) rawQuery else "$rawQuery is:starred"
    }

    private fun affectsCurrentScope(changedIds: Set<String>): Boolean {
        if (changedIds.isEmpty()) return true
        val state = _uiState.value
        val accountId = state.scopeToAccountId
        return when (val scope = state.scope) {
            SearchScope.AllMail,
            SearchScope.UnifiedStarred,
            -> {
                if (accountId == null) {
                    true
                } else {
                    resolveMailboxIds(scope, accountId).any { it in changedIds }
                }
            }

            is SearchScope.SingleMailbox -> {
                scope.mailboxId in changedIds
            }

            is SearchScope.UnifiedRole -> {
                resolveMailboxIds(scope, accountId).any { it in changedIds }
            }
        }
    }

    private suspend fun executeSearch(
        query: String,
        recordRecent: Boolean,
        showLoading: Boolean = true,
    ) {
        if (showLoading) {
            _uiState.update { state ->
                state.copy(
                    phase = if (state.results.isEmpty()) SearchPhase.LOADING_INITIAL else SearchPhase.REFRESHING,
                    errorMessage = null,
                    errorMessageResId = null,
                )
            }
        }
        val scope = _uiState.value.scope
        val accountId = _uiState.value.scopeToAccountId
        val mailboxIds = resolveMailboxIds(scope, accountId)
        val effectiveQuery = effectiveQueryForScope(query, scope)
        runSuspendCatching {
            if (isExplicitlyEmptyScope(scope, accountId, mailboxIds)) {
                emptyList()
            } else {
                mailRepository.search(query = effectiveQuery, limit = 50, mailboxIds = mailboxIds)
            }
        }.onSuccess { hits ->
            if (recordRecent) {
                recordRecentQuery(query)
            }
            _uiState.update { state ->
                state.copy(
                    results = hits,
                    phase = if (hits.isEmpty()) SearchPhase.EMPTY else SearchPhase.RESULTS,
                    completedQuery = query,
                    errorMessage = null,
                    errorMessageResId = null,
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Search failed: ${err.message}", err)
            val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.search_failed)
            _uiState.update { state ->
                state.copy(
                    phase = SearchPhase.ERROR,
                    completedQuery = query,
                    errorMessage = null,
                    errorMessageResId = mapped.messageRes,
                )
            }
        }
    }

    private fun prependRecentQuery(
        existing: List<String>,
        query: String,
    ): List<String> =
        (listOf(query) + existing.filterNot { it.equals(query, ignoreCase = true) })
            .take(SettingsRepository.MAX_RECENT_SEARCH_QUERIES)

    companion object {
        private const val TAG = "SearchViewModel"
        private const val MAILBOX_CHANGE_DEBOUNCE_MS = 80L
        private const val CONTACT_SUGGESTION_DEBOUNCE_MS = 150L
        private const val CONTACT_SUGGESTION_LIMIT = 5

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            initialScope: SearchScope = SearchScope.AllMail,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    SearchViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        initialScope = initialScope,
                    )
                }
            }
    }
}
