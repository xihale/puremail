package top.xihale.puremail.feature.thread

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.resolveEffectiveRule
import top.xihale.puremail.data.DefaultReplyAction
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.attachment.AttachmentNavQueue
import top.xihale.puremail.feature.inbox.MoveToMailboxSheet
import top.xihale.puremail.feature.inbox.cleanPreviewSnippet
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.formatSnoozeWakeTime
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.feature.remind.RemindSheet
import top.xihale.puremail.feature.remind.RemindSheetMode
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveReaderMaxWidth
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.ErrorState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.PermanentDeleteConfirmationDialog
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SemanticRadioRow
import top.xihale.puremail.ui.components.SemanticToggleRow
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationeryPillButton
import top.xihale.puremail.ui.components.StationeryPrimaryButton
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.formatStreamScopeValue
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Alarm
import top.xihale.puremail.ui.icons.AlarmOff
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.Block
import top.xihale.puremail.ui.icons.Code
import top.xihale.puremail.ui.icons.ContentCopy
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Download
import top.xihale.puremail.ui.icons.DriveFileMove
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.FilterList
import top.xihale.puremail.ui.icons.Forward
import top.xihale.puremail.ui.icons.HideImage
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.Label
import top.xihale.puremail.ui.icons.MarkEmailUnread
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Print
import top.xihale.puremail.ui.icons.PushPin
import top.xihale.puremail.ui.icons.Reply
import top.xihale.puremail.ui.icons.ReplyAll
import top.xihale.puremail.ui.icons.ReportGmailerrorred
import top.xihale.puremail.ui.icons.StarOutline
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.ui.icons.Unsubscribe
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.ClipboardUtils
import top.xihale.puremail.util.ExtractedVerificationCode
import top.xihale.puremail.util.VerificationCodeExtractor
import top.xihale.puremail.util.runSuspendCatching
import java.io.File
import kotlin.math.roundToInt

/**
 * Conversation detail screen aligned with PureMail's Things 3 Paper-on-Tray × M3 Expressive language:
 * TopAppBar with archive/delete/unread/overflow, bold subject header on the tray canvas,
 * unified elevated paper message cards (collapsed & expanded) with harmonized sandboxed HTML WebView,
 * borderless inner utility/recipient wells, and a calm floating M3 Expressive toolbar matching Inbox chrome.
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
    onOpenAttachment: (emailId: String, attachment: Attachment, queue: AttachmentNavQueue) -> Unit,
    modifier: Modifier = Modifier,
    onForwardAsAttachment: (emailId: String) -> Unit = {},
    focusedEmailId: String? = null,
    onEditDraft: ((draftEmailId: String, accountId: String) -> Unit)? = null,
    onCreateRule: ((accountId: String, senderEmail: String?, subject: String, hasAttachment: Boolean) -> Unit)? = null,
    showBackButton: Boolean = true,
    showCloseButton: Boolean = false,
    showUndoSnackbar: Boolean = showBackButton,
    isActivePage: Boolean = true,
    onTriageActionCompleted: ((ThreadTriageAction) -> Unit)? = null,
    bulkAttachmentExporter: BulkAttachmentExporter? = null,
    viewModel: ThreadViewModel =
        viewModel(
            key = if (focusedEmailId != null) "${threadId}_${mailboxId}_$focusedEmailId" else "${threadId}_$mailboxId",
            factory =
                ThreadViewModel.factory(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    threadId = threadId,
                    mailboxId = mailboxId,
                    focusedEmailId = focusedEmailId,
                    initiallyActive = isActivePage,
                    bulkAttachmentExporter =
                        bulkAttachmentExporter
                            ?: (LocalContext.current.applicationContext as? top.xihale.puremail.PureMailApp)
                                ?.container
                                ?.takeIf { it.mailRepository === mailRepository }
                                ?.bulkAttachmentExporter,
                ),
        ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val streamRules by viewModel.streamRules.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val isInJunkMailbox =
        remember(mailboxes, mailboxId) {
            mailboxes.firstOrNull { it.id == mailboxId }?.role == MailboxRole.JUNK
        }
    val isPermanentDelete =
        remember(mailboxes, mailboxId) {
            viewModel.willDeletePermanently(mailboxes)
        }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var overflowExpanded by remember { mutableStateOf(false) }
    var pendingActionConfirmation by remember { mutableStateOf<PendingThreadActionConfirmation?>(null) }
    val findState = rememberMessageFindState(key = "${threadId}_$mailboxId")
    val allMessageIds =
        remember(uiState.emails) {
            uiState.emails.map { it.id }
        }
    LaunchedEffect(allMessageIds) {
        findState.updateMessageOrder(allMessageIds)
    }
    LaunchedEffect(findState.isOpen, findState.query) {
        viewModel.updateFindQuery(if (findState.isOpen) findState.query else "")
    }
    LaunchedEffect(findState.isOpen, findState.query, uiState.findQuery, uiState.findMatchCounts) {
        if (findState.isOpen && findState.query.isNotBlank() && uiState.findQuery == findState.query) {
            findState.updateModelMatchCounts(uiState.findMatchCounts)
        }
    }
    BackHandler(enabled = findState.isOpen) {
        findState.close()
    }
    val printController =
        rememberEmailPrintController(
            snackbarHostState = snackbarHostState,
            concurrentPrintPolicy = ConcurrentPrintPolicy.IGNORE_IF_ACTIVE,
            onPrintFinished = viewModel::onPrintFinished,
        )

    UndoSnackbarEffect(
        activeUndoFlow = mailRepository.undoManager.activeEntry,
        snackbarHostState = snackbarHostState,
        onUndo = {
            mailRepository.applicationScope.launch(Dispatchers.IO) {
                runSuspendCatching { mailRepository.undoManager.undo() }
                viewModel.refreshPinState()
            }
        },
        onDismiss = mailRepository.undoManager::dismiss,
        enabled = showUndoSnackbar,
    )

    LaunchedEffect(viewModel, isActivePage) {
        viewModel.setPageActive(isActivePage)
    }

    val currentThreadEmailIds by rememberUpdatedState(
        uiState.emails.mapTo(mutableSetOf()) { it.id },
    )

    LaunchedEffect(viewModel) {
        viewModel.bulkAttachmentEvents.collect { event ->
            val emailKey = event.key as? BulkAttachmentExportKey.Email ?: return@collect
            if (emailKey.emailId !in currentThreadEmailIds) return@collect
            showBulkAttachmentExportSnackbar(
                event = event,
                resources = resources,
                snackbarHostState = snackbarHostState,
                onRetry = { viewModel.retrySaveAllAttachments(emailKey.emailId) },
            )
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is ThreadEvent.NavigateBack -> {
                    onBack()
                }

                is ThreadEvent.ActionCompleted -> {
                    val handler = onTriageActionCompleted
                    if (handler != null) {
                        handler(event.action)
                    } else {
                        onBack()
                    }
                }

                is ThreadEvent.OpenUrl -> {
                    runCatching {
                        val intent =
                            Intent(Intent.ACTION_VIEW, event.url.toUri())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }
                }

                is ThreadEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(event.message)
                }

                is ThreadEvent.ShowUnmutedMoveToInbox -> {
                    val result =
                        snackbarHostState.showSnackbar(
                            message = event.message,
                            actionLabel = event.actionLabel,
                            duration = SnackbarDuration.Short,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.moveToInbox(event.movedMessage)
                    }
                }

                is ThreadEvent.ShowMessageRes -> {
                    val text =
                        when {
                            event.categoryArg != null -> {
                                val categoryLabel =
                                    resources.getString(
                                        when (event.categoryArg) {
                                            Category.PRIMARY -> R.string.thread_category_primary
                                            Category.TRANSACTIONS -> R.string.thread_category_transactions
                                            Category.UPDATES -> R.string.thread_category_updates
                                            Category.PROMOTIONS -> R.string.thread_category_promotions
                                        },
                                    )
                                resources.getString(event.resId, categoryLabel)
                            }

                            event.formatArg != null -> {
                                resources.getString(event.resId, event.formatArg)
                            }

                            event.formatArgs.isNotEmpty() -> {
                                resources.getString(event.resId, *event.formatArgs.toTypedArray())
                            }

                            else -> {
                                resources.getString(event.resId)
                            }
                        }
                    snackbarHostState.showSnackbar(text)
                }

                is ThreadEvent.ShowPluralRes -> {
                    val text =
                        if (event.formatArgs.isEmpty()) {
                            resources.getQuantityString(event.resId, event.quantity)
                        } else {
                            resources.getQuantityString(
                                event.resId,
                                event.quantity,
                                *event.formatArgs.toTypedArray(),
                            )
                        }
                    snackbarHostState.showSnackbar(text)
                }

                is ThreadEvent.ShareSourceFile -> {
                    runCatching {
                        val file = File(event.path)
                        val uri =
                            FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                        val shareIntent =
                            Intent(Intent.ACTION_SEND).apply {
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
                            resources.getString(R.string.thread_error_share_source),
                        )
                    }
                }

                is ThreadEvent.PrintDocument -> {
                    printController.print(
                        jobTitle = event.jobTitle,
                        messages = event.messages,
                        allowRemoteImages = event.allowRemoteImages,
                        timeFormat = viewModel.settings.value.timeFormat,
                        is24HourSystem = DateFormat.is24HourFormat(context),
                    )
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
        topBar = {
            val topBarWindowInsets =
                if (showBackButton) {
                    TopAppBarDefaults.windowInsets.union(
                        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                    )
                } else {
                    TopAppBarDefaults.windowInsets
                }
            if (findState.isOpen) {
                val findPlaceholder =
                    stringResource(
                        if (uiState.emails.size > 1) {
                            R.string.thread_find_in_thread_hint
                        } else {
                            R.string.thread_find_hint
                        },
                    )
                ThreadFindBar(
                    query = findState.query,
                    counterLabel = findState.counterLabel,
                    hasMatches = findState.hasMatches,
                    isZeroMatches = findState.isZeroMatches,
                    onQueryChange = findState::updateQuery,
                    onClearQuery = { findState.updateQuery("") },
                    onPrevious = findState::previousMatch,
                    onNext = findState::nextMatch,
                    onClose = findState::close,
                    windowInsets = topBarWindowInsets,
                    placeholderText = findPlaceholder,
                )
            } else {
                TopAppBar(
                    title = {},
                    navigationIcon = {
                        if (showBackButton) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = stringResource(R.string.thread_cd_back),
                                )
                            }
                        } else if (showCloseButton) {
                            IconButton(onClick = onBack) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier =
                                        Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainer),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.thread_cd_close_conversation),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (settings.confirmBeforeArchiving) {
                                    pendingActionConfirmation = PendingThreadActionConfirmation.ARCHIVE
                                } else {
                                    viewModel.archive(resources.getString(R.string.inbox_undo_archived))
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Archive, contentDescription = stringResource(R.string.thread_cd_archive))
                        }
                        IconButton(
                            onClick = {
                                if (settings.confirmBeforeDeleting && !isPermanentDelete) {
                                    pendingActionConfirmation = PendingThreadActionConfirmation.DELETE
                                } else {
                                    viewModel.delete(
                                        undoMessage = resources.getString(R.string.inbox_undo_moved_to_trash),
                                        permanentDeletedMessage = resources.getString(R.string.delete_forever_snackbar_single),
                                    )
                                }
                            },
                        ) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription =
                                    stringResource(
                                        if (isPermanentDelete) R.string.delete_forever_action else R.string.thread_cd_delete,
                                    ),
                            )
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
                                    text = { Text(stringResource(R.string.thread_menu_find_in_thread)) },
                                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        findState.open()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (uiState.isPinned) R.string.thread_menu_unpin else R.string.thread_menu_pin,
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector =
                                                if (uiState.isPinned) {
                                                    Icons.Rounded.PushPin
                                                } else {
                                                    Icons.Outlined.PushPin
                                                },
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        viewModel.togglePin(
                                            pinnedUndoMessage = resources.getString(R.string.inbox_undo_pinned),
                                            unpinnedUndoMessage = resources.getString(R.string.inbox_undo_unpinned),
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (uiState.isMuted) R.string.thread_menu_unmute else R.string.thread_menu_mute,
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector =
                                                if (uiState.isMuted) {
                                                    Icons.Rounded.NotificationsActive
                                                } else {
                                                    Icons.Rounded.NotificationsOff
                                                },
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        if (uiState.isMuted) {
                                            viewModel.unmute(
                                                unmutedMessage = resources.getString(R.string.thread_unmuted_snackbar),
                                                moveToInboxLabel = resources.getString(R.string.thread_action_move_to_inbox),
                                                movedToInboxMessage = resources.getString(R.string.thread_moved_to_inbox),
                                            )
                                        } else {
                                            viewModel.mute(
                                                undoMessage = resources.getString(R.string.inbox_undo_muted),
                                            )
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (isInJunkMailbox) R.string.spam_action_not_spam else R.string.spam_action_report,
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector =
                                                if (isInJunkMailbox) {
                                                    Icons.Outlined.Inbox
                                                } else {
                                                    Icons.Outlined.ReportGmailerrorred
                                                },
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        if (isInJunkMailbox) {
                                            viewModel.requestNotSpam(
                                                resources.getString(R.string.inbox_undo_marked_not_spam),
                                            )
                                        } else {
                                            viewModel.reportSpam(
                                                resources.getString(R.string.inbox_undo_reported_spam),
                                            )
                                        }
                                    },
                                )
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
                                    text = { Text(stringResource(R.string.thread_menu_delivery_cadence)) },
                                    leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        viewModel.openDeliveryCadenceSheet()
                                    },
                                )
                                val hasReminder = uiState.reminder.remindAt != null
                                val isFollowUp = uiState.reminder.reminderKind == ReminderKind.FOLLOW_UP
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                when {
                                                    hasReminder && isFollowUp -> R.string.follow_up_reschedule
                                                    hasReminder -> R.string.snoozed_reschedule
                                                    else -> R.string.thread_menu_remind_me
                                                },
                                            ),
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Outlined.Alarm, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        viewModel.openRemindSheet()
                                    },
                                )
                                if (hasReminder) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (isFollowUp) R.string.follow_up_clear else R.string.snoozed_unsnooze,
                                                ),
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Outlined.AlarmOff, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            viewModel.clearReminder()
                                        },
                                    )
                                }
                                if (uiState.emails.size > 1) {
                                    val allExpanded = uiState.areAllEmailsExpanded
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (allExpanded) {
                                                        R.string.thread_menu_collapse_all
                                                    } else {
                                                        R.string.thread_menu_expand_all
                                                    },
                                                ),
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector =
                                                    if (allExpanded) {
                                                        Icons.Outlined.ExpandLess
                                                    } else {
                                                        Icons.Outlined.ExpandMore
                                                    },
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            if (allExpanded) {
                                                viewModel.collapseAll()
                                            } else {
                                                viewModel.expandAll()
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.thread_menu_print_all)) },
                                    leadingIcon = { Icon(Icons.Outlined.Print, contentDescription = null) },
                                    enabled = !uiState.isPreparingPrint,
                                    onClick = {
                                        overflowExpanded = false
                                        viewModel.printThread()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.thread_menu_export_source)) },
                                    leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                                    enabled = !uiState.isExportingSource,
                                    onClick = {
                                        overflowExpanded = false
                                        val dir = File(context.cacheDir, "eml")
                                        viewModel.exportSource(dir.absolutePath)
                                    },
                                )
                            }
                        }
                    },
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    windowInsets = topBarWindowInsets,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            when {
                uiState.isLoading && uiState.emails.isEmpty() -> {
                    FullScreenExpressiveLoading(message = stringResource(R.string.thread_loading_conversation))
                }

                uiState.emails.isEmpty() -> {
                    ErrorState(
                        title = stringResource(R.string.thread_unavailable_title),
                        message =
                            uiState.errorMessage?.takeIf { it.isNotBlank() }
                                ?: uiState.errorMessageRes?.let { stringResource(it) }
                                ?: stringResource(R.string.thread_unavailable_subtitle),
                        retryLabel = stringResource(R.string.thread_retry),
                        onRetry = viewModel::loadThread,
                        secondaryActionLabel = stringResource(R.string.thread_go_back),
                        onSecondaryAction = onBack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    val displaySubject =
                        uiState.latestEmail?.subject?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.thread_no_subject)
                    AdaptiveCenteredBox(
                        maxWidth = AdaptiveReaderMaxWidth,
                    ) {
                        val listState = rememberLazyListState()
                        val displayItems =
                            remember(
                                uiState.emails,
                                uiState.expandedEmailIds,
                                uiState.initialFirstUnreadEmailId,
                                uiState.isMiddleRunUnfolded,
                            ) {
                                buildThreadDisplayItems(
                                    emails = uiState.emails,
                                    expandedEmailIds = uiState.expandedEmailIds,
                                    firstUnreadEmailId = uiState.initialFirstUnreadEmailId,
                                    isMiddleRunUnfolded = uiState.isMiddleRunUnfolded,
                                )
                            }
                        val reduceMotion = LocalReduceMotion.current || settings.reduceMotion
                        var hasAutoScrolled by remember(threadId, mailboxId, focusedEmailId) { mutableStateOf(false) }
                        var userStartedScrolling by remember(threadId, mailboxId, focusedEmailId) { mutableStateOf(false) }

                        LaunchedEffect(listState) {
                            snapshotFlow { listState.isScrollInProgress }
                                .collect { inProgress ->
                                    if (inProgress && !hasAutoScrolled) {
                                        userStartedScrolling = true
                                    }
                                }
                        }

                        LaunchedEffect(uiState.isLoading, uiState.initialScrollTargetEmailId, displayItems) {
                            if (hasAutoScrolled || uiState.isLoading) return@LaunchedEffect
                            val targetEmailId = uiState.initialScrollTargetEmailId ?: return@LaunchedEffect
                            if (
                                userStartedScrolling ||
                                listState.isScrollInProgress ||
                                listState.firstVisibleItemIndex > 0 ||
                                listState.firstVisibleItemScrollOffset > 0
                            ) {
                                hasAutoScrolled = true
                                return@LaunchedEffect
                            }
                            val displayIndex =
                                displayItems.indexOfFirst { item ->
                                    item is ThreadDisplayItem.Message && item.email.id == targetEmailId
                                }
                            if (displayIndex > 0) {
                                val headerCount =
                                    1 + (if (uiState.isMuted) 1 else 0) + (if (isInJunkMailbox) 1 else 0)
                                val targetIndex = headerCount + displayIndex
                                hasAutoScrolled = true
                                if (reduceMotion) {
                                    listState.scrollToItem(targetIndex)
                                } else {
                                    listState.animateScrollToItem(targetIndex)
                                }
                            } else if (displayIndex == 0) {
                                hasAutoScrolled = true
                            }
                        }

                        val activeFindLocation = if (findState.isOpen) findState.activeLocation else null
                        val density = LocalDensity.current
                        val findTopMarginPx = with(density) { 48.dp.roundToPx() }
                        val findBottomMarginPx = with(density) { 120.dp.roundToPx() }
                        var reportedActiveMatchOffset by remember(threadId, mailboxId) {
                            mutableStateOf<Pair<ActiveFindMatch, Int>?>(null)
                        }

                        LaunchedEffect(activeFindLocation) {
                            val target = activeFindLocation ?: return@LaunchedEffect
                            viewModel.revealMessageForFind(target.messageId)
                        }

                        LaunchedEffect(activeFindLocation, displayItems, uiState.isMuted, isInJunkMailbox) {
                            val target = activeFindLocation ?: return@LaunchedEffect
                            val displayIndex =
                                displayItems.indexOfFirst { item ->
                                    item is ThreadDisplayItem.Message && item.email.id == target.messageId
                                }
                            if (displayIndex >= 0) {
                                val headerCount =
                                    1 + (if (uiState.isMuted) 1 else 0) + (if (isInJunkMailbox) 1 else 0)
                                val targetIndex = headerCount + displayIndex
                                val isAlreadyVisible =
                                    listState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
                                if (!isAlreadyVisible) {
                                    if (reduceMotion) {
                                        listState.scrollToItem(targetIndex)
                                    } else {
                                        listState.animateScrollToItem(targetIndex)
                                    }
                                }
                            }
                        }

                        LaunchedEffect(
                            activeFindLocation,
                            reportedActiveMatchOffset,
                            displayItems,
                            uiState.isMuted,
                            isInJunkMailbox,
                        ) {
                            val target = activeFindLocation ?: return@LaunchedEffect
                            val reported = reportedActiveMatchOffset ?: return@LaunchedEffect
                            if (reported.first != target) return@LaunchedEffect
                            val displayIndex =
                                displayItems.indexOfFirst { item ->
                                    item is ThreadDisplayItem.Message && item.email.id == target.messageId
                                }
                            if (displayIndex < 0) return@LaunchedEffect
                            val headerCount =
                                1 + (if (uiState.isMuted) 1 else 0) + (if (isInJunkMailbox) 1 else 0)
                            val targetIndex = headerCount + displayIndex
                            val matchOffsetInCardPx = reported.second
                            val itemInfo =
                                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
                            val viewportHeightPx =
                                (listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset)
                                    .coerceAtLeast(0)
                            if (
                                shouldScrollToFindMatch(
                                    itemOffsetPx = itemInfo?.offset,
                                    matchOffsetInItemPx = matchOffsetInCardPx,
                                    viewportHeightPx = viewportHeightPx,
                                    topMarginPx = findTopMarginPx,
                                    bottomMarginPx = findBottomMarginPx,
                                )
                            ) {
                                val targetScrollOffset =
                                    computeFindMatchScrollOffsetPx(
                                        matchOffsetInItemPx = matchOffsetInCardPx,
                                        topMarginPx = findTopMarginPx,
                                    )
                                if (reduceMotion) {
                                    listState.scrollToItem(targetIndex, targetScrollOffset)
                                } else {
                                    listState.animateScrollToItem(targetIndex, targetScrollOffset)
                                }
                            }
                        }

                        LazyColumn(
                            state = listState,
                            contentPadding =
                                PaddingValues(
                                    start = 0.dp,
                                    end = 0.dp,
                                    top = OpenMailboxSpacing.xs,
                                    bottom = 148.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "subject_header", contentType = "subject_header") {
                                ThreadSubjectHeader(
                                    subject = displaySubject,
                                    isFlagged = uiState.isFlagged,
                                    remindAt = uiState.reminder.remindAt,
                                    reminderKind = uiState.reminder.reminderKind,
                                    timeFormat = settings.timeFormat,
                                    onToggleFlag = viewModel::toggleFlag,
                                    onOpenRemind = viewModel::openRemindSheet,
                                    onClearRemind = viewModel::clearReminder,
                                )
                            }

                            if (uiState.isMuted) {
                                item(key = "muted_banner", contentType = "muted_banner") {
                                    MutedThreadBanner(
                                        onUnmute = {
                                            viewModel.unmute(
                                                unmutedMessage = resources.getString(R.string.thread_unmuted_snackbar),
                                                moveToInboxLabel = resources.getString(R.string.thread_action_move_to_inbox),
                                                movedToInboxMessage = resources.getString(R.string.thread_moved_to_inbox),
                                            )
                                        },
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }

                            if (isInJunkMailbox) {
                                item(key = "spam_banner", contentType = "spam_banner") {
                                    SpamWarningBanner(
                                        onNotSpam = {
                                            viewModel.requestNotSpam(
                                                resources.getString(R.string.inbox_undo_marked_not_spam),
                                            )
                                        },
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }

                            items(
                                items = displayItems,
                                key = { it.key },
                                contentType = { item ->
                                    when (item) {
                                        is ThreadDisplayItem.Message -> "message"
                                        is ThreadDisplayItem.FoldedMessages -> "folded_messages"
                                    }
                                },
                            ) { item ->
                                when (item) {
                                    is ThreadDisplayItem.FoldedMessages -> {
                                        val foldedMatchCount =
                                            if (findState.isOpen && findState.query.isNotBlank()) {
                                                item.emails.sumOf { foldedEmail ->
                                                    findState.matchCountFor(foldedEmail.id)
                                                }
                                            } else {
                                                0
                                            }
                                        FoldedMessagesStrip(
                                            count = item.count,
                                            matchCount = foldedMatchCount,
                                            onUnfold = viewModel::unfoldMiddleMessages,
                                        )
                                    }

                                    is ThreadDisplayItem.Message -> {
                                        val email = item.email
                                        val isExpanded = email.id in uiState.expandedEmailIds
                                        val body = uiState.bodies[email.id]
                                        val bodyMeta = uiState.bodyMeta[email.id]
                                        val isBodyLoading = email.id in uiState.loadingBodyIds
                                        val bodyError = uiState.bodyErrors[email.id]
                                        val normalizedSenderEmail =
                                            SettingsRepository.normalizeAllowedRemoteImageSender(primarySenderEmail(email.from))
                                        val allowRemoteImages =
                                            settings.loadRemoteImages ||
                                                email.id in uiState.remoteImagesAllowedIds ||
                                                (normalizedSenderEmail != null && normalizedSenderEmail in settings.allowedRemoteImageSenders)
                                        val msgSenderEmail =
                                            remember(email.from) { primarySenderEmail(email.from) }
                                        val isMsgSenderBlocked =
                                            remember(streamRules, email.accountId, msgSenderEmail) {
                                                viewModel.isSenderBlocked(email.accountId, msgSenderEmail)
                                            }
                                        val canBlockMsgSender =
                                            remember(msgSenderEmail) {
                                                msgSenderEmail.isNotBlank() && !viewModel.isOwnAccountEmail(msgSenderEmail)
                                            }
                                        val primaryReplyAction =
                                            remember(settings.defaultReplyAction, email) {
                                                resolvePrimaryReplyAction(
                                                    defaultReplyAction = settings.defaultReplyAction,
                                                    email = email,
                                                    isOwnAccountEmail = viewModel::isOwnAccountEmail,
                                                )
                                            }

                                        MessageCard(
                                            email = email,
                                            threadSubject = displaySubject,
                                            body = body,
                                            bodyMeta = bodyMeta,
                                            isExpanded = isExpanded,
                                            canCollapse = uiState.emails.size > 1,
                                            isBodyLoading = isBodyLoading,
                                            bodyError = bodyError,
                                            allowRemoteImages = allowRemoteImages,
                                            isUnsubscribing = uiState.unsubscribingEmailId == email.id,
                                            isUnsubscribed = email.id in uiState.unsubscribedEmailIds,
                                            isInJunkMailbox = isInJunkMailbox,
                                            isSenderBlocked = isMsgSenderBlocked,
                                            canBlockSender = canBlockMsgSender,
                                            inviteAnswer = settings.inviteAnswers[email.id],
                                            sendingInviteAnswer = uiState.sendingInviteAnswers[email.id],
                                            showContactPicture = settings.contactPictures,
                                            timeFormat = settings.timeFormat,
                                            hapticsEnabled = settings.hapticsEnabled,
                                            readingTextScalePercent = settings.readingTextScalePercent,
                                            isParentScrollingProvider = { listState.isScrollInProgress },
                                            onToggleExpand = { viewModel.toggleExpand(email.id) },
                                            onOpenCategory = viewModel::openCategorySheet,
                                            onOpenDeliveryCadence = viewModel::openDeliveryCadenceSheet,
                                            onAllowRemoteImages = { viewModel.allowRemoteImages(email.id) },
                                            onAlwaysAllowRemoteImagesFromSender =
                                                normalizedSenderEmail?.let { sender ->
                                                    { viewModel.alwaysAllowRemoteImagesFromSender(sender) }
                                                },
                                            onUnsubscribe = { viewModel.unsubscribe(email.id) },
                                            onReportSpam = {
                                                viewModel.reportMessageSpam(
                                                    emailId = email.id,
                                                    undoMessage = resources.getString(R.string.inbox_undo_reported_spam),
                                                )
                                            },
                                            onMarkNotSpam = {
                                                viewModel.requestNotSpam(
                                                    resources.getString(R.string.inbox_undo_marked_not_spam),
                                                )
                                            },
                                            onBlockSender = {
                                                viewModel.openBlockSenderSheet(email.accountId, msgSenderEmail)
                                            },
                                            onUnblockSender = {
                                                viewModel.unblockSender(
                                                    accountId = email.accountId,
                                                    senderEmail = msgSenderEmail,
                                                    undoMessage =
                                                        resources.getString(
                                                            R.string.spam_undo_unblocked_sender,
                                                            msgSenderEmail,
                                                        ),
                                                )
                                            },
                                            onCreateRule =
                                                onCreateRule?.let { createRule ->
                                                    {
                                                        createRule(
                                                            email.accountId,
                                                            msgSenderEmail.ifBlank { null },
                                                            email.subject?.takeIf { it.isNotBlank() } ?: uiState.subject,
                                                            email.hasAttachment,
                                                        )
                                                    }
                                                },
                                            onAnswerInvite = { answer -> viewModel.answerCalendarInvite(email.id, answer) },
                                            onAddToCalendar = { event ->
                                                try {
                                                    context.startActivity(createCalendarInsertIntent(event))
                                                } catch (_: ActivityNotFoundException) {
                                                    coroutineScope.launch {
                                                        snackbarHostState.showSnackbar(
                                                            resources.getString(R.string.thread_invite_no_calendar_app),
                                                        )
                                                    }
                                                }
                                            },
                                            onOpenAttachment = { attachment ->
                                                val queue =
                                                    AttachmentNavQueue.fromAttachments(
                                                        emailId = email.id,
                                                        attachments = body?.attachments.orEmpty(),
                                                        selectedAttachment = attachment,
                                                    )
                                                onOpenAttachment(email.id, attachment, queue)
                                            },
                                            bulkAttachmentExportProgress = uiState.bulkAttachmentExports[email.id],
                                            onSaveAllAttachments = { viewModel.saveAllAttachments(email.id) },
                                            onCancelSaveAllAttachments = { viewModel.cancelSaveAllAttachments(email.id) },
                                            onReply = { onReply(email.id, false) },
                                            onReplyAll = { onReply(email.id, true) },
                                            primaryReplyAction = primaryReplyAction,
                                            onForward = { onForward(email.id) },
                                            onForwardAsAttachment = { onForwardAsAttachment(email.id) },
                                            onMarkUnreadFromHere = { viewModel.markUnreadFromMessage(email.id) },
                                            isPreparingPrint = uiState.isPreparingPrint,
                                            isExportingSource = uiState.isExportingSource,
                                            onPrint = { viewModel.printMessage(email.id) },
                                            onExportSource = {
                                                val dir = File(context.cacheDir, "eml")
                                                viewModel.exportSource(dir.absolutePath, emailId = email.id)
                                            },
                                            onEditDraft =
                                                if (email.isDraft && onEditDraft != null) {
                                                    { onEditDraft(email.id, email.accountId) }
                                                } else {
                                                    null
                                                },
                                            onRetryBody = { viewModel.retryBody(email.id) },
                                            findQuery = if (findState.isOpen) findState.query else "",
                                            findMatchCount =
                                                if (findState.isOpen && findState.query.isNotBlank()) {
                                                    findState.matchCountFor(email.id)
                                                } else {
                                                    0
                                                },
                                            activeFindMatchIndex =
                                                if (findState.isOpen) {
                                                    findState.activeMatchIndexFor(email.id)
                                                } else {
                                                    -1
                                                },
                                            onFindMatchCountChanged = { count ->
                                                if (findState.isOpen && findState.query.isNotBlank()) {
                                                    findState.updateMatchCount(email.id, count)
                                                }
                                            },
                                            onActiveFindMatchOffsetChanged = { offsetInCardPx ->
                                                val localIndex = findState.activeMatchIndexFor(email.id)
                                                if (findState.isOpen && localIndex >= 0) {
                                                    reportedActiveMatchOffset =
                                                        ActiveFindMatch(email.id, localIndex) to offsetInCardPx
                                                }
                                            },
                                            onFindInMessage = { findState.open() },
                                        )
                                    }
                                }
                            }

                            if (uiState.hiddenSiblingCount > 0) {
                                item(
                                    key = "view_full_conversation",
                                    contentType = "view_full_conversation",
                                ) {
                                    FullConversationPromptStrip(
                                        hiddenSiblingCount = uiState.hiddenSiblingCount,
                                        onExpandFullConversation = viewModel::expandFullConversation,
                                    )
                                }
                            }
                        }
                    }

                    val latestEmail = uiState.latestEmail
                    if (latestEmail != null) {
                        val latestId = latestEmail.id
                        val toolbarPrimaryReplyAction =
                            remember(settings.defaultReplyAction, latestEmail) {
                                resolvePrimaryReplyAction(
                                    defaultReplyAction = settings.defaultReplyAction,
                                    email = latestEmail,
                                    isOwnAccountEmail = viewModel::isOwnAccountEmail,
                                )
                            }
                        val surfaceColor = MaterialTheme.colorScheme.surface
                        val toolbarGradient =
                            remember(surfaceColor) {
                                Brush.verticalGradient(
                                    colors =
                                        listOf(
                                            Color.Transparent,
                                            surfaceColor.copy(alpha = 0.92f),
                                            surfaceColor,
                                        ),
                                )
                            }
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(toolbarGradient)
                                    .let { if (showBackButton) it.horizontalCutoutPadding() else it }
                                    .padding(top = 24.dp, bottom = OpenMailboxSpacing.md),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            ThreadBottomToolbar(
                                onReply = { onReply(latestId, false) },
                                onReplyAll = { onReply(latestId, true) },
                                onForward = { onForward(latestId) },
                                onForwardAsAttachment = { onForwardAsAttachment(latestId) },
                                onRemind = viewModel::openRemindSheet,
                                onMove = viewModel::openMoveSheet,
                                primaryReplyAction = toolbarPrimaryReplyAction,
                            )
                        }
                    }
                }
            }

            val activeProgressBanner =
                when {
                    uiState.isPreparingPrint -> Icons.Outlined.Print to R.string.thread_preparing_print
                    uiState.isExportingSource -> Icons.Outlined.Code to R.string.thread_exporting_source
                    else -> null
                }
            AnimatedVisibility(
                visible = activeProgressBanner != null,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(),
            ) {
                val (bannerIcon, bannerLabelRes) =
                    activeProgressBanner ?: (Icons.Outlined.Print to R.string.thread_preparing_print)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = OpenMailboxSpacing.md,
                                        vertical = OpenMailboxSpacing.xs,
                                    ),
                        ) {
                            Icon(
                                imageVector = bannerIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(bannerLabelRes),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }

    when (uiState.activeSheet) {
        ThreadSheet.REMIND -> {
            RemindSheet(
                hasExistingReminder = uiState.reminder.remindAt != null || uiState.reminder.reminded,
                timeFormat = settings.timeFormat,
                is24HourSystem = LocalIs24HourClock.current,
                mode =
                    if (uiState.reminder.reminderKind == ReminderKind.FOLLOW_UP) {
                        RemindSheetMode.FOLLOW_UP
                    } else {
                        RemindSheetMode.SNOOZE
                    },
                selectedRemindAtMillis = uiState.reminder.remindAt?.toLong(),
                onSelectRemindAt = viewModel::setReminder,
                onClearReminder = viewModel::clearReminder,
                onDismiss = viewModel::dismissSheet,
            )
        }

        ThreadSheet.MOVE -> {
            val accountId = uiState.latestEmail?.accountId
            val destinations =
                remember(mailboxes, accountId) {
                    mailboxes.filter { mb ->
                        mb.selectable && (accountId == null || mb.accountId == accountId)
                    }
                }
            MoveToMailboxSheet(
                mailboxes = destinations,
                onSelectDestination = viewModel::moveThread,
                onCreateMailboxAndMove =
                    accountId?.let { targetAccountId ->
                        { name, parentMailboxId ->
                            viewModel.createMailboxAndMoveThread(
                                accountId = targetAccountId,
                                name = name,
                                parentMailboxId = parentMailboxId,
                            )
                        }
                    },
                onDismiss = viewModel::dismissSheet,
            )
        }

        ThreadSheet.CATEGORY -> {
            CategoryPickerSheet(
                onSelect = viewModel::setSenderCategory,
                onDismiss = viewModel::dismissSheet,
            )
        }

        ThreadSheet.DELIVERY_CADENCE -> {
            DeliveryCadenceSheet(
                accountId = uiState.latestEmail?.accountId,
                threadCategory = uiState.threadCategory,
                streamRules = streamRules,
                scopeValueProvider = viewModel::scopeValueFor,
                onSave = viewModel::saveDeliveryCadence,
                onReset = viewModel::resetDeliveryCadence,
                onDismiss = viewModel::dismissSheet,
            )
        }

        ThreadSheet.BLOCK_SENDER -> {
            val target = uiState.blockSenderTarget
            if (target != null) {
                BlockSenderSheet(
                    senderEmail = target.senderEmail,
                    isAlreadyInJunk = isInJunkMailbox,
                    onConfirm = { reportAsSpam ->
                        viewModel.confirmBlockSender(
                            reportAsSpam = reportAsSpam,
                            undoMessage =
                                resources.getString(
                                    R.string.spam_undo_blocked_sender,
                                    target.senderEmail,
                                ),
                        )
                    },
                    onDismiss = viewModel::dismissSheet,
                )
            }
        }

        null -> {
            Unit
        }
    }

    val pendingPermanentDeleteReason = uiState.pendingPermanentDeleteReason
    if (pendingPermanentDeleteReason != null) {
        PermanentDeleteConfirmationDialog(
            count = 1,
            reason = pendingPermanentDeleteReason,
            onConfirm = {
                viewModel.confirmPermanentDelete(
                    deletedMessage = resources.getString(R.string.delete_forever_snackbar_single),
                )
            },
            onDismiss = viewModel::dismissPermanentDeleteDialog,
        )
    }

    pendingActionConfirmation?.let { pendingAction ->
        val isDelete = pendingAction == PendingThreadActionConfirmation.DELETE
        val useMessageCopy = uiState.focusedEmailId != null && !uiState.isFullConversationExpanded
        ConfirmDialog(
            title =
                stringResource(
                    when {
                        isDelete && useMessageCopy -> R.string.confirm_action_delete_message_title
                        isDelete -> R.string.confirm_action_delete_title
                        useMessageCopy -> R.string.confirm_action_archive_message_title
                        else -> R.string.confirm_action_archive_title
                    },
                ),
            message =
                stringResource(
                    when {
                        isDelete && useMessageCopy -> R.string.confirm_action_delete_message_body
                        isDelete -> R.string.confirm_action_delete_message
                        useMessageCopy -> R.string.confirm_action_archive_message_body
                        else -> R.string.confirm_action_archive_message
                    },
                ),
            confirmLabel =
                stringResource(
                    if (isDelete) R.string.confirm_action_delete_button else R.string.confirm_action_archive_button,
                ),
            icon = if (isDelete) Icons.Outlined.DeleteOutline else Icons.Outlined.Archive,
            isDestructive = isDelete,
            onConfirm = {
                pendingActionConfirmation = null
                if (isDelete) {
                    viewModel.delete(
                        undoMessage = resources.getString(R.string.inbox_undo_moved_to_trash),
                        permanentDeletedMessage = resources.getString(R.string.delete_forever_snackbar_single),
                    )
                } else {
                    viewModel.archive(resources.getString(R.string.inbox_undo_archived))
                }
            },
            onDismiss = { pendingActionConfirmation = null },
        )
    }

    val pendingUnblock = uiState.pendingNotSpamUnblockTarget
    if (pendingUnblock != null) {
        NotSpamUnblockDialog(
            senderEmail = pendingUnblock.senderEmail,
            onDismissRequest = viewModel::dismissNotSpamUnblockDialog,
            onMoveAndUnblock = {
                viewModel.confirmNotSpam(
                    undoMessage = resources.getString(R.string.inbox_undo_marked_not_spam),
                    alsoUnblock = true,
                )
            },
            onMoveOnly = {
                viewModel.confirmNotSpam(
                    undoMessage = resources.getString(R.string.inbox_undo_marked_not_spam),
                    alsoUnblock = false,
                )
            },
        )
    }
}

private enum class PendingThreadActionConfirmation {
    ARCHIVE,
    DELETE,
}

@Composable
internal fun NotSpamUnblockDialog(
    senderEmail: String,
    onDismissRequest: () -> Unit,
    onMoveAndUnblock: () -> Unit,
    onMoveOnly: () -> Unit,
) {
    StationeryDialog(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.spam_not_spam_unblock_title, senderEmail),
        text = {
            Text(
                text = stringResource(R.string.spam_not_spam_unblock_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        onConfirm = onMoveAndUnblock,
        confirmContent = {
            Text(stringResource(R.string.spam_not_spam_move_and_unblock))
        },
        onDismiss = onMoveOnly,
        dismissContent = {
            Text(stringResource(R.string.spam_not_spam_move_only))
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadSubjectHeader(
    subject: String,
    isFlagged: Boolean,
    remindAt: Double?,
    timeFormat: TimeFormatPreference,
    onToggleFlag: () -> Unit,
    onOpenRemind: () -> Unit,
    onClearRemind: () -> Unit,
    reminderKind: ReminderKind? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = subject,
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.5).sp,
                        lineHeight = 28.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { heading() },
            )
            IconToggleButton(
                checked = isFlagged,
                onCheckedChange = { onToggleFlag() },
                modifier =
                    Modifier.sizeIn(
                        minWidth = StationeryMinTouchTarget,
                        minHeight = StationeryMinTouchTarget,
                    ),
            ) {
                Icon(
                    imageVector = if (isFlagged) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription =
                        stringResource(
                            if (isFlagged) R.string.thread_cd_unflag_conversation else R.string.thread_cd_flag_conversation,
                        ),
                    tint =
                        if (isFlagged) {
                            thingsTodayYellowColor()
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        if (remindAt != null) {
            val isFollowUp = reminderKind == ReminderKind.FOLLOW_UP
            val todayLabel = stringResource(R.string.snoozed_today)
            val tomorrowLabel = stringResource(R.string.snoozed_tomorrow)
            val is24HourSystem = LocalIs24HourClock.current
            val formattedRemindAt =
                remember(remindAt, timeFormat, is24HourSystem, todayLabel, tomorrowLabel) {
                    formatSnoozeWakeTime(
                        epochMillis = remindAt,
                        timeFormat = timeFormat,
                        is24HourSystem = is24HourSystem,
                        todayLabel = todayLabel,
                        tomorrowLabel = tomorrowLabel,
                    )
                }
            val reminderChipText =
                if (isFollowUp) {
                    stringResource(R.string.compose_follow_up_chip, formattedRemindAt)
                } else {
                    formattedRemindAt
                }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                StationeryPillButton(
                    onClick = onOpenRemind,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Alarm,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = reminderChipText,
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                StationeryPillButton(
                    onClick = onClearRemind,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isFollowUp) R.string.follow_up_clear else R.string.snoozed_unsnooze,
                            ),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullConversationPromptStrip(
    hiddenSiblingCount: Int,
    onExpandFullConversation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val siblingLabel =
        pluralStringResource(
            R.plurals.thread_hidden_sibling_messages,
            hiddenSiblingCount,
            hiddenSiblingCount,
        )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = onExpandFullConversation,
            shape = CircleShape,
            color = thingsSheetItemContainerColor(),
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.thread_view_full_conversation),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = siblingLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun FoldedMessagesStrip(
    count: Int,
    onUnfold: () -> Unit,
    modifier: Modifier = Modifier,
    matchCount: Int = 0,
) {
    val earlierLabel = pluralStringResource(R.plurals.thread_folded_earlier_messages, count, count)
    val label =
        if (matchCount > 0) {
            val matchesLabel = pluralStringResource(R.plurals.thread_find_match_count, matchCount, matchCount)
            stringResource(R.string.thread_folded_earlier_messages_with_matches, earlierLabel, matchesLabel)
        } else {
            earlierLabel
        }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = onUnfold,
            shape = CircleShape,
            color = thingsSheetItemContainerColor(),
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun MessageCard(
    email: EmailSummary,
    threadSubject: String,
    body: RenderedBody?,
    bodyMeta: PreparedBodyMeta?,
    isExpanded: Boolean,
    canCollapse: Boolean,
    isBodyLoading: Boolean,
    bodyError: Int? = null,
    allowRemoteImages: Boolean,
    isUnsubscribing: Boolean,
    isUnsubscribed: Boolean,
    isInJunkMailbox: Boolean = false,
    isSenderBlocked: Boolean = false,
    canBlockSender: Boolean = false,
    inviteAnswer: String?,
    sendingInviteAnswer: String? = null,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    hapticsEnabled: Boolean,
    isParentScrollingProvider: () -> Boolean,
    onToggleExpand: () -> Unit,
    onOpenCategory: () -> Unit,
    onOpenDeliveryCadence: () -> Unit,
    onAllowRemoteImages: () -> Unit,
    onAlwaysAllowRemoteImagesFromSender: (() -> Unit)? = null,
    onUnsubscribe: () -> Unit,
    onReportSpam: () -> Unit = {},
    onMarkNotSpam: () -> Unit = {},
    onBlockSender: () -> Unit = {},
    onUnblockSender: () -> Unit = {},
    onCreateRule: (() -> Unit)? = null,
    onAnswerInvite: (String) -> Unit,
    onAddToCalendar: (ParsedCalendarEvent) -> Unit = {},
    onOpenAttachment: (Attachment) -> Unit,
    bulkAttachmentExportProgress: BulkAttachmentExportProgress? = null,
    onSaveAllAttachments: () -> Unit = {},
    onCancelSaveAllAttachments: () -> Unit = {},
    onReply: () -> Unit,
    onReplyAll: () -> Unit,
    onForward: () -> Unit,
    onForwardAsAttachment: () -> Unit = {},
    onMarkUnreadFromHere: () -> Unit = {},
    primaryReplyAction: DefaultReplyAction = DefaultReplyAction.REPLY,
    isPreparingPrint: Boolean = false,
    isExportingSource: Boolean = false,
    onPrint: () -> Unit,
    onExportSource: () -> Unit,
    onEditDraft: (() -> Unit)? = null,
    onRetryBody: () -> Unit = {},
    findQuery: String = "",
    findMatchCount: Int = 0,
    activeFindMatchIndex: Int = -1,
    onFindMatchCountChanged: (Int) -> Unit = {},
    onActiveFindMatchOffsetChanged: ((Int) -> Unit)? = null,
    onFindInMessage: (() -> Unit)? = null,
    readingTextScalePercent: Int = SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT,
) {
    val unknownSender = stringResource(R.string.inbox_unknown_sender)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val senderName =
        remember(email.from, unknownSender) {
            primarySenderLabel(email.from, unknownLabel = unknownSender)
        }
    val senderEmail = remember(email.from) { primarySenderEmail(email.from) }
    val is24HourSystem = LocalIs24HourClock.current
    val shortTimestamp =
        remember(email.receivedAt, timeFormat, is24HourSystem, yesterdayLabel) {
            formatThreadTimestamp(
                email.receivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val fullTimestamp =
        remember(email.receivedAt, timeFormat, is24HourSystem) {
            formatFullDateTime(
                email.receivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
            )
        }
    var showRecipients by remember { mutableStateOf(false) }
    var showPlainTextFallback by remember(email.id) { mutableStateOf(false) }
    var renderMode by remember(email.id) { mutableStateOf(HtmlRenderMode.CLEAN) }
    var forceLightTheme by remember(email.id) { mutableStateOf(false) }
    var messageMenuExpanded by remember { mutableStateOf(false) }
    val recipientsChevronRotation =
        animateFloatAsState(
            targetValue = if (showRecipients) 180f else 0f,
            animationSpec = PureMailMotion.noBounceSpatialSpec(),
            label = "recipientsChevronRotation",
        )

    val html = body?.html
    val canRenderNatively =
        bodyMeta?.canRenderNatively ?: remember(email.id, html) {
            html.isNullOrBlank() || HtmlComplexityClassifier.canRenderNatively(html)
        }
    val isWebViewEmail = !html.isNullOrBlank() && !canRenderNatively
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val hasPlainTextOption = isWebViewEmail && !body.text.isNullOrBlank()
    val hasRenderModeOption = isWebViewEmail
    val hasLightThemeOption = isDarkTheme && !html.isNullOrBlank() && !showPlainTextFallback
    val hasTranslateOption = !body?.text.isNullOrBlank() || !html.isNullOrBlank()
    val hasFindOption = onFindInMessage != null && (!body?.text.isNullOrBlank() || !html.isNullOrBlank())
    val hasViewMenuOptions =
        hasFindOption || hasPlainTextOption || hasRenderModeOption || hasLightThemeOption || hasTranslateOption
    val hasMessageActions = !email.isDraft
    val hasMenuOptions = hasMessageActions || hasViewMenuOptions
    val highlightColors = rememberFindHighlightColors()
    var cardCoords by remember(email.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var bodyCoords by remember(email.id) { mutableStateOf<LayoutCoordinates?>(null) }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords -> cardCoords = coords },
    ) {
        if (!isExpanded) {
            Surface(
                onClick = onToggleExpand,
                shape = StationeryTileShape,
                color = thingsSheetItemContainerColor(),
                border = thingsPaperBorder(),
                shadowElevation = thingsPaperShadowElevation(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.md),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    AccountAvatar(
                        name = senderName,
                        email = senderEmail,
                        size = 36.dp,
                        showContactPicture = showContactPicture,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                if (!email.isSeen) {
                                    val unreadDescription = stringResource(R.string.thread_cd_unread_message)
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(8.dp)
                                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                                                .semantics { contentDescription = unreadDescription },
                                    )
                                }
                                Text(
                                    text = senderName,
                                    style =
                                        if (!email.isSeen) {
                                            MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        } else {
                                            MaterialTheme.typography.titleSmall
                                        },
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (email.isDraft) {
                                    Text(
                                        text = stringResource(R.string.thread_draft_badge),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                if (email.hasAttachment) {
                                    Icon(
                                        imageVector = Icons.Outlined.AttachFile,
                                        contentDescription = stringResource(R.string.thread_cd_has_attachment),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                Text(
                                    text = shortTimestamp,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Text(
                                text = cleanPreviewSnippet(email.preview),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (findQuery.isNotBlank() && findMatchCount > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = highlightColors.inactiveBackground,
                                ) {
                                    Text(
                                        text =
                                            pluralStringResource(
                                                R.plurals.thread_find_match_count,
                                                findMatchCount,
                                                findMatchCount,
                                            ),
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (email.isDraft && onEditDraft != null) {
                        StationeryIconButton(
                            onClick = onEditDraft,
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.thread_cd_edit_draft),
                            iconSize = 18.dp,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = isExpanded,
            enter = PureMailMotion.expandEnter(),
            exit = PureMailMotion.shrinkExit(),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
            ) {
                // Header row
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (canCollapse) {
                                    onToggleExpand()
                                } else {
                                    showRecipients = !showRecipients
                                }
                            }.padding(
                                start = 16.dp,
                                end = if (hasMenuOptions) 4.dp else 16.dp,
                                top = 12.dp,
                                bottom = 12.dp,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    AccountAvatar(
                        name = senderName,
                        email = senderEmail,
                        size = 40.dp,
                        showContactPicture = showContactPicture,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                Text(
                                    text = senderName,
                                    style =
                                        MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (email.isDraft) {
                                    Text(
                                        text = stringResource(R.string.thread_draft_badge),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                text = shortTimestamp,
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .heightIn(min = StationeryMinTouchTarget)
                                    .widthIn(min = StationeryMinTouchTarget)
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .clickable(role = Role.Button) { showRecipients = !showRecipients }
                                    .padding(top = 2.dp),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val meLabel = stringResource(R.string.thread_recipient_me)
                                Text(
                                    text =
                                        stringResource(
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
                                    imageVector = Icons.Outlined.ExpandMore,
                                    contentDescription = stringResource(R.string.thread_cd_toggle_recipients),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .size(16.dp)
                                            .graphicsLayer { rotationZ = recipientsChevronRotation.value },
                                )
                            }
                        }
                    }
                    if (email.isDraft && onEditDraft != null) {
                        StationeryIconButton(
                            onClick = onEditDraft,
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.thread_cd_edit_draft),
                            iconSize = 18.dp,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (hasMenuOptions) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (hasMessageActions) {
                                val isReplyAllPrimary = primaryReplyAction == DefaultReplyAction.REPLY_ALL
                                StationeryIconButton(
                                    onClick = if (isReplyAllPrimary) onReplyAll else onReply,
                                    imageVector =
                                        if (isReplyAllPrimary) {
                                            Icons.AutoMirrored.Outlined.ReplyAll
                                        } else {
                                            Icons.AutoMirrored.Outlined.Reply
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (isReplyAllPrimary) {
                                                R.string.thread_reply_all
                                            } else {
                                                R.string.thread_reply
                                            },
                                        ),
                                    iconSize = 20.dp,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box {
                                StationeryIconButton(
                                    onClick = { messageMenuExpanded = true },
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription =
                                        stringResource(
                                            if (hasMessageActions) {
                                                R.string.thread_cd_more_options
                                            } else {
                                                R.string.thread_cd_view_options
                                            },
                                        ),
                                    iconSize = 20.dp,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                DropdownMenu(
                                    expanded = messageMenuExpanded,
                                    onDismissRequest = { messageMenuExpanded = false },
                                ) {
                                    if (hasMessageActions) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_reply)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.Reply,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onReply()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_reply_all)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.ReplyAll,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onReplyAll()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_forward)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.Forward,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onForward()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_forward_as_attachment)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.AttachFile,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onForwardAsAttachment()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_menu_mark_unread_from_here)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.MarkEmailUnread,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onMarkUnreadFromHere()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_menu_print)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Print,
                                                    contentDescription = null,
                                                )
                                            },
                                            enabled = !isPreparingPrint,
                                            onClick = {
                                                messageMenuExpanded = false
                                                onPrint()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (isInJunkMailbox) {
                                                            R.string.spam_action_not_spam
                                                        } else {
                                                            R.string.spam_action_report
                                                        },
                                                    ),
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector =
                                                        if (isInJunkMailbox) {
                                                            Icons.Outlined.Inbox
                                                        } else {
                                                            Icons.Outlined.ReportGmailerrorred
                                                        },
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                if (isInJunkMailbox) onMarkNotSpam() else onReportSpam()
                                            },
                                        )
                                        if (canBlockSender) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (isSenderBlocked) {
                                                                R.string.spam_action_unblock_sender
                                                            } else {
                                                                R.string.spam_action_block_sender
                                                            },
                                                        ),
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Block,
                                                        contentDescription = null,
                                                    )
                                                },
                                                onClick = {
                                                    messageMenuExpanded = false
                                                    if (isSenderBlocked) onUnblockSender() else onBlockSender()
                                                },
                                            )
                                        }
                                        if (onCreateRule != null) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.thread_menu_create_rule)) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Outlined.FilterList,
                                                        contentDescription = null,
                                                    )
                                                },
                                                onClick = {
                                                    messageMenuExpanded = false
                                                    onCreateRule()
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_menu_export_source)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Download,
                                                    contentDescription = null,
                                                )
                                            },
                                            enabled = !isExportingSource,
                                            onClick = {
                                                messageMenuExpanded = false
                                                onExportSource()
                                            },
                                        )
                                        if (hasViewMenuOptions) {
                                            HorizontalDivider()
                                        }
                                    }
                                    if (hasFindOption) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_menu_find_in_message)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Search,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                messageMenuExpanded = false
                                                onFindInMessage()
                                            },
                                        )
                                    }
                                    MessageReaderMenuItems(
                                        hasRenderModeOption = hasRenderModeOption,
                                        hasPlainTextOption = hasPlainTextOption,
                                        hasTranslateOption = hasTranslateOption,
                                        renderMode = renderMode,
                                        showPlainTextFallback = showPlainTextFallback,
                                        subject = threadSubject,
                                        bodyText = body?.text,
                                        bodyHtml = html,
                                        onDismissMenu = { messageMenuExpanded = false },
                                        onRenderModeChange = { renderMode = it },
                                        onShowPlainTextFallbackChange = { showPlainTextFallback = it },
                                        hasLightThemeOption = hasLightThemeOption,
                                        forceLightTheme = forceLightTheme,
                                        onForceLightThemeChange = { forceLightTheme = it },
                                    )
                                }
                            }
                        }
                    }
                }

                // Expandable recipient details (borderless inner tonal well inside paper card)
                val effectiveSenderAuth = email.senderAuth ?: body?.senderAuth
                val replyToMismatch =
                    analyzeReplyToMismatch(
                        from = email.from,
                        replyTo = email.replyTo,
                        listId = email.listId,
                        streamKey = email.streamKey,
                        to = email.to,
                        cc = email.cc,
                        senderAuth = effectiveSenderAuth,
                    )
                val isSenderAuthFailed = hasSenderAuthFailure(effectiveSenderAuth)
                AnimatedVisibility(
                    visible = showRecipients,
                    enter = PureMailMotion.expandEnter(),
                    exit = PureMailMotion.shrinkExit(),
                ) {
                    Surface(
                        shape = StationeryIconBadgeShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .padding(bottom = OpenMailboxSpacing.sm),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HeaderDetailRow(
                                label = stringResource(R.string.thread_header_from),
                                value = formatAddressList(email.from),
                            )
                            if (email.replyTo.isNotEmpty()) {
                                ReplyToHeaderRow(
                                    replyTo = email.replyTo,
                                    mismatchLevel = replyToMismatch.level,
                                )
                            }
                            if (email.to.isNotEmpty()) {
                                HeaderDetailRow(
                                    label = stringResource(R.string.thread_header_to),
                                    value = formatAddressList(email.to),
                                )
                            }
                            if (email.cc.isNotEmpty()) {
                                HeaderDetailRow(
                                    label = stringResource(R.string.thread_header_cc),
                                    value = formatAddressList(email.cc),
                                )
                            }
                            if (body != null && body.bcc.isNotEmpty()) {
                                HeaderDetailRow(
                                    label = stringResource(R.string.thread_header_bcc),
                                    value = formatAddressList(body.bcc),
                                )
                            }
                            HeaderDetailRow(
                                label = stringResource(R.string.thread_header_date),
                                value = fullTimestamp,
                                tabular = true,
                            )
                            if (effectiveSenderAuth != null) {
                                SenderAuthHeaderRows(senderAuth = effectiveSenderAuth)
                            }
                            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.extraSmall)
                                        .clickable(onClick = onOpenCategory)
                                        .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Label,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.thread_categorize_sender),
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = onOpenDeliveryCadence)
                                        .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.thread_menu_delivery_cadence),
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                // Inline sender authentication / cross-domain Reply-To warning strip
                if (isSenderAuthFailed || replyToMismatch.isCrossDomain) {
                    SenderSecurityWarningStrip(
                        from = email.from,
                        replyToMismatch = replyToMismatch,
                        authFailed = isSenderAuthFailed,
                        detailsExpanded = showRecipients,
                        onToggleDetails = { showRecipients = !showRecipients },
                        onReportSpam = if (isSenderAuthFailed && !isInJunkMailbox) onReportSpam else null,
                        modifier =
                            Modifier
                                .padding(horizontal = 14.dp)
                                .padding(bottom = OpenMailboxSpacing.xs),
                    )
                }

                // Lightweight inner utility strip (borderless tonal well inside paper card)
                val showUnsubscribeStrip = body?.unsubscribe != null
                val showRemoteImagesStrip = body != null && body.hasRemoteContent && !allowRemoteImages
                if (showRemoteImagesStrip) {
                    val hasMoreActions =
                        onAlwaysAllowRemoteImagesFromSender != null || (showUnsubscribeStrip && !isUnsubscribed)
                    var remoteImagesMenuExpanded by remember(email.id) { mutableStateOf(false) }
                    Surface(
                        shape = StationeryIconBadgeShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .padding(bottom = OpenMailboxSpacing.xs)
                                .heightIn(min = 40.dp),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = if (hasMoreActions) 0.dp else 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.HideImage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.thread_remote_images_blocked),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                modifier =
                                    Modifier
                                        .sizeIn(
                                            minWidth = StationeryMinTouchTarget,
                                            minHeight = StationeryMinTouchTarget,
                                        ).clip(CircleShape)
                                        .clickable(role = Role.Button, onClick = onAllowRemoteImages)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.thread_load_remote_images),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                )
                            }
                            if (hasMoreActions) {
                                Box {
                                    StationeryIconButton(
                                        onClick = { remoteImagesMenuExpanded = true },
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = stringResource(R.string.thread_cd_more_options),
                                        iconSize = 18.dp,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    DropdownMenu(
                                        expanded = remoteImagesMenuExpanded,
                                        onDismissRequest = { remoteImagesMenuExpanded = false },
                                    ) {
                                        if (onAlwaysAllowRemoteImagesFromSender != null) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(stringResource(R.string.thread_always_show_remote_images_from_sender))
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Image,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                },
                                                onClick = {
                                                    remoteImagesMenuExpanded = false
                                                    onAlwaysAllowRemoteImagesFromSender()
                                                },
                                            )
                                        }
                                        if (showUnsubscribeStrip && !isUnsubscribed) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (isUnsubscribing) R.string.thread_working else R.string.thread_unsubscribe,
                                                        ),
                                                    )
                                                },
                                                enabled = !isUnsubscribing,
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Unsubscribe,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                },
                                                onClick = {
                                                    remoteImagesMenuExpanded = false
                                                    onUnsubscribe()
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (showUnsubscribeStrip) {
                    Surface(
                        shape = StationeryIconBadgeShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .padding(bottom = OpenMailboxSpacing.xs)
                                .heightIn(min = 40.dp),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Unsubscribe,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text =
                                    stringResource(
                                        if (isUnsubscribed) {
                                            R.string.thread_unsubscribe_requested
                                        } else {
                                            R.string.thread_mailing_list
                                        },
                                    ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!isUnsubscribed) {
                                Box(
                                    modifier =
                                        Modifier
                                            .sizeIn(
                                                minWidth = StationeryMinTouchTarget,
                                                minHeight = StationeryMinTouchTarget,
                                            ).clip(CircleShape)
                                            .clickable(
                                                enabled = !isUnsubscribing,
                                                role = Role.Button,
                                                onClick = onUnsubscribe,
                                            ).padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text =
                                            stringResource(
                                                if (isUnsubscribing) R.string.thread_working else R.string.thread_unsubscribe,
                                            ),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color =
                                            if (isUnsubscribing) {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                val verificationCode =
                    if (bodyMeta != null) {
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
                        hapticsEnabled = hapticsEnabled,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

                // Message body (full-bleed editorial width, preview-first progressive rendering)
                val previewText =
                    remember(email.preview) {
                        cleanPreviewSnippet(email.preview).takeIf { it.isNotBlank() }
                    }
                val bodyStage =
                    when {
                        body != null -> "body"
                        isBodyLoading -> "loading"
                        bodyError != null -> "error"
                        else -> "empty"
                    }
                Crossfade(
                    targetState = bodyStage,
                    animationSpec = tween(durationMillis = 180),
                    label = "messageBody",
                ) { stage ->
                    when (stage) {
                        "loading" -> {
                            if (previewText != null) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                ) {
                                    SelectionContainer(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = previewText,
                                            style =
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontSize = scaledReadingFontSizeSp(readingTextScalePercent),
                                                    lineHeight = scaledReadingLineHeightSp(readingTextScalePercent),
                                                ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        LinearProgressIndicator(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(2.dp),
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        )
                                        Text(
                                            text = stringResource(R.string.thread_loading_body),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = OpenMailboxSpacing.md),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                ) {
                                    ExpressiveLoadingIndicator(size = 22.dp)
                                    Text(
                                        text = stringResource(R.string.thread_loading_body),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        "error" -> {
                            val errorText = stringResource(bodyError ?: R.string.thread_error_load_body)
                            if (previewText != null) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                ) {
                                    SelectionContainer(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = previewText,
                                            style =
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontSize = scaledReadingFontSizeSp(readingTextScalePercent),
                                                    lineHeight = scaledReadingLineHeightSp(readingTextScalePercent),
                                                ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = MaterialTheme.shapes.medium,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                        ) {
                                            Text(
                                                text = errorText.ifBlank { stringResource(R.string.thread_error_load_body) },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f),
                                            )
                                            StationeryPillButton(
                                                onClick = onRetryBody,
                                                containerColor = Color.Transparent,
                                                contentColor = MaterialTheme.colorScheme.primary,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.thread_retry),
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = OpenMailboxSpacing.sm),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                    ) {
                                        Text(
                                            text = errorText.ifBlank { stringResource(R.string.thread_error_load_body) },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.weight(1f),
                                        )
                                        StationeryPillButton(
                                            onClick = onRetryBody,
                                            containerColor = Color.Transparent,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.thread_retry),
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        "body" -> {
                            val loadedBody = body ?: return@Crossfade
                            val onActiveMatchOffsetInBody: (Int) -> Unit = { offsetInBodyPx ->
                                val card = cardCoords
                                val bodyLayout = bodyCoords
                                val bodyTopInCardPx =
                                    if (card != null && bodyLayout != null && card.isAttached && bodyLayout.isAttached) {
                                        card
                                            .localPositionOf(bodyLayout, Offset.Zero)
                                            .y
                                            .roundToInt()
                                            .coerceAtLeast(0)
                                    } else {
                                        0
                                    }
                                onActiveFindMatchOffsetChanged?.invoke(bodyTopInCardPx + offsetInBodyPx)
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .onGloballyPositioned { coords -> bodyCoords = coords },
                                ) {
                                    if (!html.isNullOrBlank()) {
                                        if (canRenderNatively) {
                                            NativeHtmlBody(
                                                html = html,
                                                forceLightTheme = forceLightTheme,
                                                readingTextScalePercent = readingTextScalePercent,
                                                findQuery = findQuery,
                                                activeMatchIndex = activeFindMatchIndex,
                                                onFindMatchCountChanged = onFindMatchCountChanged,
                                                onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                            )
                                        } else if (showPlainTextFallback && loadedBody.text.isNotBlank()) {
                                            PlainTextFindBody(
                                                text = loadedBody.text,
                                                findQuery = findQuery,
                                                activeMatchIndex = activeFindMatchIndex,
                                                onFindMatchCountChanged = onFindMatchCountChanged,
                                                readingTextScalePercent = readingTextScalePercent,
                                                onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                            )
                                        } else {
                                            HtmlBodyWebView(
                                                html = html,
                                                plainText = loadedBody.text,
                                                allowRemoteImages = allowRemoteImages,
                                                renderMode = renderMode,
                                                containerColor = MaterialTheme.colorScheme.surface,
                                                forceLightTheme = forceLightTheme,
                                                readingTextScalePercent = readingTextScalePercent,
                                                isParentScrollingProvider = isParentScrollingProvider,
                                                findQuery = findQuery,
                                                activeMatchIndex = activeFindMatchIndex,
                                                onFindMatchCountChanged = onFindMatchCountChanged,
                                                onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                            )
                                        }
                                    } else {
                                        PlainTextFindBody(
                                            text = loadedBody.text,
                                            findQuery = findQuery,
                                            activeMatchIndex = activeFindMatchIndex,
                                            onFindMatchCountChanged = onFindMatchCountChanged,
                                            readingTextScalePercent = readingTextScalePercent,
                                            onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                        )
                                    }
                                }

                                if (!loadedBody.calendar.isNullOrBlank()) {
                                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = OpenMailboxSpacing.sm)) {
                                        CalendarInviteCard(
                                            icsContent = loadedBody.calendar!!,
                                            selectedAnswer = inviteAnswer,
                                            sendingAnswer = sendingInviteAnswer,
                                            timeFormat = timeFormat,
                                            onAnswer = onAnswerInvite,
                                            onAddToCalendar = onAddToCalendar,
                                        )
                                    }
                                }

                                if (loadedBody.attachments.isNotEmpty()) {
                                    if (loadedBody.attachments.size >= 2) {
                                        MessageAttachmentsHeader(
                                            attachments = loadedBody.attachments,
                                            exportProgress = bulkAttachmentExportProgress,
                                            onSaveAll = onSaveAllAttachments,
                                            onCancelSaveAll = onCancelSaveAllAttachments,
                                            horizontalPadding = 16.dp,
                                        )
                                    }
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(
                                                    top =
                                                        if (loadedBody.attachments.size >= 2) {
                                                            OpenMailboxSpacing.xs
                                                        } else {
                                                            OpenMailboxSpacing.sm
                                                        },
                                                ),
                                    ) {
                                        items(
                                            items = loadedBody.attachments,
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
                        }

                        else -> {
                            Text(
                                text = cleanPreviewSnippet(email.preview),
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = scaledReadingFontSizeSp(readingTextScalePercent),
                                        lineHeight = scaledReadingLineHeightSp(readingTextScalePercent),
                                    ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerificationCodeBannerCard(
    extracted: ExtractedVerificationCode,
    hapticsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    var copied by remember(extracted.code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000L)
            copied = false
        }
    }

    val hint = extracted.expiryHint?.takeIf { it.isNotBlank() }
    val labelText =
        if (hint != null) {
            stringResource(R.string.thread_verification_code_with_expiry, hint)
        } else {
            stringResource(R.string.thread_verification_code)
        }

    val containerColor by animateColorAsState(
        targetValue =
            if (copied) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "otp_banner_container",
    )
    val iconBadgeColor by animateColorAsState(
        targetValue =
            if (copied) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "otp_banner_icon_badge",
    )
    val iconTint by animateColorAsState(
        targetValue =
            if (copied) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.primary
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "otp_banner_icon_tint",
    )

    Surface(
        onClick = {
            ClipboardUtils.copySensitiveText(
                context = context,
                label = resources.getString(R.string.thread_verification_code),
                text = extracted.code,
            )
            haptics.confirm()
            copied = true
        },
        shape = StationeryInputShape,
        color = containerColor,
        modifier = modifier,
    ) {
        Row(
            modifier =
                Modifier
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
                        contentDescription =
                            stringResource(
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
                    style =
                        MaterialTheme.typography.headlineSmall.copy(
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
    onForwardAsAttachment: () -> Unit = {},
    primaryReplyAction: DefaultReplyAction = DefaultReplyAction.REPLY,
) {
    var splitMenuExpanded by remember { mutableStateOf(false) }
    val isReplyAllPrimary = primaryReplyAction == DefaultReplyAction.REPLY_ALL

    val toolbarBorder = thingsPaperBorder()
    HorizontalFloatingToolbar(
        expanded = true,
        colors =
            FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                toolbarContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        modifier =
            if (toolbarBorder != null) {
                modifier.border(border = toolbarBorder, shape = CircleShape)
            } else {
                modifier
            },
    ) {
        Box {
            SplitButtonLayout(
                leadingButton = {
                    SplitButtonDefaults.LeadingButton(
                        onClick = if (isReplyAllPrimary) onReplyAll else onReply,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                    ) {
                        Icon(
                            imageVector =
                                if (isReplyAllPrimary) {
                                    Icons.AutoMirrored.Outlined.ReplyAll
                                } else {
                                    Icons.AutoMirrored.Outlined.Reply
                                },
                            contentDescription = null,
                            modifier = Modifier.size(SplitButtonDefaults.LeadingIconSize),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (isReplyAllPrimary) {
                                    R.string.thread_reply_all
                                } else {
                                    R.string.thread_reply
                                },
                            ),
                        )
                    }
                },
                trailingButton = {
                    SplitButtonDefaults.TrailingButton(
                        checked = splitMenuExpanded,
                        onCheckedChange = { splitMenuExpanded = it },
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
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
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.thread_forward_as_attachment)) },
                    leadingIcon = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
                    onClick = {
                        splitMenuExpanded = false
                        onForwardAsAttachment()
                    },
                )
            }
        }

        IconButton(onClick = onForward) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Forward,
                contentDescription = stringResource(R.string.thread_forward),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onRemind) {
            Icon(
                imageVector = Icons.Outlined.Alarm,
                contentDescription = stringResource(R.string.thread_menu_remind_me),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onMove) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                contentDescription = stringResource(R.string.thread_menu_move_to_folder),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CategoryPickerSheet(
    onSelect: (Category) -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.thread_categorize_sender),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
            Category.entries.forEach { category ->
                Surface(
                    onClick = { dismiss { onSelect(category) } },
                    shape = StationeryInputShape,
                    color = thingsSheetItemContainerColor(),
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Label,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        colors =
                            ListItemDefaults.colors(
                                containerColor = Color.Transparent,
                            ),
                    ) {
                        Text(
                            text = category.displayLabel(),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeliveryCadenceSheet(
    accountId: String?,
    threadCategory: Category,
    streamRules: List<StreamRule>,
    scopeValueProvider: (StreamScopeKind) -> String?,
    onSave: (StreamScopeKind, DeliveryMode) -> Unit,
    onReset: (StreamScopeKind) -> Unit,
    onDismiss: () -> Unit,
) {
    val scopeSegments =
        remember {
            listOf(
                StreamScopeKind.STREAM to R.string.cadence_scope_stream,
                StreamScopeKind.SENDER to R.string.cadence_scope_sender,
                StreamScopeKind.CATEGORY to R.string.cadence_scope_category,
            )
        }

    var selectedScope by remember { mutableStateOf(StreamScopeKind.STREAM) }
    val currentScopeValue =
        remember(selectedScope, threadCategory, accountId) {
            scopeValueProvider(selectedScope)
        }

    val matchingRule =
        remember(streamRules, accountId, selectedScope, currentScopeValue) {
            streamRules.resolveEffectiveRule(
                accountId = accountId,
                scopeKind = selectedScope,
                scopeValue = currentScopeValue,
            )
        }

    var selectedMode by remember(selectedScope, matchingRule) {
        mutableStateOf(
            matchingRule?.deliveryMode?.takeUnless { it == DeliveryMode.BLOCK } ?: DeliveryMode.INSTANT,
        )
    }

    val modeOptions =
        remember {
            listOf(
                Triple(DeliveryMode.INSTANT, R.string.cadence_mode_instant_title, R.string.cadence_mode_instant_desc),
                Triple(DeliveryMode.BURST_COALESCED, R.string.cadence_mode_burst_title, R.string.cadence_mode_burst_desc),
                Triple(DeliveryMode.SCHEDULED_DIGEST, R.string.cadence_mode_digest_title, R.string.cadence_mode_digest_desc),
                Triple(DeliveryMode.SILENT_IN_INBOX, R.string.cadence_mode_silent_title, R.string.cadence_mode_silent_desc),
            )
        }

    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.cadence_sheet_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!currentScopeValue.isNullOrBlank()) {
                    Text(
                        text = formatStreamScopeValue(selectedScope, currentScopeValue),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Standard Material 3 3-segment scope selector
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth(),
            ) {
                scopeSegments.forEachIndexed { index, (kind, labelRes) ->
                    val isSelected = selectedScope == kind
                    SegmentedButton(
                        selected = isSelected,
                        onClick = { selectedScope = kind },
                        shape =
                            SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = scopeSegments.size,
                            ),
                        colors =
                            SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                inactiveContainerColor = thingsSheetItemContainerColor(),
                                inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                activeBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                                inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            ),
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 4 elevated paper option cards
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                modeOptions.forEach { (mode, titleRes, descRes) ->
                    val isSelected = selectedMode == mode
                    Surface(
                        shape = StationeryInputShape,
                        color = thingsSheetItemContainerColor(),
                        border =
                            if (isSelected) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                thingsPaperBorder()
                            },
                        shadowElevation = thingsPaperShadowElevation(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SemanticRadioRow(
                            selected = isSelected,
                            onClick = { selectedMode = mode },
                            leadingRadio = false,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(titleRes),
                                        style =
                                            MaterialTheme.typography.titleSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (mode == DeliveryMode.INSTANT) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.cadence_mode_default_badge),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = stringResource(descRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // Actions
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StationeryPrimaryButton(
                    onClick = { dismiss { onSave(selectedScope, selectedMode) } },
                    enabled = !currentScopeValue.isNullOrBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.cadence_action_save),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                TextButton(
                    onClick = { dismiss { onReset(selectedScope) } },
                    enabled = matchingRule != null,
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.cadence_action_reset),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MutedThreadBanner(
    onUnmute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = StationeryMinTouchTarget),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.NotificationsOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.thread_muted_banner_text),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            StationeryPillButton(
                onClick = onUnmute,
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.primary,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.thread_action_unmute),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun SpamWarningBanner(
    onNotSpam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.22f)),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = StationeryMinTouchTarget),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.ReportGmailerrorred,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.spam_banner_message),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(4.dp))
            StationeryPillButton(
                onClick = onNotSpam,
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.error,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = stringResource(R.string.spam_action_not_spam),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BlockSenderSheet(
    senderEmail: String,
    isAlreadyInJunk: Boolean,
    onConfirm: (alsoReportSpam: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var alsoReportSpam by remember(senderEmail, isAlreadyInJunk) {
        mutableStateOf(!isAlreadyInJunk)
    }

    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Block,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.block_sender_sheet_title, senderEmail),
                    style =
                        MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 28.sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = stringResource(R.string.block_sender_sheet_body),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!isAlreadyInJunk) {
                SemanticToggleRow(
                    checked = alsoReportSpam,
                    onCheckedChange = { alsoReportSpam = it },
                    role = Role.Switch,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(StationeryInputShape),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    switchThumbContent =
                        if (alsoReportSpam) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                ) {
                    Text(
                        text = stringResource(R.string.block_sender_sheet_report_spam_toggle),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FilledTonalButton(
                    onClick = { dismiss {} },
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.block_sender_sheet_cancel),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                Button(
                    onClick = { dismiss { onConfirm(alsoReportSpam && !isAlreadyInJunk) } },
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.block_sender_sheet_confirm),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
internal fun HeaderDetailRow(
    label: String,
    value: String,
    tabular: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        Text(
            text = label,
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(68.dp),
        )
        Text(
            text = value,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontFeatureSettings = if (tabular) "tnum" else null,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun resolvePrimaryReplyAction(
    defaultReplyAction: DefaultReplyAction,
    email: EmailSummary,
    isOwnAccountEmail: (String) -> Boolean,
): DefaultReplyAction {
    if (defaultReplyAction != DefaultReplyAction.REPLY_ALL) {
        return DefaultReplyAction.REPLY
    }
    val primaryToEmails =
        email.replyTo
            .ifEmpty { email.from }
            .mapNotNull {
                it.email
                    .trim()
                    .lowercase()
                    .takeIf(String::isNotEmpty)
            }.toSet()
    val hasExtraRecipients =
        (email.to + email.cc).any { addr ->
            val normalized = addr.email.trim().lowercase()
            normalized.isNotEmpty() &&
                normalized !in primaryToEmails &&
                !isOwnAccountEmail(normalized)
        }
    return if (hasExtraRecipients) DefaultReplyAction.REPLY_ALL else DefaultReplyAction.REPLY
}

internal fun recipientsSummary(
    to: List<Address>,
    meLabel: String = "me",
): String {
    if (to.isEmpty()) return meLabel
    val names = to.map { it.name?.takeIf { n -> n.isNotBlank() } ?: it.email }
    return if (names.size <= 2) names.joinToString(", ") else "${names.first()} +${names.size - 1}"
}

internal fun formatAddressList(addresses: List<Address>): String =
    addresses.joinToString(", ") { addr ->
        val name = addr.name?.trim()
        if (!name.isNullOrEmpty() && !name.equals(addr.email.trim(), ignoreCase = true)) {
            "$name <${addr.email}>"
        } else {
            addr.email
        }
    }
