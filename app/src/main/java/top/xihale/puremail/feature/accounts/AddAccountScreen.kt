package top.xihale.puremail.feature.accounts

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.navigation.RouteLaunchState
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.segmentedItemShape
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationeryPrimaryButton
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.iconRes
import top.xihale.puremail.ui.components.politeLiveRegion
import top.xihale.puremail.ui.components.rememberSyncedTextFieldState
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.components.toKeyboardActionHandler
import top.xihale.puremail.ui.icons.AutoFixHigh
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.HelpOutline
import top.xihale.puremail.ui.icons.OpenInBrowser
import top.xihale.puremail.ui.icons.OpenInNew
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.ui.motion.PureMailMotion

private val PrimaryActionShape = CircleShape

/**
 * Launches a URL in Android Chrome Custom Tabs, falling back to a standard VIEW intent
 * if no Custom Tabs provider is installed.
 */
fun launchCustomTab(
    context: Context,
    url: String,
) {
    val uri = url.toUri()
    runCatching {
        val customTabsIntent =
            CustomTabsIntent
                .Builder()
                .setShowTitle(true)
                .build()
        customTabsIntent.launchUrl(context, uri)
    }.onFailure {
        val fallback =
            Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching { context.startActivity(fallback) }
    }
}

internal data class AddAccountFormCallbacks(
    val onUpdateEmail: (String) -> Unit = {},
    val onUpdatePassword: (String) -> Unit = {},
    val onUpdateDisplayName: (String) -> Unit = {},
    val onUpdateUsername: (String) -> Unit = {},
    val onUpdateImapHost: (String) -> Unit = {},
    val onUpdateImapPort: (String) -> Unit = {},
    val onUpdateImapSecurity: (Security) -> Unit = {},
    val onUpdateSmtpHost: (String) -> Unit = {},
    val onUpdateSmtpPort: (String) -> Unit = {},
    val onUpdateSmtpSecurity: (Security) -> Unit = {},
    val onSetUseSeparateSmtpCredentials: (Boolean) -> Unit = {},
    val onUpdateSmtpUsername: (String) -> Unit = {},
    val onUpdateSmtpPassword: (String) -> Unit = {},
    val onDiscoverServers: () -> Unit = {},
    val onTestConnection: () -> Unit = {},
    val onConnectManual: () -> Unit = {},
    val onStartOAuthSignIn: () -> Unit = {},
    val onSetShowManualServerFields: (Boolean) -> Unit = {},
    val onSwitchToAppPasswordFallback: () -> Unit = {},
)

/**
 * Step 1 of the Add Account flow, hosted in its own `RouteActivity` so navigation uses
 * Android's native WindowManager / MD3 predictive back transition.
 */
@Composable
fun AddAccountProviderScreen(
    onNavigateBack: () -> Unit,
    onSelectProvider: (EmailProvider) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
        ) {
            EditorialStepHeader(
                stepNumber = 1,
                backProgress = 0f,
                onBack = onNavigateBack,
            )
            EditorialBentoProviderStep(onChooseProvider = onSelectProvider)
        }
    }
}

/**
 * Step 2 of the Add Account flow, hosted in its own `RouteActivity` so returning to Step 1
 * uses Android's genuine native WindowManager / MD3 predictive back animation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountCredentialsScreen(
    mailRepository: MailRepository,
    onNavigateBack: () -> Unit,
    onAccountAdded: (Account) -> Unit,
    modifier: Modifier = Modifier,
    initialProvider: EmailProvider = EmailProvider.GOOGLE,
    oauthCallbackUrl: String? = null,
    onOAuthCallbackConsumed: () -> Unit = {},
    viewModel: AddAccountViewModel =
        viewModel(
            factory = AddAccountViewModel.factory(mailRepository, initialProvider),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var smtpPasswordVisible by rememberSaveable { mutableStateOf(false) }
    var showGuideSheet by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(initialProvider == EmailProvider.CUSTOM) }

    LaunchedEffect(state.pendingSignInRequest) {
        val request = state.pendingSignInRequest ?: return@LaunchedEffect
        viewModel.consumeSignInRequest()
        launchCustomTab(context, request.url)
    }

    LaunchedEffect(oauthCallbackUrl) {
        val callback = oauthCallbackUrl ?: return@LaunchedEffect
        RouteLaunchState.pendingOAuthProviderName = null
        RouteLaunchState.pendingOAuthReturnToCaller = false
        onOAuthCallbackConsumed()
        viewModel.completeOAuthCallback(callback)
    }

    LaunchedEffect(state.addedAccount) {
        val added = state.addedAccount ?: return@LaunchedEffect
        onAccountAdded(added)
    }

    if (showGuideSheet) {
        ProviderHelpBottomSheet(
            provider = state.provider,
            onDismiss = { showGuideSheet = false },
            onOpenUrl = { url ->
                runCatching { uriHandler.openUri(url) }
                    .onFailure { launchCustomTab(context, url) }
            },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            EditorialStepHeader(
                stepNumber = 2,
                backProgress = 0f,
                onBack = onNavigateBack,
            )
            EditorialCredentialsStep(
                state = state,
                passwordVisible = passwordVisible,
                onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                smtpPasswordVisible = smtpPasswordVisible,
                onToggleSmtpPasswordVisible = { smtpPasswordVisible = !smtpPasswordVisible },
                advancedExpanded = advancedExpanded,
                onToggleAdvanced = { advancedExpanded = !advancedExpanded },
                onOpenGuide = { showGuideSheet = true },
                onChangeProvider = onNavigateBack,
                callbacks =
                    AddAccountFormCallbacks(
                        onUpdateEmail = viewModel::updateEmail,
                        onUpdatePassword = viewModel::updatePassword,
                        onUpdateDisplayName = viewModel::updateDisplayName,
                        onUpdateUsername = viewModel::updateUsername,
                        onUpdateImapHost = viewModel::updateImapHost,
                        onUpdateImapPort = viewModel::updateImapPort,
                        onUpdateImapSecurity = viewModel::updateImapSecurity,
                        onUpdateSmtpHost = viewModel::updateSmtpHost,
                        onUpdateSmtpPort = viewModel::updateSmtpPort,
                        onUpdateSmtpSecurity = viewModel::updateSmtpSecurity,
                        onSetUseSeparateSmtpCredentials = viewModel::setUseSeparateSmtpCredentials,
                        onUpdateSmtpUsername = viewModel::updateSmtpUsername,
                        onUpdateSmtpPassword = viewModel::updateSmtpPassword,
                        onDiscoverServers = viewModel::discoverServers,
                        onTestConnection = viewModel::testConnection,
                        onConnectManual = viewModel::connectManual,
                        onStartOAuthSignIn = viewModel::startOAuthSignIn,
                        onSetShowManualServerFields = viewModel::setShowManualServerFields,
                        onSwitchToAppPasswordFallback = viewModel::switchToAppPasswordFallback,
                    ),
            )
        }
    }
}

@Composable
internal fun EditorialStepHeader(
    stepNumber: Int,
    backProgress: Float,
    onBack: () -> Unit,
) {
    val displayedStep = if (stepNumber == 2 && backProgress > 0.5f) 1 else stepNumber
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 24.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.settings_back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }

        Text(
            text = stringResource(R.string.account_step_editorial, displayedStep),
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.5.sp,
                    letterSpacing = 1.8.sp,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.Medium,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        )
    }
}

private data class ProviderRowSpec(
    val provider: EmailProvider,
    val labelRes: Int,
    val domain: String,
)

@Composable
internal fun EditorialBentoProviderStep(onChooseProvider: (EmailProvider) -> Unit) {
    val providers =
        remember {
            listOf(
                ProviderRowSpec(EmailProvider.GOOGLE, EmailProvider.GOOGLE.displayNameRes, "gmail.com"),
                ProviderRowSpec(EmailProvider.QQ_MAIL, EmailProvider.QQ_MAIL.displayNameRes, "qq.com"),
                ProviderRowSpec(EmailProvider.NETEASE_163, R.string.account_provider_netease163_short, "163.com"),
                ProviderRowSpec(EmailProvider.MICROSOFT, EmailProvider.MICROSOFT.displayNameRes, "outlook.com"),
                ProviderRowSpec(EmailProvider.FASTMAIL, EmailProvider.FASTMAIL.displayNameRes, "fastmail.com"),
                ProviderRowSpec(EmailProvider.ICLOUD, R.string.account_provider_icloud_short, "icloud.com"),
            )
        }
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
    ) {
        Text(
            text = stringResource(R.string.account_step1_title),
            style =
                MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.6).sp,
                ),
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))

        // Unified segmented paper list — zero inner dividers
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
        ) {
            providers.forEachIndexed { index, spec ->
                val itemShape = segmentedItemShape(index, providers.size)
                Surface(
                    shape = itemShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(itemShape),
                ) {
                    ProviderListRow(
                        iconRes = spec.provider.iconRes(),
                        label = stringResource(spec.labelRes),
                        domain = spec.domain,
                        onClick = { onChooseProvider(spec.provider) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))

        // Quiet secondary Custom IMAP / SMTP card
        Surface(
            shape = StationeryTileShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(StationeryTileShape)
                    .clickable { onChooseProvider(EmailProvider.CUSTOM) },
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier.size(26.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(EmailProvider.CUSTOM.iconRes()),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = stringResource(EmailProvider.CUSTOM.displayNameRes),
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(EmailProvider.CUSTOM.subtitleRes),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.34f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
    }
}

@Composable
private fun ProviderListRow(
    @DrawableRes iconRes: Int,
    label: String,
    domain: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f),
                modifier = Modifier.size(19.dp),
            )
        }
        Text(
            text = label,
            style =
                MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = domain,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            maxLines = 1,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f),
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
internal fun EditorialCredentialsStep(
    state: AddAccountUiState,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    smtpPasswordVisible: Boolean,
    onToggleSmtpPasswordVisible: () -> Unit,
    advancedExpanded: Boolean,
    onToggleAdvanced: () -> Unit,
    onOpenGuide: () -> Unit,
    onChangeProvider: () -> Unit,
    callbacks: AddAccountFormCallbacks,
) {
    val providerDisplayName = stringResource(state.provider.displayNameRes)
    val resolvedError =
        state.errorText?.let { loc ->
            if (loc.args.isEmpty()) {
                stringResource(loc.resId)
            } else {
                stringResource(loc.resId, *loc.args.toTypedArray())
            }
        } ?: state.error
    val resolvedConnectionTest =
        state.connectionTestText?.let { loc ->
            if (loc.args.isEmpty()) {
                stringResource(loc.resId)
            } else {
                stringResource(loc.resId, *loc.args.toTypedArray())
            }
        } ?: state.connectionTestMessage

    val showPrimaryOAuth =
        (state.provider.supportsOAuth && !state.provider.defaultToAppPassword) ||
            state.discoveredOAuthIssuer != null
    val scrollState = rememberScrollState()
    val dockTopHairline =
        MaterialTheme.colorScheme.onSurface.copy(
            alpha = if (scrollState.canScrollForward) 0.08f else 0f,
        )

    val serverSummary =
        if (state.imapHost.isNotBlank()) {
            "${state.imapHost} · ${state.imapPort} · ${state.imapSecurity.name}"
        } else {
            stringResource(R.string.account_advanced_server_unconfigured)
        }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scrollState)
                    .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Calm provider header with neutral machined badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = StationeryIconBadgeShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(state.provider.iconRes()),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = providerDisplayName,
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.4).sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(state.provider.subtitleRes),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onChangeProvider,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.account_provider_change),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Error Banner
            AnimatedVisibility(
                visible = resolvedError != null,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                val showGoogleAppPasswordFallback =
                    state.provider == EmailProvider.GOOGLE &&
                        state.isOAuthError &&
                        !state.showManualServerFields
                Surface(
                    shape = StationeryInputShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier =
                            Modifier.padding(
                                start = 14.dp,
                                end = 14.dp,
                                top = 12.dp,
                                bottom = if (showGoogleAppPasswordFallback) 4.dp else 12.dp,
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = resolvedError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        if (showGoogleAppPasswordFallback) {
                            TextButton(
                                onClick = callbacks.onSwitchToAppPasswordFallback,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                modifier = Modifier.padding(start = 28.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.account_switch_to_app_password),
                                    style =
                                        MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
            }

            // Per-stage Connection Diagnostic Card
            AnimatedVisibility(
                visible = state.connectionDiagnostics != null,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                state.connectionDiagnostics?.let { diagnostics ->
                    ConnectionDiagnosticsCard(diagnostics = diagnostics)
                }
            }

            // Discovery Success Banner (shown only when auto-discovery succeeds without diagnostics)
            AnimatedVisibility(
                visible = state.connectionDiagnostics == null && resolvedConnectionTest != null,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                Surface(
                    shape = StationeryInputShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = resolvedConnectionTest.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }

            // Primary segmented credentials group — zero inner dividers
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
                ) {
                    val fieldCount = if (state.showManualServerFields) 2 else 1
                    Surface(
                        shape = segmentedItemShape(0, fieldCount),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = thingsPaperBorder(),
                        shadowElevation = thingsPaperShadowElevation(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        GroupedInputRow(
                            label = stringResource(R.string.account_email_address_label),
                            value = state.email,
                            onValueChange = callbacks.onUpdateEmail,
                            placeholder = stringResource(R.string.account_email_address_placeholder),
                            keyboardOptions =
                                KeyboardOptions(
                                    keyboardType = KeyboardType.Email,
                                    imeAction = if (state.showManualServerFields) ImeAction.Next else ImeAction.Done,
                                ),
                        )
                    }

                    if (state.showManualServerFields) {
                        Surface(
                            shape = segmentedItemShape(1, fieldCount),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = thingsPaperBorder(),
                            shadowElevation = thingsPaperShadowElevation(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            GroupedInputRow(
                                label = stringResource(R.string.account_auth_type_password),
                                value = state.password,
                                onValueChange = callbacks.onUpdatePassword,
                                placeholder = "••••••••",
                                obfuscationMode =
                                    if (passwordVisible) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.Hidden
                                    },
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                keyboardActions =
                                    KeyboardActions(
                                        onDone = {
                                            if (!state.isBusy && state.email.isNotBlank() && state.password.isNotBlank()) {
                                                callbacks.onConnectManual()
                                            }
                                        },
                                    ),
                                trailing = {
                                    StationeryIconButton(
                                        onClick = onTogglePasswordVisible,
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
                                        iconSize = 19.dp,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    )
                                },
                            )
                        }
                    }
                }

                if (state.showManualServerFields && state.provider.credentialHintRes != null) {
                    Row(
                        modifier =
                            Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .clickable(onClick = onOpenGuide)
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.account_guide_title),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // OAuth info strip when OAuth-first and manual fields hidden
            AnimatedVisibility(
                visible = showPrimaryOAuth && !state.showManualServerFields,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInBrowser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text =
                            stringResource(
                                state.provider.oauthHintRes
                                    ?: state.provider.credentialHintRes
                                    ?: R.string.account_provider_microsoft_hint,
                            ),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Auto-discover row for Custom IMAP / SMTP
            if (state.showManualServerFields && state.provider == EmailProvider.CUSTOM) {
                Surface(
                    shape = StationeryTileShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(StationeryTileShape)
                            .clickable(enabled = !state.isBusy && state.email.isNotBlank()) {
                                callbacks.onDiscoverServers()
                            },
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (state.isDiscovering) {
                            ExpressiveLoadingIndicator(size = 16.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.account_discovering_servers),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AutoFixHigh,
                                contentDescription = null,
                                tint =
                                    MaterialTheme.colorScheme.onSurface.copy(
                                        alpha = if (state.email.isNotBlank()) 0.9f else 0.38f,
                                    ),
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.account_autodiscover_button),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                color =
                                    MaterialTheme.colorScheme.onSurface.copy(
                                        alpha = if (state.email.isNotBlank()) 0.9f else 0.38f,
                                    ),
                            )
                        }
                    }
                }
            }

            // Tonal grouped Advanced Settings card — zero inner dividers
            if (state.showManualServerFields) {
                val fieldBg = MaterialTheme.colorScheme.surfaceContainer
                Surface(
                    shape = StationeryTileShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onToggleAdvanced)
                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.account_advanced_server_title),
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = serverSummary,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 12.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector =
                                    if (advancedExpanded) {
                                        Icons.Rounded.ExpandLess
                                    } else {
                                        Icons.Rounded.ExpandMore
                                    },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        AnimatedVisibility(
                            visible = advancedExpanded,
                            enter = PureMailMotion.expandEnter(),
                            exit = PureMailMotion.shrinkExit(),
                        ) {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            start = OpenMailboxSpacing.md,
                                            end = OpenMailboxSpacing.md,
                                            bottom = OpenMailboxSpacing.md,
                                        ),
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                            ) {
                                // Identity group
                                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                    Surface(shape = segmentedItemShape(0, 2), color = fieldBg) {
                                        GroupedInputRow(
                                            label = stringResource(R.string.account_your_name_label),
                                            value = state.displayName,
                                            onValueChange = callbacks.onUpdateDisplayName,
                                            placeholder = stringResource(R.string.account_your_name_placeholder),
                                        )
                                    }
                                    Surface(shape = segmentedItemShape(1, 2), color = fieldBg) {
                                        GroupedInputRow(
                                            label = stringResource(R.string.account_username_optional_label),
                                            value = state.username,
                                            onValueChange = callbacks.onUpdateUsername,
                                            placeholder =
                                                state.email.ifBlank {
                                                    stringResource(R.string.account_username_default_placeholder)
                                                },
                                        )
                                    }
                                }

                                // IMAP section
                                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                    SectionMiniHeader(stringResource(R.string.account_incoming_imap))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
                                    ) {
                                        Surface(
                                            shape = segmentedItemShape(0, 2),
                                            color = fieldBg,
                                            modifier = Modifier.weight(2.2f),
                                        ) {
                                            GroupedInputRow(
                                                label = stringResource(R.string.account_imap_host_label),
                                                value = state.imapHost,
                                                onValueChange = callbacks.onUpdateImapHost,
                                                placeholder = stringResource(R.string.account_imap_host_placeholder),
                                            )
                                        }
                                        Surface(
                                            shape = segmentedItemShape(0, 2),
                                            color = fieldBg,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            GroupedInputRow(
                                                label = stringResource(R.string.account_port_label),
                                                value = state.imapPort,
                                                onValueChange = callbacks.onUpdateImapPort,
                                                placeholder = "993",
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            )
                                        }
                                    }
                                    Surface(shape = segmentedItemShape(1, 2), color = fieldBg) {
                                        SecuritySelectorRow(
                                            selected = state.imapSecurity,
                                            onSelect = callbacks.onUpdateImapSecurity,
                                        )
                                    }
                                }

                                // SMTP section
                                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                    SectionMiniHeader(stringResource(R.string.account_outgoing_smtp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
                                    ) {
                                        Surface(
                                            shape = segmentedItemShape(0, 2),
                                            color = fieldBg,
                                            modifier = Modifier.weight(2.2f),
                                        ) {
                                            GroupedInputRow(
                                                label = stringResource(R.string.account_smtp_host_label),
                                                value = state.smtpHost,
                                                onValueChange = callbacks.onUpdateSmtpHost,
                                                placeholder = stringResource(R.string.account_smtp_host_placeholder),
                                            )
                                        }
                                        Surface(
                                            shape = segmentedItemShape(0, 2),
                                            color = fieldBg,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            GroupedInputRow(
                                                label = stringResource(R.string.account_port_label),
                                                value = state.smtpPort,
                                                onValueChange = callbacks.onUpdateSmtpPort,
                                                placeholder = "465",
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            )
                                        }
                                    }
                                    Surface(shape = segmentedItemShape(1, 2), color = fieldBg) {
                                        SecuritySelectorRow(
                                            selected = state.smtpSecurity,
                                            onSelect = callbacks.onUpdateSmtpSecurity,
                                        )
                                    }
                                }

                                // Separate SMTP credentials group
                                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap)) {
                                    val smtpCount = if (state.useSeparateSmtpCredentials) 3 else 1
                                    Surface(shape = segmentedItemShape(0, smtpCount), color = fieldBg) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.account_separate_smtp_credentials),
                                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                            Switch(
                                                checked = state.useSeparateSmtpCredentials,
                                                onCheckedChange = callbacks.onSetUseSeparateSmtpCredentials,
                                            )
                                        }
                                    }

                                    AnimatedVisibility(
                                        visible = state.useSeparateSmtpCredentials,
                                        enter = PureMailMotion.expandEnter(),
                                        exit = PureMailMotion.shrinkExit(),
                                    ) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
                                        ) {
                                            Surface(shape = segmentedItemShape(1, 3), color = fieldBg) {
                                                GroupedInputRow(
                                                    label = stringResource(R.string.account_smtp_username_label),
                                                    value = state.smtpUsername,
                                                    onValueChange = callbacks.onUpdateSmtpUsername,
                                                    placeholder = state.email.ifBlank { "name@example.com" },
                                                )
                                            }
                                            Surface(shape = segmentedItemShape(2, 3), color = fieldBg) {
                                                GroupedInputRow(
                                                    label = stringResource(R.string.account_smtp_password_label),
                                                    value = state.smtpPassword,
                                                    onValueChange = callbacks.onUpdateSmtpPassword,
                                                    placeholder = "••••••••",
                                                    obfuscationMode =
                                                        if (smtpPasswordVisible) {
                                                            TextObfuscationMode.Visible
                                                        } else {
                                                            TextObfuscationMode.Hidden
                                                        },
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                                    trailing = {
                                                        StationeryIconButton(
                                                            onClick = onToggleSmtpPasswordVisible,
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
                                                            iconSize = 19.dp,
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                                        )
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    shape = StationeryInputShape,
                                    color = fieldBg,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(StationeryInputShape)
                                            .clickable(enabled = !state.isBusy) {
                                                callbacks.onTestConnection()
                                            },
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(48.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (state.isTestingConnection) {
                                            ExpressiveLoadingIndicator(size = 17.dp)
                                        } else {
                                            Text(
                                                text = stringResource(R.string.account_test_button),
                                                style =
                                                    MaterialTheme.typography.labelLarge.copy(
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Anchored crisp bottom action dock
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawLine(
                            color = dockTopHairline,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, 0f),
                            strokeWidth = 0.5.dp.toPx(),
                        )
                    }.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val dockActions = resolveCredentialsDockActions(state)
            when (dockActions.primary) {
                CredentialsDockPrimaryAction.PROVIDER_OAUTH,
                CredentialsDockPrimaryAction.SERVER_OAUTH,
                -> {
                    StationeryPrimaryButton(
                        onClick = callbacks.onStartOAuthSignIn,
                        enabled = !state.isBusy,
                        shape = PrimaryActionShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                    ) {
                        if (state.isConnecting) {
                            ExpressiveLoadingIndicator(size = 18.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.OpenInBrowser,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text =
                                if (dockActions.primary == CredentialsDockPrimaryAction.PROVIDER_OAUTH) {
                                    stringResource(R.string.account_continue_with_provider, providerDisplayName)
                                } else {
                                    stringResource(R.string.account_sign_in_server_oauth)
                                },
                            style =
                                MaterialTheme.typography.titleSmall.copy(
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                        )
                    }
                }

                CredentialsDockPrimaryAction.MANUAL_CONNECT -> {
                    StationeryPrimaryButton(
                        onClick = callbacks.onConnectManual,
                        enabled = !state.isBusy,
                        shape = PrimaryActionShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                    ) {
                        if (state.isConnecting) {
                            ExpressiveLoadingIndicator(size = 18.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.account_connecting),
                                style =
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.account_connect_button),
                                style =
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                            )
                        }
                    }
                }
            }

            when (dockActions.secondary) {
                CredentialsDockSecondaryAction.SHOW_APP_PASSWORD_FALLBACK -> {
                    TextButton(
                        onClick = { callbacks.onSetShowManualServerFields(true) },
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_use_app_password),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CredentialsDockSecondaryAction.SHOW_MANUAL_SETUP -> {
                    TextButton(
                        onClick = { callbacks.onSetShowManualServerFields(true) },
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_use_manual_setup),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CredentialsDockSecondaryAction.MANUAL_CONNECT -> {
                    TextButton(
                        onClick = callbacks.onConnectManual,
                        enabled = !state.isBusy,
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_connect_button),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CredentialsDockSecondaryAction.USE_GOOGLE_OAUTH_INSTEAD -> {
                    TextButton(
                        onClick = callbacks.onStartOAuthSignIn,
                        enabled = !state.isBusy,
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_use_google_oauth_instead),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CredentialsDockSecondaryAction.BACK_TO_GOOGLE_OAUTH -> {
                    TextButton(
                        onClick = { callbacks.onSetShowManualServerFields(false) },
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_back_to_google_oauth),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CredentialsDockSecondaryAction.HIDE_MANUAL_SETUP -> {
                    TextButton(
                        onClick = { callbacks.onSetShowManualServerFields(false) },
                        shape = PrimaryActionShape,
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.account_hide_manual_setup),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                null -> {
                    Unit
                }
            }
        }
    }
}

internal enum class CredentialsDockPrimaryAction {
    PROVIDER_OAUTH,
    SERVER_OAUTH,
    MANUAL_CONNECT,
}

internal enum class CredentialsDockSecondaryAction {
    SHOW_APP_PASSWORD_FALLBACK,
    SHOW_MANUAL_SETUP,
    MANUAL_CONNECT,
    USE_GOOGLE_OAUTH_INSTEAD,
    BACK_TO_GOOGLE_OAUTH,
    HIDE_MANUAL_SETUP,
}

internal data class CredentialsDockActions(
    val primary: CredentialsDockPrimaryAction,
    val secondary: CredentialsDockSecondaryAction?,
)

internal fun resolveCredentialsDockActions(state: AddAccountUiState): CredentialsDockActions {
    if (state.provider.supportsOAuth && !state.provider.defaultToAppPassword && !state.showManualServerFields) {
        val secondary =
            if (state.provider == EmailProvider.GOOGLE) {
                CredentialsDockSecondaryAction.SHOW_APP_PASSWORD_FALLBACK
            } else {
                CredentialsDockSecondaryAction.SHOW_MANUAL_SETUP
            }
        return CredentialsDockActions(
            primary = CredentialsDockPrimaryAction.PROVIDER_OAUTH,
            secondary = secondary,
        )
    }

    if (!state.provider.supportsOAuth && state.discoveredOAuthIssuer != null) {
        return CredentialsDockActions(
            primary = CredentialsDockPrimaryAction.SERVER_OAUTH,
            secondary =
                if (state.showManualServerFields) {
                    CredentialsDockSecondaryAction.MANUAL_CONNECT
                } else {
                    null
                },
        )
    }

    val secondary =
        when {
            state.provider.supportsOAuth && state.provider.defaultToAppPassword -> {
                CredentialsDockSecondaryAction.USE_GOOGLE_OAUTH_INSTEAD
            }

            state.provider.supportsOAuth && !state.provider.defaultToAppPassword && state.provider == EmailProvider.GOOGLE -> {
                CredentialsDockSecondaryAction.BACK_TO_GOOGLE_OAUTH
            }

            state.provider.supportsOAuth && !state.provider.defaultToAppPassword -> {
                CredentialsDockSecondaryAction.HIDE_MANUAL_SETUP
            }

            else -> {
                null
            }
        }
    return CredentialsDockActions(
        primary = CredentialsDockPrimaryAction.MANUAL_CONNECT,
        secondary = secondary,
    )
}

@Composable
private fun SectionMiniHeader(title: String) {
    Text(
        text = title,
        style =
            MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        modifier = Modifier.padding(start = OpenMailboxSpacing.xs, end = OpenMailboxSpacing.xs, bottom = 2.dp),
    )
}

@Composable
private fun GroupedInputRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    obfuscationMode: TextObfuscationMode? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val fieldState = rememberSyncedTextFieldState(value, onValueChange)
    val focusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }
    val onKeyboardAction =
        remember(keyboardOptions, keyboardActions) {
            keyboardActions.toKeyboardActionHandler(keyboardOptions)
        }
    val textStyle =
        MaterialTheme.typography.bodyLarge.copy(
            fontSize = 15.5.sp,
            color = scheme.onSurface,
            fontFeatureSettings = if (keyboardOptions.keyboardType == KeyboardType.Number) "tnum" else null,
        )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = StationeryMinTouchTarget)
                .padding(end = if (trailing != null) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = { focusRequester.requestFocus() },
                    ).padding(
                        start = 16.dp,
                        end = if (trailing != null) 0.dp else 16.dp,
                        top = 10.dp,
                        bottom = 10.dp,
                    ),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                color = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.5.sp,
                            ),
                        color = scheme.onSurfaceVariant.copy(alpha = 0.40f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                val fieldModifier =
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = label }
                if (obfuscationMode != null) {
                    BasicSecureTextField(
                        state = fieldState,
                        textStyle = textStyle,
                        cursorBrush = SolidColor(scheme.onSurface),
                        keyboardOptions = keyboardOptions,
                        onKeyboardAction = onKeyboardAction,
                        textObfuscationMode = obfuscationMode,
                        modifier = fieldModifier,
                    )
                } else {
                    BasicTextField(
                        state = fieldState,
                        textStyle = textStyle,
                        cursorBrush = SolidColor(scheme.onSurface),
                        keyboardOptions = keyboardOptions,
                        onKeyboardAction = onKeyboardAction,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = fieldModifier,
                    )
                }
            }
        }
        trailing?.invoke()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderHelpBottomSheet(
    provider: EmailProvider,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val directLink: Pair<Int, String>? =
        when (provider) {
            EmailProvider.GOOGLE -> R.string.account_guide_open_google to "https://myaccount.google.com/apppasswords"
            EmailProvider.ICLOUD -> R.string.account_guide_open_icloud to "https://account.apple.com"
            EmailProvider.FASTMAIL -> R.string.account_guide_open_fastmail to "https://app.fastmail.com/settings/security/tokens"
            EmailProvider.QQ_MAIL -> R.string.account_guide_open_qq to "https://mail.qq.com"
            else -> null
        }

    StationeryModalBottomSheet(onDismiss = onDismiss) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = StationeryIconBadgeShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = thingsPaperBorder(),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(provider.iconRes()),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Text(
                    text =
                        stringResource(
                            if (provider == EmailProvider.GOOGLE) {
                                R.string.account_google_guide_title
                            } else {
                                provider.displayNameRes
                            },
                        ),
                    style =
                        MaterialTheme.typography.titleLarge.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Surface(
                shape = StationeryTileShape,
                color = thingsSheetItemContainerColor(),
                border = thingsPaperBorder(),
                shadowElevation = thingsPaperShadowElevation(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (provider == EmailProvider.GOOGLE) {
                        Text(
                            text = stringResource(R.string.account_google_guide_step1),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.account_google_guide_step2),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.account_google_guide_step3),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    } else {
                        provider.credentialHintRes?.let { hintRes ->
                            Text(
                                text = stringResource(hintRes),
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (directLink != null) {
                StationeryPrimaryButton(
                    onClick = { onOpenUrl(directLink.second) },
                    shape = PrimaryActionShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(directLink.first),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SecuritySelectorRow(
    selected: Security,
    onSelect: (Security) -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
    val thumbColor =
        if (isLight) {
            MaterialTheme.colorScheme.surfaceContainerLowest
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.account_security_label),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier =
                Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(
                Security.TLS to R.string.account_security_tls,
                Security.START_TLS to R.string.account_security_starttls,
            ).forEach { (security, labelRes) ->
                val isSelected = selected == security
                Surface(
                    shape = CircleShape,
                    color = if (isSelected) thumbColor else Color.Transparent,
                    shadowElevation = if (isSelected) thingsPaperShadowElevation() else 0.dp,
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .clickable { onSelect(security) },
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionDiagnosticsCard(diagnostics: ConnectionDiagnosticsUi) {
    Surface(
        shape = StationeryTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DiagnosticStageRow(row = diagnostics.imap)
            DiagnosticStageRow(row = diagnostics.smtp)
        }
    }
}

@Composable
internal fun DiagnosticStageRow(row: DiagnosticStageRowUi) {
    val containerColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiaryContainer
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.errorContainer
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainer
        }
    val iconWellColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
        }
    val accentColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val titleColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
        }
    val detailColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.88f)
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val icon =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> Icons.Rounded.CheckCircle
            DiagnosticRowTone.FAILED -> Icons.Rounded.ErrorOutline
            DiagnosticRowTone.NEUTRAL -> Icons.Rounded.Info
        }

    val title = resolveLocalizedText(row.titleText)
    val detail =
        if (row.status == ConnectionStageStatus.FAILED && row.hintText != null) {
            val hint = resolveLocalizedText(row.hintText)
            stringResource(R.string.account_diag_detail_failed, row.host, row.port, hint)
        } else {
            resolveLocalizedText(row.detailText)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(StationeryIconBadgeShape)
                .background(containerColor)
                .politeLiveRegion(mergeDescendants = true)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(top = 1.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(iconWellColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = titleColor,
            )
            Text(
                text = detail,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                color = detailColor,
            )
        }
    }
}

@Composable
private fun resolveLocalizedText(text: LocalizedText): String =
    if (text.args.isEmpty()) {
        stringResource(text.resId)
    } else {
        stringResource(text.resId, *text.args.toTypedArray())
    }
