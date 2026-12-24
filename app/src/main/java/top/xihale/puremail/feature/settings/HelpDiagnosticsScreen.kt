package top.xihale.puremail.feature.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.diagnostics.DiagnosticDeviceMetadata
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import top.xihale.puremail.data.diagnostics.SupportLinks
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SectionSwitchItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.icons.AlternateEmail
import top.xihale.puremail.ui.icons.CloudOff
import top.xihale.puremail.ui.icons.Code
import top.xihale.puremail.ui.icons.ContentCopy
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.OpenInNew
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.WarningAmber
import top.xihale.puremail.util.UserFacingErrorMapper
import java.io.File

/**
 * Dedicated Help & diagnostics hub following PureMail's Things 3 paper-on-tray layout.
 *
 * Exposes per-account sync health (including sanitized [UserFacingErrorMapper.mapSyncFailure]
 * diagnostic details), verbose debug logging toggle, redacted log preview sheet, FileProvider
 * `.txt` export, log clearing, and external support / bug report actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpDiagnosticsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    diagnosticLogStore: DiagnosticLogStore,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val logSnapshot by diagnosticLogStore.snapshot.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val uriHandler = LocalUriHandler.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var showPreviewSheet by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }

    val deviceMetadata =
        remember(state.settings.debugLoggingEnabled) {
            DiagnosticDeviceMetadata(
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                androidRelease =
                    Build.VERSION.RELEASE
                        .orEmpty()
                        .ifBlank { Build.VERSION.SDK_INT.toString() },
                androidSdkInt = Build.VERSION.SDK_INT,
                deviceManufacturer = Build.MANUFACTURER.orEmpty(),
                deviceModel = Build.MODEL.orEmpty(),
                debugLoggingEnabled = state.settings.debugLoggingEnabled,
            )
        }

    val triggerExport: () -> Unit = {
        if (!isExporting) {
            isExporting = true
            coroutineScope.launch {
                val exported =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            diagnosticLogStore.writeExportFile(
                                metadata = deviceMetadata,
                                accounts = state.accounts,
                                syncStates = state.syncStates,
                                authRequiredAccountIds = state.authRequiredAccountIds,
                            )
                        }.getOrNull()
                    }
                isExporting = false
                if (exported == null || !shareDiagnosticFile(context, exported)) {
                    snackbarHostState.showSnackbar(resources.getString(R.string.help_diag_export_failed))
                }
            }
        }
    }

    val openUrlSafely: (String) -> Unit = { url ->
        val opened =
            runCatching {
                uriHandler.openUri(url)
                true
            }.getOrDefault(false)
        if (!opened) {
            coroutineScope.launch {
                snackbarHostState.showSnackbar(resources.getString(R.string.help_diag_open_url_failed))
            }
        }
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_help_diagnostics_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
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
                // Section 1: Sync & connection health
                SectionHeader(stringResource(R.string.help_diag_section_sync_health))
                if (state.accounts.isEmpty()) {
                    SectionCard(
                        itemCount = 1,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        SectionItem(
                            title = stringResource(R.string.help_diag_no_accounts_title),
                            subtitle = stringResource(R.string.help_diag_no_accounts_subtitle),
                            icon = Icons.Rounded.Email,
                            showIconBadge = true,
                        )
                    }
                } else {
                    SectionCard(
                        itemCount = state.accounts.size,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) { index ->
                        val account = state.accounts[index]
                        val status = state.syncStates[account.id]
                        val needsAuth = account.id in state.authRequiredAccountIds
                        AccountSyncHealthRow(
                            account = account,
                            status = status,
                            needsAuth = needsAuth,
                            useAlternateIcon = index % 2 == 1,
                            resources = resources,
                        )
                    }
                }

                // Section 2: Diagnostic logs
                SectionHeader(stringResource(R.string.help_diag_section_logs))
                val formattedSize = SupportLinks.formatByteSize(logSnapshot.totalBytes)
                SectionCard(
                    itemCount = 4,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionSwitchItem(
                                title = stringResource(R.string.help_diag_debug_logging_title),
                                subtitle = stringResource(R.string.help_diag_debug_logging_subtitle),
                                icon = Icons.Rounded.Code,
                                checked = state.settings.debugLoggingEnabled,
                                onCheckedChange = { enabled ->
                                    diagnosticLogStore.setVerboseEnabled(enabled)
                                    viewModel.setDebugLoggingEnabled(enabled)
                                },
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.help_diag_preview_logs_title),
                                subtitle =
                                    stringResource(
                                        R.string.help_diag_preview_logs_subtitle,
                                        logSnapshot.entryCount,
                                        formattedSize,
                                    ),
                                icon = Icons.Rounded.Description,
                                onClick = { showPreviewSheet = true },
                            )
                        }

                        2 -> {
                            DiagnosticLogExportRow(
                                isExporting = isExporting,
                                onExport = triggerExport,
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.help_diag_clear_logs_title),
                                subtitle = stringResource(R.string.help_diag_clear_logs_subtitle),
                                icon = Icons.Rounded.DeleteOutline,
                                onClick = {
                                    diagnosticLogStore.clear()
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(
                                            resources.getString(R.string.help_diag_logs_cleared),
                                        )
                                    }
                                },
                                trailing = {},
                            )
                        }
                    }
                }

                // Section 3: Support & feedback
                SectionHeader(stringResource(R.string.help_diag_section_support))
                SectionCard(
                    itemCount = 3,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.help_diag_docs_title),
                                subtitle = stringResource(R.string.help_diag_docs_subtitle),
                                icon = Icons.Rounded.Info,
                                onClick = { openUrlSafely(SupportLinks.DOCS_URL) },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.help_diag_report_bug_title),
                                subtitle = stringResource(R.string.help_diag_report_bug_subtitle),
                                icon = Icons.Rounded.WarningAmber,
                                onClick = {
                                    val url =
                                        SupportLinks.buildBugReportUrl(
                                            versionName = deviceMetadata.appVersionName,
                                            versionCode = deviceMetadata.appVersionCode,
                                            androidRelease = deviceMetadata.androidRelease,
                                            androidSdkInt = deviceMetadata.androidSdkInt,
                                            deviceManufacturer = deviceMetadata.deviceManufacturer,
                                            deviceModel = deviceMetadata.deviceModel,
                                        )
                                    openUrlSafely(url)
                                },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.help_diag_copy_env_title),
                                subtitle =
                                    stringResource(
                                        R.string.help_diag_copy_env_subtitle,
                                        deviceMetadata.appVersionName,
                                        deviceMetadata.androidRelease,
                                    ),
                                icon = Icons.Rounded.ContentCopy,
                                onClick = {
                                    val summary =
                                        SupportLinks.buildEnvironmentSummary(
                                            versionName = deviceMetadata.appVersionName,
                                            versionCode = deviceMetadata.appVersionCode,
                                            androidRelease = deviceMetadata.androidRelease,
                                            androidSdkInt = deviceMetadata.androidSdkInt,
                                            deviceManufacturer = deviceMetadata.deviceManufacturer,
                                            deviceModel = deviceMetadata.deviceModel,
                                            accountCount = state.accounts.size,
                                            debugLoggingEnabled = state.settings.debugLoggingEnabled,
                                        )
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(
                                        ClipData.newPlainText(
                                            resources.getString(R.string.help_diag_copy_env_title),
                                            summary,
                                        ),
                                    )
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(
                                            resources.getString(R.string.help_diag_env_copied),
                                        )
                                    }
                                },
                                trailing = {},
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
            }
        }
    }

    if (showPreviewSheet) {
        val previewBundle =
            remember(
                logSnapshot,
                deviceMetadata,
                state.accounts,
                state.syncStates,
                state.authRequiredAccountIds,
            ) {
                diagnosticLogStore.buildExportBundle(
                    metadata = deviceMetadata,
                    accounts = state.accounts,
                    syncStates = state.syncStates,
                    authRequiredAccountIds = state.authRequiredAccountIds,
                )
            }
        LogPreviewBottomSheet(
            previewText = previewBundle,
            onExport = {
                showPreviewSheet = false
                triggerExport()
            },
            onDismiss = { showPreviewSheet = false },
        )
    }
}

@Composable
internal fun DiagnosticLogExportRow(
    isExporting: Boolean,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val exportingLabel = stringResource(R.string.help_diag_exporting_logs)
    SectionItem(
        title = stringResource(R.string.help_diag_export_logs_title),
        subtitle =
            if (isExporting) {
                exportingLabel
            } else {
                stringResource(R.string.help_diag_export_logs_subtitle)
            },
        icon = Icons.Rounded.Share,
        enabled = !isExporting,
        onClick = onExport,
        clickRole = Role.Button,
        interactionModifier =
            Modifier.semantics {
                if (isExporting) {
                    stateDescription = exportingLabel
                    liveRegion = LiveRegionMode.Polite
                    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                }
            },
        trailing = {
            if (isExporting) {
                CircularProgressIndicator(
                    modifier =
                        Modifier
                            .size(20.dp)
                            .clearAndSetSemantics {},
                    strokeWidth = 2.dp,
                )
            } else {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.help_diag_export_button),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun AccountSyncHealthRow(
    account: Account,
    status: SyncStatus?,
    needsAuth: Boolean,
    useAlternateIcon: Boolean,
    resources: Resources,
) {
    val presentation =
        remember(status, needsAuth, resources) {
            resolveAccountHealthPresentation(status = status, needsAuth = needsAuth, resources = resources)
        }

    val (pillContainer, pillContent, pillIcon) =
        when (presentation.tone) {
            HealthTone.HEALTHY -> {
                Triple(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer,
                    Icons.Rounded.CheckCircle,
                )
            }

            HealthTone.SYNCING -> {
                Triple(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                    Icons.Rounded.Sync,
                )
            }

            HealthTone.OFFLINE -> {
                Triple(
                    MaterialTheme.colorScheme.surfaceContainerHigh,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    Icons.Outlined.CloudOff,
                )
            }

            HealthTone.ERROR -> {
                Triple(
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                    Icons.Rounded.ErrorOutline,
                )
            }
        }

    SectionItem(
        title = account.email,
        subtitle = presentation.detail,
        icon = if (useAlternateIcon) Icons.Rounded.AlternateEmail else Icons.Rounded.Email,
        showIconBadge = true,
        trailing = {
            SyncHealthStatusPill(
                label = presentation.badgeLabel,
                icon = pillIcon,
                containerColor = pillContainer,
                contentColor = pillContent,
            )
        },
    )
}

private enum class HealthTone {
    HEALTHY,
    SYNCING,
    OFFLINE,
    ERROR,
}

private data class AccountHealthPresentation(
    val badgeLabel: String,
    val detail: String,
    val tone: HealthTone,
)

private fun resolveAccountHealthPresentation(
    status: SyncStatus?,
    needsAuth: Boolean,
    resources: Resources,
): AccountHealthPresentation =
    when {
        needsAuth -> {
            val failedDetail =
                (status as? SyncStatus.Failed)
                    ?.let { UserFacingErrorMapper.mapSyncFailure(it).diagnosticDetail }
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_auth_needed),
                detail = failedDetail ?: resources.getString(R.string.help_diag_auth_required_detail),
                tone = HealthTone.ERROR,
            )
        }

        status is SyncStatus.Failed -> {
            val mapped = UserFacingErrorMapper.mapSyncFailure(status)
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_sync_error),
                detail = mapped.diagnosticDetail ?: mapped.resolve(resources),
                tone = HealthTone.ERROR,
            )
        }

        status is SyncStatus.Syncing -> {
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_syncing),
                detail = resources.getString(R.string.help_diag_syncing_detail),
                tone = HealthTone.SYNCING,
            )
        }

        status is SyncStatus.Offline -> {
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_offline),
                detail = resources.getString(R.string.help_diag_offline_detail),
                tone = HealthTone.OFFLINE,
            )
        }

        status is SyncStatus.Idle -> {
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_healthy),
                detail = formatLastSyncedDetail(status.lastSyncedAt, resources),
                tone = HealthTone.HEALTHY,
            )
        }

        else -> {
            AccountHealthPresentation(
                badgeLabel = resources.getString(R.string.help_diag_status_healthy),
                detail = resources.getString(R.string.help_diag_synced_ready),
                tone = HealthTone.HEALTHY,
            )
        }
    }

private fun formatLastSyncedDetail(
    lastSyncedAtSeconds: Double?,
    resources: Resources,
): String {
    if (lastSyncedAtSeconds == null || lastSyncedAtSeconds <= 0.0) {
        return resources.getString(R.string.help_diag_synced_ready)
    }
    val elapsedSeconds = ((System.currentTimeMillis() / 1000L) - lastSyncedAtSeconds.toLong()).coerceAtLeast(0L)
    return when {
        elapsedSeconds < 60L -> {
            resources.getString(R.string.help_diag_synced_just_now)
        }

        elapsedSeconds < 3600L -> {
            resources.getString(
                R.string.help_diag_synced_minutes_ago,
                (elapsedSeconds / 60L).toInt(),
            )
        }

        elapsedSeconds < 86_400L -> {
            resources.getString(
                R.string.help_diag_synced_hours_ago,
                (elapsedSeconds / 3600L).toInt(),
            )
        }

        else -> {
            resources.getString(
                R.string.help_diag_synced_days_ago,
                (elapsedSeconds / 86_400L).toInt(),
            )
        }
    }
}

@Composable
private fun SyncHealthStatusPill(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = contentColor,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogPreviewBottomSheet(
    previewText: String,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.lg)
                    .padding(bottom = OpenMailboxSpacing.lg),
        ) {
            Text(
                text = stringResource(R.string.help_diag_preview_sheet_title),
                style =
                    MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
            Text(
                text = stringResource(R.string.help_diag_preview_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
            Surface(
                shape = StationeryInputShape,
                color = thingsSheetItemContainerColor(),
                border = thingsPaperBorder(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 380.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = previewText,
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 18.sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { dismiss(onDismiss) },
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.help_diag_preview_close))
                }
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Button(
                    onClick = { dismiss(onExport) },
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.help_diag_export_button))
                }
            }
        }
    }
}

private fun shareDiagnosticFile(
    context: Context,
    file: File,
): Boolean =
    runCatching {
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, file.name)
                putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.help_diag_export_chooser_title))
                clipData = ClipData.newRawUri(file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.help_diag_export_chooser_title)),
        )
        true
    }.getOrDefault(false)
