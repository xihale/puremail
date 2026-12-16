package com.soluce.openmailbox.feature.accounts

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.ExpressiveLoadingIndicator

/**
 * Launches a URL in Android Chrome Custom Tabs, falling back to a standard VIEW intent
 * if no Custom Tabs provider is installed.
 */
fun launchCustomTab(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching {
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        customTabsIntent.launchUrl(context, uri)
    }.onFailure {
        val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }
}

/**
 * Add Account screen supporting OAuth via Chrome Custom Tabs and manual IMAP/SMTP setup
 * with auto-discovery, connection test, and error display.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(
    mailRepository: MailRepository,
    onNavigateBack: () -> Unit,
    onAccountAdded: (Account) -> Unit,
    modifier: Modifier = Modifier,
    initialProvider: EmailProvider = EmailProvider.GOOGLE,
    oauthCallbackUrl: String? = null,
    onOAuthCallbackConsumed: () -> Unit = {},
    viewModel: AddAccountViewModel = viewModel(
        factory = AddAccountViewModel.factory(mailRepository, initialProvider),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var smtpPasswordVisible by rememberSaveable { mutableStateOf(false) }

    // Trigger Chrome Custom Tabs when an OAuth sign-in URL is generated.
    LaunchedEffect(state.pendingSignInRequest) {
        val request = state.pendingSignInRequest ?: return@LaunchedEffect
        launchCustomTab(context, request.url)
        viewModel.consumeSignInRequest()
    }

    // Complete OAuth callback if MainActivity forwards a redirect URI.
    LaunchedEffect(oauthCallbackUrl) {
        val callback = oauthCallbackUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        viewModel.completeOAuthCallback(callback)
        onOAuthCallbackConsumed()
    }

    // Notify navigation when an account is successfully added.
    LaunchedEffect(state.addedAccount) {
        val account = state.addedAccount ?: return@LaunchedEffect
        onAccountAdded(account)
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
                        text = "Add ${state.provider.displayName}",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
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
                .verticalScroll(rememberScrollState())
                .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            // Provider switcher chip strip
            LazyRow(
                contentPadding = PaddingValues(horizontal = OpenMailboxSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                items(
                    items = EmailProvider.entries,
                    key = { it.name },
                    contentType = { "provider" },
                ) { provider ->
                    FilterChip(
                        selected = state.provider == provider,
                        onClick = { viewModel.selectProvider(provider) },
                        label = { Text(provider.displayName) },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                // Provider hint banner
                state.provider.credentialHint?.let { hint ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(OpenMailboxSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Text(
                                text = hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }

                // Error banner
                AnimatedVisibility(visible = state.error != null) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(OpenMailboxSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Text(
                                text = state.error.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                // Connection test / discovery success banner
                AnimatedVisibility(visible = state.connectionTestMessage != null) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(OpenMailboxSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            Text(
                                text = state.connectionTestMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }

                // Display Name & Email
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = viewModel::updateDisplayName,
                    label = { Text("Your name") },
                    placeholder = { Text("Alex Mercer") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = state.email,
                    onValueChange = viewModel::updateEmail,
                    label = { Text("Email address") },
                    placeholder = { Text("name@example.com") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                // OAuth primary action for Google / Microsoft or discovered server OAuth
                if (state.provider.supportsOAuth || state.discoveredOAuthIssuer != null) {
                    Button(
                        onClick = viewModel::startOAuthSignIn,
                        enabled = !state.isConnecting,
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                    ) {
                        if (state.isConnecting) {
                            ExpressiveLoadingIndicator(
                                size = 20.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.OpenInBrowser,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        }
                        Text(
                            text = if (state.provider.supportsOAuth) {
                                "Continue with ${state.provider.displayName}"
                            } else {
                                "Sign in with Server OAuth"
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (state.provider.supportsOAuth) {
                        TextButton(
                            onClick = {
                                viewModel.setShowManualServerFields(!state.showManualServerFields)
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) {
                            Text(
                                text = if (state.showManualServerFields) {
                                    "Hide manual IMAP / SMTP setup"
                                } else {
                                    "Use app password / manual IMAP & SMTP"
                                },
                            )
                        }
                    }
                }

                // Manual IMAP / SMTP Form
                AnimatedVisibility(visible = state.showManualServerFields) {
                    Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                        if (state.provider == EmailProvider.CUSTOM) {
                            FilledTonalButton(
                                onClick = viewModel::discoverServers,
                                enabled = !state.isDiscovering && state.email.isNotBlank(),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.isDiscovering) {
                                    ExpressiveLoadingIndicator(size = 18.dp)
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                    Text("Discovering servers...")
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoFixHigh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                    Text("Auto-discover IMAP & SMTP")
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.password,
                            onValueChange = viewModel::updatePassword,
                            label = { Text("Password / App password") },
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
                                        contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Server Configuration Card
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
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                ) {
                                    OutlinedTextField(
                                        value = state.imapHost,
                                        onValueChange = viewModel::updateImapHost,
                                        label = { Text("IMAP host") },
                                        placeholder = { Text("imap.example.com") },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = state.imapPort,
                                        onValueChange = viewModel::updateImapPort,
                                        label = { Text("Port") },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.width(96.dp),
                                    )
                                }
                                SecuritySelectorRow(
                                    selected = state.imapSecurity,
                                    onSelect = viewModel::updateImapSecurity,
                                )

                                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

                                Text(
                                    text = "Outgoing (SMTP)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                ) {
                                    OutlinedTextField(
                                        value = state.smtpHost,
                                        onValueChange = viewModel::updateSmtpHost,
                                        label = { Text("SMTP host") },
                                        placeholder = { Text("smtp.example.com") },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = state.smtpPort,
                                        onValueChange = viewModel::updateSmtpPort,
                                        label = { Text("Port") },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.width(96.dp),
                                    )
                                }
                                SecuritySelectorRow(
                                    selected = state.smtpSecurity,
                                    onSelect = viewModel::updateSmtpSecurity,
                                )

                                OutlinedTextField(
                                    value = state.username,
                                    onValueChange = viewModel::updateUsername,
                                    label = { Text("Username (optional)") },
                                    placeholder = { Text(state.email.ifBlank { "Defaults to email address" }) },
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Separate SMTP credentials",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Switch(
                                        checked = state.useSeparateSmtpCredentials,
                                        onCheckedChange = viewModel::setUseSeparateSmtpCredentials,
                                    )
                                }

                                AnimatedVisibility(visible = state.useSeparateSmtpCredentials) {
                                    Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                                        OutlinedTextField(
                                            value = state.smtpUsername,
                                            onValueChange = viewModel::updateSmtpUsername,
                                            label = { Text("SMTP username") },
                                            singleLine = true,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = state.smtpPassword,
                                            onValueChange = viewModel::updateSmtpPassword,
                                            label = { Text("SMTP password") },
                                            singleLine = true,
                                            shape = MaterialTheme.shapes.small,
                                            visualTransformation = if (smtpPasswordVisible) {
                                                VisualTransformation.None
                                            } else {
                                                PasswordVisualTransformation()
                                            },
                                            trailingIcon = {
                                                IconButton(onClick = { smtpPasswordVisible = !smtpPasswordVisible }) {
                                                    Icon(
                                                        imageVector = if (smtpPasswordVisible) {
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
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            OutlinedButton(
                                onClick = viewModel::testConnection,
                                enabled = !state.isTestingConnection && !state.isConnecting,
                                shape = CircleShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp),
                            ) {
                                if (state.isTestingConnection) {
                                    ExpressiveLoadingIndicator(size = 18.dp)
                                } else {
                                    Text("Test")
                                }
                            }

                            Button(
                                onClick = viewModel::connectManual,
                                enabled = !state.isConnecting && !state.isTestingConnection,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier
                                    .weight(1.6f)
                                    .height(50.dp),
                            ) {
                                if (state.isConnecting) {
                                    ExpressiveLoadingIndicator(
                                        size = 20.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                    Text("Connecting...")
                                } else {
                                    Text("Connect")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecuritySelectorRow(
    selected: Security,
    onSelect: (Security) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Security",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilterChip(
            selected = selected == Security.TLS,
            onClick = { onSelect(Security.TLS) },
            label = { Text("TLS / SSL") },
        )
        FilterChip(
            selected = selected == Security.START_TLS,
            onClick = { onSelect(Security.START_TLS) },
            label = { Text("STARTTLS") },
        )
    }
}
