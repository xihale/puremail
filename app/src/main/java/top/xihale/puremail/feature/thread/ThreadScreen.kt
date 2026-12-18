package top.xihale.puremail.feature.thread

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.MoveToMailboxSheet
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.feature.remind.RemindSheet
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.util.ExtractedVerificationCode
import top.xihale.puremail.util.VerificationCodeExtractor
import java.io.File
import kotlinx.coroutines.delay

/**
 * Conversation detail screen matching `stitch_design_spec.md` §5.3:
 * TopAppBar with archive/delete/unread/overflow, bold subject header,
 * collapsible message cards with sandboxed HTML WebView, remote image banner,
 * List-Unsubscribe pill, calendar invite card, attachment chips, and a centered
 * M3 Expressive HorizontalFloatingToolbar with cerulean SplitButtonLayout (Reply/Reply All/Forward).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThreadScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    threadId: String,
    mailboxId: String,
    onBack: () -> Unit,
    onReply: (emailId: String, replyAll: Boolean) -> Unit,
    onForward: (emailId: String) -> Unit,
    onOpenAttachment: (emailId: String, attachment: Attachment) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ThreadViewModel = viewModel(
        factory = ThreadViewModel.Factory(mailRepository, settingsRepository, threadId, mailboxId),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var overflowExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ThreadEvent.NavigateBack -> onBack()
                is ThreadEvent.OpenUrl -> {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(event.url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }
                }
                is ThreadEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(event.message)
                }
                is ThreadEvent.ShowMessageRes -> {
                    val text = if (event.categoryArg != null) {
                        val categoryLabel = resources.getString(
                            when (event.categoryArg) {
                                Category.PRIMARY -> R.string.thread_category_primary
                                Category.TRANSACTIONS -> R.string.thread_category_transactions
                                Category.UPDATES -> R.string.thread_category_updates
                                Category.PROMOTIONS -> R.string.thread_category_promotions
                            },
                        )
                        resources.getString(event.resId, categoryLabel)
                    } else {
                        resources.getString(event.resId)
                    }
                    snackbarHostState.showSnackbar(text)
                }
                is ThreadEvent.ShareSourceFile -> {
                    runCatching {
                        val file = File(event.path)
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "message/rfc822"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(
                            Intent.createChooser(
                                shareIntent,
                                resources.getString(R.string.thread_share_source_title),
                            ),
                        )
                    }.onFailure {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.thread_saved_source_to, event.path),
                        )
                    }
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.thread_cd_back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.archive(resources.getString(R.string.inbox_undo_archived))
                        },
                    ) {
                        Icon(Icons.Outlined.Archive, contentDescription = stringResource(R.string.thread_cd_archive))
                    }
                    IconButton(
                        onClick = {
                            viewModel.delete(resources.getString(R.string.inbox_undo_moved_to_trash))
                        },
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.thread_cd_delete))
                    }
                    IconButton(onClick = viewModel::markUnread) {
                        Icon(Icons.Outlined.MarkEmailUnread, contentDescription = stringResource(R.string.thread_cd_mark_unread))
                    }
                    Box {
                        IconButton(onClick = { overflowExpanded = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.thread_cd_more_options))
                        }
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.thread_menu_move_to_folder)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.openMoveSheet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.thread_menu_change_category)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.openCategorySheet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.thread_menu_remind_me)) },
                                leadingIcon = { Icon(Icons.Outlined.Alarm, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.openRemindSheet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.thread_menu_export_source)) },
                                leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    val dir = File(context.cacheDir, "eml")
                                    viewModel.exportSource(dir.absolutePath)
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                uiState.isLoading && uiState.emails.isEmpty() -> {
                    FullScreenExpressiveLoading(message = stringResource(R.string.thread_loading_conversation))
                }
                uiState.emails.isEmpty() -> {
                    EmptyState(
                        icon = Icons.Outlined.MarkEmailUnread,
                        title = stringResource(R.string.thread_unavailable_title),
                        subtitle = uiState.errorMessage
                            ?: uiState.errorMessageRes?.let { stringResource(it) }
                            ?: stringResource(R.string.thread_unavailable_subtitle),
                        actionLabel = stringResource(R.string.thread_go_back),
                        onAction = onBack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    val displaySubject = uiState.latestEmail?.subject?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.thread_no_subject)
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 0.dp,
                            end = 0.dp,
                            top = OpenMailboxSpacing.xs,
                            bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "subject_header", contentType = "subject_header") {
                            ThreadSubjectHeader(
                                subject = displaySubject,
                                isFlagged = uiState.isFlagged,
                                remindAt = uiState.reminder.remindAt,
                                timeFormat = settings.timeFormat,
                                onToggleFlag = viewModel::toggleFlag,
                                onOpenCategory = viewModel::openCategorySheet,
                                onOpenRemind = viewModel::openRemindSheet,
                            )
                        }

                        items(
                            items = uiState.emails,
                            key = { it.id },
                            contentType = {
                                if (it.id in uiState.expandedEmailIds) {
                                    "message_expanded"
                                } else {
                                    "message_collapsed"
                                }
                            },
                        ) { email ->
                            val isExpanded = email.id in uiState.expandedEmailIds
                            val body = uiState.bodies[email.id]
                            val bodyMeta = uiState.bodyMeta[email.id]
                            val isBodyLoading = email.id in uiState.loadingBodyIds
                            val allowRemoteImages = settings.loadRemoteImages ||
                                email.id in uiState.remoteImagesAllowedIds

                            MessageCard(
                                email = email,
                                threadSubject = displaySubject,
                                body = body,
                                bodyMeta = bodyMeta,
                                isExpanded = isExpanded,
                                isBodyLoading = isBodyLoading,
                                allowRemoteImages = allowRemoteImages,
                                isUnsubscribing = uiState.unsubscribingEmailId == email.id,
                                isUnsubscribed = email.id in uiState.unsubscribedEmailIds,
                                inviteAnswer = settings.inviteAnswers[email.id],
                                showContactPicture = settings.contactPictures,
                                timeFormat = settings.timeFormat,
                                onToggleExpand = { viewModel.toggleExpand(email.id) },
                                onAllowRemoteImages = { viewModel.allowRemoteImages(email.id) },
                                onUnsubscribe = { viewModel.unsubscribe(email.id) },
                                onAnswerInvite = { answer -> viewModel.answerCalendarInvite(email.id, answer) },
                                onOpenAttachment = { attachment -> onOpenAttachment(email.id, attachment) },
                            )
                        }
                    }

                    // Bottom centered M3 Expressive HorizontalFloatingToolbar with SplitButton + gradient scrim
                    val latestId = uiState.latestEmail?.id
                    if (latestId != null) {
                        val surfaceColor = MaterialTheme.colorScheme.surface
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            surfaceColor.copy(alpha = 0.92f),
                                            surfaceColor,
                                        ),
                                    ),
                                )
                                .padding(top = 24.dp, bottom = OpenMailboxSpacing.md),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            ThreadBottomToolbar(
                                onReply = { onReply(latestId, false) },
                                onReplyAll = { onReply(latestId, true) },
                                onForward = { onForward(latestId) },
                                onRemind = viewModel::openRemindSheet,
                                onMove = viewModel::openMoveSheet,
                            )
                        }
                    }
                }
            }
        }
    }

    if (uiState.showRemindSheet) {
        RemindSheet(
            hasExistingReminder = uiState.reminder.remindAt != null || uiState.reminder.reminded,
            onSelectRemindAt = viewModel::setReminder,
            onClearReminder = viewModel::clearReminder,
            onDismiss = viewModel::dismissRemindSheet,
        )
    }

    if (uiState.showMoveSheet) {
        val accountId = uiState.latestEmail?.accountId
        val destinations = remember(mailboxes, accountId) {
            mailboxes.filter { mb ->
                mb.selectable && (accountId == null || mb.accountId == accountId)
            }
        }
        MoveToMailboxSheet(
            mailboxes = destinations,
            onSelectDestination = viewModel::moveThread,
            onDismiss = viewModel::dismissMoveSheet,
        )
    }

    if (uiState.showCategorySheet) {
        CategoryPickerSheet(
            onSelect = viewModel::setSenderCategory,
            onDismiss = viewModel::dismissCategorySheet,
        )
    }
}

@Composable
private fun ThreadSubjectHeader(
    subject: String,
    isFlagged: Boolean,
    remindAt: Double?,
    timeFormat: TimeFormatPreference,
    onToggleFlag: () -> Unit,
    onOpenCategory: () -> Unit,
    onOpenRemind: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = subject,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.5).sp,
                    lineHeight = 28.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconToggleButton(
                checked = isFlagged,
                onCheckedChange = { onToggleFlag() },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (isFlagged) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = stringResource(
                        if (isFlagged) R.string.thread_cd_unflag_conversation else R.string.thread_cd_flag_conversation,
                    ),
                    tint = if (isFlagged) {
                        thingsTodayYellowColor()
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onOpenCategory,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = thingsPaperBorder(),
                shadowElevation = thingsPaperShadowElevation(),
                modifier = Modifier.height(28.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Label,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.thread_category_chip),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (remindAt != null) {
                val yesterdayLabel = stringResource(R.string.inbox_yesterday)
                val formattedRemindAt = remember(remindAt, timeFormat, yesterdayLabel) {
                    formatThreadTimestamp(
                        remindAt,
                        timeFormat = timeFormat,
                        yesterdayLabel = yesterdayLabel,
                    )
                }
                Surface(
                    onClick = onOpenRemind,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.height(28.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Alarm,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.thread_remind_chip, formattedRemindAt),
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageCard(
    email: EmailSummary,
    threadSubject: String,
    body: RenderedBody?,
    bodyMeta: PreparedBodyMeta?,
    isExpanded: Boolean,
    isBodyLoading: Boolean,
    allowRemoteImages: Boolean,
    isUnsubscribing: Boolean,
    isUnsubscribed: Boolean,
    inviteAnswer: String?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    onToggleExpand: () -> Unit,
    onAllowRemoteImages: () -> Unit,
    onUnsubscribe: () -> Unit,
    onAnswerInvite: (String) -> Unit,
    onOpenAttachment: (Attachment) -> Unit,
) {
    val unknownSender = stringResource(R.string.inbox_unknown_sender)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val senderName = remember(email.from, unknownSender) {
        primarySenderLabel(email.from, unknownLabel = unknownSender)
    }
    val senderEmail = remember(email.from) { primarySenderEmail(email.from) }
    val shortTimestamp = remember(email.receivedAt, timeFormat, yesterdayLabel) {
        formatThreadTimestamp(
            email.receivedAt,
            timeFormat = timeFormat,
            yesterdayLabel = yesterdayLabel,
        )
    }
    val fullTimestamp = remember(email.receivedAt, timeFormat) {
        formatFullDateTime(email.receivedAt, timeFormat = timeFormat)
    }
    var showRecipients by remember { mutableStateOf(false) }
    var showPlainTextFallback by remember(email.id) { mutableStateOf(false) }
    var renderMode by remember(email.id) { mutableStateOf(HtmlRenderMode.CLEAN) }
    var messageMenuExpanded by remember { mutableStateOf(false) }

    val html = body?.html
    val canRenderNatively = bodyMeta?.canRenderNatively ?: remember(email.id, html) {
        html.isNullOrBlank() || HtmlComplexityClassifier.canRenderNatively(html)
    }
    val isWebViewEmail = !html.isNullOrBlank() && !canRenderNatively
    val hasPlainTextOption = isWebViewEmail && !body?.text.isNullOrBlank()
    val hasRenderModeOption = isWebViewEmail
    val hasViewMenuOptions = hasPlainTextOption || hasRenderModeOption

    if (!isExpanded) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                AccountAvatar(
                    name = senderName,
                    email = senderEmail,
                    size = 32.dp,
                    showContactPicture = showContactPicture,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = email.preview.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = shortTimestamp,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                AccountAvatar(
                    name = senderName,
                    email = senderEmail,
                    size = 40.dp,
                    showContactPicture = showContactPicture,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { showRecipients = !showRecipients },
                    ) {
                        val meLabel = stringResource(R.string.thread_recipient_me)
                        Text(
                            text = stringResource(
                                R.string.thread_to_recipients,
                                recipientsSummary(email.to, meLabel = meLabel),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = if (showRecipients) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(R.string.thread_cd_toggle_recipients),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = shortTimestamp,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (hasViewMenuOptions) {
                    Box {
                        IconButton(
                            onClick = { messageMenuExpanded = true },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(R.string.thread_cd_view_options),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = messageMenuExpanded,
                            onDismissRequest = { messageMenuExpanded = false },
                        ) {
                            if (hasRenderModeOption) {
                                val switchToClean = renderMode == HtmlRenderMode.ORIGINAL
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (switchToClean) {
                                                    R.string.thread_view_clean_reader
                                                } else {
                                                    R.string.thread_view_original_html
                                                },
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (switchToClean) {
                                                Icons.AutoMirrored.Outlined.Article
                                            } else {
                                                Icons.Outlined.Web
                                            },
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        messageMenuExpanded = false
                                        showPlainTextFallback = false
                                        renderMode = if (switchToClean) {
                                            HtmlRenderMode.CLEAN
                                        } else {
                                            HtmlRenderMode.ORIGINAL
                                        }
                                    },
                                )
                            }
                            if (hasPlainTextOption) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (showPlainTextFallback) {
                                                    R.string.thread_view_formatted
                                                } else {
                                                    R.string.thread_view_plain_text
                                                },
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Code,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        messageMenuExpanded = false
                                        showPlainTextFallback = !showPlainTextFallback
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Expandable recipient details
            AnimatedVisibility(visible = showRecipients) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = OpenMailboxSpacing.sm),
                ) {
                    Column(
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HeaderDetailRow(stringResource(R.string.thread_header_from), formatAddressList(email.from))
                        if (email.to.isNotEmpty()) {
                            HeaderDetailRow(stringResource(R.string.thread_header_to), formatAddressList(email.to))
                        }
                        if (email.cc.isNotEmpty()) {
                            HeaderDetailRow(stringResource(R.string.thread_header_cc), formatAddressList(email.cc))
                        }
                        if (body != null && body.bcc.isNotEmpty()) {
                            HeaderDetailRow(stringResource(R.string.thread_header_bcc), formatAddressList(body.bcc))
                        }
                        HeaderDetailRow(stringResource(R.string.thread_header_date), fullTimestamp)
                    }
                }
            }

            // List-Unsubscribe banner (compact tonal strip)
            if (body?.unsubscribe != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = OpenMailboxSpacing.sm)
                        .height(36.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Unsubscribe,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(
                                if (isUnsubscribed) R.string.thread_unsubscribe_requested else R.string.thread_mailing_list,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!isUnsubscribed) {
                            TextButton(
                                onClick = onUnsubscribe,
                                enabled = !isUnsubscribing,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (isUnsubscribing) R.string.thread_working else R.string.thread_unsubscribe,
                                    ),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                        }
                    }
                }
            }

            // Remote images blocked banner (sleek 36dp tonal strip)
            if (body != null && body.hasRemoteContent && !allowRemoteImages) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = OpenMailboxSpacing.sm)
                        .height(36.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.HideImage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.thread_remote_images_blocked),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onAllowRemoteImages,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.thread_load_remote_images),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }

            val verificationCode = if (bodyMeta != null) {
                bodyMeta.verificationCode
            } else {
                remember(email.id, threadSubject, body?.text, body?.html) {
                    VerificationCodeExtractor.extract(
                        subject = email.subject?.takeIf { it.isNotBlank() } ?: threadSubject,
                        text = body?.text,
                        html = body?.html,
                    )
                }
            }
            if (verificationCode != null) {
                VerificationCodeBannerCard(
                    extracted = verificationCode,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

            // Message body (full-bleed editorial width)
            when {
                isBodyLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = OpenMailboxSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        ExpressiveLoadingIndicator(size = 32.dp)
                    }
                }
                body != null -> {
                    if (!html.isNullOrBlank()) {
                        if (canRenderNatively) {
                            NativeHtmlBody(html = html)
                        } else if (showPlainTextFallback && body.text.isNotBlank()) {
                            SelectionContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Text(
                                    text = body.text,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 15.5.sp,
                                        lineHeight = 24.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        } else {
                            HtmlBodyWebView(
                                html = html,
                                plainText = body.text,
                                allowRemoteImages = allowRemoteImages,
                                renderMode = renderMode,
                            )
                        }
                    } else {
                        SelectionContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = body.text,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 15.5.sp,
                                    lineHeight = 24.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    if (!body.calendar.isNullOrBlank()) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = OpenMailboxSpacing.sm)) {
                            CalendarInviteCard(
                                icsContent = body.calendar!!,
                                selectedAnswer = inviteAnswer,
                                onAnswer = onAnswerInvite,
                            )
                        }
                    }

                    if (body.attachments.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = OpenMailboxSpacing.sm),
                        ) {
                            items(
                                items = body.attachments,
                                key = { "${email.id}_att_${it.index}" },
                                contentType = { "attachment" },
                            ) { attachment ->
                                AssistChip(
                                    onClick = { onOpenAttachment(attachment) },
                                    label = {
                                        Text(
                                            text = "${attachment.filename} · ${formatFileSize(attachment.size)}",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.AttachFile,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    },
                                    shape = MaterialTheme.shapes.small,
                                )
                            }
                        }
                    }
                }
                else -> {
                    Text(
                        text = email.preview.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.5.sp,
                            lineHeight = 24.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VerificationCodeBannerCard(
    extracted: ExtractedVerificationCode,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = LocalHapticFeedback.current
    var copied by remember(extracted.code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000L)
            copied = false
        }
    }

    val hint = extracted.expiryHint?.takeIf { it.isNotBlank() }
    val labelText = if (hint != null) {
        stringResource(R.string.thread_verification_code_with_expiry, hint)
    } else {
        stringResource(R.string.thread_verification_code)
    }

    val containerColor by animateColorAsState(
        targetValue = if (copied) {
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        },
        label = "otp_banner_container",
    )
    val iconBadgeColor by animateColorAsState(
        targetValue = if (copied) {
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        },
        label = "otp_banner_icon_badge",
    )
    val iconTint by animateColorAsState(
        targetValue = if (copied) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.primary
        },
        label = "otp_banner_icon_tint",
    )

    Surface(
        onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText(
                resources.getString(R.string.thread_verification_code),
                extracted.code,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard?.setPrimaryClip(clip)
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            copied = true
        },
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = iconBadgeColor,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(
                            if (copied) R.string.thread_cd_copied_code else R.string.thread_cd_copy_code,
                        ),
                        tint = iconTint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = extracted.code,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 22.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThreadBottomToolbar(
    onReply: () -> Unit,
    onReplyAll: () -> Unit,
    onForward: () -> Unit,
    onRemind: () -> Unit,
    onMove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var splitMenuExpanded by remember { mutableStateOf(false) }

    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            toolbarContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = modifier,
    ) {
        Box {
            SplitButtonLayout(
                leadingButton = {
                    SplitButtonDefaults.LeadingButton(
                        onClick = onReply,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Reply,
                            contentDescription = null,
                            modifier = Modifier.size(SplitButtonDefaults.LeadingIconSize),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.thread_reply))
                    }
                },
                trailingButton = {
                    SplitButtonDefaults.TrailingButton(
                        checked = splitMenuExpanded,
                        onCheckedChange = { splitMenuExpanded = it },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.thread_cd_more_reply_actions),
                            modifier = Modifier.size(SplitButtonDefaults.TrailingIconSize),
                        )
                    }
                },
            )
            DropdownMenu(
                expanded = splitMenuExpanded,
                onDismissRequest = { splitMenuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.thread_reply)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Reply, contentDescription = null) },
                    onClick = {
                        splitMenuExpanded = false
                        onReply()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.thread_reply_all)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ReplyAll, contentDescription = null) },
                    onClick = {
                        splitMenuExpanded = false
                        onReplyAll()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.thread_forward)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Forward, contentDescription = null) },
                    onClick = {
                        splitMenuExpanded = false
                        onForward()
                    },
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        IconButton(onClick = onForward) {
            Icon(Icons.AutoMirrored.Outlined.Forward, contentDescription = stringResource(R.string.thread_forward))
        }
        IconButton(onClick = onRemind) {
            Icon(Icons.Outlined.Alarm, contentDescription = stringResource(R.string.thread_menu_remind_me))
        }
        IconButton(onClick = onMove) {
            Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = stringResource(R.string.thread_menu_move_to_folder))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryPickerSheet(
    onSelect: (Category) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.xl)
                .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.thread_categorize_sender),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
            Category.entries.forEach { category ->
                ListItem(
                    headlineContent = {
                        Text(
                            text = category.displayLabel(),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Label,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    colors = ListItemDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onSelect(category) },
                )
            }
        }
    }
}

@Composable
private fun HeaderDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(44.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun recipientsSummary(to: List<Address>, meLabel: String = "me"): String {
    if (to.isEmpty()) return meLabel
    val names = to.map { it.name?.takeIf { n -> n.isNotBlank() } ?: it.email }
    return if (names.size <= 2) names.joinToString(", ") else "${names.first()} +${names.size - 1}"
}

private fun formatAddressList(addresses: List<Address>): String =
    addresses.joinToString(", ") { addr ->
        if (!addr.name.isNullOrBlank()) "${addr.name} <${addr.email}>" else addr.email
    }
