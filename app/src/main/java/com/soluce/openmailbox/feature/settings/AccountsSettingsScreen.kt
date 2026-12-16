package com.soluce.openmailbox.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.feature.accounts.launchCustomTab
import com.soluce.openmailbox.theme.ACCOUNT_COLORS
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.theme.accountColorFromArgb
import com.soluce.openmailbox.ui.components.AccountAvatar
import com.soluce.openmailbox.ui.components.ConfirmDialog
import com.soluce.openmailbox.ui.components.EmptyState
import com.soluce.openmailbox.ui.components.SectionCard
import com.soluce.openmailbox.ui.components.SectionHeader
import com.soluce.openmailbox.ui.components.SectionItem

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
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("Accounts", style = MaterialTheme.typography.titleLarge) },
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            if (state.accounts.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Badge,
                    title = "No accounts yet",
                    subtitle = "Connect an IMAP/SMTP, Google, Microsoft, Fastmail, or iCloud account.",
                    actionLabel = "Add account",
                    onAction = onAddAccount,
                )
            } else {
                SectionHeader("Connected accounts")
                SectionCard(
                    itemCount = state.accounts.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val account = state.accounts[index]
                    val needsAuth = account.id in state.authRequiredAccountIds
                    val isDefault = state.settings.defaultAccountId == account.id ||
                        (state.settings.defaultAccountId == null && index == 0)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenAccountDetail(account.id) }
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccountAvatar(
                            name = account.displayName,
                            email = account.email,
                            size = 40.dp,
                            accountDotColor = accountColorFromArgb(account.color),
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
                                    text = "Reconnect",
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
                                    text = "Default",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg)
                        .height(50.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text("Add account")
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
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val account = state.accounts.firstOrNull { it.id == accountId }
    val context = LocalContext.current

    var displayName by rememberSaveable(account?.id) {
        mutableStateOf(account?.displayName.orEmpty())
    }
    var showRemoveDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.pendingReauthRequest) {
        val req = state.pendingReauthRequest ?: return@LaunchedEffect
        launchCustomTab(context, req.url)
        viewModel.consumeReauthRequest()
    }

    if (showRemoveDialog && account != null) {
        ConfirmDialog(
            title = "Remove account?",
            message = "Remove ${account.email} and delete locally cached messages and credentials from this device?",
            confirmLabel = "Remove",
            isDestructive = true,
            icon = Icons.Rounded.DeleteOutline,
            onConfirm = {
                showRemoveDialog = false
                viewModel.removeAccount(account.id, onRemoved = onNavigateBack)
            },
            onDismiss = { showRemoveDialog = false },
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
                title = {
                    Text(
                        text = account?.displayName?.ifBlank { account.email } ?: "Account",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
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
                icon = Icons.Rounded.Badge,
                title = "Account not found",
                subtitle = "This account may have been removed.",
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        val needsAuth = account.id in state.authRequiredAccountIds
        val isDefault = state.settings.defaultAccountId == account.id

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            if (needsAuth) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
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
                                text = "Authentication expired",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text = "Reconnect this account to resume syncing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        FilledTonalButton(
                            onClick = { viewModel.beginReauthorize(account.id) },
                            shape = CircleShape,
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reconnect")
                        }
                    }
                }
            }

            SectionHeader("Profile")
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AccountAvatar(
                            name = displayName.ifBlank { account.displayName },
                            email = account.email,
                            size = 48.dp,
                            accountDotColor = accountColorFromArgb(account.color),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                        Column {
                            Text(
                                text = account.email,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Auth: ${account.authentication.name.lowercase().replaceFirstChar { it.uppercase() }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        OutlinedTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = { Text("Display name") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = { viewModel.renameAccount(account.id, displayName) },
                            enabled = displayName.isNotBlank() && displayName != account.displayName,
                            shape = CircleShape,
                        ) {
                            Text("Save")
                        }
                    }

                    Text(
                        text = "Account color",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val currentColor = accountColorFromArgb(account.color)
                        ACCOUNT_COLORS.forEach { color ->
                            val selected = color.toArgb() == currentColor.toArgb()
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .then(
                                        if (selected) {
                                            Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable {
                                        viewModel.setAccountColor(account.id, color.toArgb().toLong() and 0xFFFFFFFFL)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected color",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SectionHeader("Configuration")
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Identity & Signature",
                        subtitle = state.settings.signatures[account.id]?.take(40)?.ifBlank { null }
                            ?: "Edit signature & send-as aliases",
                        icon = Icons.Rounded.Badge,
                        onClick = { onOpenIdentity(account.id) },
                    )
                    1 -> SectionItem(
                        title = "Server settings",
                        subtitle = "${account.imap.host} · ${account.smtp.host}",
                        icon = Icons.Rounded.Dns,
                        onClick = { onOpenServers(account.id) },
                    )
                    else -> SectionItem(
                        title = if (isDefault) "Default sending account" else "Set as default account",
                        subtitle = if (isDefault) "Used when composing new messages" else "Use for new messages by default",
                        icon = Icons.Rounded.Star,
                        onClick = if (isDefault) null else {
                            { viewModel.setDefaultAccountId(account.id) }
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

            Button(
                onClick = { showRemoveDialog = true },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg)
                    .height(50.dp),
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text("Remove account")
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
