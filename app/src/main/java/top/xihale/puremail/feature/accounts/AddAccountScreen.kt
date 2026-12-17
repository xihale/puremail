package top.xihale.puremail.feature.accounts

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator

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
    val providerDisplayName = stringResource(state.provider.displayNameRes)
    val resolvedError = state.errorText?.let { loc ->
        if (loc.args.isEmpty()) stringResource(loc.resId) else stringResource(loc.resId, *loc.args.toTypedArray())
    } ?: state.error
    val resolvedConnectionTest = state.connectionTestText?.let { loc ->
        if (loc.args.isEmpty()) stringResource(loc.resId) else stringResource(loc.resId, *loc.args.toTypedArray())
    } ?: state.connectionTestMessage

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
                        text = stringResource(R.string.account_add_provider_title, providerDisplayName),
                        style = MaterialTheme.typography.titleLarge,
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
                        label = { Text(stringResource(provider.displayNameRes)) },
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
                state.provider.credentialHintRes?.let { hintRes ->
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
                                text = stringResource(hintRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }

                // Error banner
                AnimatedVisibility(visible = resolvedError != null) {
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
                                text = resolvedError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                // Connection test / discovery success banner
                AnimatedVisibility(visible = resolvedConnectionTest != null) {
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
                                text = resolvedConnectionTest.orEmpty(),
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
                    label = { Text(stringResource(R.string.account_your_name_label)) },
                    placeholder = { Text(stringResource(R.string.account_your_name_placeholder)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = state.email,
                    onValueChange = viewModel::updateEmail,
                    label = { Text(stringResource(R.string.account_email_address_label)) },
                    placeholder = { Text(stringResource(R.string.account_email_address_placeholder)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                // OAuth primary action for OAuth-first providers (e.g. Microsoft) or discovered server OAuth
                val showPrimaryOAuth = (state.provider.supportsOAuth && !state.provider.defaultToAppPassword) ||
                    state.discoveredOAuthIssuer != null
                if (showPrimaryOAuth) {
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
                                stringResource(R.string.account_continue_with_provider, providerDisplayName)
                            } else {
                                stringResource(R.string.account_sign_in_server_oauth)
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
                                    stringResource(R.string.account_hide_manual_setup)
                                } else {
                                    stringResource(R.string.account_use_manual_setup)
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
                                    Text(stringResource(R.string.account_discovering_servers))
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoFixHigh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                    Text(stringResource(R.string.account_autodiscover_button))
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.password,
                            onValueChange = viewModel::updatePassword,
                            label = {
                                Text(
                                    stringResource(
                                        if (state.provider == EmailProvider.GOOGLE) {
                                            R.string.account_google_app_password_label
                                        } else {
                                            R.string.account_password_label
                                        },
                                    ),
                                )
                            },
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
                                        contentDescription = stringResource(
                                            if (passwordVisible) {
                                                R.string.account_hide_password_cd
                                            } else {
                                                R.string.account_show_password_cd
                                            },
                                        ),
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
                                    text = stringResource(R.string.account_incoming_imap),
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
                                        label = { Text(stringResource(R.string.account_imap_host_label)) },
                                        placeholder = { Text(stringResource(R.string.account_imap_host_placeholder)) },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = state.imapPort,
                                        onValueChange = viewModel::updateImapPort,
                                        label = { Text(stringResource(R.string.account_port_label)) },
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
                                    text = stringResource(R.string.account_outgoing_smtp),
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
                                        label = { Text(stringResource(R.string.account_smtp_host_label)) },
                                        placeholder = { Text(stringResource(R.string.account_smtp_host_placeholder)) },
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = state.smtpPort,
                                        onValueChange = viewModel::updateSmtpPort,
                                        label = { Text(stringResource(R.string.account_port_label)) },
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
                                    label = { Text(stringResource(R.string.account_username_optional_label)) },
                                    placeholder = {
                                        Text(
                                            state.email.ifBlank {
                                                stringResource(R.string.account_username_default_placeholder)
                                            },
                                        )
                                    },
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
                                        text = stringResource(R.string.account_separate_smtp_credentials),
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
                                            label = { Text(stringResource(R.string.account_smtp_username_label)) },
                                            singleLine = true,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = state.smtpPassword,
                                            onValueChange = viewModel::updateSmtpPassword,
                                            label = { Text(stringResource(R.string.account_smtp_password_label)) },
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
                                                        contentDescription = stringResource(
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
                                    Text(stringResource(R.string.account_test_button))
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
                                    Text(stringResource(R.string.account_connecting))
                                } else {
                                    Text(stringResource(R.string.account_connect_button))
                                }
                            }
                        }
                    }
                }

                // Subtle secondary OAuth option for App-Password-first providers (Google Workspace)
                if (state.provider.supportsOAuth && state.provider.defaultToAppPassword) {
                    TextButton(
                        onClick = viewModel::startOAuthSignIn,
                        enabled = !state.isConnecting && !state.isTestingConnection,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInBrowser,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                        Text(stringResource(R.string.account_use_google_oauth_instead))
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
            text = stringResource(R.string.account_security_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilterChip(
            selected = selected == Security.TLS,
            onClick = { onSelect(Security.TLS) },
            label = { Text(stringResource(R.string.account_security_tls)) },
        )
        FilterChip(
            selected = selected == Security.START_TLS,
            onClick = { onSelect(Security.START_TLS) },
            label = { Text(stringResource(R.string.account_security_starttls)) },
        )
    }
}
