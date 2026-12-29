package top.xihale.puremail.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.mailboxes.mailboxDisplayName
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationerySheetTitle
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.components.toggleButtonSemantics
import top.xihale.puremail.ui.icons.Folder
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Schedule

internal val SYNC_PERIOD_PRESETS: List<Int> = listOf(1, 7, 14, 30, 90, 180, 365, 0)
private const val MAX_CUSTOM_FOLDER_INDENT_DEPTH = 3

internal fun sortCustomFoldersForTree(customFolders: List<Mailbox>): List<Mailbox> {
    if (customFolders.size <= 1) return customFolders
    val customById = customFolders.associateBy { it.id }
    val childrenByParent =
        customFolders.groupBy { mb ->
            mb.parentId?.takeIf { it in customById }
        }
    val ordered = ArrayList<Mailbox>(customFolders.size)
    val visited = HashSet<String>(customFolders.size)

    fun visit(parentId: String?) {
        val children =
            childrenByParent[parentId]
                .orEmpty()
                .sortedBy { it.name.lowercase() }
        for (child in children) {
            if (visited.add(child.id)) {
                ordered += child
                visit(child.id)
            }
        }
    }

    visit(null)
    // Append any remaining folders in case of unexpected parent cycles.
    customFolders
        .filter { it.id !in visited }
        .sortedBy { it.name.lowercase() }
        .forEach { ordered += it }

    return ordered
}

@Composable
internal fun formatSyncPeriodLabel(days: Int): String =
    when (days) {
        1 -> stringResource(R.string.account_sync_period_1_day)
        7 -> stringResource(R.string.account_sync_period_7_days)
        14 -> stringResource(R.string.account_sync_period_14_days)
        30 -> stringResource(R.string.account_sync_period_30_days)
        90 -> stringResource(R.string.account_sync_period_90_days)
        180 -> stringResource(R.string.account_sync_period_180_days)
        365 -> stringResource(R.string.account_sync_period_1_year)
        0 -> stringResource(R.string.account_sync_period_all)
        else -> stringResource(R.string.account_sync_period_summary_days, days)
    }

@Composable
internal fun formatSyncPeriodSummary(days: Int): String =
    when (days) {
        0 -> stringResource(R.string.account_sync_period_summary_all)
        1 -> stringResource(R.string.account_sync_period_summary_1_day)
        365 -> stringResource(R.string.account_sync_period_summary_1_year)
        else -> stringResource(R.string.account_sync_period_summary_days, days)
    }

/**
 * Per-account sync history depth and per-folder background sync & alert controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSyncSettingsScreen(
    accountId: String,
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
    val allMailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val account = state.accounts.firstOrNull { it.id == accountId }

    val accountMailboxes =
        remember(allMailboxes, accountId) {
            allMailboxes.filter { mailbox ->
                mailbox.accountId == accountId &&
                    mailbox.selectable &&
                    (mailbox.role == MailboxRole.INBOX || mailbox.role == null)
            }
        }
    val inboxMailbox = remember(accountMailboxes) { accountMailboxes.firstOrNull { it.role == MailboxRole.INBOX } }
    val customFolders =
        remember(accountMailboxes) {
            sortCustomFoldersForTree(accountMailboxes.filter { it.role == null })
        }

    var showSyncPeriodSheet by remember { mutableStateOf(false) }
    var showAllMailConfirm by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    if (showSyncPeriodSheet && account != null) {
        SyncPeriodBottomSheet(
            selectedDays = account.syncWindowDays,
            onSelect = { days ->
                if (days == 0) {
                    showAllMailConfirm = true
                } else {
                    viewModel.setAccountSyncWindow(account.id, days)
                }
            },
            onDismiss = { showSyncPeriodSheet = false },
        )
    }

    if (showAllMailConfirm && account != null) {
        ConfirmDialog(
            title = stringResource(R.string.account_sync_all_confirm_title),
            message = stringResource(R.string.account_sync_all_confirm_message),
            confirmLabel = stringResource(R.string.account_sync_all_confirm_action),
            onConfirm = {
                showAllMailConfirm = false
                viewModel.setAccountSyncWindow(account.id, 0)
            },
            onDismiss = { showAllMailConfirm = false },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.account_sync_folders_title),
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.3).sp,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (account != null) {
                            Text(
                                text = account.email,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = OpenMailboxSpacing.xxl),
        ) {
            if (account == null) {
                Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))
                SectionCard(
                    itemCount = 1,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(OpenMailboxSpacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        Text(
                            text = stringResource(R.string.account_sync_account_unavailable_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.account_sync_account_unavailable_message),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(
                            onClick = onNavigateBack,
                            shape = CircleShape,
                        ) {
                            Text(text = stringResource(R.string.account_sync_account_unavailable_action))
                        }
                    }
                }
                return@Column
            }

            val isAccountSyncing = state.syncStates[account.id] is SyncStatus.Syncing
            val isAccountSilenced = account.id in state.settings.silencedAccountIds

            SectionHeader(stringResource(R.string.account_sync_history_section))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SyncPeriodRow(
                    syncWindowDays = account.syncWindowDays,
                    isSyncing = isAccountSyncing,
                    onClick = { showSyncPeriodSheet = true },
                )
            }
            Text(
                text = stringResource(R.string.account_sync_period_retention_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier.padding(
                        start = 24.dp,
                        end = OpenMailboxSpacing.lg,
                        top = OpenMailboxSpacing.sm,
                    ),
            )

            SectionHeader(stringResource(R.string.account_sync_folders_section))
            Text(
                text = stringResource(R.string.account_sync_folders_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier.padding(
                        start = 24.dp,
                        end = OpenMailboxSpacing.lg,
                        bottom = OpenMailboxSpacing.sm,
                    ),
            )

            val displayedFolders =
                remember(inboxMailbox, customFolders) {
                    buildList {
                        if (inboxMailbox != null) add(inboxMailbox)
                        addAll(customFolders)
                    }
                }

            val cardItemCount = displayedFolders.size + if (customFolders.isEmpty()) 1 else 0
            if (cardItemCount > 0) {
                SectionCard(
                    itemCount = cardItemCount,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                    if (index < displayedFolders.size) {
                        val mailbox = displayedFolders[index]
                        if (mailbox.role == MailboxRole.INBOX) {
                            InboxLockedFolderRow(
                                mailbox = mailbox,
                                isAccountSilenced = isAccountSilenced,
                            )
                        } else {
                            CustomFolderSyncRow(
                                mailbox = mailbox,
                                onToggleSync = { enabled ->
                                    viewModel.setMailboxSyncPreferences(
                                        mailboxId = mailbox.id,
                                        syncInBackground = enabled,
                                        notifyNewMail = if (enabled) mailbox.notifyNewMail else false,
                                    )
                                },
                                onToggleAlerts = { enabled ->
                                    if (mailbox.syncInBackground) {
                                        viewModel.setMailboxSyncPreferences(
                                            mailboxId = mailbox.id,
                                            syncInBackground = true,
                                            notifyNewMail = enabled,
                                        )
                                    }
                                },
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.account_sync_folders_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(OpenMailboxSpacing.lg),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncPeriodRow(
    syncWindowDays: Int,
    isSyncing: Boolean,
    onClick: () -> Unit,
) {
    val summaryText = formatSyncPeriodSummary(syncWindowDays)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .clip(StationeryIconBadgeShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.account_sync_period_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            if (isSyncing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.account_sync_period_syncing, summaryText),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ExpressiveLoadingIndicator(
                        size = 14.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InboxLockedFolderRow(
    mailbox: Mailbox,
    isAccountSilenced: Boolean,
) {
    val lockedDescription = stringResource(R.string.account_sync_folder_inbox_locked)
    val inboxStatusText =
        if (isAccountSilenced) {
            stringResource(R.string.account_sync_folder_inbox_status_muted)
        } else {
            stringResource(R.string.account_sync_folder_inbox_status)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(StationeryIconBadgeShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Inbox,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = mailboxDisplayName(mailbox),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = inboxStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = lockedDescription,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun CustomFolderSyncRow(
    mailbox: Mailbox,
    onToggleSync: (Boolean) -> Unit,
    onToggleAlerts: (Boolean) -> Unit,
) {
    val syncOn = mailbox.syncInBackground
    val alertsOn = syncOn && mailbox.notifyNewMail
    val subtitle =
        when {
            syncOn && alertsOn -> stringResource(R.string.account_sync_folder_status_sync_alerts)
            syncOn -> stringResource(R.string.account_sync_folder_status_sync_muted)
            else -> stringResource(R.string.account_sync_folder_status_on_open)
        }
    val bellContentDescription =
        if (syncOn) {
            stringResource(R.string.account_sync_folder_toggle_alerts_cd, mailbox.name)
        } else {
            stringResource(R.string.account_sync_folder_alerts_disabled_cd, mailbox.name)
        }
    val syncContentDescription = stringResource(R.string.account_sync_folder_toggle_sync_cd, mailbox.name)
    val effectiveDepth = mailbox.depth.coerceIn(0, MAX_CUSTOM_FOLDER_INDENT_DEPTH)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (effectiveDepth > 0) {
            Spacer(modifier = Modifier.width(((effectiveDepth - 1) * 16 + 4).dp))
            Box(
                modifier =
                    Modifier
                        .width(2.dp)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Spacer(modifier = Modifier.width(10.dp))
        }
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(StationeryIconBadgeShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = mailbox.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
        val bellContainerColor =
            when {
                !syncOn -> MaterialTheme.colorScheme.surfaceContainerLow
                alertsOn -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainer
            }
        val bellIconTint =
            when {
                !syncOn -> MaterialTheme.colorScheme.outline
                alertsOn -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        IconButton(
            onClick = { onToggleAlerts(!alertsOn) },
            enabled = syncOn,
            modifier =
                Modifier
                    .size(StationeryMinTouchTarget)
                    .toggleButtonSemantics(alertsOn),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(bellContainerColor)
                        .alpha(if (syncOn) 1f else 0.45f),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (alertsOn) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff,
                    contentDescription = bellContentDescription,
                    tint = bellIconTint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
        Switch(
            checked = syncOn,
            onCheckedChange = onToggleSync,
            modifier = Modifier.semantics { contentDescription = syncContentDescription },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SyncPeriodBottomSheet(
    selectedDays: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.lg)
                    .padding(bottom = OpenMailboxSpacing.xl),
        ) {
            StationerySheetTitle(
                title = stringResource(R.string.account_sync_period_title),
                modifier = Modifier.padding(bottom = OpenMailboxSpacing.sm),
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                SYNC_PERIOD_PRESETS.forEach { presetDays ->
                    val selected = presetDays == selectedDays
                    Surface(
                        shape = StationeryInputShape,
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                thingsSheetItemContainerColor()
                            },
                        border = if (selected) null else thingsPaperBorder(),
                        shadowElevation = if (selected) 0.dp else thingsPaperShadowElevation(),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = StationeryMinTouchTarget)
                                .clip(StationeryInputShape)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onSelect(presetDays)
                                        dismiss(onDismiss)
                                    },
                                ),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = formatSyncPeriodLabel(presetDays),
                                style =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                color =
                                    if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
