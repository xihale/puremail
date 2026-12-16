package com.soluce.openmailbox.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.BuildConfig
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.data.ThemePreference
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.SectionCard
import com.soluce.openmailbox.ui.components.SectionHeader
import com.soluce.openmailbox.ui.components.SectionItem

/**
 * Settings Hub screen with collapsing `LargeTopAppBar` and M3 Expressive grouped segmented
 * cards matching `stitch_design_spec.md` §5.7.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenReading: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenBackup: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val themeLabel = when (state.settings.themePreference) {
        ThemePreference.SYSTEM -> "System"
        ThemePreference.LIGHT -> "Light"
        ThemePreference.DARK -> if (state.settings.pureDark) "Pure Dark" else "Dark"
    }
    val appearanceSubtitle = buildString {
        append(themeLabel)
        if (state.settings.dynamicColor) append(" · Dynamic Color")
    }
    val notificationsSubtitle = when {
        !state.settings.notificationsEnabled -> "Off"
        state.settings.pushEnabled -> "On · Background push active"
        else -> "On · Periodic check"
    }
    val authIssuesCount = state.authRequiredAccountIds.size

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineMedium,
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
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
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
            SectionHeader("Mail")
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = "Accounts",
                    subtitle = if (state.accounts.isEmpty()) {
                        "Add your first email account"
                    } else {
                        state.accounts.joinToString(", ") { it.email }
                    },
                    icon = Icons.Rounded.AccountCircle,
                    badgeText = if (authIssuesCount > 0) {
                        "$authIssuesCount reconnect"
                    } else {
                        state.accounts.size.toString()
                    },
                    badgeContainerColor = if (authIssuesCount > 0) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    badgeContentColor = if (authIssuesCount > 0) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    onClick = onOpenAccounts,
                )
            }

            SectionHeader("Preferences")
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Appearance",
                        subtitle = appearanceSubtitle,
                        icon = Icons.Rounded.Palette,
                        onClick = onOpenAppearance,
                    )
                    1 -> SectionItem(
                        title = "Reading & Actions",
                        subtitle = "Remote images, categories, swipe gestures",
                        icon = Icons.Rounded.MarkEmailRead,
                        onClick = onOpenReading,
                    )
                    else -> SectionItem(
                        title = "Notifications",
                        subtitle = notificationsSubtitle,
                        icon = Icons.Rounded.Notifications,
                        onClick = onOpenNotifications,
                    )
                }
            }

            SectionHeader("System")
            SectionCard(
                itemCount = 4,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Security & Privacy",
                        subtitle = if (state.settings.appLockEnabled) {
                            "App Lock on"
                        } else if (state.settings.hideAppInRecents) {
                            "Hidden in Recents"
                        } else {
                            "App Lock, biometrics & screen privacy"
                        },
                        icon = Icons.Rounded.Lock,
                        onClick = onOpenSecurity,
                    )
                    1 -> SectionItem(
                        title = "Backup & Restore",
                        subtitle = "Encrypted .ombak export & import",
                        icon = Icons.Rounded.Backup,
                        onClick = onOpenBackup,
                    )
                    2 -> SectionItem(
                        title = "Accessibility",
                        subtitle = if (state.settings.reduceMotion) "Reduce motion on" else "Motion & haptics",
                        icon = Icons.Rounded.AccessibilityNew,
                        onClick = onOpenAccessibility,
                    )
                    else -> SectionItem(
                        title = "About OpenMailbox",
                        subtitle = "v${BuildConfig.VERSION_NAME} · AGPL-3.0",
                        icon = Icons.Rounded.Info,
                        onClick = onOpenAbout,
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
