package top.xihale.puremail.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.accounts.launchCustomTab
import top.xihale.puremail.feature.compose.ComposeRichText
import top.xihale.puremail.theme.ACCOUNT_COLOR_OPTIONS
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.theme.contrastingForegroundFor
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryDialogConfirmButton
import top.xihale.puremail.ui.components.StationeryDialogDismissButton
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.politeLiveRegion
import top.xihale.puremail.ui.icons.Badge
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Dns
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff

/**
 * Accounts list settings screen showing all connected accounts, default badge,
 * reconnect badges, and an "Add account" pill action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    onOpenAccountDetail: (accountId: String) -> Unit,
    onAddAccount: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val accountAvatars by viewModel.accountAvatars.collectAsStateWithLifecycle()

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_accounts_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            if (state.accounts.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Badge,
                    title = stringResource(R.string.account_empty_title),
                    subtitle = stringResource(R.string.account_empty_subtitle),
                    actionLabel = stringResource(R.string.account_add_button),
                    onAction = onAddAccount,
                )
            } else {
                SectionHeader(stringResource(R.string.account_section_connected))
                SectionCard(
                    itemCount = state.accounts.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val account = state.accounts[index]
                    val needsAuth = account.id in state.authRequiredAccountIds
                    val isDefault =
                        state.settings.defaultAccountId == account.id ||
                            (state.settings.defaultAccountId == null && index == 0)

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onOpenAccountDetail(account.id) }
                                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccountAvatar(
                            name = account.displayName,
                            email = account.email,
                            size = 42.dp,
                            avatarUrl = accountAvatars[account.id],
                            showContactPicture = true,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.lg))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = account.displayName.ifBlank { account.email },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = account.email,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (needsAuth) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.errorContainer,
                            ) {
                                Text(
                                    text = stringResource(R.string.account_badge_reconnect),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        } else if (isDefault) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = stringResource(R.string.account_badge_default),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                Button(
                    onClick = onAddAccount,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg)
                            .height(50.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(stringResource(R.string.account_add_button))
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

/**
 * Per-account settings hub: rename display name, account color dot picker, set default,
 * reconnect OAuth, Identity & Signature, Server settings, and Remove account.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AccountDetailSettingsScreen(
    accountId: String,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    onOpenIdentity: (accountId: String) -> Unit,
    onOpenServers: (accountId: String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSyncFolders: (accountId: String) -> Unit = {},
    reauthCallbackUrl: String? = null,
    onReauthStarted: (accountId: String) -> Unit = {},
    onReauthCallbackConsumed: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val accountAvatars by viewModel.accountAvatars.collectAsStateWithLifecycle()
    val account = state.accounts.firstOrNull { it.id == accountId }
    val context = LocalContext.current

    var displayName by rememberSaveable(account?.id) {
        mutableStateOf(account?.displayName.orEmpty())
    }
    var showRemoveDialog by remember { mutableStateOf(false) }
    var showNotificationChannelsDialog by remember { mutableStateOf(false) }
    var showReconnectPasswordDialog by rememberSaveable(accountId) { mutableStateOf(false) }

    LaunchedEffect(state.pendingReauthRequest) {
        val req = state.pendingReauthRequest ?: return@LaunchedEffect
        onReauthStarted(accountId)
        launchCustomTab(context, req.url)
        viewModel.consumeReauthRequest()
    }

    LaunchedEffect(reauthCallbackUrl) {
        val callback = reauthCallbackUrl ?: return@LaunchedEffect
        onReauthCallbackConsumed()
        viewModel.completeReauthorize(accountId, callback)
    }

    if (showRemoveDialog && account != null) {
        ConfirmDialog(
            title = stringResource(R.string.account_remove_dialog_title),
            message = stringResource(R.string.account_remove_dialog_message, account.email),
            confirmLabel = stringResource(R.string.account_remove_confirm),
            isDestructive = true,
            icon = Icons.Rounded.DeleteOutline,
            onConfirm = {
                showRemoveDialog = false
                viewModel.removeAccount(account.id, onRemoved = onNavigateBack)
            },
            onDismiss = { showRemoveDialog = false },
        )
    }

    if (showNotificationChannelsDialog && account != null) {
        AccountNotificationChannelsDialog(
            account = account,
            isSilenced = account.id in state.settings.silencedAccountIds,
            enabledCategories = state.settings.notificationCategories,
            silentCategories = state.settings.silentNotificationCategories,
            onSelectCategory = { category ->
                showNotificationChannelsDialog = false
                openAccountNotificationChannel(context, account, category)
            },
            onDismiss = { showNotificationChannelsDialog = false },
        )
    }

    if (showReconnectPasswordDialog && account != null) {
        ReconnectPasswordDialog(
            account = account,
            isBusy = state.isBusy,
            errorText = state.errorRes?.let { stringResource(it) } ?: state.error,
            onClearError = viewModel::clearStatusAndError,
            onConfirm = { password, smtpPassword ->
                viewModel.reconnectWithPassword(
                    account = account,
                    password = password,
                    smtpPassword = smtpPassword,
                ) {
                    showReconnectPasswordDialog = false
                }
            },
            onOpenServers = {
                showReconnectPasswordDialog = false
                viewModel.clearStatusAndError()
                onOpenServers(account.id)
            },
            onDismiss = {
                showReconnectPasswordDialog = false
                viewModel.clearStatusAndError()
            },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state =
            if (showReconnectPasswordDialog) {
                state.copy(error = null, errorRes = null)
            } else {
                state
            },
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title =
                    account?.displayName?.ifBlank { account.email }
                        ?: stringResource(R.string.account_default_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        if (account == null) {
            EmptyState(
                icon = Icons.Rounded.Badge,
                title = stringResource(R.string.account_not_found_title),
                subtitle = stringResource(R.string.account_not_found_subtitle),
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        val needsAuth = account.id in state.authRequiredAccountIds
        val isDefault = state.settings.defaultAccountId == account.id
        val authLabel =
            when (account.authentication) {
                Authentication.GOOGLE -> stringResource(R.string.account_auth_type_google)
                Authentication.MICROSOFT -> stringResource(R.string.account_auth_type_microsoft)
                Authentication.PASSWORD -> stringResource(R.string.account_auth_type_password)
                Authentication.SERVER -> stringResource(R.string.account_auth_type_server)
            }

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            if (needsAuth) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                ) {
                    Row(
                        modifier = Modifier.padding(OpenMailboxSpacing.lg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.account_auth_expired_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text =
                                    stringResource(
                                        if (account.authentication == Authentication.PASSWORD) {
                                            R.string.account_auth_expired_password_subtitle
                                        } else {
                                            R.string.account_auth_expired_subtitle
                                        },
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                if (account.authentication == Authentication.PASSWORD) {
                                    viewModel.clearStatusAndError()
                                    showReconnectPasswordDialog = true
                                } else {
                                    viewModel.beginReauthorize(account.id)
                                }
                            },
                            enabled = !state.isBusy,
                            shape = CircleShape,
                        ) {
                            if (state.isBusy) {
                                ExpressiveLoadingIndicator(
                                    size = 16.dp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.account_badge_reconnect))
                            }
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.account_section_profile))
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AccountAvatar(
                            name = displayName.ifBlank { account.displayName },
                            email = account.email,
                            size = 48.dp,
                            avatarUrl = accountAvatars[account.id],
                            showContactPicture = true,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                        Column {
                            Text(
                                text = account.email,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.account_auth_label, authLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        StationeryTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = { Text(stringResource(R.string.account_display_name_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = { viewModel.renameAccount(account.id, displayName) },
                            enabled = !state.isBusy && displayName.isNotBlank() && displayName != account.displayName,
                            shape = CircleShape,
                        ) {
                            if (state.isBusy) {
                                ExpressiveLoadingIndicator(
                                    size = 18.dp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            } else {
                                Text(stringResource(R.string.settings_save))
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.account_color_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        val currentColor = accountColorFromArgb(account.color)
                        ACCOUNT_COLOR_OPTIONS.forEach { option ->
                            val selected = option.color.toArgb() == currentColor.toArgb()
                            val colorName = stringResource(option.labelRes)
                            Box(
                                modifier =
                                    Modifier
                                        .size(StationeryMinTouchTarget)
                                        .clip(CircleShape)
                                        .selectable(
                                            selected = selected,
                                            role = Role.RadioButton,
                                            onClick = {
                                                viewModel.setAccountColor(
                                                    account.id,
                                                    option.color.toArgb().toLong() and 0xFFFFFFFFL,
                                                )
                                            },
                                        ).semantics { contentDescription = colorName },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(option.color)
                                            .then(
                                                if (selected) {
                                                    Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = contrastingForegroundFor(option.color),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.account_section_configuration))
            val isAccountSilenced = account.id in state.settings.silencedAccountIds
            SectionCard(
                itemCount = 5,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        val primarySig =
                            state.settings
                                .resolvePrimaryIdentity(
                                    accountId = account.id,
                                    accountEmail = account.email,
                                    accountDisplayName = account.displayName,
                                ).signature
                        val previewSig =
                            ComposeRichText
                                .toPlainText(primarySig)
                                .replace('\n', ' ')
                                .trim()
                                .take(40)
                                .ifBlank { null }
                        SectionItem(
                            title = stringResource(R.string.account_identity_title),
                            subtitle =
                                previewSig
                                    ?: stringResource(R.string.account_identity_subtitle),
                            icon = Icons.Rounded.Badge,
                            onClick = { onOpenIdentity(account.id) },
                        )
                    }

                    1 -> {
                        SectionItem(
                            title = stringResource(R.string.account_servers_title),
                            subtitle = "${account.imap.host} · ${account.smtp.host}",
                            icon = Icons.Rounded.Dns,
                            onClick = { onOpenServers(account.id) },
                        )
                    }

                    2 -> {
                        SectionItem(
                            title = stringResource(R.string.account_sync_folders_title),
                            subtitle = formatSyncPeriodSummary(account.syncWindowDays),
                            icon = Icons.Rounded.Sync,
                            onClick = { onOpenSyncFolders(account.id) },
                        )
                    }

                    3 -> {
                        SectionItem(
                            title = stringResource(R.string.account_notifications_title),
                            subtitle =
                                if (isAccountSilenced) {
                                    stringResource(R.string.account_notifications_subtitle_muted)
                                } else {
                                    stringResource(R.string.account_notifications_subtitle)
                                },
                            icon = Icons.Rounded.Notifications,
                            onClick = { showNotificationChannelsDialog = true },
                        )
                    }

                    else -> {
                        SectionItem(
                            title =
                                if (isDefault) {
                                    stringResource(R.string.account_default_sending_title)
                                } else {
                                    stringResource(R.string.account_set_default_title)
                                },
                            subtitle =
                                if (isDefault) {
                                    stringResource(R.string.account_default_sending_subtitle)
                                } else {
                                    stringResource(R.string.account_set_default_subtitle)
                                },
                            icon = Icons.Rounded.Star,
                            onClick =
                                if (isDefault) {
                                    null
                                } else {
                                    { viewModel.setDefaultAccountId(account.id) }
                                },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

            Button(
                onClick = { showRemoveDialog = true },
                enabled = !state.isBusy,
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg)
                        .height(50.dp),
            ) {
                if (state.isBusy) {
                    ExpressiveLoadingIndicator(
                        size = 20.dp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                } else {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(stringResource(R.string.account_remove_button))
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
internal fun AccountNotificationChannelsDialog(
    account: Account,
    isSilenced: Boolean,
    enabledCategories: Set<Category>,
    silentCategories: Set<Category>,
    onSelectCategory: (Category) -> Unit,
    onDismiss: () -> Unit,
) {
    val accountLabel = account.displayName.ifBlank { account.email }
    StationeryDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.account_notifications_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = accountLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs)) {
                Text(
                    text = stringResource(R.string.account_notifications_dialog_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = OpenMailboxSpacing.xs),
                )
                Category.entries.forEach { category ->
                    val categoryEnabled = category in enabledCategories
                    val categorySilent = category in silentCategories
                    val icon =
                        when {
                            isSilenced || !categoryEnabled -> Icons.Rounded.NotificationsOff
                            categorySilent -> Icons.Rounded.Tune
                            category == Category.PRIMARY -> Icons.Rounded.NotificationsActive
                            else -> Icons.Rounded.Notifications
                        }
                    val iconTint =
                        if (!isSilenced && categoryEnabled && !categorySilent) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    val subtitle =
                        when {
                            isSilenced -> {
                                stringResource(R.string.settings_notifications_account_muted)
                            }

                            !categoryEnabled -> {
                                stringResource(R.string.settings_notifications_category_off)
                            }

                            categorySilent -> {
                                stringResource(R.string.settings_notifications_category_silent)
                            }

                            category == Category.PRIMARY -> {
                                stringResource(R.string.settings_notifications_channel_primary_subtitle)
                            }

                            category == Category.TRANSACTIONS -> {
                                stringResource(R.string.settings_notifications_channel_transactions_subtitle)
                            }

                            else -> {
                                stringResource(R.string.settings_notifications_channel_customize_subtitle)
                            }
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { onSelectCategory(category) }
                                .padding(horizontal = OpenMailboxSpacing.sm, vertical = OpenMailboxSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = category.displayLabel(),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            StationeryDialogDismissButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
internal fun ReconnectPasswordDialog(
    account: Account,
    isBusy: Boolean,
    errorText: String?,
    onClearError: () -> Unit,
    onConfirm: (password: String, smtpPassword: String?) -> Unit,
    onOpenServers: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasSeparateSmtpCredentials = account.smtpUsername != null
    var password by rememberSaveable(account.id) { mutableStateOf("") }
    var passwordVisible by rememberSaveable(account.id) { mutableStateOf(false) }
    var smtpPassword by rememberSaveable(account.id) { mutableStateOf("") }
    var smtpPasswordVisible by rememberSaveable(account.id) { mutableStateOf(false) }

    val submitReconnect = {
        if (!isBusy && password.isNotBlank()) {
            onConfirm(
                password,
                smtpPassword.takeIf { hasSeparateSmtpCredentials && it.isNotBlank() },
            )
        }
    }

    StationeryDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.account_reconnect_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = account.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                Text(
                    text = stringResource(R.string.account_reconnect_dialog_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StationeryTextField(
                    value = password,
                    onValueChange = { updated ->
                        password = updated
                        if (errorText != null) {
                            onClearError()
                        }
                    },
                    label = { Text(stringResource(R.string.account_reconnect_password_label)) },
                    singleLine = true,
                    enabled = !isBusy,
                    isError = errorText != null,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                            imeAction = if (hasSeparateSmtpCredentials) ImeAction.Next else ImeAction.Done,
                        ),
                    keyboardActions =
                        if (hasSeparateSmtpCredentials) {
                            KeyboardActions.Default
                        } else {
                            KeyboardActions(onDone = { submitReconnect() })
                        },
                    obfuscationMode =
                        if (passwordVisible) {
                            TextObfuscationMode.Visible
                        } else {
                            TextObfuscationMode.Hidden
                        },
                    trailingIcon = {
                        IconButton(
                            onClick = { passwordVisible = !passwordVisible },
                            enabled = !isBusy,
                        ) {
                            Icon(
                                imageVector =
                                    if (passwordVisible) {
                                        Icons.Rounded.VisibilityOff
                                    } else {
                                        Icons.Rounded.Visibility
                                    },
                                contentDescription =
                                    stringResource(
                                        if (passwordVisible) {
                                            R.string.account_hide_password_cd
                                        } else {
                                            R.string.account_show_password_cd
                                        },
                                    ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasSeparateSmtpCredentials) {
                    StationeryTextField(
                        value = smtpPassword,
                        onValueChange = { updated ->
                            smtpPassword = updated
                            if (errorText != null) {
                                onClearError()
                            }
                        },
                        label = { Text(stringResource(R.string.account_reconnect_smtp_password_label)) },
                        supportingText = { Text(stringResource(R.string.account_reconnect_smtp_password_hint)) },
                        singleLine = true,
                        enabled = !isBusy,
                        isError = errorText != null,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions = KeyboardActions(onDone = { submitReconnect() }),
                        obfuscationMode =
                            if (smtpPasswordVisible) {
                                TextObfuscationMode.Visible
                            } else {
                                TextObfuscationMode.Hidden
                            },
                        trailingIcon = {
                            IconButton(
                                onClick = { smtpPasswordVisible = !smtpPasswordVisible },
                                enabled = !isBusy,
                            ) {
                                Icon(
                                    imageVector =
                                        if (smtpPasswordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (smtpPasswordVisible) {
                                                R.string.account_hide_password_cd
                                            } else {
                                                R.string.account_show_password_cd
                                            },
                                        ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!errorText.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .politeLiveRegion(mergeDescendants = true),
                    ) {
                        Row(
                            modifier = Modifier.padding(OpenMailboxSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onOpenServers,
                    enabled = !isBusy,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = OpenMailboxSpacing.sm, vertical = OpenMailboxSpacing.xs),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                    Text(stringResource(R.string.account_reconnect_server_settings))
                }
            }
        },
        dismissButton = {
            StationeryDialogDismissButton(
                onClick = onDismiss,
                enabled = !isBusy,
            ) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
        confirmButton = {
            StationeryDialogConfirmButton(
                onClick = submitReconnect,
                enabled = !isBusy && password.isNotBlank(),
            ) {
                if (isBusy) {
                    ExpressiveLoadingIndicator(
                        size = 18.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(stringResource(R.string.account_badge_reconnect))
                }
            }
        },
    )
}
