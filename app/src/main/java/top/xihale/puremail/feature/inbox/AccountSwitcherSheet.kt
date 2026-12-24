package top.xihale.puremail.feature.inbox

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationerySheetShape
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetContainerColor
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.haptics.PureMailHaptics
import top.xihale.puremail.ui.icons.AllInbox
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Accessible Things 3 Paper-on-Tray modal bottom sheet for switching between Unified Inbox
 * and individual accounts, adding a new account, or opening Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSwitcherSheet(
    targets: List<QuickSwitchTarget>,
    accountCount: Int,
    currentScope: ThreadScope,
    haptics: PureMailHaptics,
    onSelectScope: (ThreadScope) -> Unit,
    onAddAccount: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val coroutineScope = rememberCoroutineScope()
    var isDismissing by remember { mutableStateOf(false) }

    val hideSheet: (() -> Unit) -> Unit = { onHidden ->
        if (!isDismissing) {
            isDismissing = true
            coroutineScope.launch { sheetState.hide() }.invokeOnCompletion {
                if (!sheetState.isVisible) {
                    onHidden()
                } else {
                    isDismissing = false
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isDismissing) hideSheet(onDismiss) },
        sheetState = sheetState,
        shape = StationerySheetShape,
        containerColor = thingsSheetContainerColor(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.account_switcher_title),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier.padding(
                        start = OpenMailboxSpacing.xl,
                        end = OpenMailboxSpacing.xl,
                        top = OpenMailboxSpacing.xs,
                        bottom = OpenMailboxSpacing.md,
                    ),
            )

            if (targets.isNotEmpty()) {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .selectableGroup(),
                    contentPadding =
                        PaddingValues(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            top = OpenMailboxSpacing.xs,
                            bottom = OpenMailboxSpacing.xs,
                        ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(
                        items = targets,
                        key = { it.key },
                        contentType = { target ->
                            when (target) {
                                is QuickSwitchTarget.Unified -> "unified"
                                is QuickSwitchTarget.AccountInbox -> "account"
                            }
                        },
                    ) { target ->
                        val isActive =
                            isAccountTargetSelected(
                                target = target,
                                currentScope = currentScope,
                                accountCount = accountCount,
                            )
                        AccountSwitcherCard(
                            target = target,
                            isActive = isActive,
                            onClick = {
                                if (target.scope != currentScope) {
                                    haptics.confirm()
                                    hideSheet {
                                        onDismiss()
                                        onSelectScope(target.scope)
                                    }
                                } else {
                                    haptics.segmentTick()
                                    hideSheet(onDismiss)
                                }
                            },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            bottom = OpenMailboxSpacing.xl,
                        ),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                AccountSwitcherActionCard(
                    label = stringResource(R.string.drawer_add_account),
                    icon = Icons.Outlined.AddCircle,
                    onClick = {
                        haptics.segmentTick()
                        hideSheet {
                            onDismiss()
                            onAddAccount()
                        }
                    },
                )
                AccountSwitcherActionCard(
                    label = stringResource(R.string.drawer_settings),
                    icon = Icons.Outlined.Settings,
                    onClick = {
                        haptics.segmentTick()
                        hideSheet {
                            onDismiss()
                            onOpenSettings()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AccountSwitcherCard(
    target: QuickSwitchTarget,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue =
            if (isActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                thingsSheetItemContainerColor()
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "account_switcher_card_container",
    )
    val titleColor by animateColorAsState(
        targetValue =
            if (isActive) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "account_switcher_card_title",
    )
    val subtitleColor by animateColorAsState(
        targetValue =
            if (isActive) {
                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.80f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "account_switcher_card_subtitle",
    )
    val countColor by animateColorAsState(
        targetValue =
            if (isActive) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "account_switcher_card_count",
    )

    val title =
        when (target) {
            is QuickSwitchTarget.Unified -> {
                stringResource(R.string.drawer_unified_inbox)
            }

            is QuickSwitchTarget.AccountInbox -> {
                target.account.displayName.takeIf { it.isNotBlank() } ?: target.account.email
            }
        }
    val subtitle =
        (target as? QuickSwitchTarget.AccountInbox)
            ?.takeIf { it.account.displayName.isNotBlank() }
            ?.account
            ?.email
    val unreadCd =
        if (target.unreadCount > 0) {
            pluralStringResource(R.plurals.account_switcher_cd_unread, target.unreadCount, target.unreadCount)
        } else {
            null
        }

    Surface(
        shape = StationeryInputShape,
        color = containerColor,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(StationeryInputShape)
                    .selectable(
                        selected = isActive,
                        role = Role.RadioButton,
                        onClick = onClick,
                    ).padding(
                        horizontal = OpenMailboxSpacing.lg,
                        vertical = OpenMailboxSpacing.md,
                    ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                when (target) {
                    is QuickSwitchTarget.Unified -> {
                        val iconWellColor =
                            if (isActive) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            }
                        val iconTint =
                            if (isActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        Box(
                            modifier =
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(iconWellColor),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AllInbox,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    is QuickSwitchTarget.AccountInbox -> {
                        AccountAvatar(
                            name = target.account.displayName,
                            email = target.account.email,
                            size = 40.dp,
                            avatarUrl = target.avatarUrl,
                            showContactPicture = true,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (target.unreadCount > 0 || isActive) {
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    if (target.unreadCount > 0) {
                        Text(
                            text = if (target.unreadCount > 99) "99+" else target.unreadCount.toString(),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = countColor,
                            modifier =
                                if (unreadCd != null) {
                                    Modifier.semantics { contentDescription = unreadCd }
                                } else {
                                    Modifier
                                },
                        )
                    }
                    if (isActive) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountSwitcherActionCard(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
    val iconWellColor =
        if (isLight) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }

    Surface(
        shape = StationeryInputShape,
        color = thingsSheetItemContainerColor(),
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(StationeryInputShape)
                    .clickable(
                        role = Role.Button,
                        onClick = onClick,
                    ).padding(
                        horizontal = OpenMailboxSpacing.lg,
                        vertical = OpenMailboxSpacing.md,
                    ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(iconWellColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Text(
                text = label,
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
