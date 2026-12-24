package top.xihale.puremail.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.AutoAdvanceBehavior
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.NotificationTriageAction
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.resolveUse24HourClock
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.push.canPostPromotedNotifications
import top.xihale.puremail.push.isIgnoringBatteryOptimizations
import top.xihale.puremail.push.isPromotedNotificationsSupported
import top.xihale.puremail.push.openAppNotificationPromotionSettings
import top.xihale.puremail.push.openNotificationChannelSettings
import top.xihale.puremail.push.requestIgnoreBatteryOptimizations
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SectionRadioItem
import top.xihale.puremail.ui.components.SectionSwitchItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.SyncIntervalSlider
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.formatStreamScopeValue
import top.xihale.puremail.ui.components.rememberOnResumeState
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.AlternateEmail
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.Bedtime
import top.xihale.puremail.ui.icons.BrightnessAuto
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.Contacts
import top.xihale.puremail.ui.icons.Contrast
import top.xihale.puremail.ui.icons.DarkMode
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.Forum
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.Language
import top.xihale.puremail.ui.icons.LightMode
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Palette
import top.xihale.puremail.ui.icons.Quickreply
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.SwipeLeft
import top.xihale.puremail.ui.icons.SwipeRight
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.util.AppLanguage
import top.xihale.puremail.util.PureMailLocaleManager

/**
 * Appearance settings: Theme mode (System / Light / Dark), Dynamic Color (Android 12+),
 * Pure Dark OLED mode, and Time Format.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSettingsScreen(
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
    val settings = state.settings
    val context = LocalContext.current
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val supportsPerAppLanguage = PureMailLocaleManager.isSupported()
    var currentLanguage by remember(context) {
        mutableStateOf(PureMailLocaleManager.getCurrentLanguage(context))
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_appearance_title),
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
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_appearance_section_theme))
            val themes =
                listOf(
                    Triple(ThemePreference.SYSTEM, stringResource(R.string.settings_theme_follow_system), Icons.Rounded.BrightnessAuto),
                    Triple(ThemePreference.LIGHT, stringResource(R.string.settings_theme_light), Icons.Rounded.LightMode),
                    Triple(ThemePreference.DARK, stringResource(R.string.settings_theme_dark), Icons.Rounded.DarkMode),
                )
            SectionCard(
                itemCount = themes.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (pref, label, icon) = themes[index]
                SectionRadioItem(
                    title = label,
                    icon = icon,
                    selected = settings.themePreference == pref,
                    onClick = { viewModel.setThemePreference(pref) },
                )
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_colors))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_appearance_dynamic_color_title),
                            subtitle =
                                if (supportsDynamicColor) {
                                    stringResource(R.string.settings_appearance_dynamic_color_subtitle)
                                } else {
                                    stringResource(R.string.settings_appearance_dynamic_color_unsupported)
                                },
                            icon = Icons.Rounded.Palette,
                            checked = settings.dynamicColor && supportsDynamicColor,
                            onCheckedChange = viewModel::setDynamicColor,
                            enabled = supportsDynamicColor,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_appearance_pure_dark_title),
                            subtitle = stringResource(R.string.settings_appearance_pure_dark_subtitle),
                            icon = Icons.Rounded.Contrast,
                            checked = settings.pureDark,
                            onCheckedChange = viewModel::setPureDark,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_time_format))
            val formats =
                listOf(
                    TimeFormatPreference.SYSTEM to stringResource(R.string.settings_time_format_system),
                    TimeFormatPreference.H12 to stringResource(R.string.settings_time_format_12h),
                    TimeFormatPreference.H24 to stringResource(R.string.settings_time_format_24h),
                )
            SectionCard(
                itemCount = formats.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (fmt, label) = formats[index]
                SectionRadioItem(
                    title = label,
                    selected = settings.timeFormat == fmt,
                    onClick = { viewModel.setTimeFormat(fmt) },
                )
            }

            if (supportsPerAppLanguage) {
                SectionHeader(stringResource(R.string.settings_appearance_section_language))
                val languages =
                    listOf(
                        Triple(
                            AppLanguage.SYSTEM,
                            stringResource(R.string.settings_language_system),
                            stringResource(R.string.settings_language_system_subtitle),
                        ),
                        Triple(
                            AppLanguage.ENGLISH,
                            stringResource(R.string.settings_language_english),
                            null,
                        ),
                        Triple(
                            AppLanguage.CHINESE,
                            stringResource(R.string.settings_language_chinese),
                            null,
                        ),
                    )
                SectionCard(
                    itemCount = languages.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val (lang, label, subtitle) = languages[index]
                    SectionRadioItem(
                        title = label,
                        subtitle = subtitle,
                        icon = if (lang == AppLanguage.SYSTEM) Icons.Rounded.Language else null,
                        selected = currentLanguage == lang,
                        onClick = {
                            if (lang != currentLanguage) {
                                haptics.segmentTick()
                                currentLanguage = lang
                                PureMailLocaleManager.setLanguage(context, lang)
                            }
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

/**
 * Reading & Actions settings: remote images, contact pictures, inbox categories,
 * and configurable left/right swipe actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingSettingsScreen(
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
    val settings = state.settings
    val context = LocalContext.current
    var hasContactsPermission by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasContactsPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
    }
    var contactsPermissionRequested by remember { mutableStateOf(false) }
    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            contactsPermissionRequested = true
            hasContactsPermission = granted
        }
    var pickingSwipeLeft by remember { mutableStateOf(false) }
    var pickingSwipeRight by remember { mutableStateOf(false) }
    var pickingAutoAdvance by remember { mutableStateOf(false) }
    var pickingUndoSendDelay by remember { mutableStateOf(false) }
    var managingTrustedImageSenders by remember { mutableStateOf(false) }

    if (pickingSwipeLeft) {
        SwipeActionPickerDialog(
            title = stringResource(R.string.settings_reading_swipe_left_dialog),
            selected = settings.swipeLeft,
            onSelect = { action ->
                viewModel.setSwipeLeft(action)
                pickingSwipeLeft = false
            },
            onDismiss = { pickingSwipeLeft = false },
        )
    }

    if (pickingSwipeRight) {
        SwipeActionPickerDialog(
            title = stringResource(R.string.settings_reading_swipe_right_dialog),
            selected = settings.swipeRight,
            onSelect = { action ->
                viewModel.setSwipeRight(action)
                pickingSwipeRight = false
            },
            onDismiss = { pickingSwipeRight = false },
        )
    }

    if (pickingAutoAdvance) {
        AutoAdvancePickerDialog(
            selected = settings.autoAdvance,
            onSelect = { behavior ->
                viewModel.setAutoAdvance(behavior)
                pickingAutoAdvance = false
            },
            onDismiss = { pickingAutoAdvance = false },
        )
    }

    if (pickingUndoSendDelay) {
        UndoSendDelayPickerDialog(
            selectedSeconds = settings.undoSendDelaySeconds,
            onSelect = { seconds ->
                viewModel.setUndoSendDelaySeconds(seconds)
                pickingUndoSendDelay = false
            },
            onDismiss = { pickingUndoSendDelay = false },
        )
    }

    if (managingTrustedImageSenders) {
        TrustedImageSendersSheet(
            trustedSenders = settings.allowedRemoteImageSenders,
            onRemoveSender = viewModel::removeAllowedRemoteImageSender,
            onClearAll = viewModel::clearAllowedRemoteImageSenders,
            onDismiss = { managingTrustedImageSenders = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_reading_title),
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
                    .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_reading_section_privacy_layout))
            SectionCard(
                itemCount = 4,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_remote_images_title),
                            subtitle = stringResource(R.string.settings_reading_remote_images_subtitle),
                            icon = Icons.Rounded.Image,
                            checked = settings.loadRemoteImages,
                            onCheckedChange = viewModel::setLoadRemoteImages,
                        )
                    }

                    1 -> {
                        val trustedCount = settings.allowedRemoteImageSenders.size
                        SectionItem(
                            title = stringResource(R.string.settings_reading_trusted_image_senders_title),
                            subtitle =
                                if (trustedCount == 0) {
                                    stringResource(R.string.settings_reading_trusted_image_senders_empty)
                                } else {
                                    pluralStringResource(
                                        R.plurals.settings_reading_trusted_image_senders_count,
                                        trustedCount,
                                        trustedCount,
                                    )
                                },
                            icon = Icons.Rounded.AlternateEmail,
                            onClick = { managingTrustedImageSenders = true },
                        )
                    }

                    2 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_contact_pictures_title),
                            subtitle = stringResource(R.string.settings_reading_contact_pictures_subtitle),
                            icon = Icons.Rounded.Person,
                            checked = settings.contactPictures,
                            onCheckedChange = viewModel::setContactPictures,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_categories_title),
                            subtitle = stringResource(R.string.settings_reading_categories_subtitle),
                            icon = Icons.Rounded.Inbox,
                            checked = settings.categoriesEnabled,
                            onCheckedChange = viewModel::setCategoriesEnabled,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_swipe))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_swipe_left),
                            subtitle = settings.swipeLeft.displayLabel(),
                            icon = Icons.Rounded.SwipeLeft,
                            onClick = { pickingSwipeLeft = true },
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_swipe_right),
                            subtitle = settings.swipeRight.displayLabel(),
                            icon = Icons.Rounded.SwipeRight,
                            onClick = { pickingSwipeRight = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_navigation))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.settings_reading_auto_advance),
                    subtitle = settings.autoAdvance.displayLabel(),
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = { pickingAutoAdvance = true },
                )
            }

            SectionHeader(stringResource(R.string.settings_reading_section_sending))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_reading_undo_send),
                            subtitle = undoSendDelayLabel(settings.undoSendDelaySeconds),
                            icon = Icons.Rounded.Schedule,
                            onClick = { pickingUndoSendDelay = true },
                        )
                    }

                    else -> {
                        val contactsToggleChecked = settings.deviceContactsSuggestionsEnabled && hasContactsPermission
                        val contactsSubtitle =
                            when {
                                !settings.deviceContactsSuggestionsEnabled -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_disabled)
                                }

                                hasContactsPermission -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_enabled)
                                }

                                else -> {
                                    stringResource(R.string.settings_reading_device_contacts_subtitle_permission_needed)
                                }
                            }
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_reading_device_contacts_title),
                            subtitle = contactsSubtitle,
                            icon = Icons.Outlined.Contacts,
                            checked = contactsToggleChecked,
                            onCheckedChange = { enabled ->
                                viewModel.setDeviceContactsSuggestionsEnabled(enabled)
                                if (enabled && !hasContactsPermission) {
                                    if (!contactsPermissionRequested) {
                                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                    } else {
                                        val intent =
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", context.packageName, null)
                                            }
                                        runCatching { context.startActivity(intent) }
                                    }
                                }
                            },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrustedImageSendersSheet(
    trustedSenders: Set<String>,
    onRemoveSender: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sortedSenders = remember(trustedSenders) { trustedSenders.sorted() }
    StationeryModalBottomSheet(onDismiss = onDismiss) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_reading_trusted_image_senders_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (sortedSenders.isNotEmpty()) {
                    TextButton(onClick = onClearAll, shape = CircleShape) {
                        Text(stringResource(R.string.settings_reading_trusted_image_senders_clear_all))
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_reading_trusted_image_senders_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
            if (sortedSenders.isEmpty()) {
                Surface(
                    shape = StationeryInputShape,
                    color = thingsSheetItemContainerColor(),
                    border = thingsPaperBorder(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.settings_reading_trusted_image_senders_empty_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                    )
                }
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    sortedSenders.forEach { sender ->
                        Surface(
                            shape = StationeryInputShape,
                            color = thingsSheetItemContainerColor(),
                            border = thingsPaperBorder(),
                            shadowElevation = thingsPaperShadowElevation(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                            ) {
                                Text(
                                    text = sender,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { onRemoveSender(sender) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_reading_trusted_image_senders_remove_cd,
                                                sender,
                                            ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun SwipeActionPickerDialog(
    title: String,
    selected: SwipeAction,
    onSelect: (SwipeAction) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                SwipeAction.entries.forEach { action ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(action) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = action == selected,
                            onClick = { onSelect(action) },
                        )
                        Text(
                            text = action.displayLabel(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
private fun SwipeAction.displayLabel(): String =
    when (this) {
        SwipeAction.ARCHIVE -> stringResource(R.string.settings_swipe_archive)
        SwipeAction.DELETE -> stringResource(R.string.settings_swipe_delete)
        SwipeAction.REPORT_SPAM -> stringResource(R.string.settings_swipe_report_spam)
        SwipeAction.MARK_READ -> stringResource(R.string.settings_swipe_mark_read)
        SwipeAction.FLAG -> stringResource(R.string.settings_swipe_flag)
        SwipeAction.REMIND -> stringResource(R.string.settings_swipe_remind)
        SwipeAction.NONE -> stringResource(R.string.settings_swipe_none)
    }

@Composable
private fun AutoAdvancePickerDialog(
    selected: AutoAdvanceBehavior,
    onSelect: (AutoAdvanceBehavior) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = {
            Text(
                text = stringResource(R.string.settings_reading_auto_advance_dialog),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column {
                AutoAdvanceBehavior.entries.forEach { behavior ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(behavior) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = behavior == selected,
                            onClick = { onSelect(behavior) },
                        )
                        Text(
                            text = behavior.displayLabel(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
private fun AutoAdvanceBehavior.displayLabel(): String =
    when (this) {
        AutoAdvanceBehavior.NEWER -> stringResource(R.string.settings_auto_advance_newer)
        AutoAdvanceBehavior.OLDER -> stringResource(R.string.settings_auto_advance_older)
        AutoAdvanceBehavior.BACK_TO_LIST -> stringResource(R.string.settings_auto_advance_back_to_list)
    }

private val UNDO_SEND_DELAY_OPTIONS = listOf(0, 5, 10, 20, 30)

@Composable
private fun UndoSendDelayPickerDialog(
    selectedSeconds: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = { Text(stringResource(R.string.settings_reading_undo_send_dialog), style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                UNDO_SEND_DELAY_OPTIONS.forEach { seconds ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(seconds) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = seconds == selectedSeconds,
                            onClick = { onSelect(seconds) },
                        )
                        Text(
                            text = undoSendDelayLabel(seconds),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
private fun undoSendDelayLabel(seconds: Int): String =
    if (seconds <= 0) {
        stringResource(R.string.settings_undo_send_off)
    } else {
        pluralStringResource(R.plurals.settings_undo_send_seconds, seconds, seconds)
    }

/**
 * Notifications settings: master switch, background IMAP IDLE push,
 * category filters, and per-account silence toggles.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotificationsSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPushRelay: () -> Unit = {},
    onOpenSetupGuide: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    var pickingQuietStart by remember { mutableStateOf(false) }
    var pickingQuietEnd by remember { mutableStateOf(false) }
    var pickingDigestTime by remember { mutableStateOf(false) }
    var pickingBurstWindow by remember { mutableStateOf(false) }
    var pickingTriageAction by remember { mutableStateOf(false) }
    var editingStreamRule by remember { mutableStateOf<StreamRule?>(null) }
    var expandedAccountId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.accounts) {
        val currentExpanded = expandedAccountId
        if (currentExpanded == null || (currentExpanded.isNotEmpty() && state.accounts.none { it.id == currentExpanded })) {
            expandedAccountId = state.accounts.firstOrNull()?.id
        }
    }
    val batteryIgnored by rememberOnResumeState(context) {
        isIgnoringBatteryOptimizations(context)
    }
    val relayActive = settings.pushRelayEnabled && settings.unifiedPushEndpoint.isNotBlank()
    val showIntervalSlider = settings.notificationsEnabled && settings.backgroundSyncEnabled && !settings.pushEnabled && !relayActive
    var sliderMinutes by remember(settings.backgroundSyncIntervalMinutes) {
        mutableIntStateOf(settings.backgroundSyncIntervalMinutes)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshStreamRules()
    }

    editingStreamRule?.let { rule ->
        DeliveryModePickerDialog(
            rule = rule,
            onSelectMode = { mode ->
                viewModel.updateStreamRuleMode(rule, mode)
                editingStreamRule = null
            },
            onDismiss = { editingStreamRule = null },
        )
    }

    if (pickingQuietStart) {
        HourPickerDialog(
            title = stringResource(R.string.settings_notifications_quiet_start_dialog),
            selectedHour = settings.quietHoursStartHour,
            onSelect = { hour ->
                viewModel.setQuietHoursStartHour(hour)
                pickingQuietStart = false
            },
            onDismiss = { pickingQuietStart = false },
        )
    }

    if (pickingQuietEnd) {
        HourPickerDialog(
            title = stringResource(R.string.settings_notifications_quiet_end_dialog),
            selectedHour = settings.quietHoursEndHour,
            onSelect = { hour ->
                viewModel.setQuietHoursEndHour(hour)
                pickingQuietEnd = false
            },
            onDismiss = { pickingQuietEnd = false },
        )
    }

    if (pickingDigestTime) {
        DigestTimePickerDialog(
            initialHour = settings.notificationDigestHour,
            initialMinute = settings.notificationDigestMinute,
            is24Hour = resolveUse24HourClock(settings.timeFormat, LocalIs24HourClock.current),
            onConfirm = { hour, minute ->
                viewModel.setNotificationDigestTime(hour, minute)
                pickingDigestTime = false
            },
            onDismiss = { pickingDigestTime = false },
        )
    }

    if (pickingBurstWindow) {
        BurstWindowPickerDialog(
            selectedMinutes = settings.notificationBurstWindowMinutes,
            onSelect = { minutes ->
                viewModel.setNotificationBurstWindowMinutes(minutes)
                pickingBurstWindow = false
            },
            onDismiss = { pickingBurstWindow = false },
        )
    }

    if (pickingTriageAction) {
        NotificationTriageActionPickerDialog(
            selectedAction = settings.notificationPrimaryAction,
            onSelect = { action ->
                viewModel.setNotificationPrimaryAction(action)
                pickingTriageAction = false
            },
            onDismiss = { pickingTriageAction = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_notifications_title),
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
                    .verticalScroll(rememberScrollState()),
        ) {
            NotificationPermissionBanner()

            SectionHeader(stringResource(R.string.settings_notifications_section_delivery))
            SectionCard(
                itemCount = if (showIntervalSlider) 6 else 5,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val adjustedIndex = if (!showIntervalSlider && index >= 2) index + 1 else index
                when (adjustedIndex) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_enable_title),
                            subtitle = stringResource(R.string.settings_notifications_enable_subtitle),
                            icon = Icons.Rounded.NotificationsActive,
                            checked = settings.notificationsEnabled,
                            onCheckedChange = viewModel::setNotificationsEnabled,
                        )
                    }

                    1 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_bg_sync_title),
                            subtitle =
                                if (relayActive) {
                                    stringResource(R.string.settings_notifications_bg_sync_subtitle_relay)
                                } else if (!batteryIgnored && settings.backgroundSyncEnabled && settings.notificationsEnabled) {
                                    stringResource(R.string.settings_notifications_bg_sync_subtitle_battery)
                                } else {
                                    stringResource(R.string.settings_notifications_bg_sync_subtitle)
                                },
                            icon = Icons.Rounded.Schedule,
                            checked = settings.backgroundSyncEnabled,
                            onCheckedChange = { checked ->
                                viewModel.setBackgroundSyncEnabled(checked)
                                if (checked && !batteryIgnored) {
                                    requestIgnoreBatteryOptimizations(context)
                                }
                            },
                            enabled = settings.notificationsEnabled && !settings.pushEnabled && !relayActive,
                        )
                    }

                    2 -> {
                        SyncIntervalSlider(
                            selectedMinutes = sliderMinutes,
                            onMinutesChange = { sliderMinutes = it },
                            onMinutesChangeFinished = {
                                viewModel.setBackgroundSyncIntervalMinutes(sliderMinutes)
                            },
                            modifier =
                                Modifier.padding(
                                    horizontal = OpenMailboxSpacing.lg,
                                    vertical = OpenMailboxSpacing.md,
                                ),
                        )
                    }

                    3 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_push_title),
                            subtitle = stringResource(R.string.settings_notifications_push_subtitle),
                            icon = Icons.Rounded.Sync,
                            checked = settings.pushEnabled,
                            onCheckedChange = { checked ->
                                viewModel.setPushEnabled(checked)
                                if (checked && !batteryIgnored) {
                                    requestIgnoreBatteryOptimizations(context)
                                }
                            },
                            enabled = settings.notificationsEnabled && !relayActive,
                        )
                    }

                    4 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_relay_title),
                            subtitle =
                                if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                                    stringResource(R.string.settings_notifications_relay_subtitle_on, settings.pushRelayUrl)
                                } else {
                                    stringResource(R.string.settings_notifications_relay_subtitle_off)
                                },
                            icon = Icons.Rounded.CloudSync,
                            onClick = onOpenPushRelay,
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_setup_guide_title),
                            subtitle = stringResource(R.string.settings_notifications_setup_guide_subtitle),
                            icon = Icons.Rounded.Tune,
                            onClick = onOpenSetupGuide,
                        )
                    }
                }
            }

            val liveUpdatesSupported = isPromotedNotificationsSupported()
            val canPromoteLiveUpdates by rememberOnResumeState(context, settings.liveUpdatesEnabled) {
                canPostPromotedNotifications(context)
            }
            val showTriageAction = settings.notificationShowQuickActions
            val behaviorItemCount = 3 + (if (showTriageAction) 1 else 0) + (if (liveUpdatesSupported) 1 else 0)
            SectionHeader(stringResource(R.string.settings_notifications_section_behavior))
            SectionCard(
                itemCount = behaviorItemCount,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when {
                    index == 0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_hide_content_title),
                            subtitle = stringResource(R.string.settings_notifications_hide_content_subtitle),
                            icon = Icons.Rounded.Lock,
                            checked = settings.notificationPrivacyHideContent,
                            onCheckedChange = viewModel::setNotificationPrivacyHideContent,
                            enabled = settings.notificationsEnabled,
                        )
                    }

                    index == 1 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_group_title),
                            subtitle = stringResource(R.string.settings_notifications_group_subtitle),
                            icon = Icons.Rounded.Forum,
                            checked = settings.notificationGroupByAccount,
                            onCheckedChange = viewModel::setNotificationGroupByAccount,
                            enabled = settings.notificationsEnabled,
                        )
                    }

                    index == 2 -> {
                        val quickActionsSubtitle =
                            when (settings.notificationPrimaryAction) {
                                NotificationTriageAction.DELETE -> {
                                    stringResource(R.string.settings_notifications_quick_actions_subtitle_delete)
                                }

                                NotificationTriageAction.ARCHIVE -> {
                                    stringResource(R.string.settings_notifications_quick_actions_subtitle)
                                }
                            }
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_quick_actions_title),
                            subtitle = quickActionsSubtitle,
                            icon = Icons.Rounded.Quickreply,
                            checked = settings.notificationShowQuickActions,
                            onCheckedChange = viewModel::setNotificationShowQuickActions,
                            enabled = settings.notificationsEnabled,
                        )
                    }

                    index == 3 && showTriageAction -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_triage_action_title),
                            subtitle = settings.notificationPrimaryAction.displayLabel(),
                            icon =
                                when (settings.notificationPrimaryAction) {
                                    NotificationTriageAction.DELETE -> Icons.Rounded.DeleteOutline
                                    NotificationTriageAction.ARCHIVE -> Icons.Outlined.Archive
                                },
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingTriageAction = true },
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_live_updates_title),
                            subtitle =
                                when {
                                    settings.notificationPrivacyHideContent -> {
                                        stringResource(R.string.settings_notifications_live_updates_subtitle_privacy)
                                    }

                                    settings.liveUpdatesEnabled && !canPromoteLiveUpdates -> {
                                        stringResource(R.string.settings_notifications_live_updates_subtitle_permission)
                                    }

                                    else -> {
                                        stringResource(R.string.settings_notifications_live_updates_subtitle)
                                    }
                                },
                            icon = Icons.Rounded.NotificationsActive,
                            checked = settings.liveUpdatesEnabled,
                            onCheckedChange = { checked ->
                                viewModel.setLiveUpdatesEnabled(checked)
                                if (checked && !canPromoteLiveUpdates) {
                                    openAppNotificationPromotionSettings(context)
                                }
                            },
                            enabled = settings.notificationsEnabled,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_digest))
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val formattedDigestTime =
                    NotificationPolicy.formatTime(
                        settings.notificationDigestHour,
                        settings.notificationDigestMinute,
                    )
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_digest_title),
                            subtitle =
                                if (settings.notificationDigestEnabled) {
                                    stringResource(R.string.settings_notifications_digest_subtitle_on, formattedDigestTime)
                                } else {
                                    stringResource(R.string.settings_notifications_digest_subtitle_off)
                                },
                            icon = Icons.Rounded.Schedule,
                            checked = settings.notificationDigestEnabled,
                            onCheckedChange = viewModel::setNotificationDigestEnabled,
                            enabled = settings.notificationsEnabled,
                        )
                    }

                    1 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_digest_time_title),
                            subtitle = formattedDigestTime,
                            icon = Icons.Rounded.Schedule,
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingDigestTime = true },
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_burst_window_title),
                            subtitle =
                                pluralStringResource(
                                    R.plurals.settings_notifications_burst_window_minutes,
                                    settings.notificationBurstWindowMinutes,
                                    settings.notificationBurstWindowMinutes,
                                ),
                            icon = Icons.Rounded.Tune,
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingBurstWindow = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_quiet))
            SectionCard(
                itemCount = if (settings.notificationQuietHoursEnabled) 3 else 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_notifications_quiet_title),
                            subtitle =
                                if (settings.notificationQuietHoursEnabled) {
                                    "${NotificationPolicy.formatHour(
                                        settings.quietHoursStartHour,
                                    )} – ${NotificationPolicy.formatHour(settings.quietHoursEndHour)}"
                                } else {
                                    stringResource(R.string.settings_notifications_quiet_subtitle_off)
                                },
                            icon = Icons.Rounded.Bedtime,
                            checked = settings.notificationQuietHoursEnabled,
                            onCheckedChange = viewModel::setNotificationQuietHoursEnabled,
                            enabled = settings.notificationsEnabled,
                        )
                    }

                    1 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_quiet_start),
                            subtitle = NotificationPolicy.formatHour(settings.quietHoursStartHour),
                            icon = Icons.Rounded.Schedule,
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingQuietStart = true },
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_notifications_quiet_end),
                            subtitle = NotificationPolicy.formatHour(settings.quietHoursEndHour),
                            icon = Icons.Rounded.Schedule,
                            enabled = settings.notificationsEnabled,
                            onClick = { pickingQuietEnd = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_categories))
            SectionCard(
                itemCount = Category.entries.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val category = Category.entries[index]
                val enabled = category in settings.notificationCategories
                val isSilent = category in settings.silentNotificationCategories
                val channelId = NotificationHelper.channelIdForCategory(category)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(enabled = settings.notificationsEnabled) {
                                openNotificationChannelSettings(context, channelId)
                            }.padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = category.displayLabel(),
                            style = MaterialTheme.typography.titleMedium,
                            color =
                                if (settings.notificationsEnabled && enabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            text =
                                when {
                                    !enabled -> stringResource(R.string.settings_notifications_category_off)
                                    isSilent -> stringResource(R.string.settings_notifications_category_silent)
                                    else -> stringResource(R.string.settings_notifications_category_sound)
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { viewModel.toggleNotificationCategorySound(category) },
                        enabled = settings.notificationsEnabled && enabled,
                    ) {
                        Icon(
                            imageVector = if (isSilent) Icons.Rounded.NotificationsOff else Icons.Rounded.NotificationsActive,
                            contentDescription =
                                if (isSilent) {
                                    stringResource(R.string.settings_notifications_category_silent)
                                } else {
                                    stringResource(R.string.settings_notifications_category_sound)
                                },
                            tint =
                                if (settings.notificationsEnabled && enabled && !isSilent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { viewModel.toggleNotificationCategory(category) },
                        enabled = settings.notificationsEnabled,
                    )
                }
            }

            if (state.accounts.isNotEmpty()) {
                SectionHeader(stringResource(R.string.settings_notifications_section_per_account))
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    state.accounts.forEach { account ->
                        val isSilenced = account.id in settings.silencedAccountIds
                        val isExpanded = expandedAccountId == account.id
                        PerAccountNotificationCard(
                            account = account,
                            isSilenced = isSilenced,
                            isExpanded = isExpanded,
                            notificationsEnabled = settings.notificationsEnabled,
                            enabledCategories = settings.notificationCategories,
                            silentCategories = settings.silentNotificationCategories,
                            onToggleExpand = {
                                expandedAccountId = if (isExpanded) "" else account.id
                            },
                            onToggleMuted = { enabled ->
                                viewModel.setAccountSilenced(account.id, silenced = !enabled)
                            },
                            onOpenCategoryChannel = { category ->
                                openAccountNotificationChannel(context, account, category)
                            },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_cadence_rules))
            val cadenceRules = remember(state.streamRules) { state.streamRules.filter { it.deliveryMode != DeliveryMode.BLOCK } }
            if (cadenceRules.isEmpty()) {
                SectionCard(
                    itemCount = 1,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    SectionItem(
                        title = stringResource(R.string.settings_notifications_cadence_empty_title),
                        subtitle = stringResource(R.string.settings_notifications_cadence_empty_subtitle),
                        icon = Icons.Rounded.Tune,
                    )
                }
            } else {
                val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }
                SectionCard(
                    itemCount = cadenceRules.size,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val rule = cadenceRules[index]
                    val accountLabel =
                        rule.accountId?.let { id ->
                            accountsById[id]?.let { it.displayName.ifBlank { it.email } }
                        } ?: stringResource(R.string.settings_notifications_cadence_all_accounts)
                    val scopeLabel = rule.scopeKind.displayLabel()
                    val formattedScopeValue = formatStreamScopeValue(rule.scopeKind, rule.scopeValue)
                    val modeLabel = rule.deliveryMode.displayLabel()
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { editingStreamRule = rule }
                                .padding(
                                    start = OpenMailboxSpacing.lg,
                                    end = OpenMailboxSpacing.sm,
                                    top = OpenMailboxSpacing.md,
                                    bottom = OpenMailboxSpacing.md,
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "$scopeLabel · $formattedScopeValue",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$modeLabel · $accountLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { viewModel.deleteStreamRule(rule.id) }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(R.string.settings_notifications_cadence_reset),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
private fun PerAccountNotificationCard(
    account: Account,
    isSilenced: Boolean,
    isExpanded: Boolean,
    notificationsEnabled: Boolean,
    enabledCategories: Set<Category>,
    silentCategories: Set<Category>,
    onToggleExpand: () -> Unit,
    onToggleMuted: (enabled: Boolean) -> Unit,
    onOpenCategoryChannel: (Category) -> Unit,
) {
    val accountTitle = account.displayName.ifBlank { account.email }
    val statusSuffix =
        when {
            isSilenced -> stringResource(R.string.settings_notifications_account_muted)
            isExpanded -> stringResource(R.string.settings_notifications_account_channels_active)
            else -> stringResource(R.string.settings_notifications_account_tap_to_customize)
        }
    val headerSubtitle =
        if (account.email.isNotBlank() && account.email != accountTitle) {
            "${account.email} · $statusSuffix"
        } else {
            statusSuffix
        }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(enabled = notificationsEnabled, onClick = onToggleExpand)
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(accountColorFromArgb(account.color)),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = accountTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color =
                            if (notificationsEnabled) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = headerSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription =
                        if (isExpanded) {
                            stringResource(R.string.settings_notifications_account_collapse_cd)
                        } else {
                            stringResource(R.string.settings_notifications_account_expand_cd)
                        },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Switch(
                    checked = !isSilenced,
                    onCheckedChange = onToggleMuted,
                    enabled = notificationsEnabled,
                )
            }

            AnimatedVisibility(visible = isExpanded && notificationsEnabled) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = OpenMailboxSpacing.lg),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                    Category.entries.forEachIndexed { idx, category ->
                        val categoryEnabled = category in enabledCategories
                        val categorySilent = category in silentCategories
                        val icon =
                            when {
                                isSilenced || !categoryEnabled -> Icons.Rounded.NotificationsOff
                                categorySilent -> Icons.Rounded.Tune
                                category == Category.PRIMARY -> Icons.Rounded.NotificationsActive
                                else -> Icons.Rounded.Notifications
                            }
                        val iconTint =
                            if (!isSilenced && categoryEnabled && !categorySilent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        val rowSubtitle =
                            when {
                                isSilenced -> {
                                    stringResource(R.string.settings_notifications_account_muted)
                                }

                                !categoryEnabled -> {
                                    stringResource(R.string.settings_notifications_category_off)
                                }

                                categorySilent -> {
                                    stringResource(R.string.settings_notifications_category_silent)
                                }

                                category == Category.PRIMARY -> {
                                    stringResource(R.string.settings_notifications_channel_primary_subtitle)
                                }

                                category == Category.TRANSACTIONS -> {
                                    stringResource(R.string.settings_notifications_channel_transactions_subtitle)
                                }

                                else -> {
                                    stringResource(R.string.settings_notifications_channel_customize_subtitle)
                                }
                            }
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = OpenMailboxSpacing.lg),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                            )
                        }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clickable { onOpenCategoryChannel(category) }
                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = category.displayLabel(),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = rowSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun openAccountNotificationChannel(
    context: Context,
    account: Account,
    category: Category,
) {
    NotificationHelper(context).ensureAccountChannels(account)
    openNotificationChannelSettings(
        context = context,
        channelId = NotificationHelper.channelIdForAccountCategory(account.id, category),
    )
}

@Composable
private fun StreamScopeKind.displayLabel(): String =
    when (this) {
        StreamScopeKind.STREAM -> stringResource(R.string.cadence_scope_stream)
        StreamScopeKind.SENDER -> stringResource(R.string.cadence_scope_sender)
        StreamScopeKind.DOMAIN -> stringResource(R.string.cadence_scope_domain)
        StreamScopeKind.CATEGORY -> stringResource(R.string.cadence_scope_category)
    }

@Composable
private fun DeliveryMode.displayLabel(): String =
    when (this) {
        DeliveryMode.INSTANT -> stringResource(R.string.cadence_mode_instant_title)
        DeliveryMode.BURST_COALESCED -> stringResource(R.string.cadence_mode_burst_title)
        DeliveryMode.SCHEDULED_DIGEST -> stringResource(R.string.cadence_mode_digest_title)
        DeliveryMode.SILENT_IN_INBOX -> stringResource(R.string.cadence_mode_silent_title)
        DeliveryMode.BLOCK -> stringResource(R.string.cadence_mode_block_title)
    }

@Composable
private fun DeliveryModePickerDialog(
    rule: StreamRule,
    onSelectMode: (DeliveryMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.settings_notifications_cadence_edit_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = formatStreamScopeValue(rule.scopeKind, rule.scopeValue),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DeliveryMode.entries.filter { it != DeliveryMode.BLOCK }.forEach { mode ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelectMode(mode) }
                                .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = mode == rule.deliveryMode,
                            onClick = { onSelectMode(mode) },
                        )
                        Text(
                            text = mode.displayLabel(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
private fun HourPickerDialog(
    title: String,
    selectedHour: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                modifier =
                    Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
            ) {
                (0..23).forEach { hour ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(hour) }
                                .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = hour == selectedHour,
                            onClick = { onSelect(hour) },
                        )
                        Text(
                            text = NotificationPolicy.formatHour(hour),
                            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DigestTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    is24Hour: Boolean,
    onConfirm: (hour: Int, minute: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val timePickerState =
        rememberTimePickerState(
            initialHour = initialHour.coerceIn(0, 23),
            initialMinute = initialMinute.coerceIn(0, 59),
            is24Hour = is24Hour,
        )
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = {
            Text(
                text = stringResource(R.string.settings_notifications_digest_time_dialog),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            TimePicker(state = timePickerState)
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(timePickerState.hour, timePickerState.minute) },
                shape = CircleShape,
            ) {
                Text(stringResource(R.string.settings_save))
            }
        },
    )
}

private val BURST_WINDOW_MINUTE_OPTIONS = listOf(5, 10, 15, 30, 60, 120)

@Composable
private fun BurstWindowPickerDialog(
    selectedMinutes: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options =
        remember(selectedMinutes) {
            (BURST_WINDOW_MINUTE_OPTIONS + selectedMinutes.coerceIn(1, 120)).distinct().sorted()
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = {
            Text(
                text = stringResource(R.string.settings_notifications_burst_window_dialog),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column {
                options.forEach { minutes ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(minutes) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = minutes == selectedMinutes,
                            onClick = { onSelect(minutes) },
                        )
                        Text(
                            text =
                                pluralStringResource(
                                    R.plurals.settings_notifications_burst_window_minutes,
                                    minutes,
                                    minutes,
                                ),
                            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_close))
            }
        },
    )
}

@Composable
private fun NotificationTriageAction.displayLabel(): String =
    when (this) {
        NotificationTriageAction.ARCHIVE -> stringResource(R.string.action_archive)
        NotificationTriageAction.DELETE -> stringResource(R.string.action_delete)
    }

@Composable
private fun NotificationTriageAction.displaySubtitle(): String =
    when (this) {
        NotificationTriageAction.ARCHIVE -> stringResource(R.string.settings_notifications_triage_action_archive_subtitle)
        NotificationTriageAction.DELETE -> stringResource(R.string.settings_notifications_triage_action_delete_subtitle)
    }

@Composable
private fun NotificationTriageActionPickerDialog(
    selectedAction: NotificationTriageAction,
    onSelect: (NotificationTriageAction) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = thingsDialogContainerColor(),
        title = {
            Text(
                text = stringResource(R.string.settings_notifications_triage_action_dialog),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                NotificationTriageAction.entries.forEach { action ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(action) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = action == selectedAction,
                            onClick = { onSelect(action) },
                        )
                        Column(
                            modifier = Modifier.padding(start = OpenMailboxSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = action.displayLabel(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = action.displaySubtitle(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}
