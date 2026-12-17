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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.push.PushRelayClient
import top.xihale.puremail.push.PushRelayResult
import top.xihale.puremail.push.PushTransportMode
import top.xihale.puremail.push.RelayHealthInfo
import top.xihale.puremail.push.UnifiedPushConnector
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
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
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val relayClient = remember { PushRelayClient() }

    val distributors = remember { UnifiedPushConnector.discoverDistributors(context) }

    var enabled by rememberSaveable { mutableStateOf(settings.pushRelayEnabled) }
    var serverUrl by rememberSaveable { mutableStateOf(settings.pushRelayUrl) }
    var bearerToken by rememberSaveable { mutableStateOf("") }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(settings.pushRelayMode) }
    var tokenLoaded by remember { mutableStateOf(false) }

    var isTesting by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var healthInfo by remember { mutableStateOf<RelayHealthInfo?>(null) }

    LaunchedEffect(Unit) {
        if (!tokenLoaded) {
            bearerToken = secretStore.getAsync(SecretStore.PUSH_RELAY_TOKEN_KEY).orEmpty()
            tokenLoaded = true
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

    suspend fun syncAccountsToRelay(url: String, tok: String): Pair<Boolean, String> {
        val currentAccounts = accounts.ifEmpty {
            withContext(Dispatchers.IO) { mailRepository.gateway.listAccounts() }
        }
        val payloads = withContext(Dispatchers.IO) {
            PushRelayClient.buildAccountPayloads(currentAccounts, secretStore)
        }
        if (payloads.isEmpty()) {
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
    val isBusy = isTesting || isSyncing || isClearing
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        text = stringResource(R.string.settings_push_relay_title),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp,
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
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

            // Explicit credential-sync privacy note
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
            ) {
                Row(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PrivacyTip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(
                        text = stringResource(R.string.settings_push_relay_privacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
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
                                onCheckedChange = { enabled = it },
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
                                            val pkg = UnifiedPushConnector.register(context)
                                            if (pkg != null) {
                                                scope.launch {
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

            // Primary actions: Test Connection + Save
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                FilledTonalButton(
                    enabled = !isBusy && serverUrl.isNotBlank(),
                    shape = CircleShape,
                    onClick = {
                        isTesting = true
                        testStatus = null
                        scope.launch {
                            val result = relayClient.testConnection(serverUrl, bearerToken)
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
                    enabled = !isBusy && !isUrlInvalid,
                    shape = CircleShape,
                    onClick = {
                        scope.launch {
                            val normalizedUrl = PushRelayClient.validateServerUrl(serverUrl) ?: serverUrl.trim()
                            settingsRepository.updatePushRelayConfig(
                                enabled = enabled,
                                url = normalizedUrl,
                                mode = mode,
                            )
                            if (bearerToken.isBlank()) {
                                secretStore.deleteAsync(SecretStore.PUSH_RELAY_TOKEN_KEY)
                            } else {
                                secretStore.putAsync(SecretStore.PUSH_RELAY_TOKEN_KEY, bearerToken.trim())
                            }

                            if (enabled && PushRelayClient.validateServerUrl(normalizedUrl) != null) {
                                isSyncing = true
                                if (mode == PushTransportMode.UNIFIED_PUSH) {
                                    if (settings.unifiedPushEndpoint.isNotBlank()) {
                                        relayClient.registerDevice(
                                            serverUrl = normalizedUrl,
                                            token = bearerToken,
                                            endpoint = settings.unifiedPushEndpoint,
                                            mode = mode,
                                        )
                                    } else if (distributors.isNotEmpty()) {
                                        UnifiedPushConnector.register(context)
                                    }
                                }
                                val syncOutcome = syncAccountsToRelay(normalizedUrl, bearerToken)
                                isSyncing = false
                                testStatus = syncOutcome
                                snackbarHostState.showSnackbar(syncOutcome.second)
                            } else {
                                snackbarHostState.showSnackbar(
                                    resources.getString(R.string.settings_push_relay_saved),
                                )
                            }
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
                    enabled = !isBusy && serverUrl.isNotBlank() && !isUrlInvalid,
                    onClick = {
                        isSyncing = true
                        scope.launch {
                            val outcome = syncAccountsToRelay(serverUrl, bearerToken)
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
                    enabled = !isBusy && serverUrl.isNotBlank() && !isUrlInvalid,
                    onClick = {
                        isClearing = true
                        scope.launch {
                            val res = relayClient.clearAccounts(serverUrl, bearerToken)
                            isClearing = false
                            when (res) {
                                is PushRelayResult.Success -> {
                                    refreshHealth(serverUrl, bearerToken)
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
