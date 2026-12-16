package top.xihale.puremail.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.BrandCerulean
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem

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
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(mailRepository, settingsRepository),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = state.settings

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("Accessibility", style = MaterialTheme.typography.titleLarge) },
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
            SectionHeader("Motion & touch")
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Reduce motion",
                        subtitle = "Use calmer, shorter transitions instead of expressive springs",
                        icon = Icons.Rounded.Animation,
                        trailing = {
                            Switch(
                                checked = settings.reduceMotion,
                                onCheckedChange = viewModel::setReduceMotion,
                            )
                        },
                    )
                    else -> SectionItem(
                        title = "Haptic feedback",
                        subtitle = "Subtle tactile confirmation for swipe and selection actions",
                        icon = Icons.Rounded.Vibration,
                        trailing = {
                            Switch(
                                checked = settings.hapticsEnabled,
                                onCheckedChange = viewModel::setHapticsEnabled,
                            )
                        },
                    )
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
    val licenses = listOf(
        "PureMail / OpenMailbox Rust Mail Engine" to "Direct IMAP, SMTP, MIME, OAuth & SQLite FTS5 · AGPL-3.0-only",
        "UniFFI & JNA" to "Mozilla Public License 2.0 / Apache-2.0",
        "Jetpack Compose & Material 3 Expressive" to "Apache License 2.0",
        "AndroidX DataStore, Browser & WorkManager" to "Apache License 2.0",
        "Coil 3 & Kotlinx Coroutines/Serialization" to "Apache License 2.0",
    )

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("About PureMail", style = MaterialTheme.typography.titleLarge) },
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
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))

            Surface(
                modifier = Modifier.size(68.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.MarkEmailRead,
                        contentDescription = null,
                        tint = BrandCerulean,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))

            Text(
                text = "PureMail",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Maintained by xihale · 2026",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Direct IMAP & SMTP email. Zero middle servers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(
                    horizontal = OpenMailboxSpacing.xl,
                    vertical = OpenMailboxSpacing.sm,
                ),
            )

            SectionHeader("License & Privacy", modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = 3,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "GNU AGPL-3.0-only",
                        subtitle = "Free and open-source software licensed under the GNU Affero General Public License v3.0 only. Copyright © 2026 xihale; upstream © Charles Gauthereau & Soluce Technologies.",
                        icon = Icons.Rounded.Gavel,
                    )
                    1 -> SectionItem(
                        title = "No Warranty",
                        subtitle = "Distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE (AGPL-3.0).",
                        icon = Icons.Rounded.Info,
                    )
                    else -> SectionItem(
                        title = "On-device encryption",
                        subtitle = "Credentials protected with Android Keystore AES-GCM",
                        icon = Icons.Rounded.Security,
                    )
                }
            }

            SectionHeader("Acknowledgements / 致谢", modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = "Based on OpenMailbox",
                        subtitle = "PureMail is a modified Android-native fork (modified 2026) of upstream OpenMailbox by Charles Gauthereau & Soluce Technologies.",
                        icon = Icons.Rounded.Favorite,
                    )
                    else -> SectionItem(
                        title = "Upstream Repository",
                        subtitle = "https://github.com/SoluceTechnologies/openmailbox",
                        icon = Icons.Rounded.Code,
                    )
                }
            }

            SectionHeader("Open-source components", modifier = Modifier.fillMaxWidth())
            SectionCard(
                itemCount = licenses.size,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                val (name, detail) = licenses[index]
                SectionItem(
                    title = name,
                    subtitle = detail,
                    icon = Icons.Rounded.Code,
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}
