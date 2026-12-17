package top.xihale.puremail.feature.mailboxes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.ReportGmailerrorred
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.EditorialHairline
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.ProviderEmblemBadge
import top.xihale.puremail.ui.components.PureMailLogo
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.providerIconResForHostOrEmail

/**
 * Material 3 Expressive Navigation Drawer listing Unified Inbox, collapsible
 * per-account folder trees with color dots & unread badges, sync status pill,
 * and pinned Add Account / Settings actions.
 */
@Composable
fun MailboxesDrawerContent(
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
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 280.dp, max = 360.dp),
        drawerShape = RoundedCornerShape(
            topStart = 0.dp,
            bottomStart = 0.dp,
            topEnd = 28.dp,
            bottomEnd = 28.dp,
        ),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            DrawerHeader(
                syncStates = syncStates,
                modifier = Modifier.padding(
                    horizontal = OpenMailboxSpacing.lg,
                    vertical = OpenMailboxSpacing.lg,
                ),
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "unified_inbox", contentType = "unified_inbox") {
                    NavigationDrawerItem(
                        label = {
                            Text(
                                text = stringResource(R.string.drawer_unified_inbox),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        selected = selectedScope is ThreadScope.Unified,
                        onClick = { onSelectScope(ThreadScope.Unified) },
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.AllInbox,
                                contentDescription = null,
                            )
                        },
                        badge = if (unifiedUnreadCount > 0) {
                            { UnreadBadge(count = unifiedUnreadCount) }
                        } else {
                            null
                        },
                        shape = CircleShape,
                        colors = drawerItemColors(),
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    )
                }

                item(key = "divider_top", contentType = "divider") {
                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
                    EditorialHairline(
                        modifier = Modifier.padding(horizontal = OpenMailboxSpacing.lg),
                    )
                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                }

                accounts.forEach { account ->
                    val isCollapsed = account.id in collapsedAccountIds
                    val needsAuth = account.id in authRequiredAccountIds
                    val accountMailboxes = mailboxesByAccount[account.id].orEmpty()

                    item(key = "acc_header_${account.id}", contentType = "account_header") {
                        AccountSectionHeader(
                            account = account,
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

                    if (!isCollapsed) {
                        items(
                            items = accountMailboxes,
                            key = { "mb_${it.id}" },
                            contentType = { "mailbox" },
                        ) { mailbox ->
                            val indentDp = (mailbox.depth.coerceIn(0, 3) * 16).dp
                            val isSelected = selectedScope is ThreadScope.Mailbox &&
                                selectedScope.mailboxId == mailbox.id
                            NavigationDrawerItem(
                                label = {
                                    Text(
                                        text = mailbox.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                selected = isSelected,
                                onClick = {
                                    if (mailbox.selectable) {
                                        onSelectScope(ThreadScope.Mailbox(mailbox.id))
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = mailboxIconFor(mailbox.role),
                                        contentDescription = null,
                                    )
                                },
                                badge = if (mailbox.unreadCount > 0) {
                                    { UnreadBadge(count = mailbox.unreadCount) }
                                } else {
                                    null
                                },
                                shape = CircleShape,
                                colors = drawerItemColors(),
                                modifier = Modifier
                                    .padding(NavigationDrawerItemDefaults.ItemPadding)
                                    .padding(start = indentDp),
                            )
                        }
                    }
                }
            }

            EditorialHairline(
                modifier = Modifier.padding(horizontal = OpenMailboxSpacing.lg),
            )

            Column(
                modifier = Modifier.padding(vertical = OpenMailboxSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NavigationDrawerItem(
                    label = {
                        Text(
                            text = stringResource(R.string.drawer_add_account),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                    selected = false,
                    onClick = onAddAccount,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                        )
                    },
                    shape = CircleShape,
                    colors = drawerItemColors(),
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                )
                NavigationDrawerItem(
                    label = {
                        Text(
                            text = stringResource(R.string.drawer_settings),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                    selected = false,
                    onClick = onOpenSettings,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = null,
                        )
                    },
                    shape = CircleShape,
                    colors = drawerItemColors(),
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                )
            }
        }
    }
}

@Composable
private fun DrawerHeader(
    syncStates: Map<String, SyncStatus>,
    modifier: Modifier = Modifier,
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
        SyncStatusPill(state = aggregateStatus)
    }
}

private enum class AggregateSyncState {
    IDLE,
    SYNCING,
    OFFLINE,
    FAILED,
}

@Composable
private fun SyncStatusPill(state: AggregateSyncState) {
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

@Composable
private fun AccountSectionHeader(
    account: Account,
    isCollapsed: Boolean,
    onToggle: () -> Unit,
) {
    val dotColor = remember(account.color) { accountColorFromArgb(account.color) }
    val providerIcon = remember(account.imap.host, account.email) {
        providerIconResForHostOrEmail(account.imap.host, account.email)
    }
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
        Box(contentAlignment = Alignment.BottomEnd) {
            ProviderEmblemBadge(
                iconRes = providerIcon,
                size = 34.dp,
                iconSize = 17.dp,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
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
            imageVector = if (isCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
            contentDescription = stringResource(
                if (isCollapsed) R.string.drawer_cd_expand_folders else R.string.drawer_cd_collapse_folders,
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun UnreadBadge(count: Int) {
    Text(
        text = if (count > 999) "999+" else count.toString(),
        style = MaterialTheme.typography.labelMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
    )
}

@Composable
private fun drawerItemColors() = NavigationDrawerItemDefaults.colors(
    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedBadgeColor = MaterialTheme.colorScheme.onPrimaryContainer,
    unselectedContainerColor = MaterialTheme.colorScheme.surface,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurface,
    unselectedBadgeColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun mailboxIconFor(role: MailboxRole?): ImageVector = when (role) {
    MailboxRole.INBOX -> Icons.Outlined.Inbox
    MailboxRole.DRAFTS -> Icons.Outlined.Drafts
    MailboxRole.SENT -> Icons.Outlined.Send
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
