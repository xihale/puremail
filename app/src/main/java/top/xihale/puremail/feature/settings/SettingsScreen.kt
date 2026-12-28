package top.xihale.puremail.feature.settings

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
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.editorialTitleStyle
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.icons.AccessibilityNew
import top.xihale.puremail.ui.icons.Backup
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.HelpOutline
import top.xihale.puremail.ui.icons.MarkEmailRead
import top.xihale.puremail.ui.icons.Palette
import top.xihale.puremail.ui.icons.Storage
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.util.runSuspendCatching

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
    modifier: Modifier = Modifier,
    onOpenBackup: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    onOpenPushRelay: () -> Unit = {},
    onOpenHelpDiagnostics: () -> Unit = {},
    onOpenTemplates: () -> Unit = {},
    onOpenInboxRules: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val templates by mailRepository.templates.collectAsStateWithLifecycle()
    val inboxRules by mailRepository.inboxRules.collectAsStateWithLifecycle()
    LaunchedEffect(mailRepository) {
        runSuspendCatching { mailRepository.refreshInboxRules() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val themeLabel =
        when (state.settings.themePreference) {
            ThemePreference.SYSTEM -> {
                stringResource(R.string.settings_theme_system)
            }

            ThemePreference.LIGHT -> {
                stringResource(R.string.settings_theme_light)
            }

            ThemePreference.DARK -> {
                if (state.settings.pureDark) {
                    stringResource(R.string.settings_theme_pure_dark)
                } else {
                    stringResource(R.string.settings_theme_dark)
                }
            }
        }
    val appearanceSubtitle =
        if (state.settings.dynamicColor) {
            stringResource(R.string.settings_appearance_dynamic_suffix, themeLabel)
        } else {
            themeLabel
        }
    val notificationsSubtitle =
        when {
            !state.settings.notificationsEnabled -> {
                stringResource(R.string.settings_notifications_off)
            }

            state.settings.pushRelayEnabled && state.settings.unifiedPushEndpoint.isNotBlank() -> {
                stringResource(R.string.settings_notifications_on_relay)
            }

            state.settings.pushEnabled -> {
                stringResource(R.string.settings_notifications_on_push)
            }

            state.settings.backgroundSyncEnabled -> {
                stringResource(
                    R.string.settings_notifications_on_periodic_interval,
                    state.settings.backgroundSyncIntervalMinutes,
                )
            }

            else -> {
                stringResource(R.string.settings_notifications_on_manual)
            }
        }
    val authIssuesCount = state.authRequiredAccountIds.size

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = editorialTitleStyle(),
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
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
            )
        },
    ) { innerPadding ->
        AdaptiveCenteredBox(
            maxWidth = AdaptiveFormMaxWidth,
            modifier = Modifier.padding(innerPadding),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
            ) {
                SectionHeader(stringResource(R.string.settings_section_mail))
                SectionCard(
                    itemCount = 2,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_accounts_title),
                                subtitle =
                                    if (state.accounts.isEmpty()) {
                                        stringResource(R.string.settings_accounts_empty_subtitle)
                                    } else {
                                        state.accounts.joinToString(", ") { it.email }
                                    },
                                icon = Icons.Rounded.AccountCircle,
                                showIconBadge = true,
                                badgeText =
                                    if (authIssuesCount > 0) {
                                        pluralStringResource(R.plurals.settings_accounts_reconnect_badge, authIssuesCount, authIssuesCount)
                                    } else {
                                        state.accounts.size.toString()
                                    },
                                badgeContainerColor =
                                    if (authIssuesCount > 0) {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    },
                                badgeContentColor =
                                    if (authIssuesCount > 0) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                onClick = onOpenAccounts,
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.settings_templates_title),
                                subtitle = stringResource(R.string.settings_templates_subtitle),
                                icon = Icons.Rounded.Description,
                                showIconBadge = true,
                                badgeText = if (templates.isNotEmpty()) templates.size.toString() else null,
                                onClick = onOpenTemplates,
                            )
                        }
                    }
                }

                SectionHeader(stringResource(R.string.settings_section_preferences))
                SectionCard(
                    itemCount = 5,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_appearance_title),
                                subtitle = appearanceSubtitle,
                                icon = Icons.Rounded.Palette,
                                showIconBadge = true,
                                onClick = onOpenAppearance,
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_reading_title),
                                subtitle = stringResource(R.string.settings_reading_subtitle),
                                icon = Icons.Rounded.MarkEmailRead,
                                showIconBadge = true,
                                onClick = onOpenReading,
                            )
                        }

                        2 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_inbox_rules_title),
                                subtitle = stringResource(R.string.settings_inbox_rules_subtitle),
                                icon = Icons.Rounded.Tune,
                                showIconBadge = true,
                                badgeText = if (inboxRules.isNotEmpty()) inboxRules.size.toString() else null,
                                onClick = onOpenInboxRules,
                            )
                        }

                        3 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_notifications_title),
                                subtitle = notificationsSubtitle,
                                icon = Icons.Rounded.Notifications,
                                showIconBadge = true,
                                onClick = onOpenNotifications,
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.settings_accessibility_title),
                                subtitle =
                                    if (state.settings.reduceMotion) {
                                        stringResource(R.string.settings_accessibility_reduce_motion_on)
                                    } else {
                                        stringResource(R.string.settings_accessibility_default_subtitle)
                                    },
                                icon = Icons.Rounded.AccessibilityNew,
                                showIconBadge = true,
                                onClick = onOpenAccessibility,
                            )
                        }
                    }
                }

                SectionHeader(stringResource(R.string.settings_section_system))
                SectionCard(
                    itemCount = 5,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_security_title),
                                subtitle =
                                    if (state.settings.appLockEnabled) {
                                        stringResource(R.string.settings_security_app_lock_on)
                                    } else if (state.settings.hideAppInRecents) {
                                        stringResource(R.string.settings_security_hidden_recents)
                                    } else {
                                        stringResource(R.string.settings_security_default_subtitle)
                                    },
                                icon = Icons.Rounded.Lock,
                                showIconBadge = true,
                                onClick = onOpenSecurity,
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_storage_title),
                                subtitle = stringResource(R.string.settings_storage_subtitle),
                                icon = Icons.Rounded.Storage,
                                showIconBadge = true,
                                onClick = onOpenStorage,
                            )
                        }

                        2 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_backup_title),
                                subtitle = stringResource(R.string.settings_backup_subtitle),
                                icon = Icons.Rounded.Backup,
                                showIconBadge = true,
                                onClick = onOpenBackup,
                            )
                        }

                        3 -> {
                            SectionItem(
                                title = stringResource(R.string.settings_help_diagnostics_title),
                                subtitle = stringResource(R.string.settings_help_diagnostics_subtitle),
                                icon = Icons.AutoMirrored.Rounded.HelpOutline,
                                showIconBadge = true,
                                onClick = onOpenHelpDiagnostics,
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.settings_about_title),
                                subtitle = stringResource(R.string.settings_about_version_license, BuildConfig.VERSION_NAME),
                                icon = Icons.Rounded.Info,
                                showIconBadge = true,
                                onClick = onOpenAbout,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
            }
        }
    }
}
