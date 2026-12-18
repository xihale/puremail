package top.xihale.puremail.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.stationeryTextFieldColors

/**
 * Settings screen for configuring a user's self-hosted PureMail Push Relay (`puremail-pushd`).
 * PureMail does not operate or bundle any hosted push service.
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
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val settingsLoaded by settingsRepository.isLoaded.collectAsStateWithLifecycle()
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val relayClient = remember { PushRelayClient() }

    val distributors = remember { UnifiedPushConnector.discoverDistributors(context) }

    var enabled by rememberSaveable { mutableStateOf(settings.pushRelayEnabled) }
    var serverUrl by rememberSaveable { mutableStateOf(settings.pushRelayUrl) }
    var bearerToken by remember { mutableStateOf("") }
    var savedBearerToken by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(settings.pushRelayMode) }
    var optedInAccountIds by remember { mutableStateOf(settings.pushRelayAccountIds) }
    var accountsInitialized by remember { mutableStateOf(false) }
    var tokenLoaded by remember { mutableStateOf(false) }

    var showEnableConsentDialog by remember { mutableStateOf(false) }
    var pendingCleanupFailure by remember { mutableStateOf<Pair<String, String>?>(null) }

    var isTesting by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var healthInfo by remember { mutableStateOf<RelayHealthInfo?>(null) }

    LaunchedEffect(Unit) {
        if (!tokenLoaded) {
            val loaded = secretStore.getAsync(SecretStore.PUSH_RELAY_TOKEN_KEY).orEmpty().trim()
            bearerToken = loaded
            savedBearerToken = loaded
            tokenLoaded = true
        }
    }

    LaunchedEffect(settingsLoaded, settings.pushRelayAccountIds) {
        if (settingsLoaded && !accountsInitialized) {
            optedInAccountIds = settings.pushRelayAccountIds
            accountsInitialized = true
        }
    }

    fun formatFailure(result: PushRelayResult.Failure): String = when (result.reason) {
        PushRelayResult.FailureReason.INVALID_URL ->
            resources.getString(R.string.settings_push_relay_status_invalid_url)
        PushRelayResult.FailureReason.UNAUTHORIZED ->
            resources.getString(R.string.settings_push_relay_status_unauthorized, result.statusCode)
        PushRelayResult.FailureReason.HTTP_ERROR ->
            resources.getString(R.string.settings_push_relay_status_http_error, result.statusCode)
        PushRelayResult.FailureReason.NETWORK_ERROR ->
            resources.getString(R.string.settings_push_relay_status_network_error, result.detail)
    }

    suspend fun refreshHealth(url: String, tok: String) {
        val res = relayClient.testConnection(url, tok)
        if (res is PushRelayResult.Success) {
            healthInfo = PushRelayClient.parseHealthInfo(res.body)
        }
    }

    suspend fun syncAccountsToRelay(
        url: String,
        tok: String,
        selectedIds: Set<String>,
        previouslySyncedIds: Set<String> = emptySet(),
    ): Pair<Boolean, String> {
        val currentAccounts = accounts.ifEmpty {
            withContext(Dispatchers.IO) { mailRepository.gateway.listAccounts() }
        }
        val payloads = withContext(Dispatchers.IO) {
            PushRelayClient.buildAccountPayloads(currentAccounts, secretStore, selectedIds)
        }
        if (payloads.isEmpty()) {
            if (previouslySyncedIds.isNotEmpty()) {
                val clearRes = relayClient.clearAccounts(url, tok)
                return when (clearRes) {
                    is PushRelayResult.Success -> {
                        refreshHealth(url, tok)
                        true to resources.getString(R.string.settings_push_relay_sync_no_accounts)
                    }
                    is PushRelayResult.Failure -> false to formatFailure(clearRes)
                }
            }
            return true to resources.getString(R.string.settings_push_relay_sync_no_accounts)
        }
        val res = relayClient.syncAccounts(url, tok, payloads)
        return when (res) {
            is PushRelayResult.Success -> {
                refreshHealth(url, tok)
                true to resources.getString(R.string.settings_push_relay_sync_success, payloads.size)
            }
            is PushRelayResult.Failure -> false to formatFailure(res)
        }
    }

    val isUrlInvalid = serverUrl.isNotBlank() && PushRelayClient.validateServerUrl(serverUrl) == null
    val normalizedCurrentUrl = PushRelayClient.validateServerUrl(serverUrl) ?: serverUrl.trim()
    val savedUrl = PushRelayClient.validateServerUrl(settings.pushRelayUrl) ?: settings.pushRelayUrl.trim()
    val isSavedUrlValid = savedUrl.isNotBlank() && PushRelayClient.validateServerUrl(savedUrl) != null
    val hasUnsavedConnectionChanges =
        normalizedCurrentUrl != savedUrl || bearerToken.trim() != savedBearerToken
    val isBusy = isTesting || isSyncing || isClearing
    val canCallSavedServer = tokenLoaded && !isBusy && isSavedUrlValid && !hasUnsavedConnectionChanges
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    suspend fun commitSaveLocallyAndSync() {
        val prevOptedIn = settings.pushRelayAccountIds
        val prevEndpoint = settings.unifiedPushEndpoint
        val trimmedToken = bearerToken.trim()
        settingsRepository.updatePushRelayConfig(
            enabled = enabled,
            url = normalizedCurrentUrl,
            mode = mode,
            accountIds = optedInAccountIds,
        )
        if (trimmedToken.isBlank()) {
            secretStore.deleteAsync(SecretStore.PUSH_RELAY_TOKEN_KEY)
        } else {
            secretStore.putAsync(SecretStore.PUSH_RELAY_TOKEN_KEY, trimmedToken)
        }
        savedBearerToken = trimmedToken

        if (!enabled) {
            if (prevEndpoint.isNotBlank()) {
                val instanceToken = withContext(Dispatchers.IO) {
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
            snackbarHostState.showSnackbar(
                resources.getString(R.string.settings_push_relay_saved),
            )
            return
        }

        if (PushRelayClient.validateServerUrl(normalizedCurrentUrl) != null) {
            isSyncing = true
            if (mode == PushTransportMode.UNIFIED_PUSH) {
                if (prevEndpoint.isNotBlank()) {
                    relayClient.registerDevice(
                        serverUrl = normalizedCurrentUrl,
                        token = trimmedToken,
                        endpoint = prevEndpoint,
                        mode = mode,
                    )
                } else if (distributors.isNotEmpty()) {
                    val instanceToken = withContext(Dispatchers.IO) {
                        secretStore.getOrCreateUnifiedPushInstanceToken()
                    }
                    val pkg = UnifiedPushReceiver.registerDistributor(context, instanceToken)
                    if (!pkg.isNullOrBlank()) {
                        settingsRepository.setUnifiedPushDistributorPackage(pkg)
                    }
                }
            }
            val syncOutcome = syncAccountsToRelay(
                url = normalizedCurrentUrl,
                tok = trimmedToken,
                selectedIds = optedInAccountIds,
                previouslySyncedIds = prevOptedIn,
            )
            isSyncing = false
            testStatus = syncOutcome
            snackbarHostState.showSnackbar(syncOutcome.second)
        } else {
            snackbarHostState.showSnackbar(
                resources.getString(R.string.settings_push_relay_saved),
            )
        }
    }

    suspend fun attemptCleanupAndSave() {
        val isDisabling = settings.pushRelayEnabled && !enabled
        val isChangingUrl = savedUrl.isNotBlank() && savedUrl != normalizedCurrentUrl
        val needsOldServerCleanup =
            isSavedUrlValid && (isDisabling || isChangingUrl)

        if (needsOldServerCleanup) {
            isClearing = true
            val cleanup = relayClient.cleanupOldServer(
                oldServerUrl = savedUrl,
                oldToken = savedBearerToken,
                unifiedPushEndpoint = settings.unifiedPushEndpoint,
            )
            isClearing = false
            if (!cleanup.isSuccess) {
                val errDetail = cleanup.failure?.let { formatFailure(it) }
                    ?: resources.getString(R.string.settings_push_relay_status_network_error, "cleanup failed")
                pendingCleanupFailure = savedUrl to errDetail
                return
            }
        }
        commitSaveLocallyAndSync()
    }

    if (showEnableConsentDialog) {
        AlertDialog(
            onDismissRequest = { showEnableConsentDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = { Text(stringResource(R.string.settings_push_relay_consent_title)) },
            text = { Text(stringResource(R.string.settings_push_relay_consent_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        enabled = true
                        showEnableConsentDialog = false
                    },
                ) {
                    Text(stringResource(R.string.settings_push_relay_consent_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showEnableConsentDialog = false }) {
                    Text(stringResource(R.string.settings_push_relay_consent_cancel))
                }
            },
        )
    }

    pendingCleanupFailure?.let { (failedOldUrl, errorDetail) ->
        AlertDialog(
            onDismissRequest = { pendingCleanupFailure = null },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = { Text(stringResource(R.string.settings_push_relay_cleanup_failed_title)) },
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
                    TextButton(onClick = { pendingCleanupFailure = null }) {
                        Text(stringResource(R.string.settings_push_relay_consent_cancel))
                    }
                    TextButton(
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

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_push_relay_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            NotificationPermissionBanner()

            // Self-hosted notice banner
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(
                        text = stringResource(R.string.settings_push_relay_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            // Prominent security risk warning banner
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
            ) {
                Row(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

            SectionHeader(stringResource(R.string.settings_push_relay_section_connection))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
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
                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(OpenMailboxSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = {
                                serverUrl = it
                                testStatus = null
                            },
                            label = { Text(stringResource(R.string.settings_push_relay_url_label)) },
                            placeholder = { Text(stringResource(R.string.settings_push_relay_url_placeholder)) },
                            singleLine = true,
                            shape = StationeryInputShape,
                            colors = stationeryTextFieldColors(),
                            isError = isUrlInvalid,
                            supportingText = if (isUrlInvalid) {
                                { Text(stringResource(R.string.settings_push_relay_url_invalid)) }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = bearerToken,
                            onValueChange = {
                                bearerToken = it
                                testStatus = null
                            },
                            label = { Text(stringResource(R.string.settings_push_relay_token_label)) },
                            placeholder = { Text(stringResource(R.string.settings_push_relay_token_placeholder)) },
                            singleLine = true,
                            shape = StationeryInputShape,
                            colors = stationeryTextFieldColors(),
                            visualTransformation = if (showToken) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { showToken = !showToken }) {
                                    Icon(
                                        imageVector = if (showToken) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = stringResource(
                                            if (showToken) {
                                                R.string.settings_push_relay_token_hide
                                            } else {
                                                R.string.settings_push_relay_token_show
                                            },
                                        ),
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        testStatus?.let { (ok, message) ->
                            Surface(
                                shape = StationeryInputShape,
                                color = if (ok) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                            contentDescription = null,
                                            tint = if (ok) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                        Text(
                                            text = message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (ok) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            },
                                        )
                                    }
                                    healthInfo?.takeIf { ok && it.user.isNotBlank() }?.let { info ->
                                        Text(
                                            text = stringResource(
                                                R.string.settings_push_relay_health_summary,
                                                info.user,
                                                info.registeredDevices,
                                                info.activeWatchers,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_push_relay_section_accounts))
            Text(
                text = stringResource(R.string.settings_push_relay_accounts_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = OpenMailboxSpacing.lg,
                    end = OpenMailboxSpacing.lg,
                    bottom = OpenMailboxSpacing.xs,
                ),
            )
            SectionCard(
                itemCount = maxOf(accounts.size, 1),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                if (accounts.isEmpty()) {
                    SectionItem(
                        title = stringResource(R.string.settings_push_relay_accounts_empty),
                    )
                } else {
                    val account = accounts[index]
                    val isPasswordAuth = account.authentication == Authentication.PASSWORD
                    val isOptedIn = isPasswordAuth && account.id in optedInAccountIds
                    val statusLabel = when {
                        !isPasswordAuth -> stringResource(R.string.settings_push_relay_account_oauth_unsupported)
                        isOptedIn -> stringResource(R.string.settings_push_relay_account_opt_in_enabled)
                        else -> stringResource(R.string.settings_push_relay_account_opt_in_disabled)
                    }
                    SectionItem(
                        title = account.displayName.ifBlank { account.email },
                        subtitle = "${account.email}\n$statusLabel",
                        trailing = {
                            Switch(
                                checked = isOptedIn,
                                enabled = isPasswordAuth,
                                onCheckedChange = { checked ->
                                    optedInAccountIds = if (checked) {
                                        optedInAccountIds + account.id
                                    } else {
                                        optedInAccountIds - account.id
                                    }
                                },
                            )
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_push_relay_section_transport))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val optionMode = if (index == 0) {
                    PushTransportMode.UNIFIED_PUSH
                } else {
                    PushTransportMode.WEBHOOK_POLL
                }
                val label = stringResource(
                    if (optionMode == PushTransportMode.UNIFIED_PUSH) {
                        R.string.settings_push_relay_mode_unified_push
                    } else {
                        R.string.settings_push_relay_mode_webhook
                    },
                )
                val desc = stringResource(
                    if (optionMode == PushTransportMode.UNIFIED_PUSH) {
                        R.string.settings_push_relay_mode_unified_push_desc
                    } else {
                        R.string.settings_push_relay_mode_webhook_desc
                    },
                )
                Row(
                    modifier = Modifier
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

            if (mode == PushTransportMode.UNIFIED_PUSH) {
                SectionHeader(stringResource(R.string.settings_push_relay_section_status))
                SectionCard(
                    itemCount = 2,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> SectionItem(
                            title = stringResource(R.string.settings_push_relay_distributor_label),
                            subtitle = if (distributors.isNotEmpty()) {
                                stringResource(
                                    R.string.settings_push_relay_distributor_found,
                                    distributors.joinToString(", ") { "${it.label} (${it.packageName})" },
                                )
                            } else {
                                stringResource(R.string.settings_push_relay_distributor_missing)
                            },
                            trailing = if (distributors.isNotEmpty()) {
                                {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val instanceToken = withContext(Dispatchers.IO) {
                                                    secretStore.getOrCreateUnifiedPushInstanceToken()
                                                }
                                                val pkg = UnifiedPushReceiver.registerDistributor(context, instanceToken)
                                                if (pkg != null) {
                                                    settingsRepository.setUnifiedPushDistributorPackage(pkg)
                                                    snackbarHostState.showSnackbar(
                                                        resources.getString(
                                                            R.string.settings_push_relay_register_sent,
                                                            pkg,
                                                        ),
                                                    )
                                                }
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.settings_push_relay_register_distributor))
                                    }
                                }
                            } else {
                                null
                            },
                        )
                        else -> SectionItem(
                            title = stringResource(R.string.settings_push_relay_endpoint_label),
                            subtitle = settings.unifiedPushEndpoint.ifBlank {
                                stringResource(R.string.settings_push_relay_endpoint_empty)
                            },
                        )
                    }
                }
            }

            if (hasUnsavedConnectionChanges && serverUrl.isNotBlank() && !isUrlInvalid) {
                Text(
                    text = stringResource(R.string.settings_push_relay_unsaved_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        start = OpenMailboxSpacing.lg,
                        end = OpenMailboxSpacing.lg,
                        top = OpenMailboxSpacing.sm,
                    ),
                )
            }

            // Primary actions: Test Connection + Save
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                FilledTonalButton(
                    enabled = canCallSavedServer,
                    shape = CircleShape,
                    onClick = {
                        isTesting = true
                        testStatus = null
                        scope.launch {
                            // Only tests GET /healthz against the saved, validated HTTPS URL (never sends IMAP credentials).
                            val result = relayClient.testConnection(savedUrl, savedBearerToken)
                            isTesting = false
                            when (result) {
                                is PushRelayResult.Success -> {
                                    healthInfo = PushRelayClient.parseHealthInfo(result.body)
                                    testStatus = true to resources.getString(
                                        R.string.settings_push_relay_status_ok,
                                        result.statusCode,
                                    )
                                }
                                is PushRelayResult.Failure -> {
                                    healthInfo = null
                                    testStatus = false to formatFailure(result)
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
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

                Button(
                    enabled = tokenLoaded && !isBusy && !isUrlInvalid,
                    shape = CircleShape,
                    onClick = {
                        scope.launch {
                            attemptCleanupAndSave()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                ) {
                    Text(stringResource(R.string.settings_push_relay_save_button))
                }
            }

            // Secondary actions: Sync Accounts Now + Clear Server Data
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                FilledTonalButton(
                    enabled = canCallSavedServer && settings.pushRelayEnabled && optedInAccountIds == settings.pushRelayAccountIds,
                    onClick = {
                        isSyncing = true
                        scope.launch {
                            val outcome = syncAccountsToRelay(
                                url = savedUrl,
                                tok = savedBearerToken,
                                selectedIds = settings.pushRelayAccountIds,
                                previouslySyncedIds = settings.pushRelayAccountIds,
                            )
                            isSyncing = false
                            testStatus = outcome
                            snackbarHostState.showSnackbar(outcome.second)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                        Text(stringResource(R.string.settings_push_relay_syncing))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                        Text(stringResource(R.string.settings_push_relay_sync_button))
                    }
                }

                OutlinedButton(
                    enabled = canCallSavedServer,
                    onClick = {
                        isClearing = true
                        scope.launch {
                            val res = relayClient.clearAccounts(savedUrl, savedBearerToken)
                            isClearing = false
                            when (res) {
                                is PushRelayResult.Success -> {
                                    refreshHealth(savedUrl, savedBearerToken)
                                    val msg = resources.getString(R.string.settings_push_relay_clear_success)
                                    testStatus = true to msg
                                    snackbarHostState.showSnackbar(msg)
                                }
                                is PushRelayResult.Failure -> {
                                    val msg = formatFailure(res)
                                    testStatus = false to msg
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    if (isClearing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                        Text(stringResource(R.string.settings_push_relay_clearing))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                        Text(stringResource(R.string.settings_push_relay_clear_button))
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
