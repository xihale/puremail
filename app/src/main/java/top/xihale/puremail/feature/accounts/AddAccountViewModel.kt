package top.xihale.puremail.feature.accounts

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.ConnectionErrorKind
import top.xihale.puremail.core.ConnectionStageResult
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.core.ConnectionTestResult
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SignInRequest
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.navigation.RouteLaunchState
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.isValidEmailAddress
import top.xihale.puremail.util.runSuspendCatching

/**
 * Supported email provider presets for Onboarding & Add Account flows.
 */
enum class EmailProvider(
    val displayName: String,
    @StringRes val displayNameRes: Int,
    val subtitle: String,
    @StringRes val subtitleRes: Int,
    val supportsOAuth: Boolean,
    val oauthAuthentication: Authentication?,
    val defaultToAppPassword: Boolean = false,
    val defaultImapHost: String = "",
    val defaultImapPort: Int = 993,
    val defaultImapSecurity: Security = Security.TLS,
    val defaultSmtpHost: String = "",
    val defaultSmtpPort: Int = 465,
    val defaultSmtpSecurity: Security = Security.TLS,
    val credentialHint: String? = null,
    @StringRes val credentialHintRes: Int? = null,
    val oauthHint: String? = null,
    @StringRes val oauthHintRes: Int? = null,
) {
    GOOGLE(
        displayName = "Google",
        displayNameRes = R.string.account_provider_google,
        subtitle = "Gmail & Google Workspace",
        subtitleRes = R.string.account_provider_google_subtitle,
        supportsOAuth = true,
        oauthAuthentication = Authentication.GOOGLE,
        defaultToAppPassword = false,
        defaultImapHost = "imap.gmail.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.gmail.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Use a 16-character Google App Password (Google Account → Security → 2-Step Verification → App passwords). Spaces are removed automatically.",
        credentialHintRes = R.string.account_provider_google_hint,
        oauthHint = "Sign in with your Google account in Chrome Custom Tabs.",
        oauthHintRes = R.string.account_provider_google_oauth_hint,
    ),
    QQ_MAIL(
        displayName = "QQ Mail",
        displayNameRes = R.string.account_provider_qq,
        subtitle = "@qq.com · IMAP Authorization Code",
        subtitleRes = R.string.account_provider_qq_subtitle,
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.qq.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.qq.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Enable IMAP/SMTP in QQ Mail Web Settings → Account and use the 16-character authorization code as your password.",
        credentialHintRes = R.string.account_provider_qq_hint,
    ),
    NETEASE_163(
        displayName = "163 Mail",
        displayNameRes = R.string.account_provider_netease163,
        subtitle = "@163.com · IMAP Authorization Code",
        subtitleRes = R.string.account_provider_netease163_subtitle,
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.163.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.163.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Enable IMAP/SMTP in 163 Mail Web Settings and enter your client authorization code.",
        credentialHintRes = R.string.account_provider_netease163_hint,
    ),
    MICROSOFT(
        displayName = "Microsoft",
        displayNameRes = R.string.account_provider_microsoft,
        subtitle = "Outlook, Hotmail & Office 365",
        subtitleRes = R.string.account_provider_microsoft_subtitle,
        supportsOAuth = true,
        oauthAuthentication = Authentication.MICROSOFT,
        defaultImapHost = "outlook.office365.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.office365.com",
        defaultSmtpPort = 587,
        defaultSmtpSecurity = Security.START_TLS,
        credentialHint = "Sign in securely with Microsoft OAuth in Chrome Custom Tabs.",
        credentialHintRes = R.string.account_provider_microsoft_hint,
        oauthHint = "Sign in securely with Microsoft OAuth in Chrome Custom Tabs.",
        oauthHintRes = R.string.account_provider_microsoft_hint,
    ),
    FASTMAIL(
        displayName = "Fastmail",
        displayNameRes = R.string.account_provider_fastmail,
        subtitle = "Fastmail & custom domains",
        subtitleRes = R.string.account_provider_fastmail_subtitle,
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.fastmail.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.fastmail.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Generate an app password in Fastmail Settings → Privacy & Security → Integrations.",
        credentialHintRes = R.string.account_provider_fastmail_hint,
    ),
    ICLOUD(
        displayName = "iCloud Mail",
        displayNameRes = R.string.account_provider_icloud,
        subtitle = "@icloud.com, @me.com, @mac.com",
        subtitleRes = R.string.account_provider_icloud_subtitle,
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.mail.me.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.mail.me.com",
        defaultSmtpPort = 587,
        defaultSmtpSecurity = Security.START_TLS,
        credentialHint = "Use an app-specific password created at appleid.apple.com.",
        credentialHintRes = R.string.account_provider_icloud_hint,
    ),
    CUSTOM(
        displayName = "Custom IMAP / SMTP",
        displayNameRes = R.string.account_provider_custom,
        subtitle = "Any standard mail server",
        subtitleRes = R.string.account_provider_custom_subtitle,
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Enter your email to auto-discover server settings, or configure IMAP & SMTP manually.",
        credentialHintRes = R.string.account_provider_custom_hint,
    ),
}

@Immutable
data class LocalizedText(
    @StringRes val resId: Int,
    val args: List<Any> = emptyList(),
)

enum class AccountSetupOp {
    DISCOVERING,
    TESTING,
    CONNECTING,
}

enum class DiagnosticStageStatus {
    VERIFIED,
    REACHABLE,
    FAILED,
}

@Immutable
data class ConnectionStageDiagnostic(
    val host: String,
    val port: Int,
    val status: DiagnosticStageStatus,
    val headlineText: LocalizedText,
    val detailText: LocalizedText,
)

@Immutable
data class ConnectionDiagnosticResult(
    val imap: ConnectionStageDiagnostic,
    val smtp: ConnectionStageDiagnostic,
    val oauthIssuer: String? = null,
)

@Immutable
data class AddAccountUiState(
    val provider: EmailProvider = EmailProvider.GOOGLE,
    val email: String = "",
    val displayName: String = "",
    val password: String = "",
    val username: String = "",
    val useSeparateSmtpCredentials: Boolean = false,
    val smtpUsername: String = "",
    val smtpPassword: String = "",
    val imapHost: String = EmailProvider.GOOGLE.defaultImapHost,
    val imapPort: String = EmailProvider.GOOGLE.defaultImapPort.toString(),
    val imapSecurity: Security = EmailProvider.GOOGLE.defaultImapSecurity,
    val smtpHost: String = EmailProvider.GOOGLE.defaultSmtpHost,
    val smtpPort: String = EmailProvider.GOOGLE.defaultSmtpPort.toString(),
    val smtpSecurity: Security = EmailProvider.GOOGLE.defaultSmtpSecurity,
    val showManualServerFields: Boolean = false,
    val discoveredOAuthIssuer: String? = null,
    val activeOp: AccountSetupOp? = null,
    val connectionTestMessage: String? = null,
    val connectionTestText: LocalizedText? = null,
    val connectionDiagnostic: ConnectionDiagnosticResult? = null,
    val pendingSignInRequest: SignInRequest? = null,
    val error: String? = null,
    val errorText: LocalizedText? = null,
    val isOAuthError: Boolean = false,
    val addedAccount: Account? = null,
) {
    val isBusy: Boolean get() = activeOp != null
    val isDiscovering: Boolean get() = activeOp == AccountSetupOp.DISCOVERING
    val isTestingConnection: Boolean get() = activeOp == AccountSetupOp.TESTING
    val isConnecting: Boolean get() = activeOp == AccountSetupOp.CONNECTING
}

class AddAccountViewModel(
    private val mailRepository: MailRepository,
    initialProvider: EmailProvider = EmailProvider.GOOGLE,
) : ViewModel() {
    private val _uiState = MutableStateFlow(stateForProvider(initialProvider))
    val uiState: StateFlow<AddAccountUiState> = _uiState.asStateFlow()

    fun updateEmail(value: String) {
        _uiState.update {
            it.copy(
                email = value,
                discoveredOAuthIssuer = null,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionTestMessage = null,
                connectionTestText = null,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateDisplayName(value: String) {
        _uiState.update { it.copy(displayName = value, error = null, errorText = null, isOAuthError = false) }
    }

    fun updatePassword(value: String) {
        _uiState.update {
            it.copy(
                password = value,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateUsername(value: String) {
        _uiState.update {
            it.copy(
                username = value,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun setUseSeparateSmtpCredentials(enabled: Boolean) {
        _uiState.update {
            it.copy(
                useSeparateSmtpCredentials = enabled,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateSmtpUsername(value: String) {
        _uiState.update {
            it.copy(
                smtpUsername = value,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateSmtpPassword(value: String) {
        _uiState.update {
            it.copy(
                smtpPassword = value,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateImapHost(value: String) {
        _uiState.update {
            it.copy(
                imapHost = value,
                discoveredOAuthIssuer = null,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionTestMessage = null,
                connectionTestText = null,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateImapPort(value: String) {
        _uiState.update {
            it.copy(
                imapPort = value.filter { ch -> ch.isDigit() },
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateImapSecurity(security: Security) {
        _uiState.update { current ->
            val updatedPort =
                when {
                    current.imapPort == "993" && security == Security.START_TLS -> "143"
                    current.imapPort == "143" && security == Security.TLS -> "993"
                    else -> current.imapPort
                }
            current.copy(
                imapSecurity = security,
                imapPort = updatedPort,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateSmtpHost(value: String) {
        _uiState.update {
            it.copy(
                smtpHost = value,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionTestMessage = null,
                connectionTestText = null,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateSmtpPort(value: String) {
        _uiState.update {
            it.copy(
                smtpPort = value.filter { ch -> ch.isDigit() },
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun updateSmtpSecurity(security: Security) {
        _uiState.update { current ->
            val updatedPort =
                when {
                    current.smtpPort == "465" && security == Security.START_TLS -> "587"
                    current.smtpPort == "587" && security == Security.TLS -> "465"
                    else -> current.smtpPort
                }
            current.copy(
                smtpSecurity = security,
                smtpPort = updatedPort,
                error = null,
                errorText = null,
                isOAuthError = false,
                connectionDiagnostic = null,
            )
        }
    }

    fun setShowManualServerFields(show: Boolean) {
        _uiState.update { it.copy(showManualServerFields = show, error = null, errorText = null, isOAuthError = false) }
    }

    fun switchToAppPasswordFallback() {
        setShowManualServerFields(true)
    }

    fun clearError() {
        _uiState.update { it.copy(error = null, errorText = null, isOAuthError = false) }
    }

    /**
     * Auto-discovers IMAP/SMTP server settings for the entered email address
     * and probes for server-side OAuth support.
     */
    fun discoverServers() {
        if (_uiState.value.isBusy) return
        val email = _uiState.value.email.trim()
        if (!isValidEmailAddress(email)) {
            _uiState.update {
                it.copy(
                    error = "Enter a valid email address first.",
                    errorText = LocalizedText(R.string.account_error_valid_email_first),
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOp = AccountSetupOp.DISCOVERING,
                    error = null,
                    errorText = null,
                    connectionTestMessage = null,
                    connectionTestText = null,
                    connectionDiagnostic = null,
                )
            }
            runSuspendCatching {
                val config = mailRepository.discover(email)
                val oauthIssuer =
                    runSuspendCatching {
                        mailRepository.probeOAuth(email, config.imap)
                    }.getOrNull()
                config to oauthIssuer
            }.onSuccess { (config, oauthIssuer) ->
                _uiState.update { current ->
                    current.copy(
                        activeOp = null,
                        imapHost = config.imap.host,
                        imapPort = config.imap.port.toString(),
                        imapSecurity = config.imap.security,
                        smtpHost = config.smtp.host,
                        smtpPort = config.smtp.port.toString(),
                        smtpSecurity = config.smtp.security,
                        username = config.username,
                        smtpUsername = config.smtpUsername.orEmpty(),
                        showManualServerFields = true,
                        discoveredOAuthIssuer = oauthIssuer,
                        connectionTestMessage = "Discovered ${config.imap.host} & ${config.smtp.host}",
                        connectionTestText =
                            LocalizedText(
                                R.string.account_discovered_servers,
                                listOf(config.imap.host, config.smtp.host),
                            ),
                    )
                }
            }.onFailure { err ->
                val (msg, loc) =
                    friendlyError(
                        err,
                        "Could not auto-discover server settings.",
                        R.string.account_error_autodiscover_failed,
                    )
                _uiState.update {
                    it.copy(
                        activeOp = null,
                        showManualServerFields = true,
                        error = msg,
                        errorText = loc,
                    )
                }
            }
        }
    }

    /**
     * Launches OAuth sign-in flow for Google, Microsoft, or a discovered OAuth server.
     * The UI observes [AddAccountUiState.pendingSignInRequest] to open Chrome Custom Tabs.
     */
    fun startOAuthSignIn() {
        val state = _uiState.value
        if (state.isBusy) return
        val emailHint = state.email.trim().takeIf { it.isNotEmpty() }

        val authProvider = state.provider.oauthAuthentication
        if (authProvider != null) {
            val providerName = state.provider.name
            viewModelScope.launch {
                RouteLaunchState.pendingOAuthProviderName = providerName
                _uiState.update {
                    it.copy(activeOp = AccountSetupOp.CONNECTING, error = null, errorText = null, isOAuthError = false)
                }
                runSuspendCatching {
                    mailRepository.beginSignIn(authProvider, loginHint = emailHint)
                }.onSuccess { request ->
                    _uiState.update {
                        it.copy(
                            activeOp = null,
                            pendingSignInRequest = request,
                            error = null,
                            errorText = null,
                            isOAuthError = false,
                        )
                    }
                }.onFailure { err ->
                    if (RouteLaunchState.pendingOAuthProviderName == providerName) {
                        RouteLaunchState.pendingOAuthProviderName = null
                    }
                    RouteLaunchState.pendingOAuthReturnToCaller = false
                    val (msg, loc) =
                        friendlyError(
                            err,
                            "Unable to start OAuth sign-in.",
                            R.string.account_error_oauth_start_failed,
                        )
                    _uiState.update {
                        it.copy(activeOp = null, error = msg, errorText = loc, isOAuthError = true)
                    }
                }
            }
            return
        }

        // Server-side OAuth for custom servers that advertise OAuth support.
        if (state.discoveredOAuthIssuer != null) {
            val serverConfig = buildServerConfig(state) ?: return
            val providerName = state.provider.name
            viewModelScope.launch {
                RouteLaunchState.pendingOAuthProviderName = providerName
                _uiState.update {
                    it.copy(activeOp = AccountSetupOp.CONNECTING, error = null, errorText = null, isOAuthError = false)
                }
                runSuspendCatching {
                    mailRepository.beginServerSignIn(state.email.trim(), serverConfig)
                }.onSuccess { request ->
                    _uiState.update { it.copy(activeOp = null, pendingSignInRequest = request, isOAuthError = false) }
                }.onFailure { err ->
                    if (RouteLaunchState.pendingOAuthProviderName == providerName) {
                        RouteLaunchState.pendingOAuthProviderName = null
                        RouteLaunchState.pendingOAuthReturnToCaller = false
                    }
                    val (msg, loc) =
                        friendlyError(
                            err,
                            "Unable to start server OAuth sign-in.",
                            R.string.account_error_server_oauth_start_failed,
                        )
                    _uiState.update {
                        it.copy(
                            activeOp = null,
                            error = msg,
                            errorText = loc,
                            isOAuthError = true,
                        )
                    }
                }
            }
        }
    }

    fun consumeSignInRequest() {
        _uiState.update { it.copy(pendingSignInRequest = null) }
    }

    /**
     * Completes an OAuth sign-in after Chrome Custom Tabs redirects back into the app.
     */
    fun completeOAuthCallback(callbackUrl: String) {
        if (_uiState.value.isBusy) return
        val displayName = _uiState.value.displayName.trim()
        viewModelScope.launch {
            _uiState.update {
                it.copy(activeOp = AccountSetupOp.CONNECTING, error = null, errorText = null, isOAuthError = false)
            }
            runSuspendCatching {
                mailRepository.addOAuthAccount(
                    callbackUrl = callbackUrl,
                    displayName = displayName,
                )
            }.onSuccess { account ->
                _uiState.update { it.copy(activeOp = null, addedAccount = account, isOAuthError = false) }
            }.onFailure { err ->
                val (msg, loc) =
                    friendlyError(
                        err,
                        "OAuth sign-in failed.",
                        R.string.account_error_oauth_failed,
                    )
                _uiState.update {
                    it.copy(
                        activeOp = null,
                        error = msg,
                        errorText = loc,
                        isOAuthError = true,
                    )
                }
            }
        }
    }

    /**
     * Validates server fields and verifies both IMAP and SMTP endpoints (plus optional credentials)
     * without persisting any account or secret.
     */
    fun testConnection() {
        val state = _uiState.value
        if (state.isBusy) return
        val email = state.email.trim()
        if (!isValidEmailAddress(email)) {
            _uiState.update {
                it.copy(
                    error = "Enter a valid email address.",
                    errorText = LocalizedText(R.string.account_error_valid_email),
                )
            }
            return
        }
        val servers = buildServerConfig(state) ?: return
        val imapSecret = normalizePassword(state.provider, state.password).takeIf { it.isNotEmpty() }
        val smtpSecret =
            if (state.useSeparateSmtpCredentials && state.smtpPassword.isNotEmpty()) {
                normalizePassword(state.provider, state.smtpPassword).takeIf { it.isNotEmpty() }
            } else {
                null
            }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOp = AccountSetupOp.TESTING,
                    error = null,
                    errorText = null,
                    connectionTestMessage = null,
                    connectionTestText = null,
                    connectionDiagnostic = null,
                )
            }
            runSuspendCatching {
                mailRepository.testConnection(
                    email = email,
                    servers = servers,
                    secret = imapSecret,
                    smtpSecret = smtpSecret,
                )
            }.onSuccess { result ->
                val diagnostic = mapConnectionDiagnostic(servers, result)
                _uiState.update {
                    it.copy(
                        activeOp = null,
                        discoveredOAuthIssuer = result.oauthIssuer,
                        connectionTestMessage = null,
                        connectionTestText = null,
                        connectionDiagnostic = diagnostic,
                    )
                }
            }.onFailure { err ->
                val (msg, loc) =
                    friendlyError(
                        err,
                        "Connection test failed.",
                        R.string.account_error_connection_test_failed,
                    )
                _uiState.update {
                    it.copy(
                        activeOp = null,
                        error = msg,
                        errorText = loc,
                    )
                }
            }
        }
    }

    private fun mapConnectionDiagnostic(
        servers: ServerConfig,
        result: ConnectionTestResult,
    ): ConnectionDiagnosticResult =
        ConnectionDiagnosticResult(
            imap =
                mapStageDiagnostic(
                    endpoint = servers.imap,
                    stage = result.imap,
                    isImap = true,
                    oauthSupported = result.oauthIssuer != null,
                ),
            smtp =
                mapStageDiagnostic(
                    endpoint = servers.smtp,
                    stage = result.smtp,
                    isImap = false,
                    oauthSupported = false,
                ),
            oauthIssuer = result.oauthIssuer,
        )

    private fun mapStageDiagnostic(
        endpoint: ServerEndpoint,
        stage: ConnectionStageResult,
        isImap: Boolean,
        oauthSupported: Boolean,
    ): ConnectionStageDiagnostic {
        val hostArgs = listOf<Any>(endpoint.host, endpoint.port)
        return when (stage.status) {
            ConnectionStageStatus.AUTHENTICATED -> {
                ConnectionStageDiagnostic(
                    host = endpoint.host,
                    port = endpoint.port,
                    status = DiagnosticStageStatus.VERIFIED,
                    headlineText =
                        LocalizedText(
                            if (isImap) R.string.account_diag_imap_verified else R.string.account_diag_smtp_verified,
                        ),
                    detailText = LocalizedText(R.string.account_diag_stage_login_ok, hostArgs),
                )
            }

            ConnectionStageStatus.REACHABLE -> {
                ConnectionStageDiagnostic(
                    host = endpoint.host,
                    port = endpoint.port,
                    status = DiagnosticStageStatus.REACHABLE,
                    headlineText =
                        LocalizedText(
                            if (isImap) R.string.account_diag_imap_reachable else R.string.account_diag_smtp_reachable,
                        ),
                    detailText =
                        LocalizedText(
                            if (isImap && oauthSupported) {
                                R.string.account_diag_stage_reachable_oauth
                            } else {
                                R.string.account_diag_stage_reachable_unverified
                            },
                            hostArgs,
                        ),
                )
            }

            ConnectionStageStatus.FAILED -> {
                val hintRes =
                    when (stage.errorKind) {
                        ConnectionErrorKind.AUTH -> R.string.account_diag_hint_auth
                        ConnectionErrorKind.TIMEOUT -> R.string.account_diag_hint_timeout
                        ConnectionErrorKind.SERVER -> R.string.account_diag_hint_server
                        ConnectionErrorKind.INVALID_INPUT -> R.string.account_diag_hint_invalid
                        ConnectionErrorKind.NETWORK, null -> R.string.account_diag_hint_network
                    }
                ConnectionStageDiagnostic(
                    host = endpoint.host,
                    port = endpoint.port,
                    status = DiagnosticStageStatus.FAILED,
                    headlineText =
                        LocalizedText(
                            if (isImap) R.string.account_diag_imap_failed else R.string.account_diag_smtp_failed,
                        ),
                    detailText = LocalizedText(hintRes, hostArgs),
                )
            }
        }
    }

    /**
     * Connects a manual IMAP/SMTP account and persists credentials securely via [MailRepository].
     */
    fun connectManual() {
        val state = _uiState.value
        if (state.isBusy) return
        val email = state.email.trim()
        if (!isValidEmailAddress(email)) {
            _uiState.update {
                it.copy(
                    error = "Enter a valid email address.",
                    errorText = LocalizedText(R.string.account_error_valid_email),
                )
            }
            return
        }
        val normalizedPassword = normalizePassword(state.provider, state.password)
        if (normalizedPassword.isEmpty()) {
            _uiState.update {
                it.copy(
                    error = "Enter your password or app-specific password.",
                    errorText = LocalizedText(R.string.account_error_enter_password),
                )
            }
            return
        }
        val servers = buildServerConfig(state) ?: return

        val displayName =
            state.displayName.trim().ifEmpty {
                email.substringBefore('@')
            }
        val smtpSecret =
            if (state.useSeparateSmtpCredentials && state.smtpPassword.isNotEmpty()) {
                normalizePassword(state.provider, state.smtpPassword).takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val config =
            AccountConfig(
                email = email,
                displayName = displayName,
                username = servers.username,
                smtpUsername = servers.smtpUsername,
                imap = servers.imap,
                smtp = servers.smtp,
            )

        viewModelScope.launch {
            _uiState.update { it.copy(activeOp = AccountSetupOp.CONNECTING, error = null, errorText = null) }
            runSuspendCatching {
                mailRepository.addAccount(
                    config = config,
                    secret = normalizedPassword,
                    smtpSecret = smtpSecret,
                )
            }.onSuccess { account ->
                _uiState.update { it.copy(activeOp = null, addedAccount = account) }
            }.onFailure { err ->
                val (msg, loc) =
                    friendlyError(
                        err,
                        "Could not connect to mail server.",
                        R.string.account_error_connect_failed,
                    )
                _uiState.update {
                    it.copy(
                        activeOp = null,
                        error = msg,
                        errorText = loc,
                    )
                }
            }
        }
    }

    private fun buildServerConfig(state: AddAccountUiState): ServerConfig? {
        val imapHost = state.imapHost.trim()
        val smtpHost = state.smtpHost.trim()
        val imapPort = state.imapPort.toIntOrNull()
        val smtpPort = state.smtpPort.toIntOrNull()

        if (imapHost.isEmpty()) {
            _uiState.update {
                it.copy(
                    error = "Enter an IMAP server host.",
                    errorText = LocalizedText(R.string.account_error_enter_imap_host),
                )
            }
            return null
        }
        if (imapPort == null || imapPort !in 1..65535) {
            _uiState.update {
                it.copy(
                    error = "Enter a valid IMAP port (1–65535).",
                    errorText = LocalizedText(R.string.account_error_valid_imap_port),
                )
            }
            return null
        }
        if (smtpHost.isEmpty()) {
            _uiState.update {
                it.copy(
                    error = "Enter an SMTP server host.",
                    errorText = LocalizedText(R.string.account_error_enter_smtp_host),
                )
            }
            return null
        }
        if (smtpPort == null || smtpPort !in 1..65535) {
            _uiState.update {
                it.copy(
                    error = "Enter a valid SMTP port (1–65535).",
                    errorText = LocalizedText(R.string.account_error_valid_smtp_port),
                )
            }
            return null
        }

        val username = state.username.trim().ifEmpty { state.email.trim() }
        val smtpUsername =
            if (state.useSeparateSmtpCredentials) {
                state.smtpUsername.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }

        return ServerConfig(
            imap = ServerEndpoint(imapHost, imapPort, state.imapSecurity),
            smtp = ServerEndpoint(smtpHost, smtpPort, state.smtpSecurity),
            username = username,
            smtpUsername = smtpUsername,
        )
    }

    private fun stateForProvider(provider: EmailProvider): AddAccountUiState =
        AddAccountUiState(
            provider = provider,
            imapHost = provider.defaultImapHost,
            imapPort = provider.defaultImapPort.toString(),
            imapSecurity = provider.defaultImapSecurity,
            smtpHost = provider.defaultSmtpHost,
            smtpPort = provider.defaultSmtpPort.toString(),
            smtpSecurity = provider.defaultSmtpSecurity,
            showManualServerFields = !provider.supportsOAuth || provider.defaultToAppPassword,
        )

    private fun normalizePassword(
        provider: EmailProvider,
        raw: String,
    ): String =
        if (provider == EmailProvider.GOOGLE) {
            raw.filterNot { it.isWhitespace() }
        } else {
            raw
        }

    private fun friendlyError(
        error: Throwable,
        fallback: String,
        @StringRes fallbackRes: Int,
    ): Pair<String, LocalizedText?> {
        Log.w(TAG, "Account setup error: ${error.message}", error)
        val mapped = UserFacingErrorMapper.map(error, fallbackRes = fallbackRes)
        return when (error) {
            is MailCoreException.Auth -> {
                "Authentication failed. Check your email and password or app password." to
                    LocalizedText(R.string.account_error_auth_failed)
            }

            is MailCoreException.AccountExists -> {
                "This account is already added." to
                    LocalizedText(R.string.account_error_already_added)
            }

            is MailCoreException.Cancelled -> {
                "Sign-in was cancelled." to
                    LocalizedText(R.string.account_error_cancelled)
            }

            else -> {
                fallback to LocalizedText(mapped.messageRes, mapped.formatArgs)
            }
        }
    }

    override fun onCleared() {
        if (RouteLaunchState.pendingOAuthProviderName == _uiState.value.provider.name) {
            RouteLaunchState.pendingOAuthProviderName = null
        }
        RouteLaunchState.pendingOAuthReturnToCaller = false
    }

    companion object {
        private const val TAG = "AddAccountViewModel"

        fun factory(
            mailRepository: MailRepository,
            initialProvider: EmailProvider = EmailProvider.GOOGLE,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    AddAccountViewModel(
                        mailRepository = mailRepository,
                        initialProvider = initialProvider,
                    )
                }
            }
    }
}
