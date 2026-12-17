package top.xihale.puremail.feature.inbox

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import top.xihale.puremail.R
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.util.VerificationCodeExtractor
import kotlinx.coroutines.delay

/**
 * Swipeable conversation row matching `stitch_design_spec.md` §5.1:
 * 40dp avatar (with optional 8dp account dot in Unified Inbox), bold unread hierarchy,
 * tabular timestamp, attachment/flag/reminder badges, long-press multi-select, and
 * configurable `SwipeToDismissBox` actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ThreadRow(
    thread: ThreadSummary,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    accountDotColor: Color?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    swipeLeftAction: SwipeAction,
    swipeRightAction: SwipeAction,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFlag: () -> Unit,
    onSwipeAction: (SwipeAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val dismissState = rememberSwipeToDismissBoxState()

    LaunchedEffect(dismissState.currentValue) {
        when (dismissState.currentValue) {
            SwipeToDismissBoxValue.EndToStart -> {
                if (swipeLeftAction != SwipeAction.NONE) {
                    if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSwipeAction(swipeLeftAction)
                }
                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            }
            SwipeToDismissBoxValue.StartToEnd -> {
                if (swipeRightAction != SwipeAction.NONE) {
                    if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSwipeAction(swipeRightAction)
                }
                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            }
            SwipeToDismissBoxValue.Settled -> Unit
        }
    }

    val enableStartToEnd = !isSelectionMode && swipeRightAction != SwipeAction.NONE
    val enableEndToStart = !isSelectionMode && swipeLeftAction != SwipeAction.NONE

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = enableStartToEnd,
        enableDismissFromEndToStart = enableEndToStart,
        backgroundContent = {
            SwipeBackground(
                direction = dismissState.dismissDirection,
                startToEndAction = swipeRightAction,
                endToStartAction = swipeLeftAction,
                isUnread = thread.unreadCount > 0,
            )
        },
        modifier = modifier,
    ) {
        ThreadRowContent(
            thread = thread,
            isSelected = isSelected,
            isSelectionMode = isSelectionMode,
            isSwiping = dismissState.dismissDirection != SwipeToDismissBoxValue.Settled,
            accountDotColor = accountDotColor,
            showContactPicture = showContactPicture,
            timeFormat = timeFormat,
            hapticsEnabled = hapticsEnabled,
            onClick = onClick,
            onLongClick = {
                if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
            onToggleFlag = onToggleFlag,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThreadRowContent(
    thread: ThreadSummary,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    isSwiping: Boolean,
    accountDotColor: Color?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFlag: () -> Unit,
) {
    val isUnread = thread.unreadCount > 0
    val targetContainerColor = when {
        isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        isUnread -> MaterialTheme.colorScheme.surfaceContainerLow
        isSwiping -> MaterialTheme.colorScheme.surface
        else -> Color.Transparent
    }
    val containerColor = if (isSelectionMode) {
        animateColorAsState(
            targetValue = targetContainerColor,
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            label = "threadRowBg",
        ).value
    } else {
        targetContainerColor
    }
    val unreadAccentColor = MaterialTheme.colorScheme.primary

    val unknownSender = stringResource(R.string.inbox_unknown_sender)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val senderName = remember(thread.latest.from, unknownSender) {
        primarySenderLabel(thread.latest.from, unknownLabel = unknownSender)
    }
    val senderEmail = remember(thread.latest.from) { primarySenderEmail(thread.latest.from) }
    val timestamp = remember(thread.lastReceivedAt, timeFormat, yesterdayLabel) {
        formatThreadTimestamp(
            thread.lastReceivedAt,
            timeFormat = timeFormat,
            yesterdayLabel = yesterdayLabel,
        )
    }
    val subject = thread.latest.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.inbox_no_subject)
    val preview = remember(thread.latest.preview) { cleanPreviewSnippet(thread.latest.preview) }
    val extractedCode = remember(thread.latest.subject, preview) {
        VerificationCodeExtractor.extract(
            subject = thread.latest.subject,
            text = preview,
        )
    }

    Surface(
        color = containerColor,
        shape = if (isSelected) MaterialTheme.shapes.medium else MaterialTheme.shapes.extraSmall,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isSelected) OpenMailboxSpacing.sm else 0.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (isUnread && !isSelected) {
                        val pillWidth = 3.dp.toPx()
                        val verticalInset = 8.dp.toPx()
                        val pillHeight = (size.height - verticalInset * 2).coerceAtLeast(0f)
                        drawRoundRect(
                            color = unreadAccentColor,
                            topLeft = Offset(0f, verticalInset),
                            size = Size(pillWidth, pillHeight),
                            cornerRadius = CornerRadius(pillWidth, pillWidth),
                        )
                    }
                }
                .padding(
                    horizontal = OpenMailboxSpacing.lg,
                    vertical = OpenMailboxSpacing.md,
                ),
            verticalAlignment = Alignment.Top,
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = stringResource(R.string.inbox_cd_selected),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                AccountAvatar(
                    name = senderName,
                    email = senderEmail,
                    size = 40.dp,
                    accountDotColor = accountDotColor,
                    showContactPicture = showContactPicture,
                )
            }

            Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    if (isUnread) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = senderName,
                        style = if (isUnread) {
                            MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        },
                        color = if (isUnread) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (thread.messageCount > 1) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = thread.messageCount.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        text = timestamp,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (isUnread) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f)
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                        ) {
                            Text(
                                text = subject,
                                style = if (isUnread) {
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                } else {
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Normal,
                                    )
                                },
                                color = if (isUnread) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (thread.remindAt != null || thread.reminded) {
                                Icon(
                                    imageVector = Icons.Outlined.Alarm,
                                    contentDescription = stringResource(R.string.inbox_cd_reminder_set),
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        if (preview.isNotBlank()) {
                            Text(
                                text = preview,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Normal,
                                    lineHeight = 18.sp,
                                ),
                                color = if (isUnread) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (extractedCode != null || thread.hasAttachment) {
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (extractedCode != null) {
                                    VerificationCodeChip(
                                        code = extractedCode.code,
                                        hapticsEnabled = hapticsEnabled,
                                    )
                                }
                                if (thread.hasAttachment) {
                                    AttachmentBadgePill()
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .combinedClickable(onClick = onToggleFlag),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (thread.isFlagged) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            contentDescription = stringResource(
                                if (thread.isFlagged) R.string.inbox_cd_unflag else R.string.inbox_cd_flag,
                            ),
                            tint = if (thread.isFlagged) {
                                thingsTodayYellowColor()
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwipeBackground(
    direction: SwipeToDismissBoxValue,
    startToEndAction: SwipeAction,
    endToStartAction: SwipeAction,
    isUnread: Boolean,
) {
    val action = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> startToEndAction
        SwipeToDismissBoxValue.EndToStart -> endToStartAction
        SwipeToDismissBoxValue.Settled -> SwipeAction.NONE
    }
    if (action == SwipeAction.NONE) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val (bgColor, tintColor, icon) = swipeActionStyle(action, isUnread)
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        else -> Alignment.CenterEnd
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .padding(horizontal = OpenMailboxSpacing.xl),
        contentAlignment = alignment,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = swipeActionContentDescription(action, isUnread),
            tint = tintColor,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun swipeActionContentDescription(
    action: SwipeAction,
    isUnread: Boolean,
): String? = when (action) {
    SwipeAction.ARCHIVE -> stringResource(R.string.inbox_action_archive)
    SwipeAction.DELETE -> stringResource(R.string.inbox_action_delete)
    SwipeAction.MARK_READ -> stringResource(
        if (isUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread,
    )
    SwipeAction.FLAG -> stringResource(R.string.inbox_cd_flag)
    SwipeAction.REMIND -> stringResource(R.string.inbox_swipe_remind)
    SwipeAction.NONE -> null
}

@Composable
private fun swipeActionStyle(
    action: SwipeAction,
    isUnread: Boolean,
): Triple<Color, Color, ImageVector> = when (action) {
    SwipeAction.ARCHIVE -> Triple(
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.onPrimaryContainer,
        Icons.Outlined.Archive,
    )
    SwipeAction.DELETE -> Triple(
        MaterialTheme.colorScheme.errorContainer,
        MaterialTheme.colorScheme.onErrorContainer,
        Icons.Outlined.DeleteOutline,
    )
    SwipeAction.MARK_READ -> Triple(
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.onSecondaryContainer,
        if (isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
    )
    SwipeAction.FLAG -> Triple(
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
        Icons.Outlined.StarOutline,
    )
    SwipeAction.REMIND -> Triple(
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
        Icons.Outlined.Alarm,
    )
    SwipeAction.NONE -> Triple(
        Color.Transparent,
        Color.Transparent,
        Icons.Outlined.Archive,
    )
}

private val WHITESPACE_COLLAPSE_REGEX = Regex("[\\s\\u00A0\\u200B\\u200C\\u200D\\uFEFF]+")

/**
 * Decodes HTML entities via [HtmlCompat.fromHtml] (escaping literal `<` first so
 * angle-bracketed text isn't stripped as tags) and collapses runs of whitespace /
 * invisible characters so inbox & search preview snippets stay clean.
 */
internal fun cleanPreviewSnippet(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val escaped = raw.replace("<", "&lt;")
    val decoded = HtmlCompat.fromHtml(escaped, HtmlCompat.FROM_HTML_MODE_LEGACY)
        .toString()
        .replace('\u00A0', ' ')
    return WHITESPACE_COLLAPSE_REGEX.replace(decoded, " ").trim()
}

@Composable
private fun VerificationCodeChip(
    code: String,
    hapticsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember(code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }

    val containerColor by animateColorAsState(
        targetValue = if (copied) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        },
        label = "otp_chip_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (copied) {
            MaterialTheme.colorScheme.onTertiary
        } else {
            MaterialTheme.colorScheme.onTertiaryContainer
        },
        label = "otp_chip_content",
    )

    Surface(
        onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText(context.getString(R.string.inbox_verification_code), code)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard?.setPrimaryClip(clip)
            if (hapticsEnabled) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            copied = true
        },
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                contentDescription = stringResource(
                    if (copied) R.string.inbox_cd_copied_code else R.string.inbox_cd_copy_code,
                ),
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = code,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                ),
            )
        }
    }
}

@Composable
private fun AttachmentBadgePill(
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AttachFile,
                contentDescription = stringResource(R.string.inbox_cd_has_attachment),
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(R.string.inbox_attachment_badge),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}
