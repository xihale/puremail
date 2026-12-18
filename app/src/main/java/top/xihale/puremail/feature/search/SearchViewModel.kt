package top.xihale.puremail.feature.search

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.runSuspendCatching
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class SearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val recentQueries: List<String> = emptyList(),
    val isSearching: Boolean = false,
    val scopeToMailboxId: String? = null,
    val errorMessage: String? = null,
    @StringRes val errorMessageResId: Int? = null,
)

class SearchViewModel(
    private val mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    val initialMailboxId: String? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SearchUiState(scopeToMailboxId = initialMailboxId),
    )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    val accounts: StateFlow<List<Account>> = mailRepository.accounts
    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val settings: StateFlow<UserSettings> = settingsRepository.settings

    private var searchJob: Job? = null

    fun onQueryChange(newQuery: String) {
        _uiState.update { it.copy(query = newQuery, errorMessage = null, errorMessageResId = null) }
        searchJob?.cancel()
        if (newQuery.isBlank()) {
            _uiState.update { it.copy(results = emptyList(), isSearching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(180L)
            executeSearch(newQuery.trim(), recordRecent = false)
        }
    }

    fun submitQuery(queryOverride: String? = null) {
        val raw = (queryOverride ?: _uiState.value.query).trim()
        if (raw.isEmpty()) return
        _uiState.update { it.copy(query = raw, errorMessage = null, errorMessageResId = null) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            executeSearch(raw, recordRecent = true)
        }
    }

    fun setMailboxScope(mailboxId: String?) {
        if (_uiState.value.scopeToMailboxId == mailboxId) return
        _uiState.update { it.copy(scopeToMailboxId = mailboxId) }
        val currentQuery = _uiState.value.query.trim()
        if (currentQuery.isNotEmpty()) {
            searchJob?.cancel()
            searchJob = viewModelScope.launch {
                executeSearch(currentQuery, recordRecent = false)
            }
        }
    }

    fun recordRecentQuery(query: String) {
        val raw = query.trim()
        if (raw.isEmpty()) return
        _uiState.update { state ->
            state.copy(recentQueries = prependRecentQuery(state.recentQueries, raw))
        }
    }

    fun removeRecentQuery(query: String) {
        _uiState.update { state ->
            state.copy(recentQueries = state.recentQueries.filterNot { it == query })
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        _uiState.update { it.copy(query = "", results = emptyList(), isSearching = false, errorMessage = null, errorMessageResId = null) }
    }

    private suspend fun executeSearch(query: String, recordRecent: Boolean) {
        _uiState.update { it.copy(isSearching = true, errorMessage = null, errorMessageResId = null) }
        val mailboxIds = _uiState.value.scopeToMailboxId?.let { listOf(it) } ?: emptyList()
        runSuspendCatching {
            mailRepository.search(query = query, limit = 50, mailboxIds = mailboxIds)
        }.onSuccess { hits ->
            _uiState.update { state ->
                val updatedRecent = if (recordRecent) {
                    prependRecentQuery(state.recentQueries, query)
                } else {
                    state.recentQueries
                }
                state.copy(
                    results = hits,
                    recentQueries = updatedRecent,
                    isSearching = false,
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    isSearching = false,
                    errorMessage = err.message ?: "Search failed",
                    errorMessageResId = if (err.message.isNullOrBlank()) R.string.search_failed else null,
                )
            }
        }
    }

    private fun prependRecentQuery(existing: List<String>, query: String): List<String> =
        (listOf(query) + existing.filterNot { it.equals(query, ignoreCase = true) }).take(8)

    class Factory(
        private val mailRepository: MailRepository,
        private val settingsRepository: SettingsRepository,
        private val initialMailboxId: String? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SearchViewModel(mailRepository, settingsRepository, initialMailboxId) as T
    }
}
