package com.soluce.openmailbox.feature.accounts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.AccountConfig
import com.soluce.openmailbox.core.Authentication
import com.soluce.openmailbox.core.MailCoreException
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.core.ServerConfig
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.core.SignInRequest
import com.soluce.openmailbox.data.MailRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Supported email provider presets for Onboarding & Add Account flows.
 */
enum class EmailProvider(
    val displayName: String,
    val subtitle: String,
    val supportsOAuth: Boolean,
    val oauthAuthentication: Authentication?,
    val defaultImapHost: String = "",
    val defaultImapPort: Int = 993,
    val defaultImapSecurity: Security = Security.TLS,
    val defaultSmtpHost: String = "",
    val defaultSmtpPort: Int = 465,
    val defaultSmtpSecurity: Security = Security.TLS,
    val credentialHint: String? = null,
) {
    GOOGLE(
        displayName = "Google",
        subtitle = "Gmail & Google Workspace",
        supportsOAuth = true,
        oauthAuthentication = Authentication.GOOGLE,
        defaultImapHost = "imap.gmail.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.gmail.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Sign in securely with Google OAuth, or use a 16-character App Password.",
    ),
    MICROSOFT(
        displayName = "Microsoft",
        subtitle = "Outlook, Hotmail & Office 365",
        supportsOAuth = true,
        oauthAuthentication = Authentication.MICROSOFT,
        defaultImapHost = "outlook.office365.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.office365.com",
        defaultSmtpPort = 587,
        defaultSmtpSecurity = Security.START_TLS,
        credentialHint = "Sign in securely with Microsoft OAuth in Chrome Custom Tabs.",
    ),
    FASTMAIL(
        displayName = "Fastmail",
        subtitle = "Fastmail & custom domains",
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.fastmail.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.fastmail.com",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Generate an app password in Fastmail Settings → Privacy & Security → Integrations.",
    ),
    ICLOUD(
        displayName = "iCloud Mail",
        subtitle = "@icloud.com, @me.com, @mac.com",
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "imap.mail.me.com",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "smtp.mail.me.com",
        defaultSmtpPort = 587,
        defaultSmtpSecurity = Security.START_TLS,
        credentialHint = "Use an app-specific password created at appleid.apple.com.",
    ),
    CUSTOM(
        displayName = "Custom IMAP / SMTP",
        subtitle = "Any standard mail server",
        supportsOAuth = false,
        oauthAuthentication = null,
        defaultImapHost = "",
        defaultImapPort = 993,
        defaultImapSecurity = Security.TLS,
        defaultSmtpHost = "",
        defaultSmtpPort = 465,
        defaultSmtpSecurity = Security.TLS,
        credentialHint = "Enter your email to auto-discover server settings, or configure IMAP & SMTP manually.",
    ),
}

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
    val isDiscovering: Boolean = false,
    val isTestingConnection: Boolean = false,
    val isConnecting: Boolean = false,
    val connectionTestMessage: String? = null,
    val pendingSignInRequest: SignInRequest? = null,
    val error: String? = null,
    val addedAccount: Account? = null,
)

class AddAccountViewModel(
    private val mailRepository: MailRepository,
    initialProvider: EmailProvider = EmailProvider.GOOGLE,
) : ViewModel() {

    private val _uiState = MutableStateFlow(stateForProvider(initialProvider))
    val uiState: StateFlow<AddAccountUiState> = _uiState.asStateFlow()

    fun selectProvider(provider: EmailProvider) {
        _uiState.update { current ->
            stateForProvider(provider).copy(
                email = current.email,
                displayName = current.displayName,
            )
        }
    }

    fun updateEmail(value: String) {
        _uiState.update { it.copy(email = value, error = null, connectionTestMessage = null) }
    }

    fun updateDisplayName(value: String) {
        _uiState.update { it.copy(displayName = value, error = null) }
    }

    fun updatePassword(value: String) {
        _uiState.update { it.copy(password = value, error = null) }
    }

    fun updateUsername(value: String) {
        _uiState.update { it.copy(username = value, error = null) }
    }

    fun setUseSeparateSmtpCredentials(enabled: Boolean) {
        _uiState.update { it.copy(useSeparateSmtpCredentials = enabled, error = null) }
    }

    fun updateSmtpUsername(value: String) {
        _uiState.update { it.copy(smtpUsername = value, error = null) }
    }

    fun updateSmtpPassword(value: String) {
        _uiState.update { it.copy(smtpPassword = value, error = null) }
    }

    fun updateImapHost(value: String) {
        _uiState.update { it.copy(imapHost = value, error = null, connectionTestMessage = null) }
    }

    fun updateImapPort(value: String) {
        _uiState.update { it.copy(imapPort = value.filter { ch -> ch.isDigit() }, error = null) }
    }

    fun updateImapSecurity(security: Security) {
        _uiState.update { current ->
            val updatedPort = when {
                current.imapPort == "993" && security == Security.START_TLS -> "143"
                current.imapPort == "143" && security == Security.TLS -> "993"
                else -> current.imapPort
            }
            current.copy(imapSecurity = security, imapPort = updatedPort, error = null)
        }
    }

    fun updateSmtpHost(value: String) {
        _uiState.update { it.copy(smtpHost = value, error = null, connectionTestMessage = null) }
    }

    fun updateSmtpPort(value: String) {
        _uiState.update { it.copy(smtpPort = value.filter { ch -> ch.isDigit() }, error = null) }
    }

    fun updateSmtpSecurity(security: Security) {
        _uiState.update { current ->
            val updatedPort = when {
                current.smtpPort == "465" && security == Security.START_TLS -> "587"
                current.smtpPort == "587" && security == Security.TLS -> "465"
                else -> current.smtpPort
            }
            current.copy(smtpSecurity = security, smtpPort = updatedPort, error = null)
        }
    }

    fun setShowManualServerFields(show: Boolean) {
        _uiState.update { it.copy(showManualServerFields = show, error = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    /**
     * Auto-discovers IMAP/SMTP server settings for the entered email address
     * and probes for server-side OAuth support.
     */
    fun discoverServers() {
        val email = _uiState.value.email.trim()
        if (!isValidEmail(email)) {
            _uiState.update { it.copy(error = "Enter a valid email address first.") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isDiscovering = true, error = null, connectionTestMessage = null)
            }
            runCatching {
                val config = mailRepository.discover(email)
                val oauthIssuer = runCatching {
                    mailRepository.probeOAuth(email, config.imap)
                }.getOrNull()
                config to oauthIssuer
            }.onSuccess { (config, oauthIssuer) ->
                _uiState.update { current ->
                    current.copy(
                        isDiscovering = false,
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
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isDiscovering = false,
                        showManualServerFields = true,
                        error = friendlyError(err, "Could not auto-discover server settings."),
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
        val emailHint = state.email.trim().takeIf { it.isNotEmpty() }

        val authProvider = state.provider.oauthAuthentication
        if (authProvider != null) {
            runCatching {
                mailRepository.beginSignIn(authProvider, loginHint = emailHint)
            }.onSuccess { request ->
                _uiState.update { it.copy(pendingSignInRequest = request, error = null) }
            }.onFailure { err ->
                _uiState.update { it.copy(error = friendlyError(err, "Unable to start OAuth sign-in.")) }
            }
            return
        }

        // Server-side OAuth for custom servers that advertise OAuth support.
        if (state.discoveredOAuthIssuer != null) {
            val serverConfig = buildServerConfig(state) ?: return
            viewModelScope.launch {
                _uiState.update { it.copy(isConnecting = true, error = null) }
                runCatching {
                    mailRepository.beginServerSignIn(state.email.trim(), serverConfig)
                }.onSuccess { request ->
                    _uiState.update { it.copy(isConnecting = false, pendingSignInRequest = request) }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isConnecting = false,
                            error = friendlyError(err, "Unable to start server OAuth sign-in."),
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
        val displayName = _uiState.value.displayName.trim()
        viewModelScope.launch {
            _uiState.update { it.copy(isConnecting = true, error = null) }
            runCatching {
                mailRepository.addOAuthAccount(
                    callbackUrl = callbackUrl,
                    displayName = displayName,
                )
            }.onSuccess { account ->
                _uiState.update { it.copy(isConnecting = false, addedAccount = account) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isConnecting = false,
                        error = friendlyError(err, "OAuth sign-in failed."),
                    )
                }
            }
        }
    }

    /**
     * Validates server fields and tests discovery/endpoint reachability before connecting.
     */
    fun testConnection() {
        val state = _uiState.value
        val email = state.email.trim()
        if (!isValidEmail(email)) {
            _uiState.update { it.copy(error = "Enter a valid email address.") }
            return
        }
        val servers = buildServerConfig(state) ?: return

        viewModelScope.launch {
            _uiState.update {
                it.copy(isTestingConnection = true, error = null, connectionTestMessage = null)
            }
            runCatching {
                mailRepository.probeOAuth(email, servers.imap)
            }.onSuccess { issuer ->
                val message = if (issuer != null) {
                    "Server reachable (${servers.imap.host}:${servers.imap.port}) · OAuth supported"
                } else {
                    "Configuration valid (${servers.imap.host}:${servers.imap.port} / ${servers.smtp.host}:${servers.smtp.port})"
                }
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        discoveredOAuthIssuer = issuer ?: it.discoveredOAuthIssuer,
                        connectionTestMessage = message,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        error = friendlyError(err, "Connection test failed."),
                    )
                }
            }
        }
    }

    /**
     * Connects a manual IMAP/SMTP account and persists credentials securely via [MailRepository].
     */
    fun connectManual() {
        val state = _uiState.value
        val email = state.email.trim()
        if (!isValidEmail(email)) {
            _uiState.update { it.copy(error = "Enter a valid email address.") }
            return
        }
        if (state.password.isEmpty()) {
            _uiState.update { it.copy(error = "Enter your password or app-specific password.") }
            return
        }
        val servers = buildServerConfig(state) ?: return

        val displayName = state.displayName.trim().ifEmpty {
            email.substringBefore('@')
        }
        val smtpSecret = if (state.useSeparateSmtpCredentials && state.smtpPassword.isNotEmpty()) {
            state.smtpPassword
        } else {
            null
        }
        val config = AccountConfig(
            email = email,
            displayName = displayName,
            username = servers.username,
            smtpUsername = servers.smtpUsername,
            imap = servers.imap,
            smtp = servers.smtp,
        )

        viewModelScope.launch {
            _uiState.update { it.copy(isConnecting = true, error = null) }
            runCatching {
                mailRepository.addAccount(
                    config = config,
                    secret = state.password,
                    smtpSecret = smtpSecret,
                )
            }.onSuccess { account ->
                _uiState.update { it.copy(isConnecting = false, addedAccount = account) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isConnecting = false,
                        error = friendlyError(err, "Could not connect to mail server."),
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
            _uiState.update { it.copy(error = "Enter an IMAP server host.") }
            return null
        }
        if (imapPort == null || imapPort !in 1..65535) {
            _uiState.update { it.copy(error = "Enter a valid IMAP port (1–65535).") }
            return null
        }
        if (smtpHost.isEmpty()) {
            _uiState.update { it.copy(error = "Enter an SMTP server host.") }
            return null
        }
        if (smtpPort == null || smtpPort !in 1..65535) {
            _uiState.update { it.copy(error = "Enter a valid SMTP port (1–65535).") }
            return null
        }

        val username = state.username.trim().ifEmpty { state.email.trim() }
        val smtpUsername = if (state.useSeparateSmtpCredentials) {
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

    private fun stateForProvider(provider: EmailProvider): AddAccountUiState = AddAccountUiState(
        provider = provider,
        imapHost = provider.defaultImapHost,
        imapPort = provider.defaultImapPort.toString(),
        imapSecurity = provider.defaultImapSecurity,
        smtpHost = provider.defaultSmtpHost,
        smtpPort = provider.defaultSmtpPort.toString(),
        smtpSecurity = provider.defaultSmtpSecurity,
        showManualServerFields = !provider.supportsOAuth,
    )

    private fun isValidEmail(email: String): Boolean {
        val at = email.indexOf('@')
        return at > 0 && at < email.lastIndex && email.indexOf('.', at) > at + 1 && !email.contains(' ')
    }

    private fun friendlyError(error: Throwable, fallback: String): String = when (error) {
        is MailCoreException.Auth -> "Authentication failed. Check your email and password or app password."
        is MailCoreException.AccountExists -> "This account is already added."
        is MailCoreException.Network -> "Network error: ${error.detail}"
        is MailCoreException.Server -> "Mail server error: ${error.detail}"
        is MailCoreException.InvalidInput -> error.detail
        is MailCoreException.Cancelled -> "Sign-in was cancelled."
        else -> error.message?.takeIf { it.isNotBlank() } ?: fallback
    }

    companion object {
        fun factory(
            mailRepository: MailRepository,
            initialProvider: EmailProvider = EmailProvider.GOOGLE,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AddAccountViewModel(mailRepository, initialProvider) as T
            }
        }
    }
}
