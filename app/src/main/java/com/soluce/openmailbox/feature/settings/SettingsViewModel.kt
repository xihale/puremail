package com.soluce.openmailbox.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.ServerConfig
import com.soluce.openmailbox.core.SignInRequest
import com.soluce.openmailbox.core.SyncStatus
import com.soluce.openmailbox.data.AccountIdentity
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.data.SwipeAction
import com.soluce.openmailbox.data.ThemePreference
import com.soluce.openmailbox.data.TimeFormatPreference
import com.soluce.openmailbox.data.UserSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val accounts: List<Account> = emptyList(),
    val authRequiredAccountIds: Set<String> = emptySet(),
    val syncStates: Map<String, SyncStatus> = emptyMap(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val error: String? = null,
    val pendingReauthRequest: SignInRequest? = null,
)

class SettingsViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _transient = MutableStateFlow(TransientState())
    private val transient = _transient.asStateFlow()

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        mailRepository.accounts,
        mailRepository.authRequiredAccountIds,
        mailRepository.syncStates,
        transient,
    ) { settings, accounts, authRequired, syncStates, tr ->
        SettingsUiState(
            settings = settings,
            accounts = accounts,
            authRequiredAccountIds = authRequired,
            syncStates = syncStates,
            isBusy = tr.isBusy,
            statusMessage = tr.statusMessage,
            error = tr.error,
            pendingReauthRequest = tr.pendingReauthRequest,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            settings = settingsRepository.settings.value,
            accounts = mailRepository.accounts.value,
            authRequiredAccountIds = mailRepository.authRequiredAccountIds.value,
            syncStates = mailRepository.syncStates.value,
        ),
    )

    // --- Appearance ---

    fun setThemePreference(preference: ThemePreference) {
        viewModelScope.launch { settingsRepository.setThemePreference(preference) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    fun setPureDark(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setPureDark(enabled) }
    }

    fun setLanguage(language: String) {
        viewModelScope.launch { settingsRepository.setLanguage(language) }
    }

    fun setTimeFormat(format: TimeFormatPreference) {
        viewModelScope.launch { settingsRepository.setTimeFormat(format) }
    }

    // --- Reading & Actions ---

    fun setLoadRemoteImages(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLoadRemoteImages(enabled) }
    }

    fun setContactPictures(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setContactPictures(enabled) }
    }

    fun setCategoriesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setCategoriesEnabled(enabled) }
    }

    fun setSwipeLeft(action: SwipeAction) {
        viewModelScope.launch { settingsRepository.setSwipeLeft(action) }
    }

    fun setSwipeRight(action: SwipeAction) {
        viewModelScope.launch { settingsRepository.setSwipeRight(action) }
    }

    fun setSentFromFooter(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSentFromFooter(enabled) }
    }

    // --- Notifications ---

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationsEnabled(enabled) }
    }

    fun setPushEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPushEnabled(enabled)
            mailRepository.setBackgroundWatch(enabled)
        }
    }

    fun setAccountSilenced(accountId: String, silenced: Boolean) {
        viewModelScope.launch { settingsRepository.setAccountSilenced(accountId, silenced) }
    }

    fun toggleNotificationCategory(category: Category) {
        viewModelScope.launch {
            val current = settingsRepository.settings.value.notificationCategories
            val updated = if (category in current) current - category else current + category
            settingsRepository.setNotificationCategories(updated)
        }
    }

    fun setNotificationPrivacyHideContent(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationPrivacyHideContent(enabled) }
    }

    fun setNotificationQuietHoursEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationQuietHoursEnabled(enabled) }
    }

    fun setQuietHoursStartHour(hour: Int) {
        viewModelScope.launch { settingsRepository.setQuietHoursStartHour(hour) }
    }

    fun setQuietHoursEndHour(hour: Int) {
        viewModelScope.launch { settingsRepository.setQuietHoursEndHour(hour) }
    }

    fun setNotificationGroupByAccount(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationGroupByAccount(enabled) }
    }

    fun setNotificationShowQuickActions(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationShowQuickActions(enabled) }
    }

    // --- Security & Privacy ---

    fun setAppLockEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAppLockEnabled(enabled) }
    }

    fun setAppLockTimeoutSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setAppLockTimeoutSeconds(seconds) }
    }

    fun setHideAppInRecents(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHideAppInRecents(enabled) }
    }

    // --- Accessibility ---

    fun setReduceMotion(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setReduceMotion(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHapticsEnabled(enabled) }
    }

    // --- Accounts, Identity & Servers ---

    fun setDefaultAccountId(accountId: String?) {
        viewModelScope.launch { settingsRepository.setDefaultAccountId(accountId) }
    }

    fun renameAccount(accountId: String, displayName: String) {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true, error = null, statusMessage = null) }
            runCatching {
                mailRepository.renameAccount(accountId, trimmed)
                settingsRepository.setAccountName(accountId, trimmed)
            }.onSuccess {
                _transient.update { it.copy(isBusy = false, statusMessage = "Account name updated") }
            }.onFailure { err ->
                _transient.update { it.copy(isBusy = false, error = err.message ?: "Failed to rename account") }
            }
        }
    }

    fun setAccountColor(accountId: String, argb: Long) {
        viewModelScope.launch {
            runCatching { mailRepository.setAccountColor(accountId, argb) }
                .onFailure { err ->
                    _transient.update { it.copy(error = err.message ?: "Failed to update account color") }
                }
        }
    }

    fun removeAccount(accountId: String, onRemoved: () -> Unit = {}) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true, error = null) }
            runCatching {
                mailRepository.removeAccount(accountId)
                if (settingsRepository.settings.value.defaultAccountId == accountId) {
                    settingsRepository.setDefaultAccountId(null)
                }
            }.onSuccess {
                _transient.update { it.copy(isBusy = false, statusMessage = "Account removed") }
                onRemoved()
            }.onFailure { err ->
                _transient.update { it.copy(isBusy = false, error = err.message ?: "Failed to remove account") }
            }
        }
    }

    fun beginReauthorize(accountId: String) {
        runCatching { mailRepository.beginAccountSignIn(accountId) }
            .onSuccess { req ->
                _transient.update { it.copy(pendingReauthRequest = req, error = null) }
            }
            .onFailure { err ->
                _transient.update { it.copy(error = err.message ?: "Unable to launch re-authentication") }
            }
    }

    fun consumeReauthRequest() {
        _transient.update { it.copy(pendingReauthRequest = null) }
    }

    fun setSignature(accountId: String, signature: String) {
        viewModelScope.launch {
            settingsRepository.setSignature(accountId, signature)
            _transient.update { it.copy(statusMessage = "Signature saved") }
        }
    }

    fun addIdentity(accountId: String, name: String, email: String) {
        val cleanEmail = email.trim()
        if (!cleanEmail.contains("@")) {
            _transient.update { it.copy(error = "Enter a valid alias email address.") }
            return
        }
        viewModelScope.launch {
            val current = settingsRepository.settings.value.identities[accountId].orEmpty()
            val updated = current + AccountIdentity(
                id = UUID.randomUUID().toString(),
                name = name.trim(),
                email = cleanEmail,
            )
            settingsRepository.setIdentities(accountId, updated)
            _transient.update { it.copy(statusMessage = "Alias added", error = null) }
        }
    }

    fun removeIdentity(accountId: String, identityId: String) {
        viewModelScope.launch {
            val current = settingsRepository.settings.value.identities[accountId].orEmpty()
            settingsRepository.setIdentities(accountId, current.filterNot { it.id == identityId })
        }
    }

    fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ) {
        viewModelScope.launch {
            _transient.update { it.copy(isBusy = true, error = null, statusMessage = null) }
            runCatching {
                mailRepository.updateServers(
                    accountId = accountId,
                    servers = servers,
                    secret = secret?.takeIf { it.isNotEmpty() },
                    smtpSecret = smtpSecret?.takeIf { it.isNotEmpty() },
                )
            }.onSuccess {
                _transient.update { it.copy(isBusy = false, statusMessage = "Server settings saved") }
            }.onFailure { err ->
                _transient.update {
                    it.copy(isBusy = false, error = err.message ?: "Failed to update server settings")
                }
            }
        }
    }

    fun clearStatusAndError() {
        _transient.update { it.copy(statusMessage = null, error = null) }
    }

    private data class TransientState(
        val isBusy: Boolean = false,
        val statusMessage: String? = null,
        val error: String? = null,
        val pendingReauthRequest: SignInRequest? = null,
    )

    companion object {
        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(mailRepository, settingsRepository) as T
            }
        }
    }
}
