package top.xihale.puremail.feature.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.icons.AlternateEmail
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.util.isValidEmailAddress

/**
 * Identity & Signature settings screen for a specific account:
 * plain-text signature editor, "Sent from PureMail" footer toggle, and custom send-as aliases.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentitySettingsScreen(
    accountId: String,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val account = state.accounts.firstOrNull { it.id == accountId }
    val savedSignature = state.settings.signatures[accountId].orEmpty()
    val aliases = state.settings.identities[accountId].orEmpty()

    var signatureDraft by rememberSaveable(accountId, savedSignature) {
        mutableStateOf(savedSignature)
    }
    var showAddAliasDialog by remember { mutableStateOf(false) }
    var pendingDeleteAlias by remember { mutableStateOf<AccountIdentity?>(null) }

    if (showAddAliasDialog) {
        AddAliasDialog(
            onDismiss = { showAddAliasDialog = false },
            onAdd = { name, email ->
                val trimmedEmail = email.trim()
                if (isValidEmailAddress(trimmedEmail)) {
                    viewModel.addIdentity(accountId, name, trimmedEmail)
                    showAddAliasDialog = false
                }
            },
        )
    }

    pendingDeleteAlias?.let { alias ->
        ConfirmDialog(
            title = stringResource(R.string.account_remove_alias_dialog_title),
            message = stringResource(R.string.account_remove_alias_dialog_message, alias.email),
            confirmLabel = stringResource(R.string.account_remove_confirm),
            isDestructive = true,
            icon = Icons.Rounded.DeleteOutline,
            onConfirm = {
                pendingDeleteAlias = null
                viewModel.removeIdentity(accountId, alias.id)
            },
            onDismiss = { pendingDeleteAlias = null },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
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
                title = stringResource(R.string.account_identity_title),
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
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.account_section_signature))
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
                    Text(
                        text = account?.email ?: accountId,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    StationeryTextField(
                        value = signatureDraft,
                        onValueChange = { signatureDraft = it },
                        label = { Text(stringResource(R.string.account_signature_label)) },
                        placeholder = { Text(stringResource(R.string.account_signature_placeholder)) },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            onClick = { viewModel.setSignature(accountId, signatureDraft) },
                            enabled = !state.isBusy,
                            shape = CircleShape,
                        ) {
                            if (state.isBusy) {
                                ExpressiveLoadingIndicator(
                                    size = 18.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Text(stringResource(R.string.account_save_signature))
                            }
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.account_section_footer))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.account_footer_title),
                    subtitle = stringResource(R.string.account_footer_subtitle),
                    trailing = {
                        Switch(
                            checked = state.settings.sentFromFooter,
                            onCheckedChange = viewModel::setSentFromFooter,
                        )
                    },
                )
            }

            SectionHeader(stringResource(R.string.account_section_aliases))
            if (aliases.isNotEmpty()) {
                SectionCard(
                    itemCount = aliases.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val alias = aliases[index]
                    SectionItem(
                        title = alias.name.ifBlank { alias.email },
                        subtitle = alias.email,
                        icon = Icons.Rounded.AlternateEmail,
                        trailing = {
                            IconButton(onClick = { pendingDeleteAlias = alias }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.account_remove_alias_cd),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                    )
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg),
                ) {
                    Text(
                        text = stringResource(R.string.account_aliases_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))

            FilledTonalButton(
                onClick = { showAddAliasDialog = true },
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text(stringResource(R.string.account_add_alias_button))
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
private fun AddAliasDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, email: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    val trimmedEmail = email.trim()
    val isEmailValid = isValidEmailAddress(trimmedEmail)
    val showEmailError = trimmedEmail.isNotEmpty() && !isEmailValid

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = { Text(stringResource(R.string.account_add_alias_dialog_title), style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.account_display_name_label)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.account_alias_email_label)) },
                    placeholder = { Text(stringResource(R.string.account_alias_email_placeholder)) },
                    singleLine = true,
                    isError = showEmailError,
                    supportingText =
                        if (showEmailError) {
                            { Text(stringResource(R.string.settings_error_invalid_alias)) }
                        } else {
                            null
                        },
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isEmailValid) {
                        onAdd(name.trim(), trimmedEmail)
                    }
                },
                enabled = isEmailValid,
                shape = CircleShape,
            ) {
                Text(stringResource(R.string.account_add_button_short))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

/**
 * IMAP & SMTP server configuration editor for an existing account.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersSettingsScreen(
    accountId: String,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val account = state.accounts.firstOrNull { it.id == accountId }

    var imapHost by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.host.orEmpty()) }
    var imapPort by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.port?.toString() ?: "993") }
    var imapSecurity by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.security ?: Security.TLS) }

    var smtpHost by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.host.orEmpty()) }
    var smtpPort by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.port?.toString() ?: "465") }
    var smtpSecurity by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.security ?: Security.TLS) }

    var username by rememberSaveable(account?.id) { mutableStateOf(account?.username.orEmpty()) }
    var smtpUsername by rememberSaveable(account?.id) { mutableStateOf(account?.smtpUsername.orEmpty()) }
    var newPassword by remember(account?.id) { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.account_servers_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        if (account == null) {
            EmptyState(
                icon = Icons.Rounded.AlternateEmail,
                title = stringResource(R.string.account_not_found_title),
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        val resolvedError = state.errorRes?.let { stringResource(it) } ?: state.error
        val resolvedStatus = state.statusMessageRes?.let { stringResource(it) }

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            resolvedError?.let { err ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                    )
                }
            }

            resolvedStatus?.let { msg ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_incoming_imap),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        StationeryTextField(
                            value = imapHost,
                            onValueChange = { imapHost = it },
                            label = { Text(stringResource(R.string.account_imap_host_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        StationeryTextField(
                            value = imapPort,
                            onValueChange = { imapPort = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.account_port_label)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = imapSecurity == Security.TLS,
                            onClick = { imapSecurity = Security.TLS },
                            label = { Text(stringResource(R.string.account_security_tls)) },
                        )
                        FilterChip(
                            selected = imapSecurity == Security.START_TLS,
                            onClick = { imapSecurity = Security.START_TLS },
                            label = { Text(stringResource(R.string.account_security_starttls)) },
                        )
                    }

                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

                    Text(
                        text = stringResource(R.string.account_outgoing_smtp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        StationeryTextField(
                            value = smtpHost,
                            onValueChange = { smtpHost = it },
                            label = { Text(stringResource(R.string.account_smtp_host_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        StationeryTextField(
                            value = smtpPort,
                            onValueChange = { smtpPort = it.filter(Char::isDigit) },
                            label = { Text(stringResource(R.string.account_port_label)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = smtpSecurity == Security.TLS,
                            onClick = { smtpSecurity = Security.TLS },
                            label = { Text(stringResource(R.string.account_security_tls)) },
                        )
                        FilterChip(
                            selected = smtpSecurity == Security.START_TLS,
                            onClick = { smtpSecurity = Security.START_TLS },
                            label = { Text(stringResource(R.string.account_security_starttls)) },
                        )
                    }

                    StationeryTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(stringResource(R.string.account_username_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    StationeryTextField(
                        value = smtpUsername,
                        onValueChange = { smtpUsername = it },
                        label = { Text(stringResource(R.string.account_smtp_username_optional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    StationeryTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text(stringResource(R.string.account_update_password_label)) },
                        singleLine = true,
                        obfuscationMode =
                            if (passwordVisible) {
                                TextObfuscationMode.Visible
                            } else {
                                TextObfuscationMode.Hidden
                            },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector =
                                        if (passwordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (passwordVisible) R.string.account_hide_password_cd else R.string.account_show_password_cd,
                                        ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Button(
                onClick = {
                    val iPort = imapPort.toIntOrNull() ?: 993
                    val sPort = smtpPort.toIntOrNull() ?: 465
                    viewModel.updateServers(
                        accountId = account.id,
                        servers =
                            ServerConfig(
                                imap = ServerEndpoint(imapHost.trim(), iPort, imapSecurity),
                                smtp = ServerEndpoint(smtpHost.trim(), sPort, smtpSecurity),
                                username = username.trim().ifEmpty { account.email },
                                smtpUsername = smtpUsername.trim().takeIf { it.isNotEmpty() },
                            ),
                        secret = newPassword.takeIf { it.isNotEmpty() },
                    )
                },
                enabled = !state.isBusy && imapHost.isNotBlank() && smtpHost.isNotBlank(),
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(50.dp),
            ) {
                if (state.isBusy) {
                    ExpressiveLoadingIndicator(
                        size = 20.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(stringResource(R.string.account_save_servers))
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
