package top.xihale.puremail.feature.accounts

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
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
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionItem

private enum class AddAccountStep {
    PROVIDER_SELECTION,
    CREDENTIALS,
}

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
 * Native Material Design 3 Expressive 2-step Add Account flow matching `SettingsScreen.kt` 1:1:
 * - Collapsing `LargeTopAppBar` + thin native `LinearProgressIndicator`
 * - Step 1: Authentic MD3 Expressive segmented list (`SectionCard` + `SectionItem`) directly on `surface`
 * - Step 2: Clean `surface` layout with `AssistChip`, native `OutlinedTextField`s, expandable `SectionCard`
 *   for Advanced settings, and native pill `Button` CTA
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
    var currentStep by rememberSaveable { mutableStateOf(AddAccountStep.PROVIDER_SELECTION) }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var smtpPasswordVisible by rememberSaveable { mutableStateOf(false) }
    var showGuideSheet by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = currentStep == AddAccountStep.CREDENTIALS) {
        currentStep = AddAccountStep.PROVIDER_SELECTION
    }

    LaunchedEffect(state.pendingSignInRequest) {
        val request = state.pendingSignInRequest ?: return@LaunchedEffect
        viewModel.consumeSignInRequest()
        launchCustomTab(context, request.url)
    }

    LaunchedEffect(oauthCallbackUrl) {
        val callback = oauthCallbackUrl ?: return@LaunchedEffect
        currentStep = AddAccountStep.CREDENTIALS
        onOAuthCallbackConsumed()
        viewModel.completeOAuthCallback(callback)
    }

    LaunchedEffect(state.addedAccount) {
        val added = state.addedAccount ?: return@LaunchedEffect
        onAccountAdded(added)
    }

    if (showGuideSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGuideSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl, vertical = OpenMailboxSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                Text(
                    text = stringResource(
                        if (state.provider == EmailProvider.GOOGLE) {
                            R.string.account_google_guide_title
                        } else {
                            state.provider.displayNameRes
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (state.provider == EmailProvider.GOOGLE) {
                    Text(
                        text = stringResource(R.string.account_google_guide_step1),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.account_google_guide_step2),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.account_google_guide_step3),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.provider.credentialHintRes?.let { hintRes ->
                        Text(
                            text = stringResource(hintRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val progress by animateFloatAsState(
        targetValue = if (currentStep == AddAccountStep.PROVIDER_SELECTION) 0.5f else 1f,
        animationSpec = tween(durationMillis = 260),
        label = "add_account_progress",
    )

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Column {
                LargeTopAppBar(
                    scrollBehavior = scrollBehavior,
                    title = {
                        Text(
                            text = if (currentStep == AddAccountStep.PROVIDER_SELECTION) {
                                stringResource(R.string.account_step1_title)
                            } else {
                                stringResource(state.provider.displayNameRes)
                            },
                            style = MaterialTheme.typography.headlineMedium,
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (currentStep == AddAccountStep.CREDENTIALS) {
                                    currentStep = AddAccountStep.PROVIDER_SELECTION
                                } else {
                                    onNavigateBack()
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.settings_back),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.largeTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                )
                LinearProgressIndicator(
                    progress = { progress },
                    strokeCap = StrokeCap.Round,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = currentStep,
            transitionSpec = {
                if (targetState == AddAccountStep.CREDENTIALS) {
                    (slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(200)) { -it / 4 } + fadeOut(tween(160)))
                } else {
                    (slideInHorizontally(tween(240)) { -it / 3 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(160)))
                }
            },
            label = "add_account_wizard_step",
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding(),
        ) { step ->
            when (step) {
                AddAccountStep.PROVIDER_SELECTION -> ProviderSelectionStep(
                    onChooseProvider = { provider ->
                        viewModel.selectProvider(provider)
                        advancedExpanded = provider == EmailProvider.CUSTOM
                        currentStep = AddAccountStep.CREDENTIALS
                    },
                )

                AddAccountStep.CREDENTIALS -> GuidedCredentialsStep(
                    state = state,
                    passwordVisible = passwordVisible,
                    onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                    smtpPasswordVisible = smtpPasswordVisible,
                    onToggleSmtpPasswordVisible = { smtpPasswordVisible = !smtpPasswordVisible },
                    advancedExpanded = advancedExpanded,
                    onToggleAdvanced = { advancedExpanded = !advancedExpanded },
                    onOpenGuide = { showGuideSheet = true },
                    onChangeProvider = { currentStep = AddAccountStep.PROVIDER_SELECTION },
                    viewModel = viewModel,
                )
            }
        }
    }
}

@Composable
private fun ProviderSelectionStep(
    onChooseProvider: (EmailProvider) -> Unit,
) {
    val presetProviders = listOf(
        EmailProvider.GOOGLE,
        EmailProvider.QQ_MAIL,
        EmailProvider.NETEASE_163,
        EmailProvider.MICROSOFT,
        EmailProvider.FASTMAIL,
        EmailProvider.ICLOUD,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = OpenMailboxSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
    ) {
        // Authentic PureMail MD3 Expressive segmented list (20.dp outer / 4.dp inner, 2.dp gap)
        SectionCard(
            itemCount = presetProviders.size,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) { index ->
            val provider = presetProviders[index]
            SectionItem(
                title = stringResource(provider.displayNameRes),
                icon = providerIcon(provider),
                iconContainerColor = providerBadgeContainerColor(provider),
                iconTint = providerBadgeContentColor(provider),
                onClick = { onChooseProvider(provider) },
            )
        }

        // Separate expressive tonal item for Custom IMAP / SMTP
        SectionCard(
            itemCount = 1,
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        ) {
            SectionItem(
                title = stringResource(EmailProvider.CUSTOM.displayNameRes),
                icon = Icons.Rounded.AutoFixHigh,
                iconContainerColor = MaterialTheme.colorScheme.primary,
                iconTint = MaterialTheme.colorScheme.onPrimary,
                onClick = { onChooseProvider(EmailProvider.CUSTOM) },
            )
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
    }
}

@Composable
private fun GuidedCredentialsStep(
    state: AddAccountUiState,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    smtpPasswordVisible: Boolean,
    onToggleSmtpPasswordVisible: () -> Unit,
    advancedExpanded: Boolean,
    onToggleAdvanced: () -> Unit,
    onOpenGuide: () -> Unit,
    onChangeProvider: () -> Unit,
    viewModel: AddAccountViewModel,
) {
    val providerDisplayName = stringResource(state.provider.displayNameRes)
    val resolvedError = state.errorText?.let { loc ->
        if (loc.args.isEmpty()) stringResource(loc.resId)
        else stringResource(loc.resId, *loc.args.toTypedArray())
    } ?: state.error
    val resolvedConnectionTest = state.connectionTestText?.let { loc ->
        if (loc.args.isEmpty()) stringResource(loc.resId)
        else stringResource(loc.resId, *loc.args.toTypedArray())
    } ?: state.connectionTestMessage

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = OpenMailboxSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        // Compact native MD3 AssistChip for switching provider
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = onChangeProvider,
                leadingIcon = {
                    Icon(
                        imageVector = providerIcon(state.provider),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = stringResource(R.string.account_provider_change),
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        text = "$providerDisplayName · ${stringResource(R.string.account_provider_change)}",
                    )
                },
            )
        }

        // Error Banner (only when present)
        AnimatedVisibility(visible = resolvedError != null) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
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

        // Connection Test Success Banner (only when present)
        AnimatedVisibility(visible = resolvedConnectionTest != null) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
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

        // Native MD3 form fields directly on `surface` (no nested card wrapper)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            OutlinedTextField(
                value = state.email,
                onValueChange = viewModel::updateEmail,
                label = { Text(stringResource(R.string.account_email_address_label)) },
                placeholder = { Text(stringResource(R.string.account_email_address_placeholder)) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            // OAuth primary action for OAuth-first providers (Microsoft) or discovered OAuth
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
                        onClick = { viewModel.setShowManualServerFields(!state.showManualServerFields) },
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
                        label = { Text(stringResource(R.string.account_auth_type_password)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        visualTransformation = if (passwordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onTogglePasswordVisible) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = if (passwordVisible) {
                                            stringResource(R.string.account_hide_password_cd)
                                        } else {
                                            stringResource(R.string.account_show_password_cd)
                                        },
                                    )
                                }
                                if (state.provider.credentialHintRes != null) {
                                    IconButton(onClick = onOpenGuide) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                                            contentDescription = stringResource(R.string.account_guide_title),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Standard PureMail MD3 segmented SectionCard for Advanced settings
        AnimatedVisibility(visible = state.showManualServerFields) {
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SectionItem(
                        title = stringResource(R.string.account_advanced_server_title),
                        icon = Icons.Rounded.Tune,
                        onClick = onToggleAdvanced,
                        trailing = {
                            Icon(
                                imageVector = if (advancedExpanded) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )

                    AnimatedVisibility(visible = advancedExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = OpenMailboxSpacing.lg,
                                    end = OpenMailboxSpacing.lg,
                                    bottom = OpenMailboxSpacing.lg,
                                ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            OutlinedTextField(
                                value = state.displayName,
                                onValueChange = viewModel::updateDisplayName,
                                label = { Text(stringResource(R.string.account_your_name_label)) },
                                placeholder = { Text(stringResource(R.string.account_your_name_placeholder)) },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = state.username,
                                onValueChange = viewModel::updateUsername,
                                label = { Text(stringResource(R.string.account_username_optional_label)) },
                                placeholder = { Text(state.email.ifBlank { stringResource(R.string.account_username_default_placeholder) }) },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Text(
                                text = stringResource(R.string.account_incoming_imap),
                                style = MaterialTheme.typography.labelLarge,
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
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.weight(2.2f),
                                )
                                OutlinedTextField(
                                    value = state.imapPort,
                                    onValueChange = viewModel::updateImapPort,
                                    label = { Text(stringResource(R.string.account_port_label)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            SecuritySelectorRow(
                                selected = state.imapSecurity,
                                onSelect = viewModel::updateImapSecurity,
                            )

                            Text(
                                text = stringResource(R.string.account_outgoing_smtp),
                                style = MaterialTheme.typography.labelLarge,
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
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.weight(2.2f),
                                )
                                OutlinedTextField(
                                    value = state.smtpPort,
                                    onValueChange = viewModel::updateSmtpPort,
                                    label = { Text(stringResource(R.string.account_port_label)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            SecuritySelectorRow(
                                selected = state.smtpSecurity,
                                onSelect = viewModel::updateSmtpSecurity,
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
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = state.smtpPassword,
                                        onValueChange = viewModel::updateSmtpPassword,
                                        label = { Text(stringResource(R.string.account_smtp_password_label)) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(16.dp),
                                        visualTransformation = if (smtpPasswordVisible) {
                                            VisualTransformation.None
                                        } else {
                                            PasswordVisualTransformation()
                                        },
                                        trailingIcon = {
                                            IconButton(onClick = onToggleSmtpPasswordVisible) {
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
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = viewModel::testConnection,
                                enabled = !state.isTestingConnection && !state.isConnecting,
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.isTestingConnection) {
                                    ExpressiveLoadingIndicator(size = 18.dp)
                                } else {
                                    Text(stringResource(R.string.account_test_button))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Native MD3 full-width pill Connect CTA
        AnimatedVisibility(visible = state.showManualServerFields) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
            ) {
                Button(
                    onClick = viewModel::connectManual,
                    enabled = !state.isConnecting && !state.isTestingConnection,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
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
                        Text(stringResource(R.string.account_connecting))
                    } else {
                        Text(
                            text = stringResource(R.string.account_connect_button),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (state.provider.supportsOAuth && state.provider.defaultToAppPassword) {
                    TextButton(
                        onClick = viewModel::startOAuthSignIn,
                        enabled = !state.isConnecting && !state.isTestingConnection,
                    ) {
                        Text(
                            text = stringResource(R.string.account_use_google_oauth_instead),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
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

private fun providerIcon(provider: EmailProvider): ImageVector = when (provider) {
    EmailProvider.GOOGLE -> Icons.Rounded.Mail
    EmailProvider.QQ_MAIL -> Icons.Rounded.Forum
    EmailProvider.NETEASE_163 -> Icons.Rounded.AlternateEmail
    EmailProvider.MICROSOFT -> Icons.Rounded.WorkOutline
    EmailProvider.FASTMAIL -> Icons.Rounded.Speed
    EmailProvider.ICLOUD -> Icons.Rounded.Cloud
    EmailProvider.CUSTOM -> Icons.Rounded.Dns
}

@Composable
private fun providerBadgeContainerColor(provider: EmailProvider): Color = when (provider) {
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.primaryContainer
    EmailProvider.QQ_MAIL -> MaterialTheme.colorScheme.secondaryContainer
    EmailProvider.NETEASE_163 -> MaterialTheme.colorScheme.tertiaryContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.primaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.secondaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.tertiaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.primary
}

@Composable
private fun providerBadgeContentColor(provider: EmailProvider): Color = when (provider) {
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.onPrimaryContainer
    EmailProvider.QQ_MAIL -> MaterialTheme.colorScheme.onSecondaryContainer
    EmailProvider.NETEASE_163 -> MaterialTheme.colorScheme.onTertiaryContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.onPrimaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.onSecondaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.onTertiaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.onPrimary
}
