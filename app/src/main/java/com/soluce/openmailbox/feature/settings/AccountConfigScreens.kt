package com.soluce.openmailbox.feature.settings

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.core.ServerConfig
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.EmptyState
import com.soluce.openmailbox.ui.components.ExpressiveLoadingIndicator
import com.soluce.openmailbox.ui.components.SectionCard
import com.soluce.openmailbox.ui.components.SectionHeader
import com.soluce.openmailbox.ui.components.SectionItem

/**
 * Identity & Signature settings screen for a specific account:
 * plain-text signature editor, "Sent from OpenMailbox" footer toggle, and custom send-as aliases.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentitySettingsScreen(
    accountId: String,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(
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

    if (showAddAliasDialog) {
        AddAliasDialog(
            onDismiss = { showAddAliasDialog = false },
            onAdd = { name, email ->
                viewModel.addIdentity(accountId, name, email)
                showAddAliasDialog = false
            },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("Identity & Signature", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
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
            SectionHeader("Email signature")
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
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
                    OutlinedTextField(
                        value = signatureDraft,
                        onValueChange = { signatureDraft = it },
                        label = { Text("Signature") },
                        placeholder = { Text("Best regards,\nAlex") },
                        minLines = 3,
                        maxLines = 8,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            onClick = { viewModel.setSignature(accountId, signatureDraft) },
                            shape = CircleShape,
                        ) {
                            Text("Save signature")
                        }
                    }
                }
            }

            SectionHeader("Footer")
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = "Sent from OpenMailbox",
                    subtitle = "Append a subtle OpenMailbox footer to outgoing mail",
                    trailing = {
                        Switch(
                            checked = state.settings.sentFromFooter,
                            onCheckedChange = viewModel::setSentFromFooter,
                        )
                    },
                )
            }

            SectionHeader("Send-as aliases")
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
                            IconButton(onClick = { viewModel.removeIdentity(accountId, alias.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove alias",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg),
                ) {
                    Text(
                        text = "No extra aliases configured. Add an alias to choose it in the Compose From selector.",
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text("Add send-as alias")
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

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Add alias", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display name") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Alias email") },
                    placeholder = { Text("alias@example.com") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(name, email) },
                enabled = email.contains("@"),
                shape = CircleShape,
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text("Cancel")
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
    viewModel: SettingsViewModel = viewModel(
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
    var newPassword by rememberSaveable(account?.id) { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("Server settings", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { innerPadding ->
        if (account == null) {
            EmptyState(
                icon = Icons.Rounded.AlternateEmail,
                title = "Account not found",
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            state.error?.let { err ->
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

            state.statusMessage?.let { msg ->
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
                        text = "Incoming (IMAP)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        OutlinedTextField(
                            value = imapHost,
                            onValueChange = { imapHost = it },
                            label = { Text("IMAP host") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = imapPort,
                            onValueChange = { imapPort = it.filter(Char::isDigit) },
                            label = { Text("Port") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = imapSecurity == Security.TLS,
                            onClick = { imapSecurity = Security.TLS },
                            label = { Text("TLS / SSL") },
                        )
                        FilterChip(
                            selected = imapSecurity == Security.START_TLS,
                            onClick = { imapSecurity = Security.START_TLS },
                            label = { Text("STARTTLS") },
                        )
                    }

                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

                    Text(
                        text = "Outgoing (SMTP)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        OutlinedTextField(
                            value = smtpHost,
                            onValueChange = { smtpHost = it },
                            label = { Text("SMTP host") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = smtpPort,
                            onValueChange = { smtpPort = it.filter(Char::isDigit) },
                            label = { Text("Port") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = smtpSecurity == Security.TLS,
                            onClick = { smtpSecurity = Security.TLS },
                            label = { Text("TLS / SSL") },
                        )
                        FilterChip(
                            selected = smtpSecurity == Security.START_TLS,
                            onClick = { smtpSecurity = Security.START_TLS },
                            label = { Text("STARTTLS") },
                        )
                    }

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = smtpUsername,
                        onValueChange = { smtpUsername = it },
                        label = { Text("SMTP username (optional)") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("Update password (leave blank to keep current)") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.small,
                        visualTransformation = if (passwordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) {
                                        Icons.Rounded.VisibilityOff
                                    } else {
                                        Icons.Rounded.Visibility
                                    },
                                    contentDescription = null,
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
                        servers = ServerConfig(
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
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                if (state.isBusy) {
                    ExpressiveLoadingIndicator(
                        size = 20.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text("Save server settings")
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
