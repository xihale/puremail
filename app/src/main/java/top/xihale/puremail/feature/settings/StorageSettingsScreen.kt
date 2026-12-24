package top.xihale.puremail.feature.settings

import android.text.format.Formatter
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.data.BodyPrefetchPolicy
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.data.cache.CacheStorageBreakdown
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.CleaningServices
import top.xihale.puremail.ui.icons.CloudDownload
import top.xihale.puremail.ui.icons.Compress
import top.xihale.puremail.ui.icons.DeleteSweep
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.Language
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.Storage
import top.xihale.puremail.util.UserFacingErrorMapper

private enum class CachePickerDialogType {
    ATTACHMENT_LIMIT,
    BODY_LIMIT,
    BODY_RETENTION,
    PREFETCH_POLICY,
}

private enum class CacheConfirmAction {
    CLEAR_ALL,
    CLEAR_BODIES,
    CLEAR_ATTACHMENTS,
    CLEAR_IMAGES,
    CLEAR_WEBVIEW_TEMP,
    COMPACT_DB,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageSettingsScreen(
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
    val resources = LocalResources.current
    val cacheManager =
        remember(context) {
            (context.applicationContext as? PureMailApp)?.container?.cacheManager
                ?: CacheManager(
                    context = context,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    accountAvatarRepository = null,
                )
        }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var breakdown by remember { mutableStateOf<CacheStorageBreakdown?>(null) }
    var isRefreshing by remember { mutableStateOf(true) }
    var isClearing by remember { mutableStateOf(false) }
    var activePicker by remember { mutableStateOf<CachePickerDialogType?>(null) }
    var pendingConfirm by remember { mutableStateOf<CacheConfirmAction?>(null) }

    fun refreshStats() {
        scope.launch {
            isRefreshing = true
            breakdown = runCatching { cacheManager.computeStorageBreakdown() }.getOrNull()
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) {
        refreshStats()
    }

    fun formatBytes(bytes: Long): String = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

    fun runCacheAction(action: CacheConfirmAction) {
        scope.launch {
            isClearing = true
            val message =
                runCatching {
                    when (action) {
                        CacheConfirmAction.CLEAR_ALL -> {
                            breakdown = cacheManager.clearAllCaches(compactDb = true)
                            resources.getString(R.string.storage_toast_cleared_all)
                        }

                        CacheConfirmAction.CLEAR_BODIES -> {
                            cacheManager.clearBodyCache(compactDb = true)
                            breakdown = cacheManager.computeStorageBreakdown()
                            resources.getString(R.string.storage_toast_cleared_bodies)
                        }

                        CacheConfirmAction.CLEAR_ATTACHMENTS -> {
                            cacheManager.clearAttachmentCache()
                            breakdown = cacheManager.computeStorageBreakdown()
                            resources.getString(R.string.storage_toast_cleared_attachments)
                        }

                        CacheConfirmAction.CLEAR_IMAGES -> {
                            cacheManager.clearImageAndAvatarCache()
                            breakdown = cacheManager.computeStorageBreakdown()
                            resources.getString(R.string.storage_toast_cleared_images)
                        }

                        CacheConfirmAction.CLEAR_WEBVIEW_TEMP -> {
                            cacheManager.clearWebViewAndTempCache()
                            breakdown = cacheManager.computeStorageBreakdown()
                            resources.getString(R.string.storage_toast_cleared_temp)
                        }

                        CacheConfirmAction.COMPACT_DB -> {
                            cacheManager.compactDatabase()
                            breakdown = cacheManager.computeStorageBreakdown()
                            resources.getString(R.string.storage_toast_compacted_db)
                        }
                    }
                }.getOrElse { err ->
                    Log.w(STORAGE_SETTINGS_TAG, "Cache action $action failed: ${err.message}", err)
                    UserFacingErrorMapper
                        .map(
                            err,
                            fallbackRes = R.string.storage_toast_action_failed,
                        ).resolve(resources)
                }
            isClearing = false
            snackbarHostState.showSnackbar(message)
        }
    }

    pendingConfirm?.let { action ->
        val (titleRes, bodyRes) =
            when (action) {
                CacheConfirmAction.CLEAR_ALL -> {
                    R.string.storage_confirm_clear_all_title to R.string.storage_confirm_clear_all_body
                }

                CacheConfirmAction.CLEAR_BODIES -> {
                    R.string.storage_confirm_clear_bodies_title to R.string.storage_confirm_clear_bodies_body
                }

                CacheConfirmAction.CLEAR_ATTACHMENTS -> {
                    R.string.storage_confirm_clear_attachments_title to R.string.storage_confirm_clear_attachments_body
                }

                CacheConfirmAction.CLEAR_IMAGES -> {
                    R.string.storage_confirm_clear_images_title to R.string.storage_confirm_clear_images_body
                }

                CacheConfirmAction.CLEAR_WEBVIEW_TEMP -> {
                    R.string.storage_confirm_clear_temp_title to R.string.storage_confirm_clear_temp_body
                }

                CacheConfirmAction.COMPACT_DB -> {
                    R.string.storage_confirm_compact_title to R.string.storage_confirm_compact_body
                }
            }
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            containerColor = thingsDialogContainerColor(),
            title = { Text(stringResource(titleRes)) },
            text = { Text(stringResource(bodyRes)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirm = null
                        runCacheAction(action)
                    },
                ) {
                    Text(stringResource(R.string.storage_action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    activePicker?.let { picker ->
        when (picker) {
            CachePickerDialogType.ATTACHMENT_LIMIT -> {
                val options = listOf(100, 250, 500, 1024, 0)
                SingleChoicePickerDialog(
                    title = stringResource(R.string.storage_policy_attachment_limit),
                    options = options,
                    selected = settings.attachmentCacheLimitMb,
                    labelFor = { mb -> formatLimitMb(mb, resources) },
                    onSelect = { mb ->
                        viewModel.setAttachmentCacheLimitMb(mb)
                        activePicker = null
                        scope.launch {
                            cacheManager.enforceQuotas()
                            breakdown = cacheManager.computeStorageBreakdown()
                        }
                    },
                    onDismiss = { activePicker = null },
                )
            }

            CachePickerDialogType.BODY_LIMIT -> {
                val options = listOf(100, 250, 500, 0)
                SingleChoicePickerDialog(
                    title = stringResource(R.string.storage_policy_body_limit),
                    options = options,
                    selected = settings.bodyCacheLimitMb,
                    labelFor = { mb -> formatLimitMb(mb, resources) },
                    onSelect = { mb ->
                        viewModel.setBodyCacheLimitMb(mb)
                        activePicker = null
                        scope.launch {
                            cacheManager.enforceQuotas()
                            breakdown = cacheManager.computeStorageBreakdown()
                        }
                    },
                    onDismiss = { activePicker = null },
                )
            }

            CachePickerDialogType.BODY_RETENTION -> {
                val options = listOf(30, 90, 180, 0)
                SingleChoicePickerDialog(
                    title = stringResource(R.string.storage_policy_body_retention),
                    options = options,
                    selected = settings.bodyCacheRetentionDays,
                    labelFor = { days -> formatRetentionDays(days, resources) },
                    onSelect = { days ->
                        viewModel.setBodyCacheRetentionDays(days)
                        activePicker = null
                        scope.launch {
                            cacheManager.enforceQuotas()
                            breakdown = cacheManager.computeStorageBreakdown()
                        }
                    },
                    onDismiss = { activePicker = null },
                )
            }

            CachePickerDialogType.PREFETCH_POLICY -> {
                val options =
                    listOf(
                        BodyPrefetchPolicy.WIFI_ONLY,
                        BodyPrefetchPolicy.ALWAYS,
                        BodyPrefetchPolicy.OFF,
                    )
                SingleChoicePickerDialog(
                    title = stringResource(R.string.storage_policy_prefetch),
                    options = options,
                    selected = settings.bodyPrefetchPolicy,
                    labelFor = { policy -> formatPrefetchPolicy(policy, resources) },
                    onSelect = { policy ->
                        viewModel.setBodyPrefetchPolicy(policy)
                        activePicker = null
                    },
                    onDismiss = { activePicker = null },
                )
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_storage_title),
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
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding(),
            ) {
                StorageSummaryCard(
                    breakdown = breakdown,
                    isLoading = isRefreshing || isClearing,
                    formatBytes = ::formatBytes,
                    onClearAll = { pendingConfirm = CacheConfirmAction.CLEAR_ALL },
                )

                SectionHeader(stringResource(R.string.storage_section_breakdown))
                SectionCard(
                    itemCount = 5,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    val stats = breakdown
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_item_bodies),
                                subtitle =
                                    if (stats != null) {
                                        pluralStringResource(
                                            R.plurals.storage_item_bodies_subtitle,
                                            stats.bodyCount.toInt(),
                                            formatBytes(stats.bodyCacheBytes),
                                            stats.bodyCount,
                                        )
                                    } else {
                                        stringResource(R.string.storage_calculating)
                                    },
                                icon = Icons.Rounded.Description,
                                showIconBadge = true,
                                onClick = {
                                    if (!isClearing) pendingConfirm = CacheConfirmAction.CLEAR_BODIES
                                },
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_item_attachments),
                                subtitle =
                                    if (stats != null) {
                                        pluralStringResource(
                                            R.plurals.storage_item_attachments_subtitle,
                                            stats.attachmentFileCount,
                                            formatBytes(stats.attachmentCacheBytes),
                                            stats.attachmentFileCount,
                                        )
                                    } else {
                                        stringResource(R.string.storage_calculating)
                                    },
                                icon = Icons.Rounded.AttachFile,
                                showIconBadge = true,
                                onClick = {
                                    if (!isClearing) pendingConfirm = CacheConfirmAction.CLEAR_ATTACHMENTS
                                },
                            )
                        }

                        2 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_item_images),
                                subtitle =
                                    if (stats != null) {
                                        stringResource(
                                            R.string.storage_item_size_only_subtitle,
                                            formatBytes(stats.imageAndAvatarCacheBytes),
                                        )
                                    } else {
                                        stringResource(R.string.storage_calculating)
                                    },
                                icon = Icons.Rounded.Image,
                                showIconBadge = true,
                                onClick = {
                                    if (!isClearing) pendingConfirm = CacheConfirmAction.CLEAR_IMAGES
                                },
                            )
                        }

                        3 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_item_webview_temp),
                                subtitle =
                                    if (stats != null) {
                                        stringResource(
                                            R.string.storage_item_size_only_subtitle,
                                            formatBytes(stats.webViewAndTempBytes),
                                        )
                                    } else {
                                        stringResource(R.string.storage_calculating)
                                    },
                                icon = Icons.Rounded.Language,
                                showIconBadge = true,
                                onClick = {
                                    if (!isClearing) pendingConfirm = CacheConfirmAction.CLEAR_WEBVIEW_TEMP
                                },
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.storage_item_database),
                                subtitle =
                                    if (stats != null) {
                                        pluralStringResource(
                                            R.plurals.storage_item_database_subtitle,
                                            stats.emailCount.toInt(),
                                            formatBytes(stats.databaseBytes),
                                            stats.emailCount,
                                        )
                                    } else {
                                        stringResource(R.string.storage_calculating)
                                    },
                                icon = Icons.Rounded.Compress,
                                showIconBadge = true,
                                onClick = {
                                    if (!isClearing) pendingConfirm = CacheConfirmAction.COMPACT_DB
                                },
                            )
                        }
                    }
                }

                SectionHeader(stringResource(R.string.storage_section_policies))
                SectionCard(
                    itemCount = 4,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    when (index) {
                        0 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_policy_attachment_limit),
                                subtitle = formatLimitMb(settings.attachmentCacheLimitMb, resources),
                                icon = Icons.Rounded.Storage,
                                showIconBadge = true,
                                onClick = { activePicker = CachePickerDialogType.ATTACHMENT_LIMIT },
                            )
                        }

                        1 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_policy_body_limit),
                                subtitle = formatLimitMb(settings.bodyCacheLimitMb, resources),
                                icon = Icons.Rounded.CleaningServices,
                                showIconBadge = true,
                                onClick = { activePicker = CachePickerDialogType.BODY_LIMIT },
                            )
                        }

                        2 -> {
                            SectionItem(
                                title = stringResource(R.string.storage_policy_body_retention),
                                subtitle = formatRetentionDays(settings.bodyCacheRetentionDays, resources),
                                icon = Icons.Rounded.Schedule,
                                showIconBadge = true,
                                onClick = { activePicker = CachePickerDialogType.BODY_RETENTION },
                            )
                        }

                        else -> {
                            SectionItem(
                                title = stringResource(R.string.storage_policy_prefetch),
                                subtitle = formatPrefetchPolicy(settings.bodyPrefetchPolicy, resources),
                                icon = Icons.Rounded.CloudDownload,
                                showIconBadge = true,
                                onClick = { activePicker = CachePickerDialogType.PREFETCH_POLICY },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
            }
        }
    }
}

@Composable
private fun StorageSummaryCard(
    breakdown: CacheStorageBreakdown?,
    isLoading: Boolean,
    formatBytes: (Long) -> String,
    onClearAll: () -> Unit,
) {
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.storage_summary_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                Text(
                    text =
                        if (breakdown != null) {
                            formatBytes(breakdown.totalClearableBytes)
                        } else {
                            "—"
                        },
                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
            if (breakdown != null) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.storage_summary_memory_hint,
                            breakdown.memoryStats.threadPageCount,
                            breakdown.memoryStats.threadPageCount,
                            breakdown.memoryStats.bodyCount,
                            formatBytes(breakdown.memoryStats.estimatedBodyBytes),
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
            FilledTonalButton(
                onClick = onClearAll,
                enabled = !isLoading,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text(stringResource(R.string.storage_action_clear_all))
            }
        }
    }
}

@Composable
private fun <T> SingleChoicePickerDialog(
    title: String,
    options: List<T>,
    selected: T,
    labelFor: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = thingsDialogContainerColor(),
        title = { Text(title) },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(option) }
                                .padding(vertical = OpenMailboxSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = option == selected,
                            onClick = { onSelect(option) },
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Text(
                            text = labelFor(option),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

private fun formatLimitMb(
    limitMb: Int,
    resources: android.content.res.Resources,
): String =
    when {
        limitMb <= 0 -> resources.getString(R.string.storage_option_unlimited)
        limitMb >= 1024 -> "${limitMb / 1024} GB"
        else -> "$limitMb MB"
    }

private fun formatRetentionDays(
    days: Int,
    resources: android.content.res.Resources,
): String =
    when {
        days <= 0 -> resources.getString(R.string.storage_option_unlimited)
        else -> resources.getQuantityString(R.plurals.storage_option_days, days, days)
    }

private fun formatPrefetchPolicy(
    policy: BodyPrefetchPolicy,
    resources: android.content.res.Resources,
): String =
    when (policy) {
        BodyPrefetchPolicy.WIFI_ONLY -> resources.getString(R.string.storage_prefetch_wifi_only)
        BodyPrefetchPolicy.ALWAYS -> resources.getString(R.string.storage_prefetch_always)
        BodyPrefetchPolicy.OFF -> resources.getString(R.string.storage_prefetch_off)
    }

private const val STORAGE_SETTINGS_TAG = "StorageSettingsScreen"
