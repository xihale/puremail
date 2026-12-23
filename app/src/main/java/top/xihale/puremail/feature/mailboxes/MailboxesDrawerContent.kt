package top.xihale.puremail.feature.mailboxes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import top.xihale.puremail.ui.icons.AllInbox
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.CloudOff
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Drafts
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.Folder
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.MarkEmailRead
import top.xihale.puremail.ui.icons.ReportGmailerrorred
import top.xihale.puremail.ui.icons.Schedule
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Settings
import top.xihale.puremail.ui.icons.HelpOutline
import top.xihale.puremail.ui.icons.StarOutline
import top.xihale.puremail.ui.icons.Sync
import top.xihale.puremail.ui.icons.WarningAmber
import androidx.compose.material3.DrawerState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.PureMailLogo
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Material 3 Expressive Navigation Drawer listing Unified Inbox, collapsible
 * per-account folder trees with color dots & unread badges, sync status pill,
 * and pinned Add Account / Settings actions.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailboxesDrawerContent(
    drawerState: DrawerState,
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    selectedScope: ThreadScope,
    syncStates: Map<String, SyncStatus>,
    authRequiredAccountIds: Set<String>,
    collapsedAccountIds: Set<String>,
    onSelectScope: (ThreadScope) -> Unit,
    onToggleAccountCollapsed: (String) -> Unit,
    onReconnectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenHelpDiagnostics: () -> Unit = {},
    accountAvatars: Map<String, String> = emptyMap(),
    isDrawerVisible: Boolean = true,
    onSyncAll: (() -> Unit)? = null,
    snoozedCount: Int = 0,
    outboxCount: Int = 0,
    failedSendCount: Int = 0,
    onOpenOutbox: (() -> Unit)? = null,
) {
    val unifiedUnreadCount = remember(mailboxes) {
        mailboxes
            .filter { it.role == MailboxRole.INBOX }
            .sumOf { it.unreadCount }
    }

    val mailboxesByAccount = remember(mailboxes) {
        mailboxes.groupBy { it.accountId }.mapValues { (_, list) ->
            sortMailboxesForTree(list)
        }
    }

    ModalDrawerSheet(
        drawerState = drawerState,
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 280.dp, max = 336.dp),
        drawerShape = RoundedCornerShape(
            topStart = 0.dp,
            bottomStart = 0.dp,
            topEnd = 24.dp,
            bottomEnd = 24.dp,
        ),
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            DrawerHeader(
                syncStates = syncStates,
                animateSyncIndicator = isDrawerVisible,
                onSyncAll = onSyncAll,
                modifier = Modifier.padding(
                    start = OpenMailboxSpacing.lg,
                    end = OpenMailboxSpacing.sm,
                    top = OpenMailboxSpacing.lg,
                    bottom = OpenMailboxSpacing.md,
                ),
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "unified_inbox", contentType = "unified_inbox") {
                    DrawerRowItem(
                        label = stringResource(R.string.drawer_unified_inbox),
                        icon = Icons.Outlined.AllInbox,
                        selected = selectedScope is ThreadScope.Unified,
                        unreadCount = unifiedUnreadCount,
                        onClick = { onSelectScope(ThreadScope.Unified) },
                    )
                }

                item(key = "virtual_snoozed", contentType = "virtual_snoozed") {
                    DrawerRowItem(
                        label = stringResource(R.string.drawer_snoozed),
                        icon = Icons.Outlined.Schedule,
                        selected = selectedScope is ThreadScope.Snoozed,
                        unreadCount = snoozedCount,
                        onClick = { onSelectScope(ThreadScope.Snoozed) },
                    )
                }

                if (onOpenOutbox != null) {
                    item(key = "virtual_outbox", contentType = "virtual_outbox") {
                        DrawerRowItem(
                            label = stringResource(R.string.drawer_outbox),
                            icon = Icons.AutoMirrored.Outlined.Send,
                            selected = false,
                            unreadCount = outboxCount,
                            badgeColorOverride = if (failedSendCount > 0) {
                                MaterialTheme.colorScheme.error
                            } else {
                                null
                            },
                            onClick = onOpenOutbox,
                        )
                    }
                }

                item(key = "space_top", contentType = "spacer") {
                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
                }

                accounts.forEachIndexed { accountIndex, account ->
                    val isCollapsed = account.id in collapsedAccountIds
                    val needsAuth = account.id in authRequiredAccountIds
                    val accountMailboxes = mailboxesByAccount[account.id].orEmpty()

                    if (accountIndex > 0) {
                        item(key = "acc_space_${account.id}", contentType = "spacer") {
                            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
                        }
                    }

                    item(key = "acc_header_${account.id}", contentType = "account_header") {
                        AccountSectionHeader(
                            account = account,
                            avatarUrl = accountAvatars[account.id],
                            isCollapsed = isCollapsed,
                            onToggle = { onToggleAccountCollapsed(account.id) },
                        )
                    }

                    if (needsAuth) {
                        item(key = "acc_auth_${account.id}", contentType = "account_auth_banner") {
                            ReconnectAccountBanner(
                                onClick = { onReconnectAccount(account.id) },
                                modifier = Modifier.padding(
                                    horizontal = OpenMailboxSpacing.lg,
                                    vertical = OpenMailboxSpacing.xs,
                                ),
                            )
                        }
                    }

                    item(key = "acc_mailboxes_${account.id}", contentType = "account_mailboxes") {
                        AnimatedVisibility(
                            visible = !isCollapsed,
                            enter = PureMailMotion.expandEnter(),
                            exit = PureMailMotion.shrinkExit(),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                accountMailboxes.forEach { mailbox ->
                                    val indentDp = (mailbox.depth.coerceIn(0, 3) * 16).dp
                                    val isSelected = selectedScope is ThreadScope.Mailbox &&
                                        selectedScope.mailboxId == mailbox.id
                                    DrawerRowItem(
                                        label = mailboxDisplayName(mailbox),
                                        icon = mailboxIconFor(mailbox.role),
                                        selected = isSelected,
                                        unreadCount = mailbox.unreadCount,
                                        onClick = {
                                            if (mailbox.selectable) {
                                                onSelectScope(ThreadScope.Mailbox(mailbox.id))
                                            }
                                        },
                                        modifier = Modifier.padding(start = indentDp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(vertical = OpenMailboxSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DrawerRowItem(
                        label = stringResource(R.string.drawer_add_account),
                        icon = Icons.Outlined.Add,
                        selected = false,
                        onClick = onAddAccount,
                    )
                    DrawerRowItem(
                        label = stringResource(R.string.drawer_settings),
                        icon = Icons.Outlined.Settings,
                        selected = false,
                        onClick = onOpenSettings,
                    )
                    DrawerRowItem(
                        label = stringResource(R.string.drawer_help_diagnostics),
                        icon = Icons.AutoMirrored.Rounded.HelpOutline,
                        selected = false,
                        onClick = onOpenHelpDiagnostics,
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerHeader(
    syncStates: Map<String, SyncStatus>,
    modifier: Modifier = Modifier,
    animateSyncIndicator: Boolean = true,
    onSyncAll: (() -> Unit)? = null,
) {
    val aggregateStatus = remember(syncStates) {
        when {
            syncStates.values.any { it is SyncStatus.Syncing } -> AggregateSyncState.SYNCING
            syncStates.values.any { it is SyncStatus.Failed } -> AggregateSyncState.FAILED
            syncStates.values.isNotEmpty() && syncStates.values.all { it is SyncStatus.Offline } ->
                AggregateSyncState.OFFLINE
            else -> AggregateSyncState.IDLE
        }
    }

    var lastVisibleStatus by remember { mutableStateOf(AggregateSyncState.SYNCING) }
    if (aggregateStatus != AggregateSyncState.IDLE) {
        lastVisibleStatus = aggregateStatus
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            PureMailLogo(size = 30.dp)
            Text(
                text = stringResource(R.string.drawer_app_name),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.5).sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (animateSyncIndicator && aggregateStatus != AggregateSyncState.IDLE) {
            SyncStatusPill(
                state = lastVisibleStatus,
                onClick = if (lastVisibleStatus == AggregateSyncState.SYNCING) null else onSyncAll,
                modifier = Modifier.padding(end = OpenMailboxSpacing.sm),
            )
        } else if (onSyncAll != null) {
            IconButton(
                onClick = onSyncAll,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = stringResource(R.string.drawer_cd_sync_all),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private enum class AggregateSyncState {
    IDLE,
    SYNCING,
    OFFLINE,
    FAILED,
}

@Composable
private fun SyncStatusPill(
    state: AggregateSyncState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val containerColor = when (state) {
        AggregateSyncState.FAILED -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = when (state) {
        AggregateSyncState.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = if (onClick != null) {
            modifier.clip(CircleShape).clickable(onClick = onClick)
        } else {
            modifier
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (state) {
                AggregateSyncState.SYNCING -> {
                    ExpressiveLoadingIndicator(
                        size = 14.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.drawer_sync_syncing),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                    )
                }
                AggregateSyncState.OFFLINE -> {
                    Icon(
                        imageVector = Icons.Outlined.CloudOff,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.drawer_sync_offline),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                    )
                }
                AggregateSyncState.FAILED -> {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.drawer_sync_error),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                    )
                }
                AggregateSyncState.IDLE -> {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        text = stringResource(R.string.drawer_sync_synced),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccountSectionHeader(
    account: Account,
    avatarUrl: String?,
    isCollapsed: Boolean,
    onToggle: () -> Unit,
) {
    val chevronRotation = animateFloatAsState(
        targetValue = if (isCollapsed) 0f else 180f,
        animationSpec = PureMailMotion.noBounceSpatialSpec(),
        label = "accountChevronRotation",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(
                horizontal = OpenMailboxSpacing.lg,
                vertical = OpenMailboxSpacing.md,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountAvatar(
            name = account.displayName,
            email = account.email,
            size = 34.dp,
            avatarUrl = avatarUrl,
            showContactPicture = true,
        )
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = account.displayName.ifBlank { account.email },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (account.displayName.isNotBlank() && account.displayName != account.email) {
                Text(
                    text = account.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.Outlined.ExpandMore,
            contentDescription = stringResource(
                if (isCollapsed) R.string.drawer_cd_expand_folders else R.string.drawer_cd_collapse_folders,
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { rotationZ = chevronRotation.value },
        )
    }
}

@Composable
private fun ReconnectAccountBanner(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.drawer_reconnect_banner),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DrawerRowItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unreadCount: Int = 0,
    badgeColorOverride: Color? = null,
) {
    val selectionProgress = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "drawerItemSelection",
    )
    val scheme = MaterialTheme.colorScheme
    val selectedContainerColor = scheme.primaryContainer
    val iconColor = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val textColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val badgeColor = badgeColorOverride ?: if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = OpenMailboxSpacing.md)
            .height(44.dp)
            .drawBehind {
                val p = selectionProgress.value.coerceIn(0f, 1f)
                if (p > 0.01f) {
                    val radius = size.height / 2f
                    drawRoundRect(
                        color = lerp(Color.Transparent, selectedContainerColor, p),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (unreadCount > 0) {
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                UnreadBadge(count = unreadCount, color = badgeColor)
            }
        }
    }
}

@Composable
private fun UnreadBadge(count: Int, color: Color) {
    Text(
        text = if (count > 999) "999+" else count.toString(),
        style = MaterialTheme.typography.labelMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        color = color,
    )
}

@Composable
internal fun mailboxDisplayName(mailbox: Mailbox): String =
    mailboxRoleDisplayName(mailbox.role) ?: mailbox.name

@Composable
internal fun mailboxRoleDisplayName(role: MailboxRole?): String? = when (role) {
    MailboxRole.INBOX -> stringResource(R.string.mailbox_role_inbox)
    MailboxRole.DRAFTS -> stringResource(R.string.mailbox_role_drafts)
    MailboxRole.SENT -> stringResource(R.string.mailbox_role_sent)
    MailboxRole.ARCHIVE -> stringResource(R.string.mailbox_role_archive)
    MailboxRole.TRASH -> stringResource(R.string.mailbox_role_trash)
    MailboxRole.JUNK -> stringResource(R.string.mailbox_role_junk)
    MailboxRole.FLAGGED -> stringResource(R.string.mailbox_role_flagged)
    MailboxRole.ALL -> stringResource(R.string.mailbox_role_all)
    null -> null
}

internal fun mailboxIconFor(role: MailboxRole?): ImageVector = when (role) {
    MailboxRole.INBOX -> Icons.Outlined.Inbox
    MailboxRole.DRAFTS -> Icons.Outlined.Drafts
    MailboxRole.SENT -> Icons.AutoMirrored.Outlined.Send
    MailboxRole.ARCHIVE -> Icons.Outlined.Archive
    MailboxRole.TRASH -> Icons.Outlined.DeleteOutline
    MailboxRole.JUNK -> Icons.Outlined.ReportGmailerrorred
    MailboxRole.FLAGGED -> Icons.Outlined.StarOutline
    MailboxRole.ALL -> Icons.Outlined.MarkEmailRead
    null -> Icons.Outlined.Folder
}

private fun sortMailboxesForTree(mailboxes: List<Mailbox>): List<Mailbox> {
    val rolePriority = mapOf(
        MailboxRole.INBOX to 0,
        MailboxRole.DRAFTS to 1,
        MailboxRole.SENT to 2,
        MailboxRole.ARCHIVE to 3,
        MailboxRole.FLAGGED to 4,
        MailboxRole.ALL to 5,
        MailboxRole.JUNK to 6,
        MailboxRole.TRASH to 7,
    )
    return mailboxes.sortedWith(
        compareBy<Mailbox>(
            { rolePriority[it.role] ?: 100 },
            { it.depth },
            { it.name.lowercase() },
        ),
    )
}
