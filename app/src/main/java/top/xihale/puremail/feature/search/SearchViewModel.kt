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
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.RemoteSearchResult
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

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
    val errorMessage: String? = null,
    @StringRes val errorMessageResId: Int? = null,
    val filters: ParsedSearchFilters = ParsedSearchFilters(),
    val isSearchingRemote: Boolean = false,
    val remoteSearchDone: Boolean = false,
    val remoteFetchedCount: Int = 0,
    val remoteFailedAccounts: List<String> = emptyList(),
    val remoteErrorMessage: String? = null,
    @StringRes val remoteErrorResId: Int? = null,
) {
    val scopeToMailboxId: String?
        get() = (scope as? SearchScope.SingleMailbox)?.mailboxId

    val isSearching: Boolean
        get() = phase == SearchPhase.LOADING_INITIAL || phase == SearchPhase.REFRESHING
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

    private var searchJob: Job? = null
    private var remoteSearchJob: Job? = null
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
        if (_uiState.value.scope == scope) return
        remoteSearchJob?.cancel()
        val currentQuery = _uiState.value.query.trim()
        _uiState.update { state ->
            state.clearRemoteSearchState().copy(
                scope = scope,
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

    fun setMailboxScope(mailboxId: String?) {
        setSearchScope(mailboxId?.let { SearchScope.SingleMailbox(it) } ?: SearchScope.AllMail)
    }

    fun toggleHasAttachment() {
        applyTransformedQuery(SearchQueryHelper.toggleHasAttachment(_uiState.value.query))
    }

    fun toggleUnread() {
        applyTransformedQuery(SearchQueryHelper.toggleUnread(_uiState.value.query))
    }

    fun setFromFilter(sender: String?) {
        applyTransformedQuery(SearchQueryHelper.setFrom(_uiState.value.query, sender))
    }

    fun applyDatePreset(preset: SearchDatePreset?) {
        applyTransformedQuery(SearchQueryHelper.applyDatePreset(_uiState.value.query, preset))
    }

    fun searchOnServer() {
        val raw = _uiState.value.query.trim()
        if (raw.isEmpty() || _uiState.value.isSearchingRemote) return
        remoteSearchJob?.cancel()
        val scope = _uiState.value.scope
        val mailboxIds = resolveMailboxIds(scope)
        val effectiveQuery = effectiveQueryForScope(raw, scope)
        _uiState.update {
            it.copy(
                isSearchingRemote = true,
                remoteErrorMessage = null,
                remoteErrorResId = null,
            )
        }
        remoteSearchJob =
            viewModelScope.launch {
                runSuspendCatching {
                    if (scope is SearchScope.UnifiedRole && mailboxIds.isEmpty()) {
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
                            remoteErrorMessage = null,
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
                            remoteErrorMessage = null,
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
            remoteErrorMessage = null,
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

    private fun resolveMailboxIds(scope: SearchScope): List<String> =
        when (scope) {
            SearchScope.AllMail,
            SearchScope.UnifiedStarred,
            -> {
                emptyList()
            }

            is SearchScope.SingleMailbox -> {
                listOf(scope.mailboxId)
            }

            is SearchScope.UnifiedRole -> {
                mailRepository.mailboxes.value
                    .filter { it.role == scope.role }
                    .map { it.id }
            }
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
        return when (val scope = _uiState.value.scope) {
            SearchScope.AllMail,
            SearchScope.UnifiedStarred,
            -> true

            is SearchScope.SingleMailbox -> scope.mailboxId in changedIds

            is SearchScope.UnifiedRole -> resolveMailboxIds(scope).any { it in changedIds }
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
        val mailboxIds = resolveMailboxIds(scope)
        val effectiveQuery = effectiveQueryForScope(query, scope)
        runSuspendCatching {
            if (scope is SearchScope.UnifiedRole && mailboxIds.isEmpty()) {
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
