package top.xihale.puremail.feature.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.security.AppLockManager
import top.xihale.puremail.security.BiometricAuthenticator
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import kotlinx.coroutines.launch

/**
 * Security & Privacy settings screen:
 * - Biometric / System Device Credential App Lock
 * - Auto-lock timeout selector (Immediate, 1m, 5m, 15m)
 * - Hide app content in Recents (`FLAG_SECURE`)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecuritySettingsScreen(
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
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = remember(context) { context.findFragmentActivity() }
    val appLockManager = remember(context) {
        (context.applicationContext as? PureMailApp)?.container?.appLockManager ?: AppLockManager()
    }
    val canAuthenticate = remember(context) { appLockManager.canAuthenticate(context) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showTimeoutDialog by remember { mutableStateOf(false) }

    if (showTimeoutDialog) {
        LockTimeoutPickerDialog(
            selectedSeconds = settings.appLockTimeoutSeconds,
            onSelect = { seconds ->
                viewModel.setAppLockTimeoutSeconds(seconds)
                showTimeoutDialog = false
            },
            onDismiss = { showTimeoutDialog = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        stringResource(R.string.settings_security_title),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp,
                        ),
                    )
                },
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
            SectionHeader(stringResource(R.string.security_section_app_lock))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.security_require_auth_title),
                        subtitle = if (canAuthenticate) {
                            stringResource(R.string.security_require_auth_subtitle)
                        } else {
                            stringResource(R.string.security_require_auth_unavailable)
                        },
                        icon = Icons.Rounded.Fingerprint,
                        trailing = {
                            Switch(
                                checked = settings.appLockEnabled,
                                enabled = canAuthenticate || settings.appLockEnabled,
                                onCheckedChange = { enable ->
                                    if (!enable) {
                                        viewModel.setAppLockEnabled(false)
                                        appLockManager.unlock()
                                    } else if (activity != null && canAuthenticate) {
                                        BiometricAuthenticator.authenticate(
                                            activity = activity,
                                            title = resources.getString(R.string.security_enable_lock_prompt_title),
                                            subtitle = resources.getString(R.string.security_enable_lock_prompt_subtitle),
                                            onSuccess = {
                                                appLockManager.unlock()
                                                viewModel.setAppLockEnabled(true)
                                            },
                                            onError = { msg ->
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(msg)
                                                }
                                            },
                                        )
                                    } else {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                resources.getString(R.string.security_no_biometric_snackbar),
                                            )
                                        }
                                    }
                                },
                            )
                        },
                    )
                    else -> SectionItem(
                        title = stringResource(R.string.security_auto_lock_timeout_title),
                        subtitle = lockTimeoutLabel(settings.appLockTimeoutSeconds),
                        icon = Icons.Rounded.Timer,
                        onClick = if (settings.appLockEnabled) {
                            { showTimeoutDialog = true }
                        } else {
                            null
                        },
                    )
                }
            }

            SectionHeader(stringResource(R.string.security_section_screen_privacy))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.security_hide_recents_title),
                    subtitle = stringResource(R.string.security_hide_recents_subtitle),
                    icon = Icons.Rounded.VisibilityOff,
                    trailing = {
                        Switch(
                            checked = settings.hideAppInRecents,
                            onCheckedChange = viewModel::setHideAppInRecents,
                        )
                    },
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
private fun LockTimeoutPickerDialog(
    selectedSeconds: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(R.string.security_auto_lock_timeout_title), style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                AppLockManager.TIMEOUT_OPTIONS_SECONDS.forEach { seconds ->
                    Row(
                        modifier = Modifier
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
                            text = lockTimeoutLabel(seconds),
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
private fun lockTimeoutLabel(seconds: Int): String = when (seconds) {
    0 -> stringResource(R.string.security_timeout_immediately)
    60 -> stringResource(R.string.security_timeout_1_min)
    300 -> stringResource(R.string.security_timeout_5_min)
    900 -> stringResource(R.string.security_timeout_15_min)
    else -> stringResource(R.string.security_timeout_seconds, seconds)
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
