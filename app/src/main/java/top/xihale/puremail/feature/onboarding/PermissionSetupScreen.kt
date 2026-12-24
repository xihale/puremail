package top.xihale.puremail.feature.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.push.UnifiedPushConnector
import top.xihale.puremail.push.isIgnoringBatteryOptimizations
import top.xihale.puremail.push.isNotificationPermissionGranted
import top.xihale.puremail.push.openAppNotificationSettings
import top.xihale.puremail.push.requestIgnoreBatteryOptimizations
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.SyncIntervalOptions
import top.xihale.puremail.ui.components.SyncIntervalSlider
import top.xihale.puremail.ui.components.editorialLargeTitleStyle
import top.xihale.puremail.ui.components.editorialMicroLabelStyle
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.ui.motion.PureMailMotion

internal enum class BackgroundSetupOption {
    UNIFIED_PUSH,
    AUTO_REFRESH,
    MANUAL,
}

internal enum class AutoRefreshBatteryStatus {
    BATTERY_FRIENDLY,
    UNRESTRICTED,
    NEEDS_EXEMPTION,
}

internal data class AutoRefreshBatteryUiState(
    val status: AutoRefreshBatteryStatus,
    val isPositive: Boolean,
    val showAllowAction: Boolean,
)

internal data class SetupGuideChoices(
    val notificationsEnabled: Boolean,
    val backgroundSyncEnabled: Boolean,
    val pushEnabled: Boolean,
    val backgroundSyncIntervalMinutes: Int?,
)

internal fun resolveInitialBackgroundOption(
    fromSettings: Boolean,
    settings: UserSettings,
): BackgroundSetupOption {
    val relayConnected = settings.pushRelayEnabled && settings.unifiedPushEndpoint.isNotBlank()
    return when {
        relayConnected -> {
            BackgroundSetupOption.UNIFIED_PUSH
        }

        fromSettings && settings.pushRelayEnabled -> {
            BackgroundSetupOption.UNIFIED_PUSH
        }

        fromSettings && (settings.backgroundSyncEnabled || settings.pushEnabled) -> {
            BackgroundSetupOption.AUTO_REFRESH
        }

        fromSettings -> {
            BackgroundSetupOption.MANUAL
        }

        else -> {
            BackgroundSetupOption.AUTO_REFRESH
        }
    }
}

internal fun resolveBackgroundOptionOnNotificationsEnabled(
    currentOption: BackgroundSetupOption,
    fromSettings: Boolean,
    relayConnected: Boolean,
): BackgroundSetupOption =
    if (!fromSettings && !relayConnected) {
        BackgroundSetupOption.AUTO_REFRESH
    } else {
        currentOption
    }

internal fun isUnifiedPushRecommended(
    relayConnected: Boolean,
    hasDistributors: Boolean,
): Boolean = relayConnected || hasDistributors

internal fun resolveAutoRefreshBatteryUiState(
    syncIntervalMinutes: Int,
    batteryIgnored: Boolean,
    isSelected: Boolean,
): AutoRefreshBatteryUiState =
    when {
        syncIntervalMinutes >= SyncIntervalOptions.BATTERY_WARNING_THRESHOLD_MINUTES -> {
            AutoRefreshBatteryUiState(
                status = AutoRefreshBatteryStatus.BATTERY_FRIENDLY,
                isPositive = true,
                showAllowAction = false,
            )
        }

        batteryIgnored -> {
            AutoRefreshBatteryUiState(
                status = AutoRefreshBatteryStatus.UNRESTRICTED,
                isPositive = true,
                showAllowAction = false,
            )
        }

        else -> {
            AutoRefreshBatteryUiState(
                status = AutoRefreshBatteryStatus.NEEDS_EXEMPTION,
                isPositive = false,
                showAllowAction = isSelected,
            )
        }
    }

internal fun resolveSetupGuideChoices(
    skip: Boolean,
    notificationsEnabled: Boolean,
    notificationGranted: Boolean,
    backgroundOption: BackgroundSetupOption,
    relayConnected: Boolean,
    existingPushEnabled: Boolean,
    syncIntervalMinutes: Int,
): SetupGuideChoices {
    if (skip) {
        return SetupGuideChoices(
            notificationsEnabled = false,
            backgroundSyncEnabled = false,
            pushEnabled = false,
            backgroundSyncIntervalMinutes = null,
        )
    }
    val finalNotifications = notificationsEnabled && notificationGranted
    val fallbackToAutoRefresh =
        backgroundOption == BackgroundSetupOption.UNIFIED_PUSH && !relayConnected
    val finalBackgroundSync =
        finalNotifications && (
            backgroundOption == BackgroundSetupOption.AUTO_REFRESH || fallbackToAutoRefresh
        )
    val finalPushEnabled =
        finalNotifications &&
            backgroundOption == BackgroundSetupOption.AUTO_REFRESH &&
            existingPushEnabled
    return SetupGuideChoices(
        notificationsEnabled = finalNotifications,
        backgroundSyncEnabled = finalBackgroundSync,
        pushEnabled = finalPushEnabled,
        backgroundSyncIntervalMinutes = if (finalBackgroundSync) syncIntervalMinutes else null,
    )
}

/**
 * Calm, opt-in setup screen presented on first entry (and reachable from Settings) to configure
 * notification permission and background mail delivery (battery-friendly periodic auto-refresh,
 * UnifiedPush relay, or manual refresh only).
 *
 * Permissions are requested strictly when the user enables the corresponding option.
 */
@Composable
fun PermissionSetupScreen(
    settingsRepository: SettingsRepository,
    onOpenPushRelay: () -> Unit,
    onCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    fromSettings: Boolean = false,
    onNavigateBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()

    var notificationGranted by remember { mutableStateOf(isNotificationPermissionGranted(context)) }
    var notificationRequested by remember { mutableStateOf(false) }
    var batteryIgnored by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var distributors by remember { mutableStateOf(UnifiedPushConnector.discoverDistributors(context)) }

    val initialNotificationsEnabled =
        remember {
            if (fromSettings) {
                settings.notificationsEnabled && notificationGranted
            } else {
                notificationGranted && settings.notificationsEnabled
            }
        }
    var notificationsEnabled by remember { mutableStateOf(initialNotificationsEnabled) }

    val initialBackgroundOption =
        remember {
            resolveInitialBackgroundOption(fromSettings = fromSettings, settings = settings)
        }
    var backgroundOption by remember { mutableStateOf(initialBackgroundOption) }
    var syncIntervalMinutes by remember { mutableIntStateOf(settings.backgroundSyncIntervalMinutes) }

    val relayConnected = settings.pushRelayEnabled && settings.unifiedPushEndpoint.isNotBlank()

    val notificationLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            notificationRequested = true
            val effectiveGranted = granted && isNotificationPermissionGranted(context)
            notificationGranted = effectiveGranted
            notificationsEnabled = effectiveGranted
            if (effectiveGranted) {
                backgroundOption =
                    resolveBackgroundOptionOnNotificationsEnabled(
                        currentOption = backgroundOption,
                        fromSettings = fromSettings,
                        relayConnected = relayConnected,
                    )
            }
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val nowNotifGranted = isNotificationPermissionGranted(context)
                    notificationGranted = nowNotifGranted
                    if (!nowNotifGranted && notificationRequested) {
                        notificationsEnabled = false
                    }
                    batteryIgnored = isIgnoringBatteryOptimizations(context)
                    distributors = UnifiedPushConnector.discoverDistributors(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestNotificationOptIn() {
        if (notificationGranted) {
            notificationsEnabled = true
            backgroundOption =
                resolveBackgroundOptionOnNotificationsEnabled(
                    currentOption = backgroundOption,
                    fromSettings = fromSettings,
                    relayConnected = relayConnected,
                )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationRequested) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            notificationsEnabled = true
            backgroundOption =
                resolveBackgroundOptionOnNotificationsEnabled(
                    currentOption = backgroundOption,
                    fromSettings = fromSettings,
                    relayConnected = relayConnected,
                )
            openAppNotificationSettings(context)
        }
    }

    fun handleBackgroundOptionSelected(option: BackgroundSetupOption) {
        backgroundOption = option
    }

    fun saveAndFinish(skip: Boolean) {
        scope.launch {
            val choices =
                resolveSetupGuideChoices(
                    skip = skip,
                    notificationsEnabled = notificationsEnabled,
                    notificationGranted = notificationGranted,
                    backgroundOption = backgroundOption,
                    relayConnected = relayConnected,
                    existingPushEnabled = settings.pushEnabled,
                    syncIntervalMinutes = syncIntervalMinutes,
                )
            settingsRepository.applySetupGuideChoices(
                notificationsEnabled = choices.notificationsEnabled,
                backgroundSyncEnabled = choices.backgroundSyncEnabled,
                pushEnabled = choices.pushEnabled,
                backgroundSyncIntervalMinutes = choices.backgroundSyncIntervalMinutes,
            )
            onCompleted()
        }
    }

    val scheme = MaterialTheme.colorScheme

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = scheme.surface,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .horizontalCutoutPadding()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpenMailboxSpacing.xl),
            ) {
                Spacer(modifier = Modifier.height(if (fromSettings) 8.dp else 20.dp))

                if (fromSettings && onNavigateBack != null) {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.padding(start = 0.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                } else {
                    Text(
                        text = stringResource(R.string.onboarding_brand_name).uppercase(),
                        style = editorialMicroLabelStyle(),
                        color = scheme.primary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }

                Text(
                    text = stringResource(R.string.setup_guide_title),
                    style = editorialLargeTitleStyle(),
                    color = scheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.setup_guide_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Step 1: Notifications opt-in card
                Text(
                    text = stringResource(R.string.setup_guide_section_notifications),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
                )

                SetupPaperCard(selected = false) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (notificationsEnabled) {
                                        notificationsEnabled = false
                                    } else {
                                        requestNotificationOptIn()
                                    }
                                }.padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.lg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SetupIconWell(
                            icon = Icons.Rounded.NotificationsActive,
                            highlighted = notificationsEnabled && notificationGranted,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.setup_guide_notif_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = scheme.onSurface,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.setup_guide_notif_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                            if (notificationsEnabled) {
                                Spacer(modifier = Modifier.height(8.dp))
                                SetupStatusPill(
                                    label =
                                        if (notificationGranted) {
                                            stringResource(R.string.setup_guide_status_granted)
                                        } else {
                                            stringResource(R.string.setup_guide_status_pending)
                                        },
                                    positive = notificationGranted,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Switch(
                            checked = notificationsEnabled,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    requestNotificationOptIn()
                                } else {
                                    notificationsEnabled = false
                                }
                            },
                        )
                    }
                }

                // Step 2: Background delivery choice (only shown when notifications are enabled)
                AnimatedVisibility(
                    visible = notificationsEnabled,
                    enter = PureMailMotion.expandEnter(),
                    exit = PureMailMotion.shrinkExit(),
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(24.dp))
                        Text(
                            text = stringResource(R.string.setup_guide_section_background),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.primary,
                            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
                        )

                        val unifiedPushRecommended =
                            isUnifiedPushRecommended(
                                relayConnected = relayConnected,
                                hasDistributors = distributors.isNotEmpty(),
                            )
                        val autoRefreshBatteryUi =
                            resolveAutoRefreshBatteryUiState(
                                syncIntervalMinutes = syncIntervalMinutes,
                                batteryIgnored = batteryIgnored,
                                isSelected = backgroundOption == BackgroundSetupOption.AUTO_REFRESH,
                            )
                        val recommendedBadge = stringResource(R.string.setup_guide_badge_recommended)

                        val renderUnifiedPushCard: @Composable () -> Unit = {
                            BackgroundOptionCard(
                                selected = backgroundOption == BackgroundSetupOption.UNIFIED_PUSH,
                                icon = Icons.Rounded.CloudSync,
                                title = stringResource(R.string.setup_guide_relay_title),
                                badge = if (unifiedPushRecommended) recommendedBadge else null,
                                description = stringResource(R.string.setup_guide_relay_desc),
                                statusLabel =
                                    when {
                                        relayConnected -> {
                                            stringResource(R.string.setup_guide_relay_connected)
                                        }

                                        distributors.isNotEmpty() -> {
                                            stringResource(
                                                R.string.setup_guide_relay_distributor_found,
                                                distributors.joinToString(", ") { it.label },
                                            )
                                        }

                                        else -> {
                                            stringResource(R.string.setup_guide_relay_no_distributor)
                                        }
                                    },
                                statusPositive = relayConnected,
                                actionLabel =
                                    if (relayConnected) {
                                        stringResource(R.string.setup_guide_relay_manage)
                                    } else {
                                        stringResource(R.string.setup_guide_relay_configure)
                                    },
                                onActionClick = onOpenPushRelay,
                                onClick = { handleBackgroundOptionSelected(BackgroundSetupOption.UNIFIED_PUSH) },
                            )
                        }

                        val renderAutoRefreshCard: @Composable () -> Unit = {
                            BackgroundOptionCard(
                                selected = backgroundOption == BackgroundSetupOption.AUTO_REFRESH,
                                icon = Icons.Rounded.Sync,
                                title = stringResource(R.string.setup_guide_poll_title),
                                badge = if (!unifiedPushRecommended) recommendedBadge else null,
                                description = stringResource(R.string.setup_guide_poll_desc),
                                statusLabel =
                                    when (autoRefreshBatteryUi.status) {
                                        AutoRefreshBatteryStatus.BATTERY_FRIENDLY -> {
                                            stringResource(R.string.setup_guide_battery_friendly)
                                        }

                                        AutoRefreshBatteryStatus.UNRESTRICTED -> {
                                            stringResource(R.string.setup_guide_battery_granted)
                                        }

                                        AutoRefreshBatteryStatus.NEEDS_EXEMPTION -> {
                                            stringResource(R.string.setup_guide_battery_needed)
                                        }
                                    },
                                statusPositive = autoRefreshBatteryUi.isPositive,
                                actionLabel =
                                    if (autoRefreshBatteryUi.showAllowAction) {
                                        stringResource(R.string.setup_guide_battery_action)
                                    } else {
                                        null
                                    },
                                onActionClick = { requestIgnoreBatteryOptimizations(context) },
                                onClick = { handleBackgroundOptionSelected(BackgroundSetupOption.AUTO_REFRESH) },
                                expandedContent =
                                    if (backgroundOption == BackgroundSetupOption.AUTO_REFRESH) {
                                        {
                                            SyncIntervalSlider(
                                                selectedMinutes = syncIntervalMinutes,
                                                onMinutesChange = { syncIntervalMinutes = it },
                                                modifier = Modifier.padding(top = OpenMailboxSpacing.md),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (unifiedPushRecommended) {
                                renderUnifiedPushCard()
                                renderAutoRefreshCard()
                            } else {
                                renderAutoRefreshCard()
                                renderUnifiedPushCard()
                            }

                            // Option 3: Manual only (no background permissions)
                            BackgroundOptionCard(
                                selected = backgroundOption == BackgroundSetupOption.MANUAL,
                                icon = Icons.Rounded.Tune,
                                title = stringResource(R.string.setup_guide_manual_title),
                                badge = null,
                                description = stringResource(R.string.setup_guide_manual_desc),
                                statusLabel = stringResource(R.string.setup_guide_no_bg_perm),
                                statusPositive = false,
                                actionLabel = null,
                                onActionClick = null,
                                onClick = { handleBackgroundOptionSelected(BackgroundSetupOption.MANUAL) },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }

            // Bottom action deck
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.xl, vertical = OpenMailboxSpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { saveAndFinish(skip = false) },
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (fromSettings) {
                                    R.string.setup_guide_save
                                } else {
                                    R.string.setup_guide_continue
                                },
                            ),
                        style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                }

                if (!fromSettings) {
                    TextButton(
                        onClick = { saveAndFinish(skip = true) },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.setup_guide_skip),
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundOptionCard(
    selected: Boolean,
    icon: ImageVector,
    title: String,
    badge: String?,
    description: String,
    statusLabel: String,
    statusPositive: Boolean,
    actionLabel: String?,
    onActionClick: (() -> Unit)?,
    onClick: () -> Unit,
    expandedContent: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    SetupPaperCard(selected = selected) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SetupIconWell(icon = icon, highlighted = selected)
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.onSurface,
                        )
                        if (badge != null) {
                            Box(
                                modifier =
                                    Modifier
                                        .clip(CircleShape)
                                        .background(scheme.tertiaryContainer)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = badge,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = scheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                RadioButton(
                    selected = selected,
                    onClick = onClick,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SetupStatusPill(
                    label = statusLabel,
                    positive = statusPositive,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (actionLabel != null && onActionClick != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onActionClick,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (expandedContent != null) {
                expandedContent()
            }
        }
    }
}

@Composable
private fun SetupPaperCard(
    selected: Boolean,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val border =
        if (selected) {
            BorderStroke(1.5.dp, scheme.primary)
        } else {
            thingsPaperBorder()
        }
    Surface(
        shape = StationeryTileShape,
        color = scheme.surfaceContainerLow,
        border = border,
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
        content = content,
    )
}

@Composable
private fun SetupIconWell(
    icon: ImageVector,
    highlighted: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .size(40.dp)
                .clip(StationeryIconBadgeShape)
                .background(if (highlighted) scheme.primaryContainer else scheme.surfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SetupStatusPill(
    label: String,
    positive: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            modifier
                .clip(CircleShape)
                .background(
                    if (positive) scheme.tertiaryContainer else scheme.surfaceContainer,
                ).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (positive) {
            Box(
                modifier =
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(scheme.tertiary),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (positive) scheme.onTertiaryContainer else scheme.onSurfaceVariant,
        )
    }
}
