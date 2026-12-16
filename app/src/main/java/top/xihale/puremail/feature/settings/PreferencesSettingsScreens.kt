package top.xihale.puremail.feature.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Quickreply
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SwipeLeft
import androidx.compose.material.icons.rounded.SwipeRight
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.displayLabel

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
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text(stringResource(R.string.settings_appearance_title), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_appearance_section_theme))
            val themes = listOf(
                Triple(ThemePreference.SYSTEM, stringResource(R.string.settings_theme_follow_system), Icons.Rounded.BrightnessAuto),
                Triple(ThemePreference.LIGHT, stringResource(R.string.settings_theme_light), Icons.Rounded.LightMode),
                Triple(ThemePreference.DARK, stringResource(R.string.settings_theme_dark), Icons.Rounded.DarkMode),
            )
            SectionCard(
                itemCount = themes.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (pref, label, icon) = themes[index]
                SectionItem(
                    title = label,
                    icon = icon,
                    onClick = { viewModel.setThemePreference(pref) },
                    trailing = {
                        RadioButton(
                            selected = settings.themePreference == pref,
                            onClick = { viewModel.setThemePreference(pref) },
                        )
                    },
                )
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_colors))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_appearance_dynamic_color_title),
                        subtitle = if (supportsDynamicColor) {
                            stringResource(R.string.settings_appearance_dynamic_color_subtitle)
                        } else {
                            stringResource(R.string.settings_appearance_dynamic_color_unsupported)
                        },
                        icon = Icons.Rounded.Palette,
                        trailing = {
                            Switch(
                                checked = settings.dynamicColor && supportsDynamicColor,
                                onCheckedChange = viewModel::setDynamicColor,
                                enabled = supportsDynamicColor,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_appearance_pure_dark_title),
                        subtitle = stringResource(R.string.settings_appearance_pure_dark_subtitle),
                        icon = Icons.Rounded.Contrast,
                        trailing = {
                            Switch(
                                checked = settings.pureDark,
                                onCheckedChange = viewModel::setPureDark,
                            )
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_appearance_section_time_format))
            val formats = listOf(
                TimeFormatPreference.SYSTEM to stringResource(R.string.settings_time_format_system),
                TimeFormatPreference.H12 to stringResource(R.string.settings_time_format_12h),
                TimeFormatPreference.H24 to stringResource(R.string.settings_time_format_24h),
            )
            SectionCard(
                itemCount = formats.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (fmt, label) = formats[index]
                SectionItem(
                    title = label,
                    icon = Icons.Rounded.Schedule,
                    onClick = { viewModel.setTimeFormat(fmt) },
                    trailing = {
                        RadioButton(
                            selected = settings.timeFormat == fmt,
                            onClick = { viewModel.setTimeFormat(fmt) },
                        )
                    },
                )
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
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    var pickingSwipeLeft by remember { mutableStateOf(false) }
    var pickingSwipeRight by remember { mutableStateOf(false) }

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

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text(stringResource(R.string.settings_reading_title), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_reading_section_privacy_layout))
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_reading_remote_images_title),
                        subtitle = stringResource(R.string.settings_reading_remote_images_subtitle),
                        icon = Icons.Rounded.Image,
                        trailing = {
                            Switch(
                                checked = settings.loadRemoteImages,
                                onCheckedChange = viewModel::setLoadRemoteImages,
                            )
                        },
                    )
                    1 -> SectionItem(
                        title = stringResource(R.string.settings_reading_contact_pictures_title),
                        subtitle = stringResource(R.string.settings_reading_contact_pictures_subtitle),
                        icon = Icons.Rounded.Person,
                        trailing = {
                            Switch(
                                checked = settings.contactPictures,
                                onCheckedChange = viewModel::setContactPictures,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_reading_categories_title),
                        subtitle = stringResource(R.string.settings_reading_categories_subtitle),
                        icon = Icons.Rounded.Inbox,
                        trailing = {
                            Switch(
                                checked = settings.categoriesEnabled,
                                onCheckedChange = viewModel::setCategoriesEnabled,
                            )
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_reading_section_swipe))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_reading_swipe_left),
                        subtitle = settings.swipeLeft.displayLabel(),
                        icon = Icons.Rounded.SwipeLeft,
                        onClick = { pickingSwipeLeft = true },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_reading_swipe_right),
                        subtitle = settings.swipeRight.displayLabel(),
                        icon = Icons.Rounded.SwipeRight,
                        onClick = { pickingSwipeRight = true },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                SwipeAction.entries.forEach { action ->
                    Row(
                        modifier = Modifier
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
private fun SwipeAction.displayLabel(): String = when (this) {
    SwipeAction.ARCHIVE -> stringResource(R.string.settings_swipe_archive)
    SwipeAction.DELETE -> stringResource(R.string.settings_swipe_delete)
    SwipeAction.MARK_READ -> stringResource(R.string.settings_swipe_mark_read)
    SwipeAction.FLAG -> stringResource(R.string.settings_swipe_flag)
    SwipeAction.REMIND -> stringResource(R.string.settings_swipe_remind)
    SwipeAction.NONE -> stringResource(R.string.settings_swipe_none)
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
    onOpenPushRelay: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings
    var pickingQuietStart by remember { mutableStateOf(false) }
    var pickingQuietEnd by remember { mutableStateOf(false) }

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

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text(stringResource(R.string.settings_notifications_title), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            NotificationPermissionBanner()

            SectionHeader(stringResource(R.string.settings_notifications_section_delivery))
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_enable_title),
                        subtitle = stringResource(R.string.settings_notifications_enable_subtitle),
                        icon = Icons.Rounded.NotificationsActive,
                        trailing = {
                            Switch(
                                checked = settings.notificationsEnabled,
                                onCheckedChange = viewModel::setNotificationsEnabled,
                            )
                        },
                    )
                    1 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_push_title),
                        subtitle = stringResource(R.string.settings_notifications_push_subtitle),
                        icon = Icons.Rounded.Sync,
                        trailing = {
                            Switch(
                                checked = settings.pushEnabled,
                                onCheckedChange = viewModel::setPushEnabled,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_notifications_relay_title),
                        subtitle = if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                            stringResource(R.string.settings_notifications_relay_subtitle_on, settings.pushRelayUrl)
                        } else {
                            stringResource(R.string.settings_notifications_relay_subtitle_off)
                        },
                        icon = Icons.Rounded.CloudSync,
                        onClick = onOpenPushRelay,
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_behavior))
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_hide_content_title),
                        subtitle = stringResource(R.string.settings_notifications_hide_content_subtitle),
                        icon = Icons.Rounded.Lock,
                        trailing = {
                            Switch(
                                checked = settings.notificationPrivacyHideContent,
                                onCheckedChange = viewModel::setNotificationPrivacyHideContent,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                    1 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_group_title),
                        subtitle = stringResource(R.string.settings_notifications_group_subtitle),
                        icon = Icons.Rounded.Forum,
                        trailing = {
                            Switch(
                                checked = settings.notificationGroupByAccount,
                                onCheckedChange = viewModel::setNotificationGroupByAccount,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_notifications_quick_actions_title),
                        subtitle = stringResource(R.string.settings_notifications_quick_actions_subtitle),
                        icon = Icons.Rounded.Quickreply,
                        trailing = {
                            Switch(
                                checked = settings.notificationShowQuickActions,
                                onCheckedChange = viewModel::setNotificationShowQuickActions,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_quiet))
            SectionCard(
                itemCount = if (settings.notificationQuietHoursEnabled) 3 else 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_quiet_title),
                        subtitle = if (settings.notificationQuietHoursEnabled) {
                            "${NotificationPolicy.formatHour(settings.quietHoursStartHour)} – ${NotificationPolicy.formatHour(settings.quietHoursEndHour)}"
                        } else {
                            stringResource(R.string.settings_notifications_quiet_subtitle_off)
                        },
                        icon = Icons.Rounded.Bedtime,
                        trailing = {
                            Switch(
                                checked = settings.notificationQuietHoursEnabled,
                                onCheckedChange = viewModel::setNotificationQuietHoursEnabled,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                    1 -> SectionItem(
                        title = stringResource(R.string.settings_notifications_quiet_start),
                        subtitle = NotificationPolicy.formatHour(settings.quietHoursStartHour),
                        icon = Icons.Rounded.Schedule,
                        onClick = if (settings.notificationsEnabled) {
                            { pickingQuietStart = true }
                        } else {
                            null
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.settings_notifications_quiet_end),
                        subtitle = NotificationPolicy.formatHour(settings.quietHoursEndHour),
                        icon = Icons.Rounded.Schedule,
                        onClick = if (settings.notificationsEnabled) {
                            { pickingQuietEnd = true }
                        } else {
                            null
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.settings_notifications_section_categories))
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
            ) {
                FlowRow(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Category.entries.forEach { category ->
                        FilterChip(
                            selected = category in settings.notificationCategories,
                            onClick = { viewModel.toggleNotificationCategory(category) },
                            enabled = settings.notificationsEnabled,
                            label = { Text(category.displayLabel()) },
                        )
                    }
                }
            }

            if (state.accounts.isNotEmpty()) {
                SectionHeader(stringResource(R.string.settings_notifications_section_per_account))
                SectionCard(itemCount = state.accounts.size) { index ->
                    val account = state.accounts[index]
                    val isSilenced = account.id in settings.silencedAccountIds
                    SectionItem(
                        title = account.displayName.ifBlank { account.email },
                        subtitle = if (isSilenced) {
                            stringResource(R.string.settings_notifications_account_muted)
                        } else {
                            stringResource(R.string.settings_notifications_account_active)
                        },
                        trailing = {
                            Switch(
                                checked = !isSilenced,
                                onCheckedChange = { enabled ->
                                    viewModel.setAccountSilenced(account.id, silenced = !enabled)
                                },
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                (0..23).forEach { hour ->
                    Row(
                        modifier = Modifier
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
