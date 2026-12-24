package top.xihale.puremail.feature.inbox

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Alarm
import top.xihale.puremail.ui.icons.FilterList
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Top app bar for the virtual Snoozed destination matching the approved Stitch layout:
 * navigation menu button (with attention dot), "Snoozed" title + "{count} scheduled" subtitle,
 * and trailing filter icon button.
 */
@Composable
internal fun SnoozedTopBar(
    scheduledCount: Int,
    filterActive: Boolean,
    hasDrawerAttention: StateFlow<Boolean>,
    onOpenDrawer: () -> Unit,
    onOpenFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showAttentionDot by hasDrawerAttention.collectAsStateWithLifecycle()

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.sm, vertical = OpenMailboxSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Box {
                        Icon(
                            imageVector = Icons.Outlined.Menu,
                            contentDescription = stringResource(R.string.snoozed_cd_open_drawer),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (showAttentionDot) {
                            Box(
                                modifier =
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }
                Column {
                    Text(
                        text = stringResource(R.string.snoozed_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.snoozed_scheduled_count, scheduledCount),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontFeatureSettings = "tnum",
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            IconButton(onClick = onOpenFilters) {
                Icon(
                    imageVector = Icons.Outlined.FilterList,
                    contentDescription = stringResource(R.string.snoozed_cd_filter),
                    tint =
                        if (filterActive) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        }
    }
}

@Composable
internal fun SnoozedSectionHeader(
    bucket: SnoozeWakeBucket,
    modifier: Modifier = Modifier,
) {
    val labelRes =
        when (bucket) {
            SnoozeWakeBucket.LATER_TODAY -> R.string.snoozed_section_later_today
            SnoozeWakeBucket.TOMORROW -> R.string.snoozed_section_tomorrow
            SnoozeWakeBucket.THIS_WEEK -> R.string.snoozed_section_this_week
            SnoozeWakeBucket.LATER -> R.string.snoozed_section_later
        }
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    start = OpenMailboxSpacing.lg + 4.dp,
                    end = OpenMailboxSpacing.lg,
                    top = OpenMailboxSpacing.md,
                    bottom = OpenMailboxSpacing.xs,
                ),
    )
}

/**
 * Tactile paper-on-tray card for a snoozed conversation matching the approved Snoozed mockup:
 * sender + teal alarm wake-time pill (tappable to reschedule), bold subject, 2-line preview,
 * and outlined one-tap "Unsnooze" pill button. Preserves swipe gestures and selection mode.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun SnoozedThreadCard(
    thread: ThreadSummary,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    accountDotColor: Color?,
    timeFormat: TimeFormatPreference,
    swipeLeftAction: SwipeAction,
    swipeRightAction: SwipeAction,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReschedule: () -> Unit,
    onUnsnooze: () -> Unit,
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

    val enableStartToEnd = !isSelectionMode && swipeRightAction != SwipeAction.NONE
    val enableEndToStart = !isSelectionMode && swipeLeftAction != SwipeAction.NONE

    val unknownSender = stringResource(R.string.inbox_unknown_sender)
    val todayLabel = stringResource(R.string.snoozed_today)
    val tomorrowLabel = stringResource(R.string.snoozed_tomorrow)
    val computed =
        remember(thread.key, thread.lastReceivedAt, thread.latest.id, unknownSender) {
            ThreadRowDisplayCache.getOrCompute(thread, unknownSender)
        }
    val wakeTimeLabel =
        remember(thread.remindAt, timeFormat, todayLabel, tomorrowLabel) {
            thread.remindAt?.let {
                formatSnoozeWakeTime(
                    epochMillis = it,
                    timeFormat = timeFormat,
                    todayLabel = todayLabel,
                    tomorrowLabel = tomorrowLabel,
                )
            }
        }
    val subject =
        thread.latest.subject?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.inbox_no_subject)

    val targetContainerColor =
        when {
            isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            isActiveDetail -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        }
    val containerColor =
        if (isSelectionMode) {
            animateColorAsState(
                targetValue = targetContainerColor,
                animationSpec = PureMailMotion.fastEffectsSpec(),
                label = "snoozedCardBg",
            ).value
        } else {
            targetContainerColor
        }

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
                coroutineScope.launch { dismissState.reset() }
            }
        },
        backgroundContent = {
            val direction = dismissState.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                ) {
                    SwipeBackground(
                        dismissState = dismissState,
                        direction = direction,
                        startToEndAction = swipeRightAction,
                        endToStartAction = swipeLeftAction,
                        isUnread = thread.unreadCount > 0,
                    )
                }
            }
        },
        modifier = modifier.padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
    ) {
        StationeryPaperCard(
            containerColor = containerColor,
            shape = RoundedCornerShape(12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = {
                            haptics.longPress()
                            onLongClick()
                        },
                    ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(OpenMailboxSpacing.lg),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f).padding(end = OpenMailboxSpacing.sm),
                    ) {
                        if (accountDotColor != null) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(accountDotColor),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = computed.senderName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (wakeTimeLabel != null) {
                        val rescheduleCd = stringResource(R.string.snoozed_cd_reschedule)
                        Surface(
                            onClick = {
                                haptics.segmentTick()
                                onReschedule()
                            },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier =
                                Modifier
                                    .heightIn(min = StationeryMinTouchTarget)
                                    .semantics { contentDescription = rescheduleCd },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Alarm,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = wakeTimeLabel,
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = subject,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (computed.preview.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = computed.preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = {
                            haptics.confirm()
                            onUnsnooze()
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        modifier = Modifier.heightIn(min = StationeryMinTouchTarget),
                    ) {
                        Text(
                            text = stringResource(R.string.snoozed_unsnooze),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
