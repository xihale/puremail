package top.xihale.puremail.feature.inbox

import android.util.LruCache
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.ThreadAttachmentPreview
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.attachment.AttachmentNavQueue
import top.xihale.puremail.feature.attachment.AttachmentQueueItem
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.StationeryCompactChipHitTarget
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.resolveInboxListDensityMetrics
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Alarm
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.AudioFile
import top.xihale.puremail.ui.icons.Code
import top.xihale.puremail.ui.icons.ContentCopy
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.FolderZip
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.InsertDriveFile
import top.xihale.puremail.ui.icons.MarkEmailRead
import top.xihale.puremail.ui.icons.MarkEmailUnread
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.PictureAsPdf
import top.xihale.puremail.ui.icons.PushPin
import top.xihale.puremail.ui.icons.ReportGmailerrorred
import top.xihale.puremail.ui.icons.StarOutline
import top.xihale.puremail.ui.icons.VideoFile
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.VerificationCodeExtractor
import kotlin.math.abs

internal data class ThreadRowComputed(
    val senderName: String,
    val senderEmail: String,
    val preview: String,
    val extractedCode: top.xihale.puremail.util.ExtractedVerificationCode?,
)

internal object ThreadRowDisplayCache {
    private val cache = LruCache<String, ThreadRowComputed>(512)

    private fun cacheKey(
        thread: ThreadSummary,
        unknownSender: String,
    ): String = "${thread.key}|${thread.lastReceivedAt}|${thread.latest.id}|$unknownSender"

    fun getOrCompute(
        thread: ThreadSummary,
        unknownSender: String,
    ): ThreadRowComputed {
        val key = cacheKey(thread, unknownSender)
        cache.get(key)?.let { return it }
        val senderName = primarySenderLabel(thread.latest.from, unknownLabel = unknownSender)
        val senderEmail = primarySenderEmail(thread.latest.from)
        val preview = cleanPreviewSnippet(thread.latest.preview)
        val extractedCode =
            VerificationCodeExtractor.extract(
                subject = thread.latest.subject,
                text = preview,
            )
        return ThreadRowComputed(
            senderName = senderName,
            senderEmail = senderEmail,
            preview = preview,
            extractedCode = extractedCode,
        ).also { cache.put(key, it) }
    }

    fun clear() {
        cache.evictAll()
    }
}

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
    isActiveDetail: Boolean = false,
    density: InboxDensity = InboxDensity.DEFAULT,
    previewLines: Int = SettingsRepository.DEFAULT_PREVIEW_LINES,
    onOpenAttachment: ((emailId: String, attachment: Attachment, queue: AttachmentNavQueue) -> Unit)? = null,
    onShowAttachments: (() -> Unit)? = null,
    onCopyVerificationCode: ((String) -> Unit)? = null,
    isPermanentDelete: Boolean = false,
    showMessageCountBadge: Boolean = true,
    requiresConfirmation: (SwipeAction) -> Boolean = { false },
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)

    SwipeableInboxRow(
        isSelectionMode = isSelectionMode,
        swipeLeftAction = swipeLeftAction,
        swipeRightAction = swipeRightAction,
        isUnread = thread.unreadCount > 0,
        haptics = haptics,
        onSwipeAction = onSwipeAction,
        backgroundContent = { dismissState ->
            val direction = dismissState.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                SwipeBackground(
                    dismissState = dismissState,
                    direction = direction,
                    startToEndAction = swipeRightAction,
                    endToStartAction = swipeLeftAction,
                    isUnread = thread.unreadCount > 0,
                    isPermanentDelete = isPermanentDelete,
                )
            }
        },
        modifier = modifier,
        isPermanentDelete = isPermanentDelete,
        requiresConfirmation = requiresConfirmation,
    ) { customActionsModifier ->
        ThreadRowContent(
            thread = thread,
            isSelected = isSelected,
            isActiveDetail = isActiveDetail,
            isSelectionMode = isSelectionMode,
            accountDotColor = accountDotColor,
            showContactPicture = showContactPicture,
            timeFormat = timeFormat,
            density = density,
            previewLines = previewLines,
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
            onOpenAttachment = onOpenAttachment,
            onShowAttachments = onShowAttachments,
            onCopyVerificationCode = onCopyVerificationCode,
            showMessageCountBadge = showMessageCountBadge,
            modifier = customActionsModifier,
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
    isActiveDetail: Boolean,
    isSelectionMode: Boolean,
    accountDotColor: Color?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    density: InboxDensity,
    previewLines: Int,
    hapticsEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFlag: () -> Unit,
    onOpenAttachment: ((emailId: String, attachment: Attachment, queue: AttachmentNavQueue) -> Unit)?,
    onShowAttachments: (() -> Unit)?,
    onCopyVerificationCode: ((String) -> Unit)?,
    showMessageCountBadge: Boolean,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    val isUnread = thread.unreadCount > 0
    val targetContainerColor =
        when {
            isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            isActiveDetail -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            isUnread -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> Color.Transparent
        }
    val containerColor =
        if (isSelectionMode) {
            animateColorAsState(
                targetValue = targetContainerColor,
                animationSpec = PureMailMotion.fastEffectsSpec(),
                label = "threadRowBg",
            ).value
        } else {
            targetContainerColor
        }

    val unknownSender = stringResource(R.string.inbox_unknown_sender)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val computed =
        remember(thread.key, thread.lastReceivedAt, thread.latest.id, unknownSender) {
            ThreadRowDisplayCache.getOrCompute(thread, unknownSender)
        }
    val senderName = computed.senderName
    val senderEmail = computed.senderEmail
    val is24HourSystem = LocalIs24HourClock.current
    val timestamp =
        remember(thread.lastReceivedAt, timeFormat, is24HourSystem, yesterdayLabel) {
            formatThreadTimestamp(
                thread.lastReceivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val subject = thread.latest.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.inbox_no_subject)
    val preview = computed.preview
    val extractedCode = computed.extractedCode
    val densityMetrics = resolveInboxListDensityMetrics(density = density, previewLines = previewLines)
    val clampedPreviewLines = densityMetrics.previewLines
    val showAttachmentChips = densityMetrics.showAttachmentChips
    val hasAttachments = thread.hasAttachment || thread.attachments.isNotEmpty()
    val hasCompactAttachmentIndicator = !showAttachmentChips && hasAttachments
    val avatarSize = densityMetrics.avatarSize
    val selectionCheckSize = densityMetrics.selectionCheckSize
    val hasInteractiveAttachmentChips =
        showAttachmentChips &&
            !isSelectionMode &&
            if (thread.attachments.isNotEmpty()) {
                val visibleAttachments = thread.attachments.take(MAX_VISIBLE_ATTACHMENT_CHIPS)
                val hasClickablePreview =
                    onOpenAttachment != null && visibleAttachments.any { it.emailId.isNotBlank() }
                val hasClickableOverflow =
                    thread.attachments.size > visibleAttachments.size && onShowAttachments != null
                hasClickablePreview || hasClickableOverflow
            } else {
                thread.hasAttachment
            }
    val hasInteractiveChips = extractedCode != null || hasInteractiveAttachmentChips
    val rowTopPadding = densityMetrics.verticalPadding
    val rowBottomPadding =
        if (hasInteractiveChips) {
            densityMetrics.compactBottomPadding
        } else {
            densityMetrics.verticalPadding
        }

    val rowStateDescription =
        buildList {
            if (isUnread) add(stringResource(R.string.filter_unread))
            if (thread.isFlagged) add(stringResource(R.string.filter_flagged))
            if (thread.isPinned) add(stringResource(R.string.filter_pinned))
            if (isSelected) add(stringResource(R.string.inbox_cd_selected))
        }.joinToString(separator = ", ")

    val rowShape = if (isSelected) MaterialTheme.shapes.medium else MaterialTheme.shapes.extraSmall
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (isSelected) Modifier.clip(rowShape) else Modifier)
                .background(containerColor)
                .then(modifier)
                .then(
                    if (rowStateDescription.isNotEmpty()) {
                        Modifier.semantics {
                            stateDescription = rowStateDescription
                        }
                    } else {
                        Modifier
                    },
                ).combinedClickable(
                    onClick = onClick,
                    onLongClick = if (isSelectionMode) null else onLongClick,
                ).padding(
                    start = OpenMailboxSpacing.lg,
                    end = OpenMailboxSpacing.lg,
                    top = rowTopPadding,
                    bottom = rowBottomPadding,
                ),
        verticalAlignment = Alignment.Top,
    ) {
        if (isSelected) {
            Box(
                modifier =
                    Modifier
                        .size(avatarSize)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(selectionCheckSize),
                )
            }
        } else {
            AccountAvatar(
                name = senderName,
                email = senderEmail,
                size = avatarSize,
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
                        modifier =
                            Modifier
                                .size(8.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
                Text(
                    text = senderName,
                    style =
                        if (isUnread) {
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
                    color =
                        if (isUnread) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showMessageCountBadge && thread.messageCount > 1) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = thread.messageCount.toString(),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                if (hasCompactAttachmentIndicator) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = stringResource(R.string.inbox_attachment_badge),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = timestamp,
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    color =
                        if (isUnread) {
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
                            style =
                                if (isUnread) {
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
                            color =
                                if (isUnread) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (thread.reminded && thread.reminderKind == ReminderKind.FOLLOW_UP) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Alarm,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.inbox_badge_follow_up),
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                    )
                                }
                            }
                        } else if (thread.remindAt != null || thread.reminded) {
                            Icon(
                                imageVector = Icons.Outlined.Alarm,
                                contentDescription = stringResource(R.string.inbox_cd_reminder_set),
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (clampedPreviewLines > 0 && preview.isNotBlank()) {
                        Text(
                            text = preview,
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Normal,
                                    lineHeight = 18.sp,
                                ),
                            color =
                                if (isUnread) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                                },
                            maxLines = clampedPreviewLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val showAttachmentChipRow = showAttachmentChips && hasAttachments
                    if (extractedCode != null || showAttachmentChipRow) {
                        FlowRow(
                            modifier = Modifier.padding(top = if (hasInteractiveChips) 0.dp else 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(if (hasInteractiveChips) 0.dp else 5.dp),
                        ) {
                            if (extractedCode != null) {
                                VerificationCodeChip(
                                    code = extractedCode.code,
                                    hapticsEnabled = hapticsEnabled,
                                    onCopyCode = onCopyVerificationCode,
                                )
                            }
                            if (showAttachmentChipRow) {
                                if (thread.attachments.isNotEmpty()) {
                                    val visibleAttachments = thread.attachments.take(MAX_VISIBLE_ATTACHMENT_CHIPS)
                                    val overflowCount = thread.attachments.size - visibleAttachments.size
                                    visibleAttachments.forEach { attachment ->
                                        val canOpenAttachment =
                                            !isSelectionMode &&
                                                onOpenAttachment != null &&
                                                attachment.emailId.isNotBlank()
                                        AttachmentPreviewChip(
                                            attachment = attachment,
                                            onClick =
                                                if (canOpenAttachment) {
                                                    {
                                                        haptics.segmentTick()
                                                        val selectedItem =
                                                            AttachmentQueueItem(
                                                                emailId = attachment.emailId,
                                                                attachmentIndex = attachment.index,
                                                                filename = attachment.filename,
                                                                mimeType = attachment.mimeType,
                                                                sizeBytes = attachment.size,
                                                            )
                                                        val queueItems =
                                                            thread.attachments
                                                                .filter { it.emailId.isNotBlank() }
                                                                .map { sibling ->
                                                                    AttachmentQueueItem(
                                                                        emailId = sibling.emailId,
                                                                        attachmentIndex = sibling.index,
                                                                        filename = sibling.filename,
                                                                        mimeType = sibling.mimeType,
                                                                        sizeBytes = sibling.size,
                                                                    )
                                                                }
                                                        val queue =
                                                            AttachmentNavQueue.fromItems(
                                                                items = queueItems,
                                                                selected = selectedItem,
                                                            )
                                                        onOpenAttachment(
                                                            attachment.emailId,
                                                            Attachment(
                                                                index = attachment.index,
                                                                filename = attachment.filename,
                                                                mimeType = attachment.mimeType,
                                                                size = attachment.size,
                                                            ),
                                                            queue,
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                        )
                                    }
                                    if (overflowCount > 0) {
                                        AttachmentOverflowPill(
                                            count = overflowCount,
                                            onClick =
                                                if (!isSelectionMode && onShowAttachments != null) {
                                                    {
                                                        haptics.segmentTick()
                                                        onShowAttachments()
                                                    }
                                                } else {
                                                    null
                                                },
                                        )
                                    }
                                } else if (thread.hasAttachment) {
                                    AttachmentBadgePill(
                                        onClick = if (!isSelectionMode) onClick else null,
                                    )
                                }
                            }
                        }
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .sizeIn(
                                minWidth = StationeryMinTouchTarget,
                                minHeight = StationeryMinTouchTarget,
                            ).clip(CircleShape)
                            .toggleable(
                                value = thread.isFlagged,
                                role = Role.Switch,
                                onValueChange = { onToggleFlag() },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (thread.isFlagged) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription =
                            stringResource(
                                if (thread.isFlagged) R.string.inbox_cd_unflag else R.string.inbox_cd_flag,
                            ),
                        tint =
                            if (thread.isFlagged) {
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SwipeBackground(
    dismissState: SwipeToDismissBoxState,
    direction: SwipeToDismissBoxValue,
    startToEndAction: SwipeAction,
    endToStartAction: SwipeAction,
    isUnread: Boolean,
    isPermanentDelete: Boolean = false,
) {
    val action =
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> startToEndAction
            SwipeToDismissBoxValue.EndToStart -> endToStartAction
            SwipeToDismissBoxValue.Settled -> SwipeAction.NONE
        }
    if (action == SwipeAction.NONE) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val (bgColor, tintColor, icon) = swipeActionStyle(action, isUnread)
    val alignment =
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
            else -> Alignment.CenterEnd
        }
    var containerWidth by remember { mutableIntStateOf(0) }
    val readProgress = {
        if (containerWidth > 0) {
            val offset =
                try {
                    dismissState.requireOffset()
                } catch (_: IllegalStateException) {
                    0f
                }
            (abs(offset) / containerWidth).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .onSizeChanged { containerWidth = it.width }
                .drawBehind {
                    val p = readProgress()
                    drawRect(color = lerp(bgColor.copy(alpha = 0.45f), bgColor, p))
                }.padding(horizontal = OpenMailboxSpacing.xl),
        contentAlignment = alignment,
    ) {
        val actionDescription = swipeActionContentDescription(action, isUnread, isPermanentDelete)
        if (action == SwipeAction.DELETE && isPermanentDelete) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                modifier =
                    Modifier.graphicsLayer {
                        val p = readProgress()
                        val s = 0.90f + (1.06f - 0.90f) * p
                        scaleX = s
                        scaleY = s
                        alpha = 0.55f + 0.45f * p
                    },
            ) {
                if (direction == SwipeToDismissBoxValue.EndToStart) {
                    Text(
                        text = stringResource(R.string.delete_forever_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = tintColor,
                        maxLines = 1,
                    )
                }
                Icon(
                    imageVector = icon,
                    contentDescription = actionDescription,
                    tint = tintColor,
                    modifier = Modifier.size(24.dp),
                )
                if (direction == SwipeToDismissBoxValue.StartToEnd) {
                    Text(
                        text = stringResource(R.string.delete_forever_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = tintColor,
                        maxLines = 1,
                    )
                }
            }
        } else {
            Icon(
                imageVector = icon,
                contentDescription = actionDescription,
                tint = tintColor,
                modifier =
                    Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            val p = readProgress()
                            val s = 0.84f + (1.16f - 0.84f) * p
                            scaleX = s
                            scaleY = s
                            alpha = 0.55f + 0.45f * p
                        },
            )
        }
    }
}

@Composable
internal fun swipeActionContentDescription(
    action: SwipeAction,
    isUnread: Boolean,
    isPermanentDelete: Boolean = false,
): String? =
    when (action) {
        SwipeAction.ARCHIVE -> {
            stringResource(R.string.inbox_action_archive)
        }

        SwipeAction.DELETE -> {
            stringResource(
                if (isPermanentDelete) R.string.delete_forever_action else R.string.inbox_action_delete,
            )
        }

        SwipeAction.REPORT_SPAM -> {
            stringResource(R.string.spam_action_report)
        }

        SwipeAction.MARK_READ -> {
            stringResource(
                if (isUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread,
            )
        }

        SwipeAction.FLAG -> {
            stringResource(R.string.inbox_cd_flag)
        }

        SwipeAction.PIN -> {
            stringResource(R.string.inbox_action_toggle_pin)
        }

        SwipeAction.REMIND -> {
            stringResource(R.string.inbox_swipe_remind)
        }

        SwipeAction.MUTE -> {
            stringResource(R.string.inbox_swipe_mute)
        }

        SwipeAction.NONE -> {
            null
        }
    }

@Composable
private fun swipeActionStyle(
    action: SwipeAction,
    isUnread: Boolean,
): Triple<Color, Color, ImageVector> =
    when (action) {
        SwipeAction.ARCHIVE -> {
            Triple(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                Icons.Outlined.Archive,
            )
        }

        SwipeAction.DELETE -> {
            Triple(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                Icons.Outlined.DeleteOutline,
            )
        }

        SwipeAction.REPORT_SPAM -> {
            Triple(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                Icons.Outlined.ReportGmailerrorred,
            )
        }

        SwipeAction.MARK_READ -> {
            Triple(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                if (isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
            )
        }

        SwipeAction.FLAG -> {
            Triple(
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer,
                Icons.Outlined.StarOutline,
            )
        }

        SwipeAction.PIN -> {
            Triple(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                Icons.Outlined.PushPin,
            )
        }

        SwipeAction.REMIND -> {
            Triple(
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer,
                Icons.Outlined.Alarm,
            )
        }

        SwipeAction.MUTE -> {
            Triple(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                Icons.Rounded.NotificationsOff,
            )
        }

        SwipeAction.NONE -> {
            Triple(
                Color.Transparent,
                Color.Transparent,
                Icons.Outlined.Archive,
            )
        }
    }

private const val PREVIEW_SNIPPET_CACHE_MAX = 256
private val previewSnippetCacheLock = Any()
private val previewSnippetCache =
    object : LinkedHashMap<String, String>(
        PREVIEW_SNIPPET_CACHE_MAX,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > PREVIEW_SNIPPET_CACHE_MAX
    }

internal fun clearPreviewSnippetCache() {
    synchronized(previewSnippetCacheLock) {
        previewSnippetCache.clear()
    }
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

private val NAMED_HTML_ENTITIES =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "lsquo" to "‘",
        "rsquo" to "’",
        "ldquo" to "“",
        "rdquo" to "”",
        "bull" to "•",
        "middot" to "·",
        "laquo" to "«",
        "raquo" to "»",
        "euro" to "€",
        "pound" to "£",
        "yen" to "¥",
        "cent" to "¢",
        "zwj" to "",
        "zwnj" to "",
    )

/**
 * Single-pass zero-TagSoup HTML entity decoder for inbox preview snippets.
 * Avoids initializing Android's heavy TagSoup HTML parser on the Main thread.
 */
private fun decodeHtmlEntitiesFast(input: String): String {
    val len = input.length
    val sb = StringBuilder(len)
    var i = 0
    while (i < len) {
        val ch = input[i]
        if (ch == '&') {
            val semi = input.indexOf(';', startIndex = i + 1)
            if (semi > i + 1 && semi - i <= 12) {
                val entity = input.substring(i + 1, semi)
                val decoded =
                    if (entity[0] == '#') {
                        val codePoint =
                            if (entity.length > 1 && (entity[1] == 'x' || entity[1] == 'X')) {
                                entity.substring(2).toIntOrNull(16)
                            } else {
                                entity.substring(1).toIntOrNull(10)
                            }
                        if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                            String(Character.toChars(codePoint))
                        } else {
                            null
                        }
                    } else {
                        NAMED_HTML_ENTITIES[entity] ?: NAMED_HTML_ENTITIES[entity.lowercase()]
                    }
                if (decoded != null) {
                    sb.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        sb.append(ch)
        i++
    }
    return sb.toString()
}

private val PREVIEW_ZH_AT_WROTE_REGEX =
    Regex(
        pattern = """<[^>\s]+@[^>\s]+>\s*于\s*\d{4}年[^：\n]{1,60}写道\s*[：:]""",
    )

private val PREVIEW_ZH_ON_WROTE_REGEX =
    Regex(
        pattern = """(?:^|\s)在\s*[^：\n]{4,140}写道\s*[：:]""",
    )

private val PREVIEW_EN_ON_WROTE_REGEX =
    Regex(
        pattern = """(?:^|\s)On\s+.{8,140}?\bwrote\s*:""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val PREVIEW_ORIGINAL_SEPARATOR_REGEX =
    Regex(
        pattern = """(?:^|\s)-{4,}\s*(?:原始邮件|Original(?:\s+Message)?)\s*-{4,}""",
        options = setOf(RegexOption.IGNORE_CASE),
    )

private val PREVIEW_TWO_WORD_NAME_SUFFIX_REGEX =
    Regex(
        pattern = """^(.+?)\s+[A-Za-z][A-Za-z._-]*\s+[A-Za-z][A-Za-z._-]*$""",
    )

private fun stripQuotedReplyFromPreview(text: String): String {
    if (text.isBlank()) return text
    var cutIndex = text.length

    val zhAtMatch = PREVIEW_ZH_AT_WROTE_REGEX.find(text)
    if (zhAtMatch != null) {
        val before = text.substring(0, zhAtMatch.range.first).trimEnd()
        val twoWord = PREVIEW_TWO_WORD_NAME_SUFFIX_REGEX.matchEntire(before)
        val trimmed =
            when {
                twoWord != null && twoWord.groupValues[1].isNotBlank() -> {
                    twoWord.groupValues[1].trimEnd()
                }

                else -> {
                    val lastSpace = before.lastIndexOf(' ')
                    if (lastSpace > 0) before.substring(0, lastSpace).trimEnd() else before
                }
            }
        if (trimmed.isNotBlank() && trimmed.length < cutIndex) {
            cutIndex = trimmed.length
        }
    }

    for (regex in arrayOf(
        PREVIEW_ZH_ON_WROTE_REGEX,
        PREVIEW_EN_ON_WROTE_REGEX,
        PREVIEW_ORIGINAL_SEPARATOR_REGEX,
    )) {
        val match = regex.find(text) ?: continue
        val idx = match.range.first
        if (idx in 1 until cutIndex && text.substring(0, idx).isNotBlank()) {
            cutIndex = idx
        }
    }

    return if (cutIndex < text.length) text.substring(0, cutIndex).trimEnd() else text
}

/**
 * Decodes HTML entities in a single linear pass (zero TagSoup / [HtmlCompat.fromHtml]
 * overhead on the Main thread), collapses runs of whitespace / invisible characters,
 * and trims trailing quoted reply headers so inbox & search preview snippets stay clean
 * and scroll at 120fps.
 */
internal fun cleanPreviewSnippet(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    synchronized(previewSnippetCacheLock) {
        previewSnippetCache[raw]?.let { return it }
    }
    val normalized =
        if ('&' !in raw) {
            collapsePreviewWhitespace(raw)
        } else {
            collapsePreviewWhitespace(decodeHtmlEntitiesFast(raw))
        }
    val cleaned = stripQuotedReplyFromPreview(normalized)
    synchronized(previewSnippetCacheLock) {
        previewSnippetCache[raw] = cleaned
    }
    return cleaned
}

@Composable
private fun VerificationCodeChip(
    code: String,
    hapticsEnabled: Boolean,
    onCopyCode: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    var copied by remember(code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }

    val copiedProgress by animateFloatAsState(
        targetValue = if (copied) 1f else 0f,
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "otp_chip_progress",
    )
    val scheme = MaterialTheme.colorScheme
    val containerColor = lerp(scheme.tertiaryContainer, scheme.tertiary, copiedProgress)
    val contentColor = lerp(scheme.onTertiaryContainer, scheme.onTertiary, copiedProgress)

    StationeryCompactChipHitTarget(
        shape = CircleShape,
        containerColor = containerColor,
        contentColor = contentColor,
        modifier = modifier,
        onClick = {
            onCopyCode?.invoke(code)
            haptics.confirm()
            copied = true
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                contentDescription =
                    stringResource(
                        if (copied) R.string.inbox_cd_copied_code else R.string.inbox_cd_copy_code,
                    ),
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = code,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    ),
            )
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
    val extFromName =
        if (dotIdx > 0 && dotIdx < cleanName.lastIndex) {
            cleanName.substring(dotIdx + 1).trim().uppercase()
        } else {
            null
        }
    val subtype =
        mimeType
            .substringAfter('/', "")
            .substringBefore(';')
            .trim()
            .uppercase()
    val typeTag =
        when {
            extFromName != null && extFromName.length in 1..6 && extFromName.all { it.isLetterOrDigit() } -> {
                extFromName
            }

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

            subtype == "PLAIN" -> {
                "TXT"
            }

            else -> {
                null
            }
        }
    val baseTitle =
        when {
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
private val CODE_EXTENSIONS =
    setOf(
        "dat",
        "lic",
        "pem",
        "key",
        "json",
        "xml",
        "yaml",
        "yml",
        "toml",
        "kt",
        "rs",
        "py",
        "js",
        "ts",
        "sh",
        "c",
        "cpp",
        "h",
    )
private val DOC_EXTENSIONS = setOf("txt", "md", "doc", "docx", "rtf", "csv", "xls", "xlsx", "ppt", "pptx")

internal fun attachmentIconFor(
    filename: String,
    mimeType: String,
): ImageVector {
    val mime = mimeType.trim().lowercase()
    val ext = filename.substringAfterLast('.', "").trim().lowercase()
    return when {
        mime.startsWith("image/") || ext in IMAGE_EXTENSIONS -> {
            Icons.Rounded.Image
        }

        mime == "application/pdf" || ext == "pdf" -> {
            Icons.Rounded.PictureAsPdf
        }

        mime.contains("zip") || mime.contains("tar") || mime.contains("gzip") ||
            mime.contains("compressed") || ext in ARCHIVE_EXTENSIONS -> {
            Icons.Rounded.FolderZip
        }

        mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS -> {
            Icons.Rounded.AudioFile
        }

        mime.startsWith("video/") || ext in VIDEO_EXTENSIONS -> {
            Icons.Rounded.VideoFile
        }

        ext in CODE_EXTENSIONS -> {
            Icons.Rounded.Code
        }

        mime.startsWith("text/") || ext in DOC_EXTENSIONS -> {
            Icons.Rounded.Description
        }

        else -> {
            Icons.Rounded.InsertDriveFile
        }
    }
}

@Composable
private fun AttachmentPreviewChip(
    attachment: ThreadAttachmentPreview,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    val display =
        remember(attachment.filename, attachment.mimeType, fallbackTitle) {
            formatAttachmentChipDisplay(
                filename = attachment.filename,
                mimeType = attachment.mimeType,
                fallbackTitle = fallbackTitle,
            )
        }
    val icon =
        remember(attachment.filename, attachment.mimeType) {
            attachmentIconFor(attachment.filename, attachment.mimeType)
        }
    val chipContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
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
                style =
                    MaterialTheme.typography.labelMedium.copy(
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
                        style =
                            MaterialTheme.typography.labelSmall.copy(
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

    StationeryCompactChipHitTarget(
        shape = StationeryIconBadgeShape,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
        onClick = onClick,
        content = chipContent,
    )
}

@Composable
private fun AttachmentOverflowPill(
    count: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val description = pluralStringResource(R.plurals.inbox_cd_more_attachments, count, count)
    val pillContent: @Composable () -> Unit = {
        Text(
            text = "+$count",
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            modifier =
                Modifier
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .semantics { contentDescription = description },
        )
    }

    StationeryCompactChipHitTarget(
        shape = StationeryIconBadgeShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
        onClick = onClick,
        content = pillContent,
    )
}

@Composable
private fun AttachmentBadgePill(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val pillContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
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
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
            )
        }
    }

    StationeryCompactChipHitTarget(
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
        onClick = onClick,
        content = pillContent,
    )
}
