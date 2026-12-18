package top.xihale.puremail.feature.inbox

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import top.xihale.puremail.R
import top.xihale.puremail.core.ThreadAttachmentPreview
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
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
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    val dismissState = rememberSwipeToDismissBoxState(
        positionalThreshold = { totalDistance -> totalDistance * 0.25f },
    )

    val crossedThreshold by remember(dismissState) {
        derivedStateOf { dismissState.targetValue != SwipeToDismissBoxValue.Settled }
    }
    val isSwiping by remember(dismissState) {
        derivedStateOf { dismissState.dismissDirection != SwipeToDismissBoxValue.Settled }
    }
    LaunchedEffect(crossedThreshold) {
        if (crossedThreshold) {
            haptics.gestureStart()
        }
    }

    LaunchedEffect(dismissState.currentValue) {
        when (dismissState.currentValue) {
            SwipeToDismissBoxValue.EndToStart -> {
                if (swipeLeftAction != SwipeAction.NONE) {
                    if (swipeLeftAction == SwipeAction.DELETE) {
                        haptics.reject()
                    } else {
                        haptics.confirm()
                    }
                    onSwipeAction(swipeLeftAction)
                }
                dismissState.reset()
            }
            SwipeToDismissBoxValue.StartToEnd -> {
                if (swipeRightAction != SwipeAction.NONE) {
                    if (swipeRightAction == SwipeAction.DELETE) {
                        haptics.reject()
                    } else {
                        haptics.confirm()
                    }
                    onSwipeAction(swipeRightAction)
                }
                dismissState.reset()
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
                crossedThreshold = crossedThreshold,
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
            isSwiping = isSwiping,
            accountDotColor = accountDotColor,
            showContactPicture = showContactPicture,
            timeFormat = timeFormat,
            hapticsEnabled = hapticsEnabled,
            onClick = onClick,
            onLongClick = {
                haptics.longPress()
                onLongClick()
            },
            onToggleFlag = {
                haptics.segmentTick()
                onToggleFlag()
            },
        )
    }
}

@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalLayoutApi::class,
)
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

                        if (extractedCode != null || thread.hasAttachment || thread.attachments.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.padding(top = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (extractedCode != null) {
                                    VerificationCodeChip(
                                        code = extractedCode.code,
                                        hapticsEnabled = hapticsEnabled,
                                    )
                                }
                                if (thread.attachments.isNotEmpty()) {
                                    val visibleAttachments = thread.attachments.take(MAX_VISIBLE_ATTACHMENT_CHIPS)
                                    val overflowCount = thread.attachments.size - visibleAttachments.size
                                    visibleAttachments.forEach { attachment ->
                                        AttachmentPreviewChip(attachment = attachment)
                                    }
                                    if (overflowCount > 0) {
                                        AttachmentOverflowPill(count = overflowCount)
                                    }
                                } else if (thread.hasAttachment) {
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SwipeBackground(
    direction: SwipeToDismissBoxValue,
    crossedThreshold: Boolean,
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
    val animatedBg by animateColorAsState(
        targetValue = if (crossedThreshold) bgColor else bgColor.copy(alpha = 0.45f),
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "swipeBg",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (crossedThreshold) 1.16f else 0.84f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "swipeIconScale",
    )
    val alignment = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        else -> Alignment.CenterEnd
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(animatedBg)
            .padding(horizontal = OpenMailboxSpacing.xl),
        contentAlignment = alignment,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = swipeActionContentDescription(action, isUnread),
            tint = tintColor,
            modifier = Modifier
                .size(24.dp)
                .scale(iconScale),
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

private const val PREVIEW_SNIPPET_CACHE_MAX = 256
private val previewSnippetCacheLock = Any()
private val previewSnippetCache = object : LinkedHashMap<String, String>(
    PREVIEW_SNIPPET_CACHE_MAX,
    0.75f,
    true,
) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
        size > PREVIEW_SNIPPET_CACHE_MAX
}

private fun isPreviewWhitespaceOrInvisible(ch: Char): Boolean =
    ch.isWhitespace() ||
        ch == '\u00A0' ||
        ch == '\u200B' ||
        ch == '\u200C' ||
        ch == '\u200D' ||
        ch == '\uFEFF'

private fun collapsePreviewWhitespace(input: String): String {
    val len = input.length
    var start = 0
    while (start < len && isPreviewWhitespaceOrInvisible(input[start])) start++
    var end = len
    while (end > start && isPreviewWhitespaceOrInvisible(input[end - 1])) end--
    if (start >= end) return ""

    val sb = StringBuilder(end - start)
    var inWhitespace = false
    for (i in start until end) {
        val ch = input[i]
        if (isPreviewWhitespaceOrInvisible(ch)) {
            if (!inWhitespace) {
                sb.append(' ')
                inWhitespace = true
            }
        } else {
            sb.append(ch)
            inWhitespace = false
        }
    }
    return sb.toString()
}

/**
 * Decodes HTML entities via [HtmlCompat.fromHtml] (escaping literal `<` first so
 * angle-bracketed text isn't stripped as tags) and collapses runs of whitespace /
 * invisible characters so inbox & search preview snippets stay clean.
 *
 * Fast-paths previews without `&` to avoid instantiating TagSoup's HTML parser on
 * the Main thread during LazyColumn scroll, and caches recent results.
 */
internal fun cleanPreviewSnippet(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    synchronized(previewSnippetCacheLock) {
        previewSnippetCache[raw]?.let { return it }
    }
    val cleaned = if ('&' !in raw) {
        collapsePreviewWhitespace(raw)
    } else {
        val escaped = raw.replace("<", "&lt;")
        val decoded = HtmlCompat.fromHtml(escaped, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
        collapsePreviewWhitespace(decoded)
    }
    synchronized(previewSnippetCacheLock) {
        previewSnippetCache[raw] = cleaned
    }
    return cleaned
}

@Composable
private fun VerificationCodeChip(
    code: String,
    hapticsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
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

    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Surface(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText(resources.getString(R.string.inbox_verification_code), code)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                clipboard?.setPrimaryClip(clip)
                haptics.confirm()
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
}

private const val MAX_VISIBLE_ATTACHMENT_CHIPS = 2

internal data class AttachmentChipDisplay(
    val title: String,
    val typeTag: String?,
)

internal fun formatAttachmentChipDisplay(
    filename: String,
    mimeType: String,
    fallbackTitle: String,
): AttachmentChipDisplay {
    val cleanName = filename.trim()
    val dotIdx = cleanName.lastIndexOf('.')
    val extFromName = if (dotIdx > 0 && dotIdx < cleanName.lastIndex) {
        cleanName.substring(dotIdx + 1).trim().uppercase()
    } else {
        null
    }
    val subtype = mimeType.substringAfter('/', "").substringBefore(';').trim().uppercase()
    val typeTag = when {
        extFromName != null && extFromName.length in 1..6 && extFromName.all { it.isLetterOrDigit() } -> extFromName
        subtype.isNotBlank() && subtype != "OCTET-STREAM" && subtype != "PLAIN" -> {
            when (subtype) {
                "VND.OPENXMLFORMATS-OFFICEDOCUMENT.WORDPROCESSINGML.DOCUMENT", "MSWORD" -> "DOC"
                "VND.OPENXMLFORMATS-OFFICEDOCUMENT.SPREADSHEETML.SHEET", "VND.MS-EXCEL" -> "XLS"
                "VND.OPENXMLFORMATS-OFFICEDOCUMENT.PRESENTATIONML.PRESENTATION", "VND.MS-POWERPOINT" -> "PPT"
                "X-ZIP-COMPRESSED" -> "ZIP"
                "SVG+XML" -> "SVG"
                else -> subtype.take(6)
            }
        }
        subtype == "PLAIN" -> "TXT"
        else -> null
    }
    val baseTitle = when {
        cleanName.isBlank() -> fallbackTitle
        extFromName != null && extFromName == typeTag -> cleanName.substring(0, dotIdx).ifBlank { cleanName }
        else -> cleanName
    }
    return AttachmentChipDisplay(title = baseTitle, typeTag = typeTag)
}

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "heic", "bmp", "svg")
private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "7z", "rar", "xz")
private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "flac", "m4a", "aac")
private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "webm", "avi")
private val CODE_EXTENSIONS = setOf(
    "dat", "lic", "pem", "key", "json", "xml", "yaml", "yml", "toml",
    "kt", "rs", "py", "js", "ts", "sh", "c", "cpp", "h",
)
private val DOC_EXTENSIONS = setOf("txt", "md", "doc", "docx", "rtf", "csv", "xls", "xlsx", "ppt", "pptx")

internal fun attachmentIconFor(filename: String, mimeType: String): ImageVector {
    val mime = mimeType.trim().lowercase()
    val ext = filename.substringAfterLast('.', "").trim().lowercase()
    return when {
        mime.startsWith("image/") || ext in IMAGE_EXTENSIONS ->
            Icons.Rounded.Image
        mime == "application/pdf" || ext == "pdf" ->
            Icons.Rounded.PictureAsPdf
        mime.contains("zip") || mime.contains("tar") || mime.contains("gzip") ||
            mime.contains("compressed") || ext in ARCHIVE_EXTENSIONS ->
            Icons.Rounded.FolderZip
        mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS ->
            Icons.Rounded.AudioFile
        mime.startsWith("video/") || ext in VIDEO_EXTENSIONS ->
            Icons.Rounded.VideoFile
        ext in CODE_EXTENSIONS ->
            Icons.Rounded.Code
        mime.startsWith("text/") || ext in DOC_EXTENSIONS ->
            Icons.Rounded.Description
        else -> Icons.Rounded.InsertDriveFile
    }
}

@Composable
private fun AttachmentPreviewChip(
    attachment: ThreadAttachmentPreview,
    modifier: Modifier = Modifier,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    val display = remember(attachment.filename, attachment.mimeType, fallbackTitle) {
        formatAttachmentChipDisplay(
            filename = attachment.filename,
            mimeType = attachment.mimeType,
            fallbackTitle = fallbackTitle,
        )
    }
    val icon = remember(attachment.filename, attachment.mimeType) {
        attachmentIconFor(attachment.filename, attachment.mimeType)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = display.title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 148.dp),
            )
            if (display.typeTag != null) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                ) {
                    Text(
                        text = display.typeTag,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AttachmentOverflowPill(
    count: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    ) {
        Text(
            text = "+$count",
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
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
