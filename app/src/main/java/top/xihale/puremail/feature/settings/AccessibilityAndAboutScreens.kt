package top.xihale.puremail.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.PureMailSealBadge
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SectionSwitchItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.icons.Animation
import top.xihale.puremail.ui.icons.Code
import top.xihale.puremail.ui.icons.FormatColorText
import top.xihale.puremail.ui.icons.Gavel
import top.xihale.puremail.ui.icons.Security
import top.xihale.puremail.ui.icons.Vibration

/**
 * Accessibility settings: Reduce Motion (switches `MotionScheme.expressive()` to `standard()`)
 * and Haptic Feedback toggle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccessibilitySettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenReadingTextSize: () -> Unit = {},
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_accessibility_title),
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
            SectionHeader(stringResource(R.string.settings_accessibility_section_reading))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.settings_reading_text_size_title),
                    subtitle =
                        stringResource(
                            R.string.settings_accessibility_reading_text_size_subtitle,
                            settings.readingTextScalePercent,
                        ),
                    icon = Icons.Rounded.FormatColorText,
                    onClick = onOpenReadingTextSize,
                )
            }

            SectionHeader(stringResource(R.string.settings_accessibility_section_motion))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_accessibility_reduce_motion_title),
                            subtitle = stringResource(R.string.settings_accessibility_reduce_motion_subtitle),
                            icon = Icons.Rounded.Animation,
                            checked = settings.reduceMotion,
                            onCheckedChange = viewModel::setReduceMotion,
                        )
                    }

                    else -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.settings_accessibility_haptics_title),
                            subtitle = stringResource(R.string.settings_accessibility_haptics_subtitle),
                            icon = Icons.Rounded.Vibration,
                            checked = settings.hapticsEnabled,
                            onCheckedChange = viewModel::setHapticsEnabled,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

/**
 * About PureMail screen: version, maintainer, AGPL-3.0 §5d legal & no-warranty notices,
 * upstream OpenMailbox acknowledgements, and open-source component notices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutSettingsScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val licenses =
        listOf(
            stringResource(R.string.settings_about_oss_engine_name) to stringResource(R.string.settings_about_oss_engine_detail),
            stringResource(R.string.settings_about_oss_uniffi_name) to stringResource(R.string.settings_about_oss_uniffi_detail),
            stringResource(R.string.settings_about_oss_compose_name) to stringResource(R.string.settings_about_oss_compose_detail),
            stringResource(R.string.settings_about_oss_androidx_name) to stringResource(R.string.settings_about_oss_compose_detail),
            stringResource(R.string.settings_about_oss_coil_name) to stringResource(R.string.settings_about_oss_compose_detail),
        )

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_about_title),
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
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))

            PureMailSealBadge(
                badgeSize = 80.dp,
                logoSize = 60.dp,
            )

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))

            Text(
                text = stringResource(R.string.settings_about_app_name),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.5).sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_about_version_full, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_about_maintainer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_about_tagline),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier =
                    Modifier.padding(
                        horizontal = OpenMailboxSpacing.xl,
                        vertical = OpenMailboxSpacing.sm,
                    ),
            )

            SectionHeader(stringResource(R.string.settings_about_section_license), modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_about_license_agpl_title),
                            subtitle = stringResource(R.string.settings_about_license_agpl_subtitle),
                            icon = Icons.Rounded.Gavel,
                        )
                    }

                    1 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_about_no_warranty_title),
                            subtitle = stringResource(R.string.settings_about_no_warranty_subtitle),
                            icon = Icons.Rounded.Info,
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_about_encryption_title),
                            subtitle = stringResource(R.string.settings_about_encryption_subtitle),
                            icon = Icons.Rounded.Security,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_about_section_acknowledgements), modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionItem(
                            title = stringResource(R.string.settings_about_upstream_title),
                            subtitle = stringResource(R.string.settings_about_upstream_subtitle),
                            icon = Icons.Rounded.Favorite,
                        )
                    }

                    else -> {
                        SectionItem(
                            title = stringResource(R.string.settings_about_upstream_repo_title),
                            subtitle = "https://github.com/SoluceTechnologies/openmailbox",
                            icon = Icons.Rounded.Code,
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.settings_about_section_oss), modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = licenses.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (name, detail) = licenses[index]
                SectionItem(
                    title = name,
                    subtitle = detail,
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
