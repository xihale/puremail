package top.xihale.puremail.feature.settings

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.push.PushRelayClient
import top.xihale.puremail.push.PushRelayResult
import top.xihale.puremail.push.PushTransportMode
import top.xihale.puremail.push.RelayHealthInfo
import top.xihale.puremail.push.UnifiedPushConnector
import top.xihale.puremail.push.UnifiedPushReceiver
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.rememberOnResumeState
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.components.thingsOnTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowTextColor
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.ui.icons.WarningAmber

private const val UNIFIED_PUSH_DISTRIBUTORS_URL = "https://unifiedpush.org/users/distributors/"

internal sealed interface PushRelayActionResult {
    val message: String

    data class Success(
        override val message: String,
    ) : PushRelayActionResult

    data class PartialWarning(
        override val message: String,
        val warningDetail: String,
        val showInstallGuide: Boolean = false,
    ) : PushRelayActionResult

    data class Error(
        override val message: String,
    ) : PushRelayActionResult
}

internal sealed interface UnifiedPushRegistrationIssue {
    data object NoDistributorInstalled : UnifiedPushRegistrationIssue

    data object DistributorRegistrationFailed : UnifiedPushRegistrationIssue

    data class DeviceRegistrationFailed(
        val failure: PushRelayResult.Failure,
    ) : UnifiedPushRegistrationIssue
}

internal enum class PushRelayBackAction {
    IgnoreBusy,
    ConfirmDiscard,
    NavigateBack,
}

internal fun resolveBackAction(
    isBusy: Boolean,
    hasUnsavedChanges: Boolean,
): PushRelayBackAction =
    when {
        isBusy -> PushRelayBackAction.IgnoreBusy
        hasUnsavedChanges -> PushRelayBackAction.ConfirmDiscard
        else -> PushRelayBackAction.NavigateBack
    }

internal fun resolveSaveAndSyncResult(
    syncResult: PushRelayActionResult,
    unifiedPushIssue: UnifiedPushRegistrationIssue?,
    formatIssue: (UnifiedPushRegistrationIssue) -> String,
): PushRelayActionResult =
    when (syncResult) {
        is PushRelayActionResult.Error -> {
            syncResult
        }

        is PushRelayActionResult.Success, is PushRelayActionResult.PartialWarning -> {
            if (unifiedPushIssue != null) {
                PushRelayActionResult.PartialWarning(
                    message = syncResult.message,
                    warningDetail = formatIssue(unifiedPushIssue),
                    showInstallGuide = unifiedPushIssue is UnifiedPushRegistrationIssue.NoDistributorInstalled,
                )
            } else {
                syncResult
            }
        }
    }

/**
 * Settings screen for configuring a user's self-hosted PureMail Push Relay (`puremail-pushd`).
 * PureMail does not operate or bundle any hosted push service.
 *
 * By default, when enabling push relay for the first time, all password-based IMAP accounts are
 * pre-selected to sync to the relay. Unchecking an account and tapping "Save & Sync" replaces the
 * cloud account list (removing unchecked accounts); unchecking all accounts clears cloud data.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PushRelaySettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    secretStore: SecretStore,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val settingsLoaded by settingsRepository.isLoaded.collectAsStateWithLifecycle()
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val relayClient = remember { PushRelayClient() }

    val distributors by rememberOnResumeState(context) {
        UnifiedPushConnector.discoverDistributors(context)
    }
    val passwordAccountIds =
        remember(accounts) {
            accounts.filter { it.authentication == Authentication.PASSWORD }.map { it.id }.toSet()
        }

    var enabled by rememberSaveable { mutableStateOf(settings.pushRelayEnabled) }
    var serverUrl by rememberSaveable { mutableStateOf(settings.pushRelayUrl) }
    var bearerToken by remember { mutableStateOf("") }
    var savedBearerToken by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(settings.pushRelayMode) }
    var optedInAccountIds by remember { mutableStateOf(settings.pushRelayAccountIds) }
    var autoSyncNewAccounts by rememberSaveable { mutableStateOf(settings.pushRelayAutoSyncNewAccounts) }
    var accountsInitialized by remember { mutableStateOf(false) }
    var autoSyncInitialized by remember { mutableStateOf(false) }
    var tokenLoaded by remember { mutableStateOf(false) }

    var showEnableConsentDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var pendingCleanupFailure by remember { mutableStateOf<Pair<String, String>?>(null) }

    var isTesting by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    var actionResult by remember { mutableStateOf<PushRelayActionResult?>(null) }
    var healthInfo by remember { mutableStateOf<RelayHealthInfo?>(null) }

    LaunchedEffect(Unit) {
        if (!tokenLoaded) {
            val loaded = secretStore.getAsync(SecretStore.PUSH_RELAY_TOKEN_KEY).orEmpty().trim()
            bearerToken = loaded
            savedBearerToken = loaded
            tokenLoaded = true
        }
    }

    LaunchedEffect(settingsLoaded, settings.pushRelayEnabled, settings.pushRelayAccountIds, passwordAccountIds) {
        if (settingsLoaded && !accountsInitialized) {
            val isFirstSetup = !settings.pushRelayEnabled && settings.pushRelayAccountIds.isEmpty()
            if (isFirstSetup) {
                if (passwordAccountIds.isNotEmpty()) {
                    optedInAccountIds = passwordAccountIds
                    accountsInitialized = true
                }
            } else {
                optedInAccountIds = settings.pushRelayAccountIds
                accountsInitialized = true
            }
        }
    }

    LaunchedEffect(settingsLoaded, settings.pushRelayAutoSyncNewAccounts) {
        if (settingsLoaded && !autoSyncInitialized) {
            autoSyncNewAccounts = settings.pushRelayAutoSyncNewAccounts
            autoSyncInitialized = true
        }
    }

    fun formatFailure(result: PushRelayResult.Failure): String =
        when (result.reason) {
            PushRelayResult.FailureReason.INVALID_URL -> {
                resources.getString(R.string.settings_push_relay_status_invalid_url)
            }

            PushRelayResult.FailureReason.UNAUTHORIZED -> {
                resources.getString(R.string.settings_push_relay_status_unauthorized, result.statusCode)
            }

            PushRelayResult.FailureReason.HTTP_ERROR -> {
                resources.getString(R.string.settings_push_relay_status_http_error, result.statusCode)
            }

            PushRelayResult.FailureReason.NETWORK_ERROR -> {
                resources.getString(R.string.settings_push_relay_status_network_error, result.detail)
            }
        }

    fun formatUnifiedPushIssue(issue: UnifiedPushRegistrationIssue): String =
        when (issue) {
            UnifiedPushRegistrationIssue.NoDistributorInstalled -> {
                resources.getString(R.string.settings_push_relay_warning_no_distributor)
            }

            UnifiedPushRegistrationIssue.DistributorRegistrationFailed -> {
                resources.getString(R.string.settings_push_relay_warning_distributor_failed)
            }

            is UnifiedPushRegistrationIssue.DeviceRegistrationFailed -> {
                resources.getString(
                    R.string.settings_push_relay_warning_device_failed,
                    formatFailure(issue.failure),
                )
            }
        }

    suspend fun refreshHealth(
        url: String,
        tok: String,
    ) {
        val res = relayClient.testConnection(url, tok)
        if (res is PushRelayResult.Success) {
            healthInfo = PushRelayClient.parseHealthInfo(res.body)
        }
    }

    suspend fun syncAccountsToRelay(
        url: String,
        tok: String,
        selectedIds: Set<String>,
    ): PushRelayActionResult {
        val currentAccounts =
            accounts.ifEmpty {
                withContext(Dispatchers.IO) { mailRepository.gateway.listAccounts() }
            }
        val payloads =
            withContext(Dispatchers.IO) {
                PushRelayClient.buildAccountPayloads(currentAccounts, secretStore, selectedIds)
            }
        if (payloads.isEmpty()) {
            // Unchecked all accounts: explicitly clear cloud state and stop all IMAP watchers.
            val clearRes = relayClient.clearAccounts(url, tok)
            return when (clearRes) {
                is PushRelayResult.Success -> {
                    refreshHealth(url, tok)
                    PushRelayActionResult.Success(
                        resources.getString(R.string.settings_push_relay_sync_no_accounts),
                    )
                }

                is PushRelayResult.Failure -> {
                    PushRelayActionResult.Error(formatFailure(clearRes))
                }
            }
        }
        // Backend replaces the entire account list for this user, deleting any unchecked accounts.
        val res = relayClient.syncAccounts(url, tok, payloads)
        return when (res) {
            is PushRelayResult.Success -> {
                refreshHealth(url, tok)
                PushRelayActionResult.Success(
                    resources.getQuantityString(R.plurals.settings_push_relay_sync_success, payloads.size, payloads.size),
                )
            }

            is PushRelayResult.Failure -> {
                PushRelayActionResult.Error(formatFailure(res))
            }
        }
    }

    val validatedCurrentUrl = PushRelayClient.validateServerUrl(serverUrl)
    val isUrlInvalid = serverUrl.isNotBlank() && validatedCurrentUrl == null
    val normalizedCurrentUrl = validatedCurrentUrl ?: serverUrl.trim()
    val savedUrl = PushRelayClient.validateServerUrl(settings.pushRelayUrl) ?: settings.pushRelayUrl.trim()
    val isSavedUrlValid = savedUrl.isNotBlank() && PushRelayClient.validateServerUrl(savedUrl) != null
    val hasUnsavedChanges =
        enabled != settings.pushRelayEnabled ||
            normalizedCurrentUrl != savedUrl ||
            bearerToken.trim() != savedBearerToken ||
            mode != settings.pushRelayMode ||
            optedInAccountIds != settings.pushRelayAccountIds ||
            autoSyncNewAccounts != settings.pushRelayAutoSyncNewAccounts
    val isBusy = isTesting || isSyncing || isClearing
    val canTestCurrentInput = tokenLoaded && !isBusy && validatedCurrentUrl != null
    val canClearSavedServer = tokenLoaded && !isBusy && isSavedUrlValid
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val handleNavigateBack: () -> Unit = {
        when (resolveBackAction(isBusy = isBusy, hasUnsavedChanges = hasUnsavedChanges)) {
            PushRelayBackAction.IgnoreBusy -> Unit
            PushRelayBackAction.ConfirmDiscard -> showDiscardDialog = true
            PushRelayBackAction.NavigateBack -> onNavigateBack()
        }
    }

    BackHandler(enabled = isBusy) {
        // Prevent dismissing active network operations while save/sync/clear is running.
    }
    BackHandler(enabled = hasUnsavedChanges && !isBusy) {
        showDiscardDialog = true
    }

    suspend fun commitSaveLocallyAndSync() {
        val prevEndpoint = settings.unifiedPushEndpoint
        val trimmedToken = bearerToken.trim()
        settingsRepository.updatePushRelayConfig(
            enabled = enabled,
            url = normalizedCurrentUrl,
            mode = mode,
            accountIds = optedInAccountIds,
            autoSyncNewAccounts = autoSyncNewAccounts,
        )
        if (trimmedToken.isBlank()) {
            secretStore.deleteAsync(SecretStore.PUSH_RELAY_TOKEN_KEY)
        } else {
            secretStore.putAsync(SecretStore.PUSH_RELAY_TOKEN_KEY, trimmedToken)
        }
        savedBearerToken = trimmedToken

        if (!enabled) {
            if (prevEndpoint.isNotBlank()) {
                val instanceToken =
                    withContext(Dispatchers.IO) {
                        secretStore.getUnifiedPushInstanceToken()
                    }
                if (!instanceToken.isNullOrBlank()) {
                    UnifiedPushReceiver.unregisterDistributor(
                        context = context,
                        instanceToken = instanceToken,
                        distributorPackage = settings.unifiedPushDistributorPackage.ifBlank { null },
                    )
                }
                settingsRepository.setUnifiedPushEndpoint("")
            }
            healthInfo = null
            actionResult = PushRelayActionResult.Success(resources.getString(R.string.settings_push_relay_saved))
            return
        }

        if (validatedCurrentUrl != null) {
            isSyncing = true
            var unifiedPushIssue: UnifiedPushRegistrationIssue? = null
            if (mode == PushTransportMode.UNIFIED_PUSH) {
                if (distributors.isNotEmpty()) {
                    // Always re-confirm the live endpoint with the distributor so a stale saved
                    // prevEndpoint cannot overwrite the relay with the wrong topic/domain.
                    val instanceToken =
                        withContext(Dispatchers.IO) {
                            secretStore.getOrCreateUnifiedPushInstanceToken()
                        }
                    val pkg = UnifiedPushReceiver.registerDistributor(context, instanceToken)
                    if (!pkg.isNullOrBlank()) {
                        settingsRepository.setUnifiedPushDistributorPackage(pkg)
                    } else {
                        Log.w("PushRelaySettings", "Failed to send REGISTER to UnifiedPush distributor")
                        unifiedPushIssue = UnifiedPushRegistrationIssue.DistributorRegistrationFailed
                    }
                } else if (prevEndpoint.isNotBlank()) {
                    val wakeupKey =
                        withContext(Dispatchers.IO) {
                            secretStore.getOrCreateUnifiedPushWakeupKey()
                        }
                    val result =
                        relayClient.registerDevice(
                            serverUrl = validatedCurrentUrl,
                            token = trimmedToken,
                            endpoint = prevEndpoint,
                            mode = mode,
                            wakeupKey = wakeupKey,
                        )
                    if (result is PushRelayResult.Failure) {
                        Log.w(
                            "PushRelaySettings",
                            "Failed to register saved UnifiedPush endpoint with relay " +
                                "(reason=${result.reason}, status=${result.statusCode}, detail=${result.detail})",
                        )
                        unifiedPushIssue = UnifiedPushRegistrationIssue.DeviceRegistrationFailed(result)
                    }
                } else {
                    unifiedPushIssue = UnifiedPushRegistrationIssue.NoDistributorInstalled
                }
            }
            val syncOutcome =
                syncAccountsToRelay(
                    url = validatedCurrentUrl,
                    tok = trimmedToken,
                    selectedIds = optedInAccountIds,
                )
            isSyncing = false
            actionResult =
                resolveSaveAndSyncResult(
                    syncResult = syncOutcome,
                    unifiedPushIssue = unifiedPushIssue,
                    formatIssue = ::formatUnifiedPushIssue,
                )
        } else {
            actionResult = PushRelayActionResult.Success(resources.getString(R.string.settings_push_relay_saved))
        }
    }

    suspend fun attemptCleanupAndSave() {
        val isDisabling = settings.pushRelayEnabled && !enabled
        val isChangingUrl = savedUrl.isNotBlank() && savedUrl != normalizedCurrentUrl
        val needsOldServerCleanup = isSavedUrlValid && (isDisabling || isChangingUrl)

        if (needsOldServerCleanup) {
            isClearing = true
            val cleanup =
                relayClient.cleanupOldServer(
                    oldServerUrl = savedUrl,
                    oldToken = savedBearerToken,
                    unifiedPushEndpoint = settings.unifiedPushEndpoint,
                )
            isClearing = false
            if (!cleanup.isSuccess) {
                val errDetail =
                    cleanup.failure?.let { formatFailure(it) }
                        ?: resources.getString(R.string.settings_push_relay_status_network_error, "cleanup failed")
                pendingCleanupFailure = savedUrl to errDetail
                return
            }
        }
        commitSaveLocallyAndSync()
    }

    if (showEnableConsentDialog) {
        StationeryDialog(
            onDismissRequest = { showEnableConsentDialog = false },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.settings_push_relay_consent_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = { Text(stringResource(R.string.settings_push_relay_consent_body)) },
            confirmButton = {
                Button(
                    shape = CircleShape,
                    onClick = {
                        enabled = true
                        if (!settings.pushRelayEnabled && optedInAccountIds.isEmpty() && passwordAccountIds.isNotEmpty()) {
                            optedInAccountIds = passwordAccountIds
                        }
                        showEnableConsentDialog = false
                    },
                ) {
                    Text(stringResource(R.string.settings_push_relay_consent_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    shape = CircleShape,
                    onClick = { showEnableConsentDialog = false },
                ) {
                    Text(stringResource(R.string.settings_push_relay_consent_cancel))
                }
            },
        )
    }

    pendingCleanupFailure?.let { (failedOldUrl, errorDetail) ->
        StationeryDialog(
            onDismissRequest = { pendingCleanupFailure = null },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.settings_push_relay_cleanup_failed_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.settings_push_relay_cleanup_failed_body,
                        failedOldUrl,
                        errorDetail,
                    ),
                )
            },
            confirmButton = {
                Button(
                    shape = CircleShape,
                    onClick = {
                        pendingCleanupFailure = null
                        scope.launch { attemptCleanupAndSave() }
                    },
                ) {
                    Text(stringResource(R.string.settings_push_relay_cleanup_retry))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs)) {
                    TextButton(
                        shape = CircleShape,
                        onClick = { pendingCleanupFailure = null },
                    ) {
                        Text(stringResource(R.string.settings_push_relay_consent_cancel))
                    }
                    TextButton(
                        shape = CircleShape,
                        onClick = {
                            pendingCleanupFailure = null
                            scope.launch { commitSaveLocallyAndSync() }
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.settings_push_relay_cleanup_force),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
        )
    }

    if (showClearConfirmDialog) {
        StationeryDialog(
            onDismissRequest = { if (!isBusy) showClearConfirmDialog = false },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            properties =
                DialogProperties(
                    dismissOnBackPress = !isBusy,
                    dismissOnClickOutside = !isBusy,
                ),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.settings_push_relay_clear_confirm_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(stringResource(R.string.settings_push_relay_clear_confirm_body))
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    onClick = {
                        showClearConfirmDialog = false
                        isClearing = true
                        scope.launch {
                            val res = relayClient.clearAccounts(savedUrl, savedBearerToken)
                            isClearing = false
                            when (res) {
                                is PushRelayResult.Success -> {
                                    optedInAccountIds = emptySet()
                                    settingsRepository.setPushRelayAccountIds(emptySet())
                                    refreshHealth(savedUrl, savedBearerToken)
                                    val msg = resources.getString(R.string.settings_push_relay_clear_success)
                                    actionResult = PushRelayActionResult.Success(msg)
                                }

                                is PushRelayResult.Failure -> {
                                    val msg = formatFailure(res)
                                    actionResult = PushRelayActionResult.Error(msg)
                                }
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_push_relay_clear_confirm_action))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    shape = CircleShape,
                    onClick = { showClearConfirmDialog = false },
                ) {
                    Text(stringResource(R.string.settings_push_relay_consent_cancel))
                }
            },
        )
    }

    if (showDiscardDialog) {
        StationeryDialog(
            onDismissRequest = { if (!isBusy) showDiscardDialog = false },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            properties =
                DialogProperties(
                    dismissOnBackPress = !isBusy,
                    dismissOnClickOutside = !isBusy,
                ),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = thingsTodayYellowTextColor(),
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.settings_push_relay_discard_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(stringResource(R.string.settings_push_relay_discard_body))
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    onClick = {
                        showDiscardDialog = false
                        onNavigateBack()
                    },
                ) {
                    Text(stringResource(R.string.settings_push_relay_discard_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    shape = CircleShape,
                    onClick = { showDiscardDialog = false },
                ) {
                    Text(stringResource(R.string.settings_push_relay_discard_keep))
                }
            },
        )
    }

    actionResult?.let { result ->
        StationeryDialog(
            onDismissRequest = { if (!isBusy) actionResult = null },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            properties =
                DialogProperties(
                    dismissOnBackPress = !isBusy,
                    dismissOnClickOutside = !isBusy,
                ),
            icon = {
                when (result) {
                    is PushRelayActionResult.Success -> {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    is PushRelayActionResult.PartialWarning -> {
                        Box(
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .background(
                                        color = thingsTodayYellowContainerColor(),
                                        shape = CircleShape,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = thingsOnTodayYellowContainerColor(),
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }

                    is PushRelayActionResult.Error -> {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            title = {
                Text(
                    text =
                        stringResource(
                            when (result) {
                                is PushRelayActionResult.Success -> R.string.settings_push_relay_result_ok_title
                                is PushRelayActionResult.PartialWarning -> R.string.settings_push_relay_result_warning_title
                                is PushRelayActionResult.Error -> R.string.settings_push_relay_result_error_title
                            },
                        ),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                    Text(text = result.message)
                    if (result is PushRelayActionResult.PartialWarning) {
                        Text(
                            text = result.warningDetail,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val showHealth =
                        result is PushRelayActionResult.Success || result is PushRelayActionResult.PartialWarning
                    healthInfo?.takeIf { showHealth && it.user.isNotBlank() }?.let { info ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.settings_push_relay_health_summary,
                                        info.user,
                                        info.registeredDevices,
                                        info.activeWatchers,
                                    ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            },
            dismissButton =
                if (result is PushRelayActionResult.PartialWarning && result.showInstallGuide) {
                    {
                        TextButton(
                            enabled = !isBusy,
                            shape = CircleShape,
                            onClick = {
                                runCatching { uriHandler.openUri(UNIFIED_PUSH_DISTRIBUTORS_URL) }
                                actionResult = null
                            },
                        ) {
                            Text(stringResource(R.string.settings_push_relay_install_guide))
                        }
                    }
                } else {
                    null
                },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    shape = CircleShape,
                    onClick = { actionResult = null },
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_push_relay_title),
                onNavigateBack = handleNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
        ) {
            NotificationPermissionBanner()

            // Single concise security & self-hosted notice card
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.settings_push_relay_risk_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = stringResource(R.string.settings_push_relay_risk_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            // 1. Relay server connection
            SectionHeader(stringResource(R.string.settings_push_relay_section_connection))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_push_relay_enable_title),
                            subtitle = stringResource(R.string.settings_push_relay_enable_subtitle),
                            icon = Icons.Rounded.CloudSync,
                            trailing = {
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { target ->
                                        if (target && !enabled) {
                                            showEnableConsentDialog = true
                                        } else {
                                            enabled = false
                                        }
                                    },
                                )
                            },
                        )
                    }

                    else -> {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(OpenMailboxSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            OutlinedTextField(
                                value = serverUrl,
                                onValueChange = {
                                    serverUrl = it
                                    actionResult = null
                                },
                                label = { Text(stringResource(R.string.settings_push_relay_url_label)) },
                                placeholder = { Text(stringResource(R.string.settings_push_relay_url_placeholder)) },
                                singleLine = true,
                                shape = StationeryInputShape,
                                colors = stationeryTextFieldColors(),
                                isError = isUrlInvalid,
                                supportingText =
                                    if (isUrlInvalid) {
                                        { Text(stringResource(R.string.settings_push_relay_url_invalid)) }
                                    } else {
                                        null
                                    },
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Next,
                                    ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            StationeryTextField(
                                value = bearerToken,
                                onValueChange = {
                                    bearerToken = it
                                    actionResult = null
                                },
                                label = { Text(stringResource(R.string.settings_push_relay_token_label)) },
                                placeholder = { Text(stringResource(R.string.settings_push_relay_token_placeholder)) },
                                singleLine = true,
                                shape = StationeryInputShape,
                                colors = stationeryTextFieldColors(),
                                obfuscationMode =
                                    if (showToken) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.Hidden
                                    },
                                trailingIcon = {
                                    IconButton(onClick = { showToken = !showToken }) {
                                        Icon(
                                            imageVector =
                                                if (showToken) {
                                                    Icons.Rounded.VisibilityOff
                                                } else {
                                                    Icons.Rounded.Visibility
                                                },
                                            contentDescription =
                                                stringResource(
                                                    if (showToken) {
                                                        R.string.settings_push_relay_token_hide
                                                    } else {
                                                        R.string.settings_push_relay_token_show
                                                    },
                                                ),
                                        )
                                    }
                                },
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // Connection test button works directly with the current input URL & token
                            FilledTonalButton(
                                enabled = canTestCurrentInput,
                                shape = CircleShape,
                                onClick = {
                                    val targetUrl = validatedCurrentUrl ?: return@FilledTonalButton
                                    val targetToken = bearerToken.trim()
                                    isTesting = true
                                    actionResult = null
                                    scope.launch {
                                        val result = relayClient.testConnection(targetUrl, targetToken)
                                        isTesting = false
                                        when (result) {
                                            is PushRelayResult.Success -> {
                                                healthInfo = PushRelayClient.parseHealthInfo(result.body)
                                                actionResult =
                                                    PushRelayActionResult.Success(
                                                        resources.getString(
                                                            R.string.settings_push_relay_status_ok,
                                                            result.statusCode,
                                                        ),
                                                    )
                                            }

                                            is PushRelayResult.Failure -> {
                                                healthInfo = null
                                                actionResult = PushRelayActionResult.Error(formatFailure(result))
                                            }
                                        }
                                    }
                                },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(44.dp),
                            ) {
                                if (isTesting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                                    Text(stringResource(R.string.settings_push_relay_testing))
                                } else {
                                    Text(stringResource(R.string.settings_push_relay_test_button))
                                }
                            }
                        }
                    }
                }
            }

            // 2. Transport mode (with inline UnifiedPush distributor status)
            SectionHeader(stringResource(R.string.settings_push_relay_section_transport))
            SectionCard(
                itemCount = if (mode == PushTransportMode.UNIFIED_PUSH) 3 else 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0, 1 -> {
                        val optionMode =
                            if (index == 0) {
                                PushTransportMode.UNIFIED_PUSH
                            } else {
                                PushTransportMode.WEBHOOK_POLL
                            }
                        val label =
                            stringResource(
                                if (optionMode == PushTransportMode.UNIFIED_PUSH) {
                                    R.string.settings_push_relay_mode_unified_push
                                } else {
                                    R.string.settings_push_relay_mode_webhook
                                },
                            )
                        val desc =
                            stringResource(
                                if (optionMode == PushTransportMode.UNIFIED_PUSH) {
                                    R.string.settings_push_relay_mode_unified_push_desc
                                } else {
                                    R.string.settings_push_relay_mode_webhook_desc
                                },
                            )
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { mode = optionMode }
                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = mode == optionMode,
                                onClick = { mode = optionMode },
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    else -> {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                Text(
                                    text = stringResource(R.string.settings_push_relay_distributor_label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text =
                                        if (distributors.isNotEmpty()) {
                                            stringResource(
                                                R.string.settings_push_relay_distributor_found,
                                                distributors.joinToString(", ") { "${it.label} (${it.packageName})" },
                                            )
                                        } else {
                                            stringResource(R.string.settings_push_relay_distributor_missing)
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                Text(
                                    text = stringResource(R.string.settings_push_relay_endpoint_label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text =
                                        settings.unifiedPushEndpoint.ifBlank {
                                            stringResource(R.string.settings_push_relay_endpoint_empty)
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Cloud-synced IMAP accounts (default all checked; uncheck + Save & Sync deletes from cloud)
            SectionHeader(stringResource(R.string.settings_push_relay_section_accounts))
            SectionCard(
                itemCount = 1 + maxOf(accounts.size, 1),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                if (index == 0) {
                    SectionItem(
                        title = stringResource(R.string.settings_push_relay_auto_sync_new_title),
                        subtitle = stringResource(R.string.settings_push_relay_auto_sync_new_subtitle),
                        onClick = { autoSyncNewAccounts = !autoSyncNewAccounts },
                        trailing = {
                            Switch(
                                checked = autoSyncNewAccounts,
                                onCheckedChange = { autoSyncNewAccounts = it },
                            )
                        },
                    )
                } else if (accounts.isEmpty()) {
                    SectionItem(
                        title = stringResource(R.string.settings_push_relay_accounts_empty),
                    )
                } else {
                    val account = accounts[index - 1]
                    val isPasswordAuth = account.authentication == Authentication.PASSWORD
                    val isChecked = isPasswordAuth && account.id in optedInAccountIds
                    val subtitle =
                        if (!isPasswordAuth) {
                            "${account.email} · ${stringResource(R.string.settings_push_relay_account_oauth_unsupported)}"
                        } else {
                            account.email
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isPasswordAuth) {
                                    optedInAccountIds =
                                        if (isChecked) {
                                            optedInAccountIds - account.id
                                        } else {
                                            optedInAccountIds + account.id
                                        }
                                }.padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = isChecked,
                            enabled = isPasswordAuth,
                            onCheckedChange = { checked ->
                                optedInAccountIds =
                                    if (checked) {
                                        optedInAccountIds + account.id
                                    } else {
                                        optedInAccountIds - account.id
                                    }
                            },
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = account.displayName.ifBlank { account.email },
                                style = MaterialTheme.typography.bodyLarge,
                                color =
                                    if (isPasswordAuth) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (hasUnsavedChanges) {
                Text(
                    text = stringResource(R.string.settings_push_relay_unsaved_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier.padding(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            top = OpenMailboxSpacing.md,
                        ),
                )
            }

            // 4. Clean, unambiguous action hierarchy
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                Button(
                    enabled = tokenLoaded && !isBusy && !isUrlInvalid && (!enabled || validatedCurrentUrl != null),
                    shape = CircleShape,
                    onClick = {
                        scope.launch {
                            attemptCleanupAndSave()
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                ) {
                    if (isSyncing || isClearing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Text(
                            stringResource(
                                if (isClearing) {
                                    R.string.settings_push_relay_clearing
                                } else {
                                    R.string.settings_push_relay_syncing
                                },
                            ),
                        )
                    } else {
                        if (enabled) {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        }
                        Text(
                            stringResource(
                                if (enabled) {
                                    R.string.settings_push_relay_save_and_sync_button
                                } else {
                                    R.string.settings_push_relay_save_button
                                },
                            ),
                        )
                    }
                }

                if (isSavedUrlValid) {
                    FilledTonalButton(
                        enabled = canClearSavedServer,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        onClick = { showClearConfirmDialog = true },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                    ) {
                        if (isClearing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Text(stringResource(R.string.settings_push_relay_clearing))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Text(stringResource(R.string.settings_push_relay_clear_button))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
        }
    }
}
