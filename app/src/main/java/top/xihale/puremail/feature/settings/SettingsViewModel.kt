package top.xihale.puremail.feature.settings

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.SignInRequest
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.AutoAdvanceBehavior
import top.xihale.puremail.data.BodyPrefetchPolicy
import top.xihale.puremail.data.DefaultReplyAction
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.MailDeliveryMode
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.NotificationTriageAction
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.accounts.ConnectionDiagnosticsUi
import top.xihale.puremail.feature.accounts.buildConnectionDiagnosticsUi
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.isValidEmailAddress
import top.xihale.puremail.util.runSuspendCatching
import java.util.UUID

@Immutable
data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val accounts: List<Account> = emptyList(),
    val authRequiredAccountIds: Set<String> = emptySet(),
    val syncStates: Map<String, SyncStatus> = emptyMap(),
    val streamRules: List<StreamRule> = emptyList(),
    val isBusy: Boolean = false,
    val isTestingConnection: Boolean = false,
    val connectionDiagnostics: ConnectionDiagnosticsUi? = null,
    @StringRes val statusMessageRes: Int? = null,
    val statusMessageArg: String? = null,
    val error: String? = null,
    @StringRes val errorRes: Int? = null,
    val pendingReauthRequest: SignInRequest? = null,
)

class SettingsViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    private val transientState = MutableStateFlow(TransientState())

    val accountAvatars: StateFlow<Map<String, String>> = mailRepository.accountAvatars
    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes

    val uiState: StateFlow<SettingsUiState> =
        combine(
            combine(
                settingsRepository.settings,
                mailRepository.accounts,
                mailRepository.authRequiredAccountIds,
                mailRepository.syncStates,
            ) { settings, accounts, authRequired, syncStates ->
                BaseState(settings, accounts, authRequired, syncStates)
            },
            mailRepository.streamRules,
            transientState,
        ) { base, streamRules, tr ->
            SettingsUiState(
                settings = base.settings,
                accounts = base.accounts,
                authRequiredAccountIds = base.authRequired,
                syncStates = base.syncStates,
                streamRules = streamRules,
                isBusy = tr.isBusy,
                isTestingConnection = tr.isTestingConnection,
                connectionDiagnostics = tr.connectionDiagnostics,
                statusMessageRes = tr.statusMessageRes,
                statusMessageArg = tr.statusMessageArg,
                error = tr.error,
                errorRes = tr.errorRes,
                pendingReauthRequest = tr.pendingReauthRequest,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue =
                SettingsUiState(
                    settings = settingsRepository.settings.value,
                    accounts = mailRepository.accounts.value,
                    authRequiredAccountIds = mailRepository.authRequiredAccountIds.value,
                    syncStates = mailRepository.syncStates.value,
                    streamRules = mailRepository.streamRules.value,
                ),
        )

    init {
        refreshStreamRules()
    }

    fun refreshStreamRules() {
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshStreamRules() }
        }
    }

    fun updateStreamRuleMode(
        rule: StreamRule,
        mode: DeliveryMode,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setStreamRule(
                    accountId = rule.accountId,
                    scopeKind = rule.scopeKind,
                    scopeValue = rule.scopeValue,
                    deliveryMode = mode,
                )
                if (mode == DeliveryMode.SCHEDULED_DIGEST) {
                    val currentSettings = settingsRepository.settings.value
                    val autoEnabled = !currentSettings.notificationDigestEnabled
                    if (autoEnabled) {
                        settingsRepository.setNotificationDigestEnabled(true)
                    }
                    val formattedTime =
                        NotificationPolicy.formatTime(
                            currentSettings.notificationDigestHour,
                            currentSettings.notificationDigestMinute,
                        )
                    autoEnabled to formattedTime
                } else {
                    null
                }
            }.onSuccess { digestInfo ->
                transientState.update {
                    if (digestInfo != null) {
                        val (autoEnabled, formattedTime) = digestInfo
                        it.copy(
                            statusMessageRes =
                                if (autoEnabled) {
                                    R.string.cadence_digest_auto_enabled
                                } else {
                                    R.string.cadence_digest_saved_at_time
                                },
                            statusMessageArg = formattedTime,
                            error = null,
                            errorRes = null,
                        )
                    } else {
                        it.copy(
                            statusMessageRes = R.string.settings_notifications_cadence_updated,
                            statusMessageArg = null,
                            error = null,
                            errorRes = null,
                        )
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to update stream rule mode: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_update_cadence)
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun deleteStreamRule(ruleId: String) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.deleteStreamRule(ruleId)
            }.onSuccess {
                transientState.update {
                    it.copy(
                        statusMessageRes = R.string.settings_notifications_cadence_deleted,
                        statusMessageArg = null,
                        error = null,
                        errorRes = null,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to delete stream rule: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_update_cadence)
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun unblockRule(
        rule: StreamRule,
        undoMessage: String = "Unblocked ${rule.scopeValue}",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.unblockRuleWithUndo(rule = rule, undoMessage = undoMessage)
            }.onFailure { err ->
                Log.w(TAG, "Failed to unblock sender rule: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_unblock_sender)
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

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

    fun setInboxDensity(density: InboxDensity) {
        viewModelScope.launch { settingsRepository.setInboxDensity(density) }
    }

    fun setPreviewLines(lines: Int) {
        viewModelScope.launch { settingsRepository.setPreviewLines(lines) }
    }

    // --- Reading & Actions ---

    fun setReadingTextScalePercent(percent: Int) {
        viewModelScope.launch { settingsRepository.setReadingTextScalePercent(percent) }
    }

    fun setLoadRemoteImages(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLoadRemoteImages(enabled) }
    }

    fun removeAllowedRemoteImageSender(senderEmail: String) {
        viewModelScope.launch { settingsRepository.removeAllowedRemoteImageSender(senderEmail) }
    }

    fun clearAllowedRemoteImageSenders() {
        viewModelScope.launch {
            settingsRepository.clearAllowedRemoteImageSenders()
            transientState.update {
                it.copy(
                    statusMessageRes = R.string.settings_status_trusted_image_senders_cleared,
                    statusMessageArg = null,
                    error = null,
                    errorRes = null,
                )
            }
        }
    }

    fun setContactPictures(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setContactPictures(enabled) }
    }

    fun setDeviceContactsSuggestionsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDeviceContactsSuggestionsEnabled(enabled) }
    }

    fun setContactsPermissionRequested(requested: Boolean = true) {
        viewModelScope.launch { settingsRepository.setContactsPermissionRequested(requested) }
    }

    fun setCategoriesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setCategoriesEnabled(enabled) }
    }

    fun setConversationView(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConversationView(enabled) }
    }

    fun setSwipeLeft(action: SwipeAction) {
        viewModelScope.launch { settingsRepository.setSwipeLeft(action) }
    }

    fun setSwipeRight(action: SwipeAction) {
        viewModelScope.launch { settingsRepository.setSwipeRight(action) }
    }

    fun setAutoAdvance(behavior: AutoAdvanceBehavior) {
        viewModelScope.launch { settingsRepository.setAutoAdvance(behavior) }
    }

    fun setDefaultReplyAction(action: DefaultReplyAction) {
        viewModelScope.launch { settingsRepository.setDefaultReplyAction(action) }
    }

    fun setUndoSendDelaySeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setUndoSendDelaySeconds(seconds) }
    }

    fun setConfirmBeforeDeleting(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConfirmBeforeDeleting(enabled) }
    }

    fun setConfirmBeforeArchiving(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConfirmBeforeArchiving(enabled) }
    }

    fun setConfirmBeforeSending(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConfirmBeforeSending(enabled) }
    }

    fun setSentFromFooter(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSentFromFooter(enabled) }
    }

    // --- Notifications ---

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationsEnabled(enabled) }
    }

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setBackgroundSyncEnabled(enabled) }
    }

    fun setBackgroundSyncIntervalMinutes(minutes: Int) {
        viewModelScope.launch { settingsRepository.setBackgroundSyncIntervalMinutes(minutes) }
    }

    fun setPushEnabled(enabled: Boolean) {
        viewModelScope.launch {
            mailRepository.setInstantPushEnabled(enabled)
        }
    }

    fun setMailDeliveryMode(mode: MailDeliveryMode) {
        viewModelScope.launch {
            mailRepository.setMailDeliveryMode(mode)
        }
    }

    fun setAccountSilenced(
        accountId: String,
        silenced: Boolean,
    ) {
        viewModelScope.launch { settingsRepository.setAccountSilenced(accountId, silenced) }
    }

    fun toggleNotificationCategory(category: Category) {
        viewModelScope.launch {
            val current = settingsRepository.settings.value.notificationCategories
            val updated = if (category in current) current - category else current + category
            settingsRepository.setNotificationCategories(updated)
        }
    }

    fun toggleNotificationCategorySound(category: Category) {
        viewModelScope.launch {
            val currentlySilent = category in settingsRepository.settings.value.silentNotificationCategories
            settingsRepository.setNotificationCategorySilent(category, silent = !currentlySilent)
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

    fun setNotificationDigestEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationDigestEnabled(enabled) }
    }

    fun setNotificationDigestTime(
        hour: Int,
        minute: Int,
    ) {
        viewModelScope.launch { settingsRepository.setNotificationDigestTime(hour, minute) }
    }

    fun setNotificationBurstWindowMinutes(minutes: Int) {
        viewModelScope.launch { settingsRepository.setNotificationBurstWindowMinutes(minutes) }
    }

    fun setNotificationGroupByAccount(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationGroupByAccount(enabled) }
    }

    fun setNotificationShowQuickActions(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationShowQuickActions(enabled) }
    }

    fun setNotificationPrimaryAction(action: NotificationTriageAction) {
        viewModelScope.launch { settingsRepository.setNotificationPrimaryAction(action) }
    }

    fun setLiveUpdatesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveUpdatesEnabled(enabled) }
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

    // --- Storage & Cache ---

    fun setAttachmentCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { settingsRepository.setAttachmentCacheLimitMb(limitMb) }
    }

    fun setBodyCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { settingsRepository.setBodyCacheLimitMb(limitMb) }
    }

    fun setBodyCacheRetentionDays(days: Int) {
        viewModelScope.launch { settingsRepository.setBodyCacheRetentionDays(days) }
    }

    fun setBodyPrefetchPolicy(policy: BodyPrefetchPolicy) {
        viewModelScope.launch { settingsRepository.setBodyPrefetchPolicy(policy) }
    }

    // --- Accessibility ---

    fun setReduceMotion(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setReduceMotion(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHapticsEnabled(enabled) }
    }

    // --- Diagnostics ---

    fun setDebugLoggingEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDebugLoggingEnabled(enabled) }
    }

    // --- Accounts, Identity & Servers ---

    fun setDefaultAccountId(accountId: String?) {
        viewModelScope.launch { settingsRepository.setDefaultAccountId(accountId) }
    }

    fun renameAccount(
        accountId: String,
        displayName: String,
    ) {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty() || transientState.value.isBusy) return
        viewModelScope.launch {
            transientState.update {
                it.copy(isBusy = true, error = null, errorRes = null, statusMessageRes = null, statusMessageArg = null)
            }
            runSuspendCatching {
                mailRepository.renameAccount(accountId, trimmed)
                settingsRepository.setAccountName(accountId, trimmed)
            }.onSuccess {
                transientState.update {
                    it.copy(
                        isBusy = false,
                        statusMessageRes = R.string.settings_status_account_name_updated,
                        statusMessageArg = null,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to rename account: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_rename_account)
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun setAccountColor(
        accountId: String,
        argb: Long,
    ) {
        viewModelScope.launch {
            runSuspendCatching { mailRepository.setAccountColor(accountId, argb) }
                .onFailure { err ->
                    Log.w(TAG, "Failed to update account color: ${err.message}", err)
                    val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_account_color)
                    transientState.update {
                        it.copy(
                            error = null,
                            errorRes = mapped.messageRes,
                        )
                    }
                }
        }
    }

    fun removeAccount(
        accountId: String,
        onRemoved: () -> Unit = {},
    ) {
        if (transientState.value.isBusy) return
        viewModelScope.launch {
            transientState.update {
                it.copy(isBusy = true, error = null, errorRes = null, statusMessageRes = null, statusMessageArg = null)
            }
            runSuspendCatching {
                mailRepository.removeAccount(accountId)
                if (settingsRepository.settings.value.defaultAccountId == accountId) {
                    settingsRepository.setDefaultAccountId(null)
                }
            }.onSuccess {
                transientState.update {
                    it.copy(
                        isBusy = false,
                        statusMessageRes = R.string.settings_status_account_removed,
                        statusMessageArg = null,
                    )
                }
                onRemoved()
            }.onFailure { err ->
                Log.w(TAG, "Failed to remove account: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_remove_account)
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun beginReauthorize(accountId: String) {
        if (transientState.value.isBusy) return
        viewModelScope.launch {
            transientState.update { it.copy(isBusy = true, error = null, errorRes = null) }
            runSuspendCatching { mailRepository.beginAccountSignIn(accountId) }
                .onSuccess { req ->
                    transientState.update { it.copy(isBusy = false, pendingReauthRequest = req, error = null, errorRes = null) }
                }.onFailure { err ->
                    Log.w(TAG, "Failed to begin reauthorization: ${err.message}", err)
                    val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_reauth)
                    transientState.update {
                        it.copy(
                            isBusy = false,
                            error = null,
                            errorRes = mapped.messageRes,
                        )
                    }
                }
        }
    }

    fun consumeReauthRequest() {
        transientState.update { it.copy(pendingReauthRequest = null) }
    }

    fun completeReauthorize(
        accountId: String,
        callbackUrl: String,
    ) {
        if (transientState.value.isBusy) return
        viewModelScope.launch {
            transientState.update {
                it.copy(isBusy = true, error = null, errorRes = null, statusMessageRes = null, statusMessageArg = null)
            }
            runSuspendCatching {
                mailRepository.reauthorize(accountId, callbackUrl)
            }.onSuccess {
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = null,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to complete reauthorization: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_reauth)
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun reconnectWithPassword(
        account: Account,
        password: String,
        smtpPassword: String? = null,
        onSuccess: () -> Unit = {},
    ) {
        if (password.isBlank() || transientState.value.isBusy || transientState.value.isTestingConnection) return
        val servers =
            ServerConfig(
                imap = account.imap,
                smtp = account.smtp,
                username = account.username,
                smtpUsername = account.smtpUsername,
            )
        viewModelScope.launch {
            transientState.update {
                it.copy(isBusy = true, error = null, errorRes = null, statusMessageRes = null, statusMessageArg = null)
            }
            runSuspendCatching {
                mailRepository.updateServers(
                    accountId = account.id,
                    servers = servers,
                    secret = password,
                    smtpSecret = smtpPassword?.takeIf { it.isNotBlank() },
                )
            }.onSuccess {
                transientState.update {
                    it.copy(
                        isBusy = false,
                        statusMessageRes = R.string.settings_status_account_reconnected,
                        statusMessageArg = null,
                        error = null,
                        errorRes = null,
                    )
                }
                onSuccess()
            }.onFailure { err ->
                Log.w(TAG, "Failed to reconnect password account: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_reconnect_password)
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun setSignature(
        accountId: String,
        signature: String,
    ) {
        viewModelScope.launch {
            settingsRepository.setSignature(accountId, signature)
            transientState.update {
                it.copy(statusMessageRes = R.string.settings_status_signature_saved, statusMessageArg = null)
            }
        }
    }

    fun saveIdentity(
        accountId: String,
        identity: AccountIdentity,
    ): Boolean {
        val cleanEmail = identity.email.trim()
        if (!identity.isPrimary && !isValidEmailAddress(cleanEmail)) {
            transientState.update { it.copy(error = null, errorRes = R.string.settings_error_invalid_alias) }
            return false
        }
        val cleanReplyTo = identity.replyTo?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanReplyTo != null && !isValidEmailAddress(cleanReplyTo)) {
            transientState.update { it.copy(error = null, errorRes = R.string.settings_error_invalid_reply_to) }
            return false
        }
        val normalized =
            identity.copy(
                name = identity.name.trim(),
                email = cleanEmail,
                replyTo = cleanReplyTo,
                signature = identity.signature.trimEnd(),
            )
        viewModelScope.launch {
            settingsRepository.upsertIdentity(accountId, normalized)
            transientState.update {
                it.copy(
                    statusMessageRes = R.string.settings_status_identity_saved,
                    statusMessageArg = null,
                    error = null,
                    errorRes = null,
                )
            }
        }
        return true
    }

    fun addIdentity(
        accountId: String,
        name: String,
        email: String,
        replyTo: String? = null,
    ): String? {
        val cleanEmail = email.trim()
        if (!isValidEmailAddress(cleanEmail)) {
            transientState.update { it.copy(error = null, errorRes = R.string.settings_error_invalid_alias) }
            return null
        }
        val cleanReplyTo = replyTo?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanReplyTo != null && !isValidEmailAddress(cleanReplyTo)) {
            transientState.update { it.copy(error = null, errorRes = R.string.settings_error_invalid_reply_to) }
            return null
        }
        val newId = UUID.randomUUID().toString()
        viewModelScope.launch {
            settingsRepository.upsertIdentity(
                accountId = accountId,
                identity =
                    AccountIdentity(
                        id = newId,
                        name = name.trim(),
                        email = cleanEmail,
                        replyTo = cleanReplyTo,
                    ),
            )
            transientState.update {
                it.copy(
                    statusMessageRes = R.string.settings_status_alias_added,
                    statusMessageArg = null,
                    error = null,
                    errorRes = null,
                )
            }
        }
        return newId
    }

    fun removeIdentity(
        accountId: String,
        identityId: String,
    ) {
        viewModelScope.launch {
            val current =
                settingsRepository.settings.value.identities[accountId]
                    .orEmpty()
            settingsRepository.setIdentities(accountId, current.filterNot { it.id == identityId })
            transientState.update {
                it.copy(
                    statusMessageRes = R.string.settings_status_alias_removed,
                    statusMessageArg = null,
                    error = null,
                    errorRes = null,
                )
            }
        }
    }

    fun updateServers(
        accountId: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
    ) {
        if (transientState.value.isBusy || transientState.value.isTestingConnection) return
        val portErrorRes = validateServerPorts(servers)
        if (portErrorRes != null) {
            transientState.update {
                it.copy(
                    error = null,
                    errorRes = portErrorRes,
                    statusMessageRes = null,
                    statusMessageArg = null,
                )
            }
            return
        }
        viewModelScope.launch {
            transientState.update {
                it.copy(isBusy = true, error = null, errorRes = null, statusMessageRes = null, statusMessageArg = null)
            }
            runSuspendCatching {
                mailRepository.updateServers(
                    accountId = accountId,
                    servers = servers,
                    secret = secret?.takeIf { it.isNotEmpty() },
                    smtpSecret = smtpSecret?.takeIf { it.isNotEmpty() },
                )
            }.onSuccess {
                transientState.update {
                    it.copy(isBusy = false, statusMessageRes = R.string.settings_status_servers_saved, statusMessageArg = null)
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to update server settings: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.settings_error_update_servers)
                transientState.update {
                    it.copy(
                        isBusy = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun testExistingAccountConnection(
        accountId: String,
        email: String,
        servers: ServerConfig,
        secret: String? = null,
        smtpSecret: String? = null,
        useSeparateSmtpCredentials: Boolean = servers.smtpUsername != null || !smtpSecret.isNullOrEmpty(),
    ) {
        if (transientState.value.isBusy || transientState.value.isTestingConnection) return
        val portErrorRes = validateServerPorts(servers)
        if (portErrorRes != null) {
            transientState.update {
                it.copy(
                    error = null,
                    errorRes = portErrorRes,
                    statusMessageRes = null,
                    statusMessageArg = null,
                )
            }
            return
        }
        viewModelScope.launch {
            transientState.update {
                it.copy(
                    isTestingConnection = true,
                    connectionDiagnostics = null,
                    error = null,
                    errorRes = null,
                    statusMessageRes = null,
                    statusMessageArg = null,
                )
            }
            runSuspendCatching {
                mailRepository.testExistingAccountConnection(
                    accountId = accountId,
                    email = email,
                    servers = servers,
                    secret = secret?.takeIf { it.isNotEmpty() },
                    smtpSecret = smtpSecret?.takeIf { it.isNotEmpty() },
                    useSeparateSmtpCredentials = useSeparateSmtpCredentials,
                )
            }.onSuccess { result ->
                val diagnostics = buildConnectionDiagnosticsUi(servers, result)
                transientState.update {
                    it.copy(
                        isTestingConnection = false,
                        connectionDiagnostics = diagnostics,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to test server connection: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.account_error_connection_test_failed)
                transientState.update {
                    it.copy(
                        isTestingConnection = false,
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun clearConnectionDiagnostics() {
        transientState.update { it.copy(connectionDiagnostics = null) }
    }

    fun setAccountSyncWindow(
        accountId: String,
        syncWindowDays: Int,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setAccountSyncWindow(accountId, syncWindowDays)
            }.onSuccess {
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = null,
                        statusMessageRes = R.string.account_sync_period_updated,
                        statusMessageArg = null,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to update account sync window: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.account_sync_error_update_failed)
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun setMailboxSyncPreferences(
        mailboxId: String,
        syncInBackground: Boolean,
        notifyNewMail: Boolean,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setMailboxSyncPreferences(
                    mailboxId = mailboxId,
                    syncInBackground = syncInBackground,
                    notifyNewMail = notifyNewMail,
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to update mailbox sync preferences: ${err.message}", err)
                val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.account_sync_error_update_failed)
                transientState.update {
                    it.copy(
                        error = null,
                        errorRes = mapped.messageRes,
                    )
                }
            }
        }
    }

    fun clearStatusAndError() {
        transientState.update { it.copy(statusMessageRes = null, statusMessageArg = null, error = null, errorRes = null) }
    }

    @StringRes
    private fun validateServerPorts(servers: ServerConfig): Int? =
        when {
            servers.imap.port !in MIN_SERVER_PORT..MAX_SERVER_PORT -> R.string.account_error_valid_imap_port
            servers.smtp.port !in MIN_SERVER_PORT..MAX_SERVER_PORT -> R.string.account_error_valid_smtp_port
            else -> null
        }

    private data class BaseState(
        val settings: UserSettings,
        val accounts: List<Account>,
        val authRequired: Set<String>,
        val syncStates: Map<String, SyncStatus>,
    )

    private data class TransientState(
        val isBusy: Boolean = false,
        val isTestingConnection: Boolean = false,
        val connectionDiagnostics: ConnectionDiagnosticsUi? = null,
        @StringRes val statusMessageRes: Int? = null,
        val statusMessageArg: String? = null,
        val error: String? = null,
        @StringRes val errorRes: Int? = null,
        val pendingReauthRequest: SignInRequest? = null,
    )

    companion object {
        private const val TAG = "SettingsViewModel"

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    SettingsViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                    )
                }
            }
    }
}
