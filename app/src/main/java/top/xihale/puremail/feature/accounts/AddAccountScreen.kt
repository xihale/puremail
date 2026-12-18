package top.xihale.puremail.feature.accounts

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.DrawableRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.StationeryFeaturedTileShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationerySheetShape
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.iconRes
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetContainerColor
import top.xihale.puremail.ui.motion.PureMailMotion
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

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
 * Editorial Stationery (极简信纸美学) 2-step Add Account experience in MD3 Expressive:
 * - Chrome-free editorial header with tabular `01 / 02` step marker & 2.dp hairline progress
 * - Step 1: Asymmetric Bento Provider Grid (2 featured tiles + 2x2 compact tiles + Custom strip)
 * - Step 2: Calm tactile form on `surface` + on-demand help `ModalBottomSheet` with direct provider URLs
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
    val uriHandler = LocalUriHandler.current
    var currentStep by rememberSaveable { mutableStateOf(AddAccountStep.PROVIDER_SELECTION) }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var smtpPasswordVisible by rememberSaveable { mutableStateOf(false) }
    var showGuideSheet by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    val backProgress = remember { Animatable(0f) }
    var backSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val backProgressSpec = PureMailMotion.noBounceSpatialSpec<Float>()

    PredictiveBackHandler(enabled = currentStep == AddAccountStep.CREDENTIALS) { progress ->
        try {
            progress.collect { backEvent ->
                backProgress.snapTo(backEvent.progress)
                backSwipeEdge = backEvent.swipeEdge
            }
            currentStep = AddAccountStep.PROVIDER_SELECTION
        } catch (_: CancellationException) {
            // Back gesture cancelled; settle smoothly without overshoot.
            backProgress.animateTo(0f, animationSpec = backProgressSpec)
        }
    }

    LaunchedEffect(currentStep) {
        if (currentStep == AddAccountStep.CREDENTIALS && backProgress.value != 0f) {
            backProgress.snapTo(0f)
        }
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
        ProviderHelpBottomSheet(
            provider = state.provider,
            onDismiss = { showGuideSheet = false },
            onOpenUrl = { url ->
                runCatching { uriHandler.openUri(url) }
                    .onFailure { launchCustomTab(context, url) }
            },
        )
    }

    val stepNumber = if (currentStep == AddAccountStep.PROVIDER_SELECTION) 1 else 2
    val stepProgress by animateFloatAsState(
        targetValue = if (currentStep == AddAccountStep.PROVIDER_SELECTION) 0.5f else 1f,
        animationSpec = PureMailMotion.noBounceSpatialSpec<Float>(),
        label = "editorial_step_progress",
    )
    val stepSpatialSpec = PureMailMotion.noBounceSpatialSpec<IntOffset>()
    val stepEffectsSpec = PureMailMotion.fastEffectsSpec<Float>()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Chrome-free editorial header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 24.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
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
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Text(
                    text = stringResource(R.string.account_step_editorial, stepNumber),
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 2.sp,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Thin 2.dp animated editorial hairline progress
            LinearProgressIndicator(
                progress = {
                    val p = if (currentStep == AddAccountStep.CREDENTIALS) backProgress.value else 0f
                    (stepProgress - p * 0.5f).coerceIn(0.5f, 1f)
                },
                strokeCap = StrokeCap.Round,
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .height(2.dp),
            )

            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    if (targetState == AddAccountStep.CREDENTIALS) {
                        (slideInHorizontally(stepSpatialSpec) { it } + fadeIn(stepEffectsSpec, initialAlpha = 0.85f)) togetherWith
                            (slideOutHorizontally(stepSpatialSpec) { -it / 4 } + fadeOut(stepEffectsSpec, targetAlpha = 0.85f))
                    } else {
                        (slideInHorizontally(stepSpatialSpec) { -it / 4 } + fadeIn(stepEffectsSpec, initialAlpha = 0.85f)) togetherWith
                            (slideOutHorizontally(stepSpatialSpec) { it })
                    }
                },
                label = "editorial_add_account_step",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { step ->
                val stepBackModifier = if (step == AddAccountStep.CREDENTIALS) {
                    Modifier.graphicsLayer {
                        val p = backProgress.value
                        if (p > 0f) {
                            val s = 1f - p * 0.08f
                            val isRightEdge = backSwipeEdge == BackEventCompat.EDGE_RIGHT
                            val dir = if (isRightEdge) -1f else 1f
                            transformOrigin = TransformOrigin(if (isRightEdge) 0f else 1f, 0.5f)
                            scaleX = s
                            scaleY = s
                            translationX = dir * p * 28.dp.toPx()
                            alpha = 1f - p * 0.15f
                        }
                    }
                } else {
                    Modifier
                }
                Box(modifier = Modifier.fillMaxSize().then(stepBackModifier)) {
                when (step) {
                    AddAccountStep.PROVIDER_SELECTION -> EditorialBentoProviderStep(
                        onChooseProvider = { provider ->
                            viewModel.selectProvider(provider)
                            advancedExpanded = provider == EmailProvider.CUSTOM
                            currentStep = AddAccountStep.CREDENTIALS
                        },
                    )

                    AddAccountStep.CREDENTIALS -> EditorialCredentialsStep(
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
    }
}

@Composable
private fun EditorialBentoProviderStep(
    onChooseProvider: (EmailProvider) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.account_step1_title),
            style = MaterialTheme.typography.headlineLarge.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Top Row: 2 featured 124.dp expressive tiles (Google + QQ Mail)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FeaturedBentoTile(
                iconRes = EmailProvider.GOOGLE.iconRes(),
                label = stringResource(EmailProvider.GOOGLE.displayNameRes),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onChooseProvider(EmailProvider.GOOGLE) },
                modifier = Modifier.weight(1f),
            )
            FeaturedBentoTile(
                iconRes = EmailProvider.QQ_MAIL.iconRes(),
                label = stringResource(EmailProvider.QQ_MAIL.displayNameRes),
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = { onChooseProvider(EmailProvider.QQ_MAIL) },
                modifier = Modifier.weight(1f),
            )
        }

        // Middle 2x2 compact hairline tiles (163 | Microsoft, Fastmail | iCloud)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompactBentoTile(
                iconRes = EmailProvider.NETEASE_163.iconRes(),
                label = stringResource(R.string.account_provider_netease163_short),
                onClick = { onChooseProvider(EmailProvider.NETEASE_163) },
                modifier = Modifier.weight(1f),
            )
            CompactBentoTile(
                iconRes = EmailProvider.MICROSOFT.iconRes(),
                label = stringResource(EmailProvider.MICROSOFT.displayNameRes),
                onClick = { onChooseProvider(EmailProvider.MICROSOFT) },
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompactBentoTile(
                iconRes = EmailProvider.FASTMAIL.iconRes(),
                label = stringResource(EmailProvider.FASTMAIL.displayNameRes),
                onClick = { onChooseProvider(EmailProvider.FASTMAIL) },
                modifier = Modifier.weight(1f),
            )
            CompactBentoTile(
                iconRes = EmailProvider.ICLOUD.iconRes(),
                label = stringResource(R.string.account_provider_icloud_short),
                onClick = { onChooseProvider(EmailProvider.ICLOUD) },
                modifier = Modifier.weight(1f),
            )
        }

        // Bottom full-width Custom IMAP / SMTP strip (64.dp, tactile paper card)
        Surface(
            shape = StationeryTileShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(StationeryTileShape)
                .clickable { onChooseProvider(EmailProvider.CUSTOM) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(EmailProvider.CUSTOM.iconRes()),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = stringResource(EmailProvider.CUSTOM.displayNameRes),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun FeaturedBentoTile(
    @DrawableRes iconRes: Int,
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryFeaturedTileShape,
        color = containerColor,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier
            .height(124.dp)
            .clip(StationeryFeaturedTileShape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.NorthEast,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactBentoTile(
    @DrawableRes iconRes: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier
            .height(76.dp)
            .clip(StationeryTileShape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EditorialCredentialsStep(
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

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        focusedBorderColor = MaterialTheme.colorScheme.primary,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Editorial provider emblem + large provider title + quiet Change button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(state.provider.iconRes()),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = providerDisplayName,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.5).sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onChangeProvider) {
                Text(stringResource(R.string.account_provider_change))
            }
        }

        // Error Banner (only when present)
        AnimatedVisibility(
            visible = resolvedError != null,
            enter = PureMailMotion.expandEnter(),
            exit = PureMailMotion.shrinkExit(),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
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

        // Connection Test Success Banner (only when present)
        AnimatedVisibility(
            visible = resolvedConnectionTest != null,
            enter = PureMailMotion.expandEnter(),
            exit = PureMailMotion.shrinkExit(),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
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

        // Tactile Editorial Fields (18.dp radius, surfaceContainerLow fill)
        OutlinedTextField(
            value = state.email,
            onValueChange = viewModel::updateEmail,
            label = { Text(stringResource(R.string.account_email_address_label)) },
            placeholder = { Text(stringResource(R.string.account_email_address_placeholder)) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            colors = fieldColors,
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
                enabled = !state.isBusy,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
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
                    style = MaterialTheme.typography.titleMedium,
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

        AnimatedVisibility(
            visible = state.showManualServerFields,
            enter = PureMailMotion.expandEnter(),
            exit = PureMailMotion.shrinkExit(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (state.provider == EmailProvider.CUSTOM) {
                    FilledTonalButton(
                        onClick = viewModel::discoverServers,
                        enabled = !state.isBusy && state.email.isNotBlank(),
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

                // Generic Password field (NO "App Password" label; silent space-stripping for Google)
                OutlinedTextField(
                    value = state.password,
                    onValueChange = viewModel::updatePassword,
                    label = { Text(stringResource(R.string.account_auth_type_password)) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = fieldColors,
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

                // Quiet hairline-bordered collapsible Advanced row
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(onClick = onToggleAdvanced)
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.account_advanced_server_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AnimatedVisibility(
                            visible = advancedExpanded,
                            enter = PureMailMotion.expandEnter(),
                            exit = PureMailMotion.shrinkExit(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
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

                                AnimatedVisibility(
                                    visible = state.useSeparateSmtpCredentials,
                                    enter = PureMailMotion.expandEnter(),
                                    exit = PureMailMotion.shrinkExit(),
                                ) {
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
                                    enabled = !state.isBusy,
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

                Spacer(modifier = Modifier.height(4.dp))

                // Prominent 56.dp pill Connect CTA
                Button(
                    onClick = viewModel::connectManual,
                    enabled = !state.isBusy,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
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
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                // Quiet OAuth link for Google
                if (state.provider.supportsOAuth && state.provider.defaultToAppPassword) {
                    TextButton(
                        onClick = viewModel::startOAuthSignIn,
                        enabled = !state.isBusy,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderHelpBottomSheet(
    provider: EmailProvider,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val directLink: Pair<Int, String>? = when (provider) {
        EmailProvider.GOOGLE -> R.string.account_guide_open_google to "https://myaccount.google.com/apppasswords"
        EmailProvider.ICLOUD -> R.string.account_guide_open_icloud to "https://account.apple.com"
        EmailProvider.FASTMAIL -> R.string.account_guide_open_fastmail to "https://app.fastmail.com/settings/security/tokens"
        EmailProvider.QQ_MAIL -> R.string.account_guide_open_qq to "https://mail.qq.com"
        else -> null
    }

    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var isDismissing by remember { mutableStateOf(false) }
    val hideSheet: (() -> Unit) -> Unit = { onHidden ->
        if (!isDismissing) {
            isDismissing = true
            scope.launch { sheetState.hide() }.invokeOnCompletion {
                if (!sheetState.isVisible) {
                    onHidden()
                } else {
                    isDismissing = false
                }
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (!isDismissing) hideSheet(onDismiss) },
        sheetState = sheetState,
        shape = StationerySheetShape,
        containerColor = thingsSheetContainerColor(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(
                    if (provider == EmailProvider.GOOGLE) {
                        R.string.account_google_guide_title
                    } else {
                        provider.displayNameRes
                    },
                ),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (provider == EmailProvider.GOOGLE) {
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
                provider.credentialHintRes?.let { hintRes ->
                    Text(
                        text = stringResource(hintRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (directLink != null) {
                Spacer(modifier = Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = { onOpenUrl(directLink.second) },
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                    Text(
                        text = stringResource(directLink.first),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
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
