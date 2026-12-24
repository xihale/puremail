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
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxListItem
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
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    val coroutineScope = rememberCoroutineScope()
    val currentOnSwipeAction by rememberUpdatedState(onSwipeAction)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentSwipeLeftAction by rememberUpdatedState(swipeLeftAction)
    val currentSwipeRightAction by rememberUpdatedState(swipeRightAction)

    val dismissState =
        rememberSwipeToDismissBoxState(
            positionalThreshold = { totalDistance -> totalDistance * 0.40f },
        )

    val crossedThreshold by remember(dismissState) {
        derivedStateOf { dismissState.targetValue != SwipeToDismissBoxValue.Settled }
    }
    if (crossedThreshold) {
        LaunchedEffect(Unit) {
            haptics.gestureStart()
        }
    }

    if (isSelectionMode) {
        LaunchedEffect(Unit) {
            val anchorsReady =
                try {
                    dismissState.requireOffset()
                    true
                } catch (_: IllegalStateException) {
                    false
                }
            if (anchorsReady) {
                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            }
        }
    }

    val enableStartToEnd = !isSelectionMode && swipeRightAction != SwipeAction.NONE
    val enableEndToStart = !isSelectionMode && swipeLeftAction != SwipeAction.NONE

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = enableStartToEnd,
        enableDismissFromEndToStart = enableEndToStart,
        onDismiss = { value ->
            val action =
                when (value) {
                    SwipeToDismissBoxValue.EndToStart -> currentSwipeLeftAction
                    SwipeToDismissBoxValue.StartToEnd -> currentSwipeRightAction
                    SwipeToDismissBoxValue.Settled -> SwipeAction.NONE
                }
            if (action != SwipeAction.NONE) {
                if (action == SwipeAction.DELETE) {
                    currentHaptics.reject()
                } else {
                    currentHaptics.confirm()
                }
                currentOnSwipeAction(action)
            }
            if (value != SwipeToDismissBoxValue.Settled) {
                // Reset back to Settled so the row can be restored via Undo
                // without retaining a stale dismissed state.
                coroutineScope.launch {
                    dismissState.reset()
                }
            }
        },
        backgroundContent = {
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
                    )
                }
            }
        },
        modifier = modifier,
    ) {
        BurstBundleCardContent(
            bundle = bundle,
            isSelected = isSelected,
            isActiveDetail = isActiveDetail,
            isSelectionMode = isSelectionMode,
            accountDotColor = accountDotColor,
            timeFormat = timeFormat,
            onClick = onClick,
            onLongClick = {
                haptics.longPress()
                onLongClick()
            },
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
    onClick: () -> Unit,
    onLongClick: () -> Unit,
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

    Surface(
        shape = StationeryTileShape,
        color = containerColor,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = 3.dp)
                .semantics { contentDescription = accessibilityDesc },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 68.dp)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = if (isSelectionMode) null else onLongClick,
                    ).padding(
                        horizontal = OpenMailboxSpacing.lg,
                        vertical = OpenMailboxSpacing.md,
                    ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp)) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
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
                        modifier = Modifier.size(20.dp),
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
