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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator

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
 * Material Design 3 Expressive 2-step guided Add Account wizard:
 * - Step 1: Layered Provider Selection (Google 16-char App Password, QQ, 163, Microsoft, Fastmail, iCloud, Custom)
 * - Step 2: Guided Credentials with collapsible setup guide, elevated form card, and collapsible IMAP/SMTP settings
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
    var guideExpanded by rememberSaveable { mutableStateOf(true) }
    var advancedServersExpanded by rememberSaveable { mutableStateOf(false) }

    // System back on Step 2 returns cleanly to Step 1 Provider Selection before popping screen.
    BackHandler(enabled = currentStep == AddAccountStep.CREDENTIALS) {
        currentStep = AddAccountStep.PROVIDER_SELECTION
    }

    // Trigger Chrome Custom Tabs when an OAuth sign-in URL is generated.
    LaunchedEffect(state.pendingSignInRequest) {
        val request = state.pendingSignInRequest ?: return@LaunchedEffect
        viewModel.consumeSignInRequest()
        launchCustomTab(context, request.url)
    }

    // Complete OAuth callback delivered from MainActivity deep link.
    LaunchedEffect(oauthCallbackUrl) {
        val callback = oauthCallbackUrl ?: return@LaunchedEffect
        currentStep = AddAccountStep.CREDENTIALS
        onOAuthCallbackConsumed()
        viewModel.completeOAuthCallback(callback)
    }

    // Navigate forward once account creation succeeds.
    LaunchedEffect(state.addedAccount) {
        val added = state.addedAccount ?: return@LaunchedEffect
        onAccountAdded(added)
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val stepNumber = if (currentStep == AddAccountStep.PROVIDER_SELECTION) 1 else 2
    val progress by animateFloatAsState(
        targetValue = if (currentStep == AddAccountStep.PROVIDER_SELECTION) 0.5f else 1f,
        animationSpec = tween(durationMillis = 280),
        label = "add_account_step_progress",
    )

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
                        text = if (currentStep == AddAccountStep.PROVIDER_SELECTION) {
                            stringResource(R.string.onboarding_add_account_cta)
                        } else {
                            stringResource(
                                R.string.account_add_provider_title,
                                stringResource(state.provider.displayNameRes),
                            )
                        },
                        style = MaterialTheme.typography.titleLarge,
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
                actions = {
                    // 2-step progress indicator pill
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.padding(end = OpenMailboxSpacing.md),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.account_step_indicator, stepNumber),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(
                                progress = { progress },
                                strokeCap = StrokeCap.Round,
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .width(44.dp)
                                    .height(6.dp),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = currentStep,
            transitionSpec = {
                if (targetState == AddAccountStep.CREDENTIALS) {
                    (slideInHorizontally(tween(260)) { it / 3 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220)) { -it / 4 } + fadeOut(tween(180)))
                } else {
                    (slideInHorizontally(tween(260)) { -it / 3 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220)) { it / 4 } + fadeOut(tween(180)))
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
                        guideExpanded = provider == EmailProvider.GOOGLE
                        advancedServersExpanded = provider == EmailProvider.CUSTOM
                        currentStep = AddAccountStep.CREDENTIALS
                    },
                )

                AddAccountStep.CREDENTIALS -> GuidedCredentialsStep(
                    state = state,
                    passwordVisible = passwordVisible,
                    onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                    smtpPasswordVisible = smtpPasswordVisible,
                    onToggleSmtpPasswordVisible = { smtpPasswordVisible = !smtpPasswordVisible },
                    guideExpanded = guideExpanded,
                    onToggleGuideExpanded = { guideExpanded = !guideExpanded },
                    advancedServersExpanded = advancedServersExpanded,
                    onToggleAdvancedServers = { advancedServersExpanded = !advancedServersExpanded },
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
            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.account_step1_title),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.account_step1_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Layered tonal group container (surfaceContainerLow -> elevated surfaceContainerLowest cards)
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                presetProviders.forEach { provider ->
                    ElevatedProviderRowCard(
                        provider = provider,
                        badgeText = if (provider == EmailProvider.GOOGLE) {
                            stringResource(R.string.account_provider_google_badge)
                        } else {
                            null
                        },
                        onClick = { onChooseProvider(provider) },
                    )
                }
            }
        }

        // Distinct tonal accent card for Custom IMAP / SMTP
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .clickable { onChooseProvider(EmailProvider.CUSTOM) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(EmailProvider.CUSTOM.displayNameRes),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(EmailProvider.CUSTOM.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))
    }
}

@Composable
private fun ElevatedProviderRowCard(
    provider: EmailProvider,
    badgeText: String?,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(providerBadgeContainerColor(provider)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = providerIcon(provider),
                    contentDescription = null,
                    tint = providerBadgeContentColor(provider),
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(provider.displayNameRes),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (badgeText != null) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(provider.subtitleRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GuidedCredentialsStep(
    state: AddAccountUiState,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    smtpPasswordVisible: Boolean,
    onToggleSmtpPasswordVisible: () -> Unit,
    guideExpanded: Boolean,
    onToggleGuideExpanded: () -> Unit,
    advancedServersExpanded: Boolean,
    onToggleAdvancedServers: () -> Unit,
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
            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        // Selected Provider Header Pill
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.md, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(providerBadgeContainerColor(state.provider)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = providerIcon(state.provider),
                        contentDescription = null,
                        tint = providerBadgeContentColor(state.provider),
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = providerDisplayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(state.provider.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = onChangeProvider,
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.account_provider_change),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        // Collapsible Tonal Setup Guide Card
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onToggleGuideExpanded),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (state.provider == EmailProvider.GOOGLE) Icons.Rounded.Key else Icons.Rounded.HelpOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(
                        text = stringResource(
                            if (state.provider == EmailProvider.GOOGLE) {
                                R.string.account_google_guide_title
                            } else {
                                R.string.account_guide_title
                            },
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (guideExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }

                AnimatedVisibility(visible = guideExpanded) {
                    if (state.provider == EmailProvider.GOOGLE) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.account_google_guide_step1),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                text = stringResource(R.string.account_google_guide_step2),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                text = stringResource(R.string.account_google_guide_step3),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    } else {
                        state.provider.credentialHintRes?.let { hintRes ->
                            Text(
                                text = stringResource(hintRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }
        }

        // Error Banner
        AnimatedVisibility(visible = resolvedError != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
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

        // Connection Test / Discovery Success Banner
        AnimatedVisibility(visible = resolvedConnectionTest != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f),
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

        // Elevated Main Form Card (surfaceContainerLowest, 24.dp radius)
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = 1.dp,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = viewModel::updateDisplayName,
                    label = { Text(stringResource(R.string.account_your_name_label)) },
                    placeholder = { Text(stringResource(R.string.account_your_name_placeholder)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )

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

                // Credentials fields (shown by default for Google, QQ, 163, Fastmail, iCloud, Custom)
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
                            supportingText = if (state.provider == EmailProvider.GOOGLE) {
                                { Text(stringResource(R.string.account_google_app_password_helper)) }
                            } else {
                                null
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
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
        }

        // Collapsible Advanced Server Settings (IMAP / SMTP) Tonal Card
        AnimatedVisibility(visible = state.showManualServerFields) {
            val serverSummary = if (state.imapHost.isNotBlank() && state.smtpHost.isNotBlank()) {
                stringResource(
                    R.string.account_advanced_server_summary,
                    state.imapHost,
                    state.imapPort,
                    if (state.imapSecurity == Security.TLS) {
                        stringResource(R.string.account_security_tls)
                    } else {
                        stringResource(R.string.account_security_starttls)
                    },
                    state.smtpHost,
                    state.smtpPort,
                    if (state.smtpSecurity == Security.TLS) {
                        stringResource(R.string.account_security_tls)
                    } else {
                        stringResource(R.string.account_security_starttls)
                    },
                )
            } else {
                stringResource(R.string.account_advanced_server_unconfigured)
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .clickable(onClick = onToggleAdvancedServers)
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SettingsEthernet,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.account_advanced_server_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = serverSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = if (advancedServersExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    AnimatedVisibility(visible = advancedServersExpanded) {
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
                        }
                    }
                }
            }
        }

        // Primary Action Buttons
        AnimatedVisibility(visible = state.showManualServerFields) {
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
                        .height(52.dp),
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
                        Text(stringResource(R.string.account_connect_button))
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
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.errorContainer
    EmailProvider.QQ_MAIL -> MaterialTheme.colorScheme.primaryContainer
    EmailProvider.NETEASE_163 -> MaterialTheme.colorScheme.tertiaryContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.secondaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.tertiaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.secondaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.primary
}

@Composable
private fun providerBadgeContentColor(provider: EmailProvider): Color = when (provider) {
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.onErrorContainer
    EmailProvider.QQ_MAIL -> MaterialTheme.colorScheme.onPrimaryContainer
    EmailProvider.NETEASE_163 -> MaterialTheme.colorScheme.onTertiaryContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.onSecondaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.onTertiaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.onSecondaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.onPrimary
}
