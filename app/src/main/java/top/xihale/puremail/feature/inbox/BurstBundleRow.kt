package top.xihale.puremail.feature.inbox

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Compress
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Calm Things 3 × PureMail elevated paper card representing a virtual burst bundle
 * projected at read time from ≥3 automated/bulk notification threads in the same stream.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BurstBundleRow(
    bundle: InboxListItem.BurstBundle,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    accountDotColor: Color?,
    timeFormat: TimeFormatPreference,
    swipeLeftAction: SwipeAction,
    swipeRightAction: SwipeAction,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwipeAction: (SwipeAction) -> Unit,
    modifier: Modifier = Modifier,
    isActiveDetail: Boolean = false,
    density: InboxDensity = InboxDensity.DEFAULT,
    isPermanentDelete: Boolean = false,
    requiresConfirmation: (SwipeAction) -> Boolean = { false },
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)

    SwipeableInboxRow(
        isSelectionMode = isSelectionMode,
        swipeLeftAction = swipeLeftAction,
        swipeRightAction = swipeRightAction,
        isUnread = bundle.unreadCount > 0,
        haptics = haptics,
        onSwipeAction = onSwipeAction,
        backgroundContent = { dismissState ->
            val direction = dismissState.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                Box(
                    modifier =
                        Modifier
                            .padding(horizontal = OpenMailboxSpacing.md, vertical = 3.dp)
                            .clip(StationeryTileShape),
                ) {
                    SwipeBackground(
                        dismissState = dismissState,
                        direction = direction,
                        startToEndAction = swipeRightAction,
                        endToStartAction = swipeLeftAction,
                        isUnread = bundle.unreadCount > 0,
                        isPermanentDelete = isPermanentDelete,
                    )
                }
            }
        },
        modifier = modifier,
        isPermanentDelete = isPermanentDelete,
        requiresConfirmation = requiresConfirmation,
    ) { customActionsModifier ->
        BurstBundleCardContent(
            bundle = bundle,
            isSelected = isSelected,
            isActiveDetail = isActiveDetail,
            isSelectionMode = isSelectionMode,
            accountDotColor = accountDotColor,
            timeFormat = timeFormat,
            density = density,
            onClick = onClick,
            onLongClick = {
                haptics.longPress()
                onLongClick()
            },
            modifier = customActionsModifier,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BurstBundleCardContent(
    bundle: InboxListItem.BurstBundle,
    isSelected: Boolean,
    isActiveDetail: Boolean,
    isSelectionMode: Boolean,
    accountDotColor: Color?,
    timeFormat: TimeFormatPreference,
    density: InboxDensity,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val hasUnread = bundle.unreadCount > 0
    val targetContainerColor =
        when {
            isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
            isActiveDetail -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        }
    val containerColor =
        if (isSelectionMode && !reduceMotion) {
            animateColorAsState(
                targetValue = targetContainerColor,
                animationSpec = PureMailMotion.fastEffectsSpec(),
                label = "burstBundleRowBg",
            ).value
        } else {
            targetContainerColor
        }

    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val is24HourSystem = LocalIs24HourClock.current
    val windowText =
        remember(bundle.windowStart, bundle.windowEnd, timeFormat, is24HourSystem, yesterdayLabel) {
            formatTimeWindow(
                windowStartMillis = bundle.windowStart,
                windowEndMillis = bundle.windowEnd,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val countPillText =
        if (hasUnread) {
            pluralStringResource(R.plurals.burst_unread_count_pill, bundle.unreadCount, bundle.unreadCount)
        } else {
            pluralStringResource(R.plurals.burst_total_count_pill, bundle.threadCount, bundle.threadCount)
        }
    val accessibilityDesc =
        pluralStringResource(
            R.plurals.burst_row_cd,
            bundle.threadCount,
            bundle.streamLabel,
            bundle.threadCount,
            bundle.unreadCount,
            windowText,
        )

    val minHeight =
        when (density) {
            InboxDensity.COMFORTABLE -> 76.dp
            InboxDensity.DEFAULT -> 68.dp
            InboxDensity.COMPACT -> 56.dp
        }
    val verticalPadding =
        when (density) {
            InboxDensity.COMFORTABLE -> OpenMailboxSpacing.lg
            InboxDensity.DEFAULT -> OpenMailboxSpacing.md
            InboxDensity.COMPACT -> OpenMailboxSpacing.sm
        }
    val badgeSize = if (density == InboxDensity.COMPACT) 32.dp else 40.dp
    val badgeIconSize = if (density == InboxDensity.COMPACT) 16.dp else 20.dp

    Surface(
        shape = StationeryTileShape,
        color = containerColor,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = 3.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = minHeight)
                    .semantics(mergeDescendants = true) {
                        contentDescription = accessibilityDesc
                    }.then(modifier)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = if (isSelectionMode) null else onLongClick,
                    ).padding(
                        horizontal = OpenMailboxSpacing.lg,
                        vertical = verticalPadding,
                    ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(badgeSize)) {
                Box(
                    modifier =
                        Modifier
                            .size(badgeSize)
                            .clip(StationeryIconBadgeShape)
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else if (hasUnread) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.Check else Icons.Rounded.Compress,
                        contentDescription =
                            if (isSelected) {
                                stringResource(R.string.inbox_cd_selected)
                            } else {
                                null
                            },
                        tint =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else if (hasUnread) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.size(badgeIconSize),
                    )
                }
                if (accountDotColor != null && !isSelected) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(accountDotColor)
                                .border(1.5.dp, containerColor, CircleShape),
                    )
                }
            }

            Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (hasUnread) {
                        Box(
                            modifier =
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = bundle.streamLabel,
                        style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = windowText,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text =
                            bundle.summaryRollup.ifBlank {
                                pluralStringResource(R.plurals.burst_summary_fallback, bundle.threadCount, bundle.threadCount)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = CircleShape,
                        color =
                            if (hasUnread) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        contentColor =
                            if (hasUnread) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    ) {
                        Text(
                            text = countPillText,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}
