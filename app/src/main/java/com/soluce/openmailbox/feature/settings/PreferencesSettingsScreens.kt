package com.soluce.openmailbox.feature.settings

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.data.SwipeAction
import com.soluce.openmailbox.data.ThemePreference
import com.soluce.openmailbox.data.TimeFormatPreference
import com.soluce.openmailbox.push.NotificationPolicy
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.SectionCard
import com.soluce.openmailbox.ui.components.SectionHeader
import com.soluce.openmailbox.ui.components.SectionItem
import com.soluce.openmailbox.ui.components.displayLabel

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
                title = { Text("Appearance", style = MaterialTheme.typography.titleLarge) },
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
            SectionHeader("Theme")
            val themes = listOf(
                Triple(ThemePreference.SYSTEM, "Follow system", Icons.Rounded.BrightnessAuto),
                Triple(ThemePreference.LIGHT, "Light", Icons.Rounded.LightMode),
                Triple(ThemePreference.DARK, "Dark", Icons.Rounded.DarkMode),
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

            SectionHeader("Colors")
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Dynamic color",
                        subtitle = if (supportsDynamicColor) {
                            "Match your Android wallpaper colors"
                        } else {
                            "Requires Android 12 or newer"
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
                        title = "Pure dark mode",
                        subtitle = "True black background in dark theme for OLED displays",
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

            SectionHeader("Time format")
            val formats = listOf(
                TimeFormatPreference.SYSTEM to "System default",
                TimeFormatPreference.H12 to "12-hour (2:30 PM)",
                TimeFormatPreference.H24 to "24-hour (14:30)",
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
            title = "Swipe left action",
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
            title = "Swipe right action",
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
                title = { Text("Reading & Actions", style = MaterialTheme.typography.titleLarge) },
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
            SectionHeader("Message privacy & layout")
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Load remote images",
                        subtitle = "Automatically load external images in messages",
                        icon = Icons.Rounded.Image,
                        trailing = {
                            Switch(
                                checked = settings.loadRemoteImages,
                                onCheckedChange = viewModel::setLoadRemoteImages,
                            )
                        },
                    )
                    1 -> SectionItem(
                        title = "Contact pictures",
                        subtitle = "Show sender avatars when available",
                        icon = Icons.Rounded.Person,
                        trailing = {
                            Switch(
                                checked = settings.contactPictures,
                                onCheckedChange = viewModel::setContactPictures,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = "Inbox categories",
                        subtitle = "Group inbox into Primary, Transactions, Updates & Promotions",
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

            SectionHeader("Swipe gestures")
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Swipe left",
                        subtitle = settings.swipeLeft.displayLabel(),
                        icon = Icons.Rounded.SwipeLeft,
                        onClick = { pickingSwipeLeft = true },
                    )
                    else -> SectionItem(
                        title = "Swipe right",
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
                Text("Close")
            }
        },
    )
}

private fun SwipeAction.displayLabel(): String = when (this) {
    SwipeAction.ARCHIVE -> "Archive"
    SwipeAction.DELETE -> "Delete"
    SwipeAction.MARK_READ -> "Mark read / unread"
    SwipeAction.FLAG -> "Star / Flag"
    SwipeAction.REMIND -> "Remind me"
    SwipeAction.NONE -> "None"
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
            title = "Quiet hours start",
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
            title = "Quiet hours end",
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
                title = { Text("Notifications", style = MaterialTheme.typography.titleLarge) },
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
            SectionHeader("Delivery")
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Enable notifications",
                        subtitle = "Show Android notifications for incoming mail",
                        icon = Icons.Rounded.NotificationsActive,
                        trailing = {
                            Switch(
                                checked = settings.notificationsEnabled,
                                onCheckedChange = viewModel::setNotificationsEnabled,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = "Background push (IMAP IDLE)",
                        subtitle = "Maintain a lightweight foreground connection for instant alerts",
                        icon = Icons.Rounded.Sync,
                        trailing = {
                            Switch(
                                checked = settings.pushEnabled,
                                onCheckedChange = viewModel::setPushEnabled,
                                enabled = settings.notificationsEnabled,
                            )
                        },
                    )
                }
            }

            SectionHeader("Behavior & privacy")
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Hide content on lock screen",
                        subtitle = "Show only \"New email\" until your device is unlocked",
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
                        title = "Group by account",
                        subtitle = "Bundle notifications separately for each email account",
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
                        title = "Quick actions",
                        subtitle = "Inline Reply, Mark read, and Archive buttons on notifications",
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

            SectionHeader("Quiet hours")
            SectionCard(
                itemCount = if (settings.notificationQuietHoursEnabled) 3 else 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Silence during quiet hours",
                        subtitle = if (settings.notificationQuietHoursEnabled) {
                            "${NotificationPolicy.formatHour(settings.quietHoursStartHour)} – ${NotificationPolicy.formatHour(settings.quietHoursEndHour)}"
                        } else {
                            "Deliver notifications silently during scheduled hours"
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
                        title = "Start time",
                        subtitle = NotificationPolicy.formatHour(settings.quietHoursStartHour),
                        icon = Icons.Rounded.Schedule,
                        onClick = if (settings.notificationsEnabled) {
                            { pickingQuietStart = true }
                        } else {
                            null
                        },
                    )
                    else -> SectionItem(
                        title = "End time",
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

            SectionHeader("Notify for categories")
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
                SectionHeader("Per-account notifications")
                SectionCard(itemCount = state.accounts.size) { index ->
                    val account = state.accounts[index]
                    val isSilenced = account.id in settings.silencedAccountIds
                    SectionItem(
                        title = account.displayName.ifBlank { account.email },
                        subtitle = if (isSilenced) "Muted" else "Notifications active",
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
                Text("Close")
            }
        },
    )
}
