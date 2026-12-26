package top.xihale.puremail.feature.inbox

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadAttachmentPreview
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.LocalFallbackDraft
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.filters.DateRangePreset
import top.xihale.puremail.feature.filters.FiltersSheet
import top.xihale.puremail.feature.filters.inferDatePreset
import top.xihale.puremail.feature.mailboxes.CreateFolderDialog
import top.xihale.puremail.feature.mailboxes.MailboxesDrawerContent
import top.xihale.puremail.feature.mailboxes.mailboxDisplayName
import top.xihale.puremail.feature.mailboxes.mailboxIconFor
import top.xihale.puremail.feature.mailboxes.mailboxRoleDisplayName
import top.xihale.puremail.feature.remind.RemindSheet
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.feature.thread.ThreadScreen
import top.xihale.puremail.feature.thread.resolveTwoPaneAutoAdvance
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.CategoryButtonGroup
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ErrorState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.InlineErrorBanner
import top.xihale.puremail.ui.components.PureMailLogo
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.isTwoPaneLayout
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.CloudOff
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.DriveFileMove
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.FilterList
import top.xihale.puremail.ui.icons.Folder
import top.xihale.puremail.ui.icons.Inbox
import top.xihale.puremail.ui.icons.MarkEmailRead
import top.xihale.puremail.ui.icons.MarkEmailUnread
import top.xihale.puremail.ui.icons.ReportGmailerrorred
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.SelectAll
import top.xihale.puremail.ui.icons.StarOutline
import top.xihale.puremail.ui.motion.PureMailMotion
import kotlin.coroutines.cancellation.CancellationException

internal sealed interface DetailPaneTarget {
    data class Thread(
        val threadId: String,
        val mailboxId: String,
    ) : DetailPaneTarget

    data class Burst(
        val accountId: String,
        val mailboxId: String,
        val streamKey: String,
        val bundleId: String,
        val streamLabel: String = "",
        val windowStart: Double = 0.0,
        val windowEnd: Double = 0.0,
        val category: Category? = null,
    ) : DetailPaneTarget
}

internal val DetailPaneTargetSaver: Saver<DetailPaneTarget?, List<String>> =
    Saver(
        save = { target ->
            when (target) {
                null -> {
                    emptyList()
                }

                is DetailPaneTarget.Thread -> {
                    listOf(
                        "thread",
                        target.threadId,
                        target.mailboxId,
                    )
                }

                is DetailPaneTarget.Burst -> {
                    listOf(
                        "burst",
                        target.accountId,
                        target.mailboxId,
                        target.streamKey,
                        target.bundleId,
                        target.streamLabel,
                        target.windowStart.toString(),
                        target.windowEnd.toString(),
                        target.category?.name.orEmpty(),
                    )
                }
            }
        },
        restore = { saved ->
            when (saved.firstOrNull()) {
                "thread" -> {
                    if (saved.size >= 3) {
                        DetailPaneTarget.Thread(
                            threadId = saved[1],
                            mailboxId = saved[2],
                        )
                    } else {
                        null
                    }
                }

                "burst" -> {
                    if (saved.size >= 5) {
                        DetailPaneTarget.Burst(
                            accountId = saved[1],
                            mailboxId = saved[2],
                            streamKey = saved[3],
                            bundleId = saved[4],
                            streamLabel = saved.getOrElse(5) { "" },
                            windowStart = saved.getOrNull(6)?.toDoubleOrNull() ?: 0.0,
                            windowEnd = saved.getOrNull(7)?.toDoubleOrNull() ?: 0.0,
                            category = Category.entries.firstOrNull { it.name == saved.getOrNull(8) },
                        )
                    } else {
                        null
                    }
                }

                else -> {
                    null
                }
            }
        },
    )

/**
 * Primary Mailbox / Unified Inbox screen with ModalNavigationDrawer,
 * docked M3 pill search bar, expressive connected CategoryButtonGroup,
 * PullToRefreshBox with expressive LoadingIndicator, SwipeToDismissBox rows,
 * long-press multi-select HorizontalFloatingToolbar, Undo Snackbar, and Compose Extended FAB.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailboxScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    modifier: Modifier = Modifier,
    initialScope: ThreadScope = ThreadScope.Unified,
    onOpenThread: (threadId: String, mailboxId: String, queue: ThreadNavQueue) -> Unit,
    onOpenBurstDigest: (InboxListItem.BurstBundle, Category?) -> Unit = { _, _ -> },
    onOpenSearch: (mailboxId: String?) -> Unit,
    onOpenCompose: (accountId: String?) -> Unit,
    onEditDraft: ((draftEmailId: String, accountId: String, threadId: String, mailboxId: String) -> Unit)? = null,
    onEditLocalDraft: ((LocalFallbackDraft) -> Unit)? = null,
    onAddAccount: () -> Unit,
    onReconnectAccount: (accountId: String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHelpDiagnostics: () -> Unit = {},
    onOpenOutbox: () -> Unit = {},
    onReply: ((threadId: String, mailboxId: String, emailId: String, replyAll: Boolean) -> Unit)? = null,
    onForward: ((threadId: String, mailboxId: String, emailId: String) -> Unit)? = null,
    onOpenAttachment: ((emailId: String, attachment: Attachment) -> Unit)? = null,
    viewModel: MailboxViewModel =
        viewModel(
            factory =
                MailboxViewModel.factory(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    initialScope = initialScope,
                    cacheManager =
                        (androidx.compose.ui.platform.LocalContext.current.applicationContext as? top.xihale.puremail.PureMailApp)
                            ?.container
                            ?.cacheManager,
                ),
        ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val accountAvatars by viewModel.accountAvatars.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val showCategories by viewModel.showCategories.collectAsStateWithLifecycle()
    val snoozedCount by viewModel.snoozedCount.collectAsStateWithLifecycle()
    val outboxMessages by mailRepository.outboxMessages.collectAsStateWithLifecycle()
    val failedSendCount by mailRepository.failedSendCount.collectAsStateWithLifecycle()
    val localFallbackDrafts by viewModel.localFallbackDrafts.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val onCopyVerificationCode: (String) -> Unit =
        remember(context, resources) {
            { code ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText(resources.getString(R.string.inbox_verification_code), code)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras =
                        PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                }
                clipboard?.setPrimaryClip(clip)
            }
        }
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val pullToRefreshState = rememberPullToRefreshState()
    val selectionBackProgress = remember { Animatable(0f) }
    val selectionCancelSpec = PureMailMotion.noBounceSpatialSpec<Float>()
    val isTwoPane = isTwoPaneLayout() && onReply != null && onForward != null && onOpenAttachment != null
    var selectedDetailTarget by rememberSaveable(stateSaver = DetailPaneTargetSaver) {
        mutableStateOf<DetailPaneTarget?>(null)
    }
    var lastSelectedThreadIndex by remember { mutableIntStateOf(-1) }
    var lastAutoAdvancedFromTarget by remember { mutableStateOf<DetailPaneTarget.Thread?>(null) }
    var attachmentSheetThread by remember { mutableStateOf<ThreadSummary?>(null) }
    val latestThreads by rememberUpdatedState(uiState.threads)

    LaunchedEffect(selectedDetailTarget, uiState.threads) {
        val threadTarget = selectedDetailTarget as? DetailPaneTarget.Thread ?: return@LaunchedEffect
        val idx =
            uiState.threads.indexOfFirst {
                it.threadId == threadTarget.threadId && it.mailboxId == threadTarget.mailboxId
            }
        if (idx >= 0) {
            lastSelectedThreadIndex = idx
        }
    }

    PredictiveBackHandler(enabled = uiState.isSelectionMode) { progress ->
        try {
            progress.collect { backEvent ->
                selectionBackProgress.snapTo(backEvent.progress)
            }
            haptics.segmentTick()
            viewModel.clearSelection()
        } catch (_: CancellationException) {
            selectionBackProgress.animateTo(0f, animationSpec = selectionCancelSpec)
        }
    }

    LaunchedEffect(uiState.isSelectionMode) {
        if (uiState.isSelectionMode && selectionBackProgress.value != 0f) {
            selectionBackProgress.snapTo(0f)
        }
    }

    var hasUserScrolled by remember(uiState.scope, uiState.selectedCategory) {
        mutableStateOf(false)
    }

    LaunchedEffect(listState, uiState.scope, uiState.selectedCategory) {
        snapshotFlow {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > 0 ||
                listState.canScrollBackward
        }.first { it }
        hasUserScrolled = true
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            shouldTriggerLoadMore(
                totalItemsCount = layoutInfo.totalItemsCount,
                lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
                hasUserScrolled = hasUserScrolled,
            )
        }
    }

    LaunchedEffect(
        shouldLoadMore,
        uiState.nextCursor,
        uiState.pagination,
    ) {
        if (shouldLoadMore && !uiState.isLoadingMore) {
            if (uiState.nextCursor != null || !uiState.hasReachedServerEnd) {
                viewModel.loadMore()
            }
        }
    }

    UndoSnackbarEffect(
        activeUndoFlow = viewModel.activeUndo,
        snackbarHostState = snackbarHostState,
        onUndo = {
            viewModel.undoLastAction()
            val previousTarget = lastAutoAdvancedFromTarget
            if (isTwoPane && previousTarget != null) {
                lastAutoAdvancedFromTarget = null
                selectedDetailTarget = previousTarget
            }
        },
        onDismiss = {
            lastAutoAdvancedFromTarget = null
            viewModel.dismissUndo()
        },
    )

    val resolvedError =
        uiState.errorMessage?.takeIf { it.isNotBlank() }
            ?: uiState.errorMessageRes?.let { stringResource(it) }

    // Outgoing message queued snackbar (from Compose)
    LaunchedEffect(mailRepository) {
        mailRepository.sendQueuedEvents.collect {
            snackbarHostState.showSnackbar(
                message = resources.getString(R.string.compose_queued_snackbar),
                duration = SnackbarDuration.Short,
            )
        }
    }

    // Scheduled send confirmation snackbar with Undo action (from Compose)
    LaunchedEffect(mailRepository) {
        mailRepository.scheduledSendEvents.collect { event ->
            val formattedTime =
                top.xihale.puremail.feature.compose.formatScheduledSendTimestamp(
                    epochMillis = event.scheduledAtMillis,
                    timeFormat = settings.timeFormat,
                    is24HourSystem =
                        android.text.format.DateFormat
                            .is24HourFormat(context),
                )
            val result =
                snackbarHostState.showSnackbar(
                    message = resources.getString(R.string.schedule_send_snackbar, formattedTime),
                    actionLabel = resources.getString(R.string.schedule_send_snackbar_undo),
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) {
                val attachmentDir =
                    java.io
                        .File(context.cacheDir, "outbox_edit_attachments")
                        .apply { mkdirs() }
                        .absolutePath
                try {
                    mailRepository.cancelScheduledSend(event.opId, attachmentDir)
                    snackbarHostState.showSnackbar(
                        message = resources.getString(R.string.schedule_send_snackbar_undone),
                        duration = SnackbarDuration.Short,
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Ignore if already in flight or removed
                }
            }
        }
    }

    val accountById = remember(accounts) { accounts.associateBy { it.id } }
    val accountColorById =
        remember(accounts) {
            accounts.associate { it.id to accountColorFromArgb(it.color) }
        }
    val currentMailbox =
        remember(uiState.scope, mailboxes) {
            (uiState.scope as? ThreadScope.Mailbox)?.let { scope ->
                mailboxes.firstOrNull { it.id == scope.mailboxId }
            }
        }
    val isDraftsMailbox = currentMailbox?.role == MailboxRole.DRAFTS
    val visibleLocalDrafts =
        remember(isDraftsMailbox, currentMailbox?.accountId, localFallbackDrafts) {
            if (!isDraftsMailbox) {
                emptyList()
            } else {
                val targetAccountId = currentMailbox.accountId
                localFallbackDrafts.filter { it.accountId == targetAccountId }
            }
        }
    val activeAccount =
        remember(currentMailbox, accounts, settings.defaultAccountId) {
            currentMailbox?.let { accountById[it.accountId] }
                ?: settings.defaultAccountId?.let { accountById[it] }
                ?: accounts.firstOrNull()
        }
    val accountSwitcherTargets =
        remember(accounts, mailboxes, accountAvatars) {
            buildAccountSwitcherTargets(
                accounts = accounts,
                mailboxes = mailboxes,
                accountAvatars = accountAvatars,
            )
        }
    val quickSwitchTargets =
        remember(accounts, mailboxes, accountAvatars) {
            buildQuickSwitchTargets(
                accounts = accounts,
                mailboxes = mailboxes,
                accountAvatars = accountAvatars,
            )
        }
    val quickSwitcherState = rememberQuickAccountSwitcherState()

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !uiState.isSelectionMode && !quickSwitcherState.isOpen,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
        drawerContent = {
            val isDrawerVisible =
                drawerState.isOpen ||
                    drawerState.isAnimationRunning ||
                    drawerState.targetValue == DrawerValue.Open
            MailboxDrawerHost(
                drawerState = drawerState,
                viewModel = viewModel,
                accounts = accounts,
                accountAvatars = accountAvatars,
                mailboxes = mailboxes,
                selectedScope = uiState.scope,
                collapsedAccountIds = settings.collapsedIds,
                isDrawerVisible = isDrawerVisible,
                onSelectScope = { scope ->
                    viewModel.selectScope(scope)
                    coroutineScope.launch { drawerState.close() }
                },
                onReconnectAccount = { accountId ->
                    coroutineScope.launch { drawerState.close() }
                    onReconnectAccount(accountId)
                },
                onAddAccount = {
                    coroutineScope.launch { drawerState.close() }
                    onAddAccount()
                },
                onOpenSettings = {
                    coroutineScope.launch { drawerState.close() }
                    onOpenSettings()
                },
                onOpenHelpDiagnostics = {
                    coroutineScope.launch { drawerState.close() }
                    onOpenHelpDiagnostics()
                },
                outboxCount = outboxMessages.size,
                failedSendCount = failedSendCount,
                snoozedCount = snoozedCount,
                onOpenOutbox = {
                    coroutineScope.launch { drawerState.close() }
                    onOpenOutbox()
                },
            )
        },
        modifier = modifier,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .horizontalCutoutPadding(),
        ) {
            Box(
                modifier =
                    if (isTwoPane) {
                        Modifier
                            .weight(0.42f)
                            .widthIn(min = 300.dp, max = 420.dp)
                            .fillMaxHeight()
                    } else {
                        Modifier.fillMaxSize()
                    },
            ) {
                val effectiveFilterCriteria =
                    remember(settings.filterCriteria, uiState.scope) {
                        settings.filterCriteria.scopedFor(uiState.scope)
                    }
                val isFilterActive = settings.filterEnabled && !effectiveFilterCriteria.isEmpty()

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.surface,
                    snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
                    topBar = {
                        val topBarEffects = PureMailMotion.fastEffectsSpec<Float>()
                        AnimatedContent(
                            targetState = uiState.isSelectionMode,
                            transitionSpec = { fadeIn(topBarEffects) togetherWith fadeOut(topBarEffects) },
                            label = "mailbox_top_bar",
                        ) { selecting ->
                            if (selecting) {
                                SelectionTopBar(
                                    selectedCount = uiState.selectedThreadKeys.size,
                                    onClearSelection = viewModel::clearSelection,
                                    onSelectAll = {
                                        haptics.segmentTick()
                                        viewModel.selectAll()
                                    },
                                    modifier =
                                        Modifier.graphicsLayer {
                                            val p = selectionBackProgress.value
                                            if (p > 0f) {
                                                alpha = 1f - p * 0.45f
                                                translationY = -p * 12.dp.toPx()
                                            }
                                        },
                                )
                            } else if (uiState.scope is ThreadScope.Snoozed) {
                                SnoozedTopBar(
                                    scheduledCount = if (isFilterActive) uiState.threads.size else snoozedCount,
                                    filterActive = isFilterActive,
                                    hasDrawerAttention = viewModel.hasDrawerAttention,
                                    onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                                    onOpenFilters = viewModel::openFiltersSheet,
                                )
                            } else {
                                DockedMailboxSearchBar(
                                    placeholder =
                                        when (uiState.scope) {
                                            is ThreadScope.Unified -> {
                                                stringResource(R.string.inbox_search_mail)
                                            }

                                            is ThreadScope.Snoozed -> {
                                                stringResource(R.string.snoozed_title)
                                            }

                                            is ThreadScope.Mailbox -> {
                                                stringResource(
                                                    R.string.inbox_search_mailbox,
                                                    currentMailbox?.name ?: stringResource(R.string.inbox_mailbox_fallback),
                                                )
                                            }
                                        },
                                    filterActive = isFilterActive,
                                    activeAccount = activeAccount,
                                    activeAccountAvatarUrl = activeAccount?.let { accountAvatars[it.id] },
                                    isUnifiedScope = uiState.scope is ThreadScope.Unified,
                                    currentScope = uiState.scope,
                                    quickSwitchTargets = quickSwitchTargets,
                                    quickSwitcherState = quickSwitcherState,
                                    quickSwitchGestureEnabled = uiState.activeSheet == null,
                                    haptics = haptics,
                                    hasDrawerAttention = viewModel.hasDrawerAttention,
                                    onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                                    onOpenSearch = {
                                        val mbId = (uiState.scope as? ThreadScope.Mailbox)?.mailboxId
                                        onOpenSearch(mbId)
                                    },
                                    onOpenFilters = viewModel::openFiltersSheet,
                                    onOpenAccountMenu = viewModel::openAccountSwitcherSheet,
                                    onSelectScope = viewModel::selectScope,
                                )
                            }
                        }
                    },
                    floatingActionButton = {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !uiState.isSelectionMode,
                            enter =
                                fadeIn(PureMailMotion.fastEffectsSpec()) +
                                    slideInVertically(PureMailMotion.fastSpatialSpec()) { it },
                            exit =
                                fadeOut(PureMailMotion.fastEffectsSpec()) +
                                    slideOutVertically(PureMailMotion.fastSpatialSpec()) { it },
                        ) {
                            // Things 3 signature circular Magic Plus (+) Inbox Blue FAB
                            FloatingActionButton(
                                onClick = {
                                    haptics.confirm()
                                    onOpenCompose(activeAccount?.id)
                                },
                                shape = CircleShape,
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                elevation =
                                    FloatingActionButtonDefaults.elevation(
                                        defaultElevation = 4.dp,
                                        pressedElevation = 6.dp,
                                    ),
                                modifier = Modifier.size(56.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.inbox_compose),
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            AnimatedVisibility(
                                visible = showCategories,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                Column {
                                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                                    CategoryButtonGroup(
                                        selected = uiState.selectedCategory,
                                        onSelect = viewModel::selectCategory,
                                        unreadCategories = uiState.unreadCategories,
                                        hapticsEnabled = settings.hapticsEnabled,
                                    )
                                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                                }
                            }

                            AnimatedVisibility(
                                visible = isFilterActive,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                ActiveFiltersBar(
                                    criteria = settings.filterCriteria,
                                    scope = uiState.scope,
                                    accounts = accounts,
                                    onUpdateCriteria = viewModel::applyFilter,
                                    onClearFilters = viewModel::clearFilter,
                                )
                            }

                            val emptyableRole =
                                currentMailbox?.role?.takeIf {
                                    it == MailboxRole.TRASH || it == MailboxRole.JUNK
                                }
                            val showEmptyMailboxBanner =
                                emptyableRole != null &&
                                    !uiState.isLoading &&
                                    !isFilterActive &&
                                    (uiState.threads.isNotEmpty() || currentMailbox.totalCount > 0)
                            AnimatedVisibility(
                                visible = showEmptyMailboxBanner,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                val isTrash = emptyableRole == MailboxRole.TRASH
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = StationeryIconBadgeShape,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(
                                                    start = OpenMailboxSpacing.md,
                                                    end = OpenMailboxSpacing.xs,
                                                    top = 4.dp,
                                                    bottom = 4.dp,
                                                ),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(
                                                imageVector =
                                                    if (isTrash) {
                                                        Icons.Outlined.DeleteOutline
                                                    } else {
                                                        Icons.Outlined.ReportGmailerrorred
                                                    },
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text =
                                                    stringResource(
                                                        if (isTrash) {
                                                            R.string.mailbox_empty_trash_banner_message
                                                        } else {
                                                            R.string.mailbox_empty_spam_banner_message
                                                        },
                                                    ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextButton(
                                            onClick = viewModel::openEmptyMailboxDialog,
                                            enabled = !uiState.isEmptyingMailbox,
                                        ) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        when {
                                                            uiState.isEmptyingMailbox -> R.string.mailbox_emptying_action
                                                            isTrash -> R.string.mailbox_empty_trash_now_action
                                                            else -> R.string.mailbox_empty_spam_now_action
                                                        },
                                                    ),
                                                style = MaterialTheme.typography.labelMedium,
                                                color =
                                                    if (uiState.isEmptyingMailbox) {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    } else {
                                                        MaterialTheme.colorScheme.error
                                                    },
                                            )
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = failedSendCount > 0,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = StationeryIconBadgeShape,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs, top = 4.dp, bottom = 4.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.ErrorOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text =
                                                    if (failedSendCount == 1) {
                                                        stringResource(R.string.inbox_send_failed_banner_single)
                                                    } else {
                                                        pluralStringResource(R.plurals.inbox_send_failed_banner_multiple, failedSendCount, failedSendCount)
                                                    },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextButton(
                                            onClick = onOpenOutbox,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.inbox_send_failed_view_outbox),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                            )
                                        }
                                    }
                                }
                            }

                            val scopedUnfetchedUnread =
                                when (val scope = uiState.scope) {
                                    is ThreadScope.Unified -> mailboxes.filter { it.role == MailboxRole.INBOX }.sumOf { it.remoteUnfetchedUnread }
                                    is ThreadScope.Mailbox -> mailboxes.firstOrNull { it.id == scope.mailboxId && it.role == MailboxRole.INBOX }?.remoteUnfetchedUnread ?: 0
                                    is ThreadScope.Snoozed -> 0
                                }
                            val showRemoteUnreadBanner =
                                !uiState.isLoading &&
                                    !isFilterActive &&
                                    uiState.threads.isNotEmpty() &&
                                    scopedUnfetchedUnread > 0
                            AnimatedVisibility(
                                visible = showRemoteUnreadBanner,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = StationeryIconBadgeShape,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs, top = 4.dp, bottom = 4.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Inbox,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = pluralStringResource(R.plurals.inbox_remote_unread_banner, scopedUnfetchedUnread, scopedUnfetchedUnread),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextButton(
                                            onClick = { viewModel.refresh() },
                                            enabled = !uiState.isRefreshing,
                                        ) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        if (uiState.isRefreshing) R.string.drawer_sync_syncing else R.string.inbox_remote_unread_sync_action,
                                                    ),
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                }
                            }

                            InboxSyncStatusBanner(
                                viewModel = viewModel,
                                isRefreshing = uiState.isRefreshing,
                                onRetry = { viewModel.refresh() },
                                onReconnectAccount = onReconnectAccount,
                            )

                            AnimatedVisibility(
                                visible = resolvedError != null && uiState.threads.isNotEmpty(),
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                InlineErrorBanner(
                                    message = resolvedError.orEmpty(),
                                    onRetry = { viewModel.refresh() },
                                    onDismiss = viewModel::clearError,
                                    isRetrying = uiState.isRefreshing,
                                    modifier =
                                        Modifier.padding(
                                            horizontal = OpenMailboxSpacing.md,
                                            vertical = OpenMailboxSpacing.xs,
                                        ),
                                )
                            }

                            PullToRefreshBox(
                                isRefreshing = uiState.isRefreshing,
                                onRefresh = {
                                    haptics.gestureStart()
                                    viewModel.refresh()
                                },
                                state = pullToRefreshState,
                                indicator = {
                                    PullToRefreshDefaults.Indicator(
                                        state = pullToRefreshState,
                                        isRefreshing = uiState.isRefreshing,
                                        modifier = Modifier.align(Alignment.TopCenter),
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                val reduceMotion = LocalReduceMotion.current
                                val categorySlideSpec = PureMailMotion.noBounceSpatialSpec<Float>()
                                val categoryFadeSpec = PureMailMotion.fastEffectsSpec<Float>()
                                var previousCategoryOrdinal by remember { mutableIntStateOf(uiState.selectedCategory.ordinal) }
                                val categoryOffsetPx = remember { Animatable(0f) }
                                val categoryAlpha = remember { Animatable(1f) }
                                LaunchedEffect(uiState.selectedCategory, reduceMotion) {
                                    val newOrdinal = uiState.selectedCategory.ordinal
                                    if (newOrdinal == previousCategoryOrdinal) return@LaunchedEffect
                                    val direction = if (newOrdinal > previousCategoryOrdinal) 1f else -1f
                                    previousCategoryOrdinal = newOrdinal
                                    if (reduceMotion) {
                                        categoryOffsetPx.snapTo(0f)
                                        categoryAlpha.snapTo(1f)
                                    } else {
                                        categoryOffsetPx.snapTo(direction * 48f)
                                        categoryAlpha.snapTo(0.75f)
                                        launch { categoryOffsetPx.animateTo(0f, categorySlideSpec) }
                                        launch { categoryAlpha.animateTo(1f, categoryFadeSpec) }
                                    }
                                }
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                translationX = categoryOffsetPx.value
                                                alpha = categoryAlpha.value
                                            },
                                ) {
                                    val showAccountDot = (uiState.scope is ThreadScope.Unified || uiState.scope is ThreadScope.Snoozed) && accounts.size > 1
                                    val isSnoozedScope = uiState.scope is ThreadScope.Snoozed
                                    val isSelectionMode = uiState.isSelectionMode
                                    val archiveUndoMsg = stringResource(R.string.inbox_undo_archived)
                                    val deleteUndoMsg = stringResource(R.string.inbox_undo_moved_to_trash)
                                    val reportSpamUndoMsg = stringResource(R.string.inbox_undo_reported_spam)
                                    val notSpamUndoMsg = stringResource(R.string.inbox_undo_marked_not_spam)
                                    val unsnoozeUndoMsg = stringResource(R.string.snoozed_undo_unsnoozed)
                                    val rowPlacementSpec = PureMailMotion.defaultSpatialSpec<IntOffset>()

                                    LazyColumn(
                                        state = listState,
                                        contentPadding =
                                            PaddingValues(
                                                top = OpenMailboxSpacing.xs,
                                                bottom = 96.dp,
                                            ),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .dragToSelect(
                                                    listState = listState,
                                                    items = uiState.displayItems,
                                                    selectedKeys = uiState.selectedThreadKeys,
                                                    isSelectionMode = isSelectionMode,
                                                    haptics = haptics,
                                                    onSelectionChange = viewModel::setSelection,
                                                ),
                                    ) {
                                        if (visibleLocalDrafts.isNotEmpty()) {
                                            itemsIndexed(
                                                items = visibleLocalDrafts,
                                                key = { _, draft -> "local_draft_${draft.id}" },
                                                contentType = { _, _ -> "local_fallback_draft" },
                                            ) { _, draft ->
                                                LocalFallbackDraftRow(
                                                    draft = draft,
                                                    onOpen = { onEditLocalDraft?.invoke(draft) },
                                                    onDiscard = { viewModel.discardLocalFallbackDraft(draft.id) },
                                                )
                                            }
                                        }
                                        itemsIndexed(
                                            items = uiState.displayItems,
                                            key = { _, it -> it.listKey },
                                            contentType = { _, item ->
                                                when (item) {
                                                    is InboxListItem.SingleThread -> if (isSnoozedScope) "snoozed_thread" else "thread"
                                                    is InboxListItem.BurstBundle -> "burst_bundle"
                                                }
                                            },
                                        ) { index, item ->
                                            when (item) {
                                                is InboxListItem.SingleThread -> {
                                                    val thread = item.thread
                                                    val isSelected = thread.key in uiState.selectedThreadKeys
                                                    val activeThread = selectedDetailTarget as? DetailPaneTarget.Thread
                                                    val isActiveDetail =
                                                        isTwoPane && !isSelectionMode &&
                                                            activeThread != null &&
                                                            thread.threadId == activeThread.threadId &&
                                                            thread.mailboxId == activeThread.mailboxId
                                                    val dotColor =
                                                        if (showAccountDot) {
                                                            accountColorById[thread.accountId]
                                                        } else {
                                                            null
                                                        }
                                                    val onRowClick =
                                                        remember(
                                                            thread.key,
                                                            thread.threadId,
                                                            thread.mailboxId,
                                                            thread.latest.id,
                                                            thread.accountId,
                                                            isSelectionMode,
                                                            isTwoPane,
                                                            isDraftsMailbox,
                                                            onEditDraft,
                                                        ) {
                                                            {
                                                                if (isSelectionMode) {
                                                                    viewModel.toggleSelection(thread.key)
                                                                } else if (isDraftsMailbox && onEditDraft != null) {
                                                                    onEditDraft(
                                                                        thread.latest.id,
                                                                        thread.accountId,
                                                                        thread.threadId,
                                                                        thread.mailboxId,
                                                                    )
                                                                } else if (isTwoPane) {
                                                                    lastAutoAdvancedFromTarget = null
                                                                    selectedDetailTarget =
                                                                        DetailPaneTarget.Thread(
                                                                            threadId = thread.threadId,
                                                                            mailboxId = thread.mailboxId,
                                                                        )
                                                                } else {
                                                                    val queue =
                                                                        ThreadNavQueue.fromItems(
                                                                            items =
                                                                                latestThreads.map {
                                                                                    ThreadQueueItem(
                                                                                        threadId = it.threadId,
                                                                                        mailboxId = it.mailboxId,
                                                                                    )
                                                                                },
                                                                            selectedThreadId = thread.threadId,
                                                                            selectedMailboxId = thread.mailboxId,
                                                                        )
                                                                    onOpenThread(thread.threadId, thread.mailboxId, queue)
                                                                }
                                                            }
                                                        }
                                                    val onRowLongClick =
                                                        remember(thread.key) {
                                                            { viewModel.toggleSelection(thread.key) }
                                                        }
                                                    val onRowToggleFlag =
                                                        remember(thread) {
                                                            { viewModel.toggleFlag(thread) }
                                                        }
                                                    val onRowSwipeAction =
                                                        remember(thread, archiveUndoMsg, deleteUndoMsg, reportSpamUndoMsg, notSpamUndoMsg) {
                                                            { action: top.xihale.puremail.data.SwipeAction ->
                                                                viewModel.performSwipeAction(
                                                                    thread = thread,
                                                                    action = action,
                                                                    archiveUndoMessage = archiveUndoMsg,
                                                                    deleteUndoMessage = deleteUndoMsg,
                                                                    reportSpamUndoMessage = reportSpamUndoMsg,
                                                                    notSpamUndoMessage = notSpamUndoMsg,
                                                                )
                                                            }
                                                        }
                                                    val itemModifier =
                                                        if (reduceMotion) {
                                                            Modifier
                                                        } else {
                                                            Modifier.animateItem(
                                                                fadeInSpec = null,
                                                                placementSpec = rowPlacementSpec,
                                                                fadeOutSpec = null,
                                                            )
                                                        }
                                                    if (isSnoozedScope) {
                                                        val bucket = thread.remindAt?.let { snoozeWakeBucket(it) }
                                                        val prevBucket =
                                                            (uiState.displayItems.getOrNull(index - 1) as? InboxListItem.SingleThread)
                                                                ?.thread
                                                                ?.remindAt
                                                                ?.let { snoozeWakeBucket(it) }
                                                        val onRowReschedule =
                                                            remember(thread) {
                                                                { viewModel.openRemindSheet(thread) }
                                                            }
                                                        val onRowUnsnooze =
                                                            remember(thread, unsnoozeUndoMsg) {
                                                                { viewModel.unsnoozeThread(thread, unsnoozeUndoMsg) }
                                                            }
                                                        Column(modifier = itemModifier) {
                                                            if (bucket != null && bucket != prevBucket) {
                                                                SnoozedSectionHeader(bucket = bucket)
                                                            }
                                                            SnoozedThreadCard(
                                                                thread = thread,
                                                                isSelected = isSelected,
                                                                isActiveDetail = isActiveDetail,
                                                                isSelectionMode = isSelectionMode,
                                                                accountDotColor = dotColor,
                                                                timeFormat = settings.timeFormat,
                                                                swipeLeftAction = settings.swipeLeft,
                                                                swipeRightAction = settings.swipeRight,
                                                                hapticsEnabled = settings.hapticsEnabled,
                                                                onClick = onRowClick,
                                                                onLongClick = onRowLongClick,
                                                                onReschedule = onRowReschedule,
                                                                onUnsnooze = onRowUnsnooze,
                                                                onSwipeAction = onRowSwipeAction,
                                                            )
                                                        }
                                                    } else {
                                                        val onRowShowAttachments =
                                                            remember(thread, onOpenAttachment) {
                                                                if (onOpenAttachment != null && thread.attachments.size > 2) {
                                                                    { attachmentSheetThread = thread }
                                                                } else {
                                                                    null
                                                                }
                                                            }
                                                        ThreadRow(
                                                            thread = thread,
                                                            isSelected = isSelected,
                                                            isActiveDetail = isActiveDetail,
                                                            isSelectionMode = isSelectionMode,
                                                            accountDotColor = dotColor,
                                                            showContactPicture = settings.contactPictures,
                                                            timeFormat = settings.timeFormat,
                                                            swipeLeftAction = settings.swipeLeft,
                                                            swipeRightAction = settings.swipeRight,
                                                            hapticsEnabled = settings.hapticsEnabled,
                                                            onClick = onRowClick,
                                                            onLongClick = onRowLongClick,
                                                            onToggleFlag = onRowToggleFlag,
                                                            onSwipeAction = onRowSwipeAction,
                                                            onOpenAttachment = onOpenAttachment,
                                                            onShowAttachments = onRowShowAttachments,
                                                            onCopyVerificationCode = onCopyVerificationCode,
                                                            modifier = itemModifier,
                                                        )
                                                    }
                                                }

                                                is InboxListItem.BurstBundle -> {
                                                    val isSelected =
                                                        item.threads.isNotEmpty() &&
                                                            item.threads.all { it.key in uiState.selectedThreadKeys }
                                                    val activeBurst = selectedDetailTarget as? DetailPaneTarget.Burst
                                                    val isActiveDetail =
                                                        isTwoPane && !isSelectionMode &&
                                                            activeBurst?.bundleId == item.bundleId &&
                                                            activeBurst.mailboxId == item.mailboxId &&
                                                            activeBurst.accountId == item.accountId &&
                                                            activeBurst.streamKey == item.streamKey
                                                    val dotColor =
                                                        if (showAccountDot) {
                                                            accountColorById[item.accountId]
                                                        } else {
                                                            null
                                                        }
                                                    val onBundleClick =
                                                        remember(item, isSelectionMode, isTwoPane) {
                                                            {
                                                                if (isSelectionMode) {
                                                                    viewModel.toggleBundleSelection(item)
                                                                } else if (isTwoPane) {
                                                                    selectedDetailTarget =
                                                                        DetailPaneTarget.Burst(
                                                                            accountId = item.accountId,
                                                                            mailboxId = item.mailboxId,
                                                                            streamKey = item.streamKey,
                                                                            bundleId = item.bundleId,
                                                                            streamLabel = item.streamLabel,
                                                                            windowStart = item.windowStart,
                                                                            windowEnd = item.windowEnd,
                                                                            category = viewModel.activeCategoryOrNull(),
                                                                        )
                                                                } else {
                                                                    onOpenBurstDigest(item, viewModel.activeCategoryOrNull())
                                                                }
                                                            }
                                                        }
                                                    val onBundleLongClick =
                                                        remember(item) {
                                                            { viewModel.toggleBundleSelection(item) }
                                                        }
                                                    val onBundleSwipe =
                                                        remember(item, resources) {
                                                            { action: top.xihale.puremail.data.SwipeAction ->
                                                                viewModel.performBundleSwipeAction(
                                                                    bundle = item,
                                                                    action = action,
                                                                    archiveUndoMessage =
                                                                        resources.getQuantityString(
                                                                            R.plurals.inbox_undo_archived_count,
                                                                            item.threadCount,
                                                                            item.threadCount,
                                                                        ),
                                                                    deleteUndoMessage =
                                                                        resources.getQuantityString(
                                                                            R.plurals.inbox_undo_moved_to_trash_count,
                                                                            item.threadCount,
                                                                            item.threadCount,
                                                                        ),
                                                                    reportSpamUndoMessage =
                                                                        resources.getQuantityString(
                                                                            R.plurals.inbox_undo_reported_spam_count,
                                                                            item.threadCount,
                                                                            item.threadCount,
                                                                        ),
                                                                    notSpamUndoMessage =
                                                                        resources.getQuantityString(
                                                                            R.plurals.inbox_undo_marked_not_spam_count,
                                                                            item.threadCount,
                                                                            item.threadCount,
                                                                        ),
                                                                    markReadUndoMessage = { markRead, count ->
                                                                        when {
                                                                            markRead && count == 1 -> resources.getString(R.string.inbox_undo_marked_read)
                                                                            markRead -> resources.getString(R.string.inbox_undo_marked_read_count, count)
                                                                            count == 1 -> resources.getString(R.string.inbox_undo_marked_unread)
                                                                            else -> resources.getString(R.string.inbox_undo_marked_unread_count, count)
                                                                        }
                                                                    },
                                                                    flagUndoMessage = { flagged, count ->
                                                                        when {
                                                                            flagged && count == 1 -> resources.getString(R.string.inbox_undo_flagged)
                                                                            flagged -> resources.getString(R.string.inbox_undo_flagged_count, count)
                                                                            count == 1 -> resources.getString(R.string.inbox_undo_unflagged)
                                                                            else -> resources.getString(R.string.inbox_undo_unflagged_count, count)
                                                                        }
                                                                    },
                                                                )
                                                            }
                                                        }
                                                    BurstBundleRow(
                                                        bundle = item,
                                                        isSelected = isSelected,
                                                        isActiveDetail = isActiveDetail,
                                                        isSelectionMode = isSelectionMode,
                                                        accountDotColor = dotColor,
                                                        timeFormat = settings.timeFormat,
                                                        swipeLeftAction = settings.swipeLeft,
                                                        swipeRightAction = settings.swipeRight,
                                                        hapticsEnabled = settings.hapticsEnabled,
                                                        onClick = onBundleClick,
                                                        onLongClick = onBundleLongClick,
                                                        onSwipeAction = onBundleSwipe,
                                                        modifier =
                                                            if (reduceMotion) {
                                                                Modifier
                                                            } else {
                                                                Modifier.animateItem(
                                                                    fadeInSpec = null,
                                                                    placementSpec = rowPlacementSpec,
                                                                    fadeOutSpec = null,
                                                                )
                                                            },
                                                    )
                                                }
                                            }
                                        }

                                        if (uiState.isLoadingMore || uiState.isLoadingOlderFromServer) {
                                            item(key = "loading_more", contentType = "loading_more") {
                                                Row(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(OpenMailboxSpacing.lg),
                                                    horizontalArrangement =
                                                        Arrangement.spacedBy(
                                                            OpenMailboxSpacing.sm,
                                                            Alignment.CenterHorizontally,
                                                        ),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    ExpressiveLoadingIndicator(size = 24.dp)
                                                    if (uiState.isLoadingOlderFromServer) {
                                                        Text(
                                                            text = stringResource(R.string.inbox_loading_older),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        } else if (
                                            (
                                                uiState.hasReachedServerEnd ||
                                                    (
                                                        uiState.nextCursor != null &&
                                                            !listState.canScrollForward &&
                                                            !listState.canScrollBackward
                                                    )
                                            ) &&
                                            uiState.threads.isNotEmpty()
                                        ) {
                                            item(key = "load_older_manual", contentType = "load_older_manual") {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = OpenMailboxSpacing.sm),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    TextButton(onClick = viewModel::loadOlderExplicitly) {
                                                        Text(
                                                            text = stringResource(R.string.inbox_load_older_action),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if ((uiState.isLoading || uiState.isRefreshing) && uiState.threads.isEmpty() && visibleLocalDrafts.isEmpty()) {
                                        FullScreenExpressiveLoading(message = stringResource(R.string.inbox_loading_conversations))
                                    } else if (uiState.threads.isEmpty() && visibleLocalDrafts.isEmpty() && resolvedError != null) {
                                        ErrorState(
                                            icon = Icons.Outlined.CloudOff,
                                            title = stringResource(R.string.inbox_error_title),
                                            message = resolvedError,
                                            onRetry = { viewModel.refresh() },
                                            isRetrying = uiState.isRefreshing,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else if (uiState.threads.isEmpty() && visibleLocalDrafts.isEmpty()) {
                                        val onlyUnreadOrAccount =
                                            isFilterActive &&
                                                effectiveFilterCriteria.unread &&
                                                !effectiveFilterCriteria.flagged &&
                                                !effectiveFilterCriteria.toMe &&
                                                !effectiveFilterCriteria.ccMe &&
                                                !effectiveFilterCriteria.withAttachment &&
                                                effectiveFilterCriteria.since == null
                                        val remoteUnreadCount =
                                            if (onlyUnreadOrAccount) {
                                                val scopedMailboxes =
                                                    when (val scope = uiState.scope) {
                                                        is ThreadScope.Unified -> mailboxes.filter { it.role == MailboxRole.INBOX }
                                                        is ThreadScope.Mailbox -> listOfNotNull(mailboxes.firstOrNull { it.id == scope.mailboxId })
                                                        is ThreadScope.Snoozed -> emptyList()
                                                    }
                                                scopedMailboxes
                                                    .filter { mb ->
                                                        effectiveFilterCriteria.accountIds.isEmpty() ||
                                                            mb.accountId in effectiveFilterCriteria.accountIds
                                                    }.sumOf { it.remoteUnfetchedUnread }
                                            } else {
                                                0
                                            }
                                        if (remoteUnreadCount > 0 && uiState.isLoadingOlderFromServer) {
                                            FullScreenExpressiveLoading(message = stringResource(R.string.inbox_loading_older))
                                        } else if (remoteUnreadCount > 0) {
                                            EmptyState(
                                                icon = Icons.Outlined.Inbox,
                                                title = stringResource(R.string.inbox_empty_remote_unread_title),
                                                subtitle = pluralStringResource(R.plurals.inbox_empty_remote_unread_subtitle, remoteUnreadCount, remoteUnreadCount),
                                                actionLabel = stringResource(R.string.inbox_load_older_action),
                                                onAction = viewModel::loadOlderExplicitly,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else if (uiState.scope is ThreadScope.Snoozed && !isFilterActive) {
                                            EmptyState(
                                                icon = Icons.Outlined.Schedule,
                                                title = stringResource(R.string.snoozed_empty_title),
                                                subtitle = stringResource(R.string.snoozed_empty_subtitle),
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            EmptyState(
                                                icon = Icons.Outlined.Inbox,
                                                title =
                                                    stringResource(
                                                        if (isFilterActive) {
                                                            R.string.inbox_empty_filtered_title
                                                        } else {
                                                            R.string.inbox_empty_title
                                                        },
                                                    ),
                                                subtitle =
                                                    stringResource(
                                                        if (isFilterActive) {
                                                            R.string.inbox_empty_filtered_subtitle
                                                        } else {
                                                            R.string.inbox_empty_subtitle
                                                        },
                                                    ),
                                                actionLabel =
                                                    if (isFilterActive) {
                                                        stringResource(R.string.inbox_clear_filters)
                                                    } else {
                                                        null
                                                    },
                                                onAction = if (isFilterActive) viewModel::clearFilter else null,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Multi-select bottom HorizontalFloatingToolbar
                        androidx.compose.animation.AnimatedVisibility(
                            visible = uiState.isSelectionMode,
                            enter =
                                fadeIn(PureMailMotion.fastEffectsSpec()) +
                                    slideInVertically(PureMailMotion.fastSpatialSpec()) { it },
                            exit =
                                fadeOut(PureMailMotion.fastEffectsSpec()) +
                                    slideOutVertically(PureMailMotion.fastSpatialSpec()) { it },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = OpenMailboxSpacing.lg)
                                    .graphicsLayer {
                                        val p = selectionBackProgress.value
                                        if (p > 0f) {
                                            val s = 1f - p * 0.06f
                                            scaleX = s
                                            scaleY = s
                                            translationY = p * 28.dp.toPx()
                                            alpha = 1f - p * 0.5f
                                        }
                                    },
                        ) {
                            val anyUnread =
                                remember(uiState.threads, uiState.selectedThreadKeys) {
                                    uiState.threads.any { it.key in uiState.selectedThreadKeys && it.unreadCount > 0 }
                                }
                            val hasMultipleSelectedAccounts =
                                remember(uiState.threads, uiState.selectedThreadKeys) {
                                    uiState.threads
                                        .asSequence()
                                        .filter { it.key in uiState.selectedThreadKeys }
                                        .map { it.accountId }
                                        .distinct()
                                        .take(2)
                                        .count() > 1
                                }
                            val isViewingJunkMailbox =
                                remember(uiState.scope, mailboxes) {
                                    val scope = uiState.scope as? ThreadScope.Mailbox ?: return@remember false
                                    mailboxes.firstOrNull { it.id == scope.mailboxId }?.role == MailboxRole.JUNK
                                }
                            HorizontalFloatingToolbar(
                                expanded = true,
                                colors =
                                    FloatingToolbarDefaults.standardFloatingToolbarColors(
                                        toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        toolbarContentColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                            ) {
                                IconButton(
                                    onClick = {
                                        haptics.confirm()
                                        viewModel.batchArchive { count ->
                                            if (count == 1) {
                                                resources.getString(R.string.inbox_undo_archived)
                                            } else {
                                                resources.getQuantityString(R.plurals.inbox_undo_archived_count, count, count)
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.Archive, contentDescription = stringResource(R.string.inbox_action_archive))
                                }
                                IconButton(
                                    onClick = {
                                        haptics.reject()
                                        viewModel.batchDelete { count ->
                                            if (count == 1) {
                                                resources.getString(R.string.inbox_undo_moved_to_trash)
                                            } else {
                                                resources.getQuantityString(R.plurals.inbox_undo_moved_to_trash_count, count, count)
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.inbox_action_delete))
                                }
                                if (isViewingJunkMailbox) {
                                    IconButton(
                                        onClick = {
                                            haptics.confirm()
                                            viewModel.batchMarkNotSpam { count ->
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_marked_not_spam)
                                                } else {
                                                    resources.getQuantityString(R.plurals.inbox_undo_marked_not_spam_count, count, count)
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Outlined.Inbox, contentDescription = stringResource(R.string.spam_action_not_spam))
                                    }
                                } else {
                                    IconButton(
                                        onClick = {
                                            haptics.reject()
                                            viewModel.batchReportSpam { count ->
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_reported_spam)
                                                } else {
                                                    resources.getQuantityString(R.plurals.inbox_undo_reported_spam_count, count, count)
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(
                                            Icons.Outlined.ReportGmailerrorred,
                                            contentDescription = stringResource(R.string.spam_action_report),
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        haptics.segmentTick()
                                        viewModel.batchMarkRead(markRead = anyUnread) { count ->
                                            if (anyUnread) {
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_marked_read)
                                                } else {
                                                    resources.getString(R.string.inbox_undo_marked_read_count, count)
                                                }
                                            } else {
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_marked_unread)
                                                } else {
                                                    resources.getString(R.string.inbox_undo_marked_unread_count, count)
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                                        contentDescription =
                                            stringResource(
                                                if (anyUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread,
                                            ),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.segmentTick()
                                        viewModel.batchToggleFlag { shouldFlag, count ->
                                            if (shouldFlag) {
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_flagged)
                                                } else {
                                                    resources.getQuantityString(R.plurals.inbox_undo_flagged_count, count, count)
                                                }
                                            } else {
                                                if (count == 1) {
                                                    resources.getString(R.string.inbox_undo_unflagged)
                                                } else {
                                                    resources.getQuantityString(R.plurals.inbox_undo_unflagged_count, count, count)
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.StarOutline, contentDescription = stringResource(R.string.inbox_action_toggle_flag))
                                }
                                IconButton(
                                    onClick = {
                                        haptics.segmentTick()
                                        viewModel.openMoveSheetForSelection()
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                                        contentDescription =
                                            stringResource(
                                                if (hasMultipleSelectedAccounts) {
                                                    R.string.inbox_move_to_folder
                                                } else {
                                                    R.string.inbox_action_move
                                                },
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }
                QuickAccountSwitcherOverlay(
                    state = quickSwitcherState,
                    targets = quickSwitchTargets,
                    currentScope = uiState.scope,
                )
            }
            if (isTwoPane) {
                VerticalDivider(
                    thickness = 0.5.dp,
                    color = editorialHairlineColor(),
                )
                Box(
                    modifier =
                        Modifier
                            .weight(0.58f)
                            .fillMaxHeight(),
                ) {
                    when (val detail = selectedDetailTarget) {
                        is DetailPaneTarget.Thread -> {
                            key(detail.threadId, detail.mailboxId) {
                                ThreadScreen(
                                    mailRepository = mailRepository,
                                    settingsRepository = settingsRepository,
                                    threadId = detail.threadId,
                                    mailboxId = detail.mailboxId,
                                    showBackButton = false,
                                    onBack = {
                                        lastAutoAdvancedFromTarget = null
                                        selectedDetailTarget = null
                                    },
                                    onTriageActionCompleted = { _ ->
                                        val nextItem =
                                            resolveTwoPaneAutoAdvance(
                                                liveThreads = latestThreads,
                                                removedItem =
                                                    ThreadQueueItem(
                                                        threadId = detail.threadId,
                                                        mailboxId = detail.mailboxId,
                                                    ),
                                                lastKnownIndex = lastSelectedThreadIndex,
                                                behavior = settings.autoAdvance,
                                            )
                                        lastAutoAdvancedFromTarget = detail
                                        selectedDetailTarget =
                                            nextItem?.let {
                                                DetailPaneTarget.Thread(
                                                    threadId = it.threadId,
                                                    mailboxId = it.mailboxId,
                                                )
                                            }
                                    },
                                    onReply = { emailId, replyAll ->
                                        onReply(detail.threadId, detail.mailboxId, emailId, replyAll)
                                    },
                                    onForward = { emailId ->
                                        onForward(detail.threadId, detail.mailboxId, emailId)
                                    },
                                    onEditDraft =
                                        onEditDraft?.let { editDraft ->
                                            { draftEmailId, accountId ->
                                                editDraft(draftEmailId, accountId, detail.threadId, detail.mailboxId)
                                            }
                                        },
                                    onOpenAttachment = { emailId, attachment ->
                                        onOpenAttachment(emailId, attachment)
                                    },
                                )
                            }
                        }

                        is DetailPaneTarget.Burst -> {
                            key(detail.accountId, detail.mailboxId, detail.streamKey, detail.bundleId, detail.category) {
                                BurstDigestScreen(
                                    accountId = detail.accountId,
                                    mailboxId = detail.mailboxId,
                                    streamKey = detail.streamKey,
                                    bundleId = detail.bundleId,
                                    category = detail.category,
                                    initialStreamLabel = detail.streamLabel,
                                    initialWindowStart = detail.windowStart,
                                    initialWindowEnd = detail.windowEnd,
                                    mailRepository = mailRepository,
                                    settingsRepository = settingsRepository,
                                    showBackButton = false,
                                    onOpenThread = { threadId, mailboxId, _ ->
                                        lastAutoAdvancedFromTarget = null
                                        selectedDetailTarget =
                                            DetailPaneTarget.Thread(
                                                threadId = threadId,
                                                mailboxId = mailboxId,
                                            )
                                    },
                                    onBack = { selectedDetailTarget = null },
                                    onBundleDissolved = {
                                        lastAutoAdvancedFromTarget = null
                                        selectedDetailTarget = null
                                    },
                                )
                            }
                        }

                        null -> {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .padding(OpenMailboxSpacing.xl),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md, Alignment.CenterVertically),
                            ) {
                                PureMailLogo(size = 44.dp)
                                Text(
                                    text = stringResource(R.string.inbox_select_conversation),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    when (val sheet = uiState.activeSheet) {
        MailboxSheet.Filters -> {
            FiltersSheet(
                initialCriteria = settings.filterCriteria,
                accounts = accounts,
                scope = uiState.scope,
                onApply = viewModel::applyFilter,
                onReset = viewModel::clearFilter,
                onDismiss = viewModel::dismissSheet,
            )
        }

        MailboxSheet.AccountSwitcher -> {
            AccountSwitcherSheet(
                targets = accountSwitcherTargets,
                accountCount = accounts.size,
                currentScope = uiState.scope,
                haptics = haptics,
                onSelectScope = viewModel::selectScope,
                onAddAccount = onAddAccount,
                onOpenSettings = onOpenSettings,
                onDismiss = viewModel::dismissSheet,
            )
        }

        is MailboxSheet.Remind -> {
            val target = sheet.thread
            val todayLabel = stringResource(R.string.snoozed_today)
            val tomorrowLabel = stringResource(R.string.snoozed_tomorrow)
            val is24HourSystem = LocalIs24HourClock.current
            RemindSheet(
                hasExistingReminder = target.remindAt != null || target.reminded,
                timeFormat = settings.timeFormat,
                is24HourSystem = is24HourSystem,
                onSelectRemindAt = { remindAt ->
                    val formatted =
                        formatSnoozeWakeTime(
                            epochMillis = remindAt,
                            timeFormat = settings.timeFormat,
                            is24HourSystem = is24HourSystem,
                            todayLabel = todayLabel,
                            tomorrowLabel = tomorrowLabel,
                        )
                    val undoMsg = resources.getString(R.string.snoozed_undo_snoozed_until, formatted)
                    viewModel.setReminder(remindAt, undoMsg)
                },
                onClearReminder = viewModel::clearReminder,
                onDismiss = viewModel::dismissSheet,
            )
        }

        is MailboxSheet.Move -> {
            val targets = sheet.threads
            val distinctAccountIds =
                remember(targets) {
                    targets.mapTo(LinkedHashSet()) { it.accountId }
                }
            val isMultiAccount = distinctAccountIds.size > 1
            val targetAccountId = distinctAccountIds.singleOrNull()
            val destinationMailboxes =
                remember(mailboxes, targetAccountId, isMultiAccount) {
                    if (isMultiAccount || targetAccountId == null) {
                        emptyList()
                    } else {
                        mailboxes.filter { mb ->
                            mb.selectable && mb.accountId == targetAccountId
                        }
                    }
                }
            MoveToMailboxSheet(
                mailboxes = destinationMailboxes,
                isMultiAccount = isMultiAccount,
                onSelectDestination = { destination ->
                    viewModel.moveTargetsTo(destination) { count ->
                        moveUndoMessage(resources, destination, count)
                    }
                },
                onCreateMailboxAndMove =
                    if (!isMultiAccount && targetAccountId != null) {
                        { name, parentMailboxId ->
                            viewModel
                                .createMailboxAndMoveTargets(
                                    accountId = targetAccountId,
                                    name = name,
                                    parentMailboxId = parentMailboxId,
                                    undoMessage = { created, count ->
                                        moveUndoMessage(resources, Destination.Mailbox(created.id), count)
                                    },
                                ).map { Unit }
                        }
                    } else {
                        null
                    },
                onDismiss = viewModel::dismissSheet,
            )
        }

        null -> {
            Unit
        }
    }

    if (uiState.showEmptyMailboxDialog && currentMailbox != null &&
        (currentMailbox.role == MailboxRole.TRASH || currentMailbox.role == MailboxRole.JUNK)
    ) {
        val isTrash = currentMailbox.role == MailboxRole.TRASH
        StationeryDialog(
            onDismissRequest = viewModel::dismissEmptyMailboxDialog,
            icon = {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .background(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = CircleShape,
                            ),
                ) {
                    Icon(
                        imageVector =
                            if (isTrash) {
                                Icons.Outlined.DeleteOutline
                            } else {
                                Icons.Outlined.ReportGmailerrorred
                            },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(22.dp),
                    )
                }
            },
            title = {
                Text(
                    text =
                        stringResource(
                            if (isTrash) {
                                R.string.mailbox_empty_trash_dialog_title
                            } else {
                                R.string.mailbox_empty_spam_dialog_title
                            },
                        ),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(
                    text =
                        stringResource(
                            if (isTrash) {
                                R.string.mailbox_empty_trash_dialog_message
                            } else {
                                R.string.mailbox_empty_spam_dialog_message
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        haptics.confirm()
                        viewModel.emptyCurrentMailbox()
                    },
                    enabled = !uiState.isEmptyingMailbox,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isTrash) {
                                    R.string.mailbox_empty_trash_confirm
                                } else {
                                    R.string.mailbox_empty_spam_confirm
                                },
                            ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissEmptyMailboxDialog,
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.common_cancel))
                }
            },
        )
    }

    attachmentSheetThread?.let { targetThread ->
        if (onOpenAttachment != null) {
            ThreadAttachmentsSheet(
                thread = targetThread,
                onSelectAttachment = { attachment ->
                    attachmentSheetThread = null
                    onOpenAttachment(
                        attachment.emailId,
                        Attachment(
                            index = attachment.index,
                            filename = attachment.filename,
                            mimeType = attachment.mimeType,
                            size = attachment.size,
                        ),
                    )
                },
                onDismiss = { attachmentSheetThread = null },
            )
        }
    }
}

/**
 * Isolates [MailboxViewModel.syncStates] and [MailboxViewModel.authRequiredAccountIds]
 * collection inside the drawer scope so background sync ticks never recompose the
 * inbox list or scaffold.
 */
@Composable
private fun MailboxDrawerHost(
    drawerState: DrawerState,
    viewModel: MailboxViewModel,
    accounts: List<Account>,
    accountAvatars: Map<String, String>,
    mailboxes: List<Mailbox>,
    selectedScope: ThreadScope,
    collapsedAccountIds: Set<String>,
    isDrawerVisible: Boolean,
    onSelectScope: (ThreadScope) -> Unit,
    onReconnectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHelpDiagnostics: () -> Unit = {},
    outboxCount: Int = 0,
    failedSendCount: Int = 0,
    snoozedCount: Int = 0,
    onOpenOutbox: (() -> Unit)? = null,
) {
    val syncStates by viewModel.syncStates.collectAsStateWithLifecycle()
    val authRequiredIds by viewModel.authRequiredAccountIds.collectAsStateWithLifecycle()
    MailboxesDrawerContent(
        drawerState = drawerState,
        accounts = accounts,
        accountAvatars = accountAvatars,
        mailboxes = mailboxes,
        selectedScope = selectedScope,
        syncStates = syncStates,
        authRequiredAccountIds = authRequiredIds,
        collapsedAccountIds = collapsedAccountIds,
        isDrawerVisible = isDrawerVisible,
        onSelectScope = onSelectScope,
        onToggleAccountCollapsed = viewModel::toggleAccountCollapsed,
        onReconnectAccount = onReconnectAccount,
        onAddAccount = onAddAccount,
        onOpenSettings = onOpenSettings,
        onOpenHelpDiagnostics = onOpenHelpDiagnostics,
        onSyncAll = viewModel::syncAll,
        outboxCount = outboxCount,
        failedSendCount = failedSendCount,
        snoozedCount = snoozedCount,
        onOpenOutbox = onOpenOutbox,
        onCreateMailbox = { accountId, name, parentId ->
            viewModel.createMailbox(accountId, name, parentId).map { }
        },
        onRenameMailbox = { mailboxId, newName ->
            viewModel.renameMailbox(mailboxId, newName).map { }
        },
        onDeleteMailbox = { mailboxId ->
            viewModel.deleteMailbox(mailboxId)
        },
    )
}

/**
 * Isolates [MailboxViewModel.inboxSyncBannerState] collection so background sync ticks
 * never recompose [MailboxScreen] or the inbox thread list.
 */
@Composable
private fun InboxSyncStatusBanner(
    viewModel: MailboxViewModel,
    isRefreshing: Boolean,
    onRetry: () -> Unit,
    onReconnectAccount: (String) -> Unit,
) {
    val bannerState by viewModel.inboxSyncBannerState.collectAsStateWithLifecycle()
    var lastVisibleState by remember { mutableStateOf<InboxSyncBannerState?>(null) }
    if (bannerState !is InboxSyncBannerState.None) {
        lastVisibleState = bannerState
    }

    AnimatedVisibility(
        visible = bannerState !is InboxSyncBannerState.None,
        enter = PureMailMotion.expandEnter(),
        exit = PureMailMotion.shrinkExit(),
    ) {
        val displayed = lastVisibleState ?: return@AnimatedVisibility
        val isOffline = displayed is InboxSyncBannerState.Offline
        val containerColor =
            if (isOffline) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.errorContainer
            }
        val contentColor =
            if (isOffline) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            }
        val actionColor =
            if (isOffline) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            }
        val icon = if (isOffline) Icons.Outlined.CloudOff else Icons.Outlined.ErrorOutline
        val message =
            when (displayed) {
                is InboxSyncBannerState.AuthRequired -> stringResource(R.string.inbox_sync_banner_auth_required)
                is InboxSyncBannerState.SyncError -> stringResource(displayed.messageRes)
                InboxSyncBannerState.Offline -> stringResource(R.string.inbox_sync_banner_offline)
                InboxSyncBannerState.None -> ""
            }
        val actionLabel =
            when (displayed) {
                is InboxSyncBannerState.AuthRequired -> {
                    stringResource(R.string.inbox_sync_banner_reconnect)
                }

                is InboxSyncBannerState.SyncError, InboxSyncBannerState.Offline -> {
                    stringResource(
                        if (isRefreshing) R.string.drawer_sync_syncing else R.string.thread_retry,
                    )
                }

                InboxSyncBannerState.None -> {
                    ""
                }
            }
        val actionEnabled = displayed is InboxSyncBannerState.AuthRequired || !isRefreshing
        val onAction: () -> Unit =
            when (displayed) {
                is InboxSyncBannerState.AuthRequired -> ({ onReconnectAccount(displayed.accountId) })
                is InboxSyncBannerState.SyncError, InboxSyncBannerState.Offline -> onRetry
                InboxSyncBannerState.None -> ({})
            }

        Surface(
            color = containerColor,
            shape = StationeryIconBadgeShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs, top = 4.dp, bottom = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                    colors = ButtonDefaults.textButtonColors(contentColor = actionColor),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/**
 * Isolates [MailboxViewModel.hasDrawerAttention] collection inside the menu button so
 * background sync ticks never recompose [DockedMailboxSearchBar].
 */
@Composable
private fun DrawerMenuIconWithBadge(
    hasAttentionFlow: StateFlow<Boolean>,
) {
    val hasAttention by hasAttentionFlow.collectAsStateWithLifecycle()
    Box(contentAlignment = Alignment.Center) {
        Icon(
            imageVector = Icons.Outlined.Menu,
            contentDescription = stringResource(R.string.inbox_cd_open_drawer),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasAttention) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                        .border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = CircleShape,
                        ),
            )
        }
    }
}

@Composable
private fun DockedMailboxSearchBar(
    placeholder: String,
    filterActive: Boolean,
    activeAccount: Account?,
    activeAccountAvatarUrl: String?,
    isUnifiedScope: Boolean,
    currentScope: ThreadScope,
    quickSwitchTargets: List<QuickSwitchTarget>,
    quickSwitcherState: QuickAccountSwitcherState,
    quickSwitchGestureEnabled: Boolean,
    haptics: top.xihale.puremail.ui.haptics.PureMailHaptics,
    hasDrawerAttention: StateFlow<Boolean>,
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenFilters: () -> Unit,
    onOpenAccountMenu: () -> Unit,
    onSelectScope: (ThreadScope) -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    horizontal = OpenMailboxSpacing.lg,
                    vertical = OpenMailboxSpacing.sm,
                ),
    ) {
        Surface(
            onClick = onOpenSearch,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(56.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = OpenMailboxSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    DrawerMenuIconWithBadge(hasAttentionFlow = hasDrawerAttention)
                }

                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(horizontal = OpenMailboxSpacing.xs),
                )

                val filterContainerColor by animateColorAsState(
                    targetValue =
                        if (filterActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            Color.Transparent
                        },
                    animationSpec = PureMailMotion.fastEffectsSpec(),
                    label = "filterButtonContainer",
                )
                val filterContentColor by animateColorAsState(
                    targetValue =
                        if (filterActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    animationSpec = PureMailMotion.fastEffectsSpec(),
                    label = "filterButtonContent",
                )
                IconButton(
                    onClick = onOpenFilters,
                    colors =
                        IconButtonDefaults.iconButtonColors(
                            containerColor = filterContainerColor,
                            contentColor = filterContentColor,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FilterList,
                        contentDescription = stringResource(R.string.inbox_cd_filter_conversations),
                    )
                }

                QuickSwitchAccountAvatarButton(
                    activeAccount = activeAccount,
                    activeAccountAvatarUrl = activeAccountAvatarUrl,
                    isUnifiedScope = isUnifiedScope,
                    targets = quickSwitchTargets,
                    currentScope = currentScope,
                    switcherState = quickSwitcherState,
                    haptics = haptics,
                    onOpenAccountMenu = onOpenAccountMenu,
                    onSelectScope = onSelectScope,
                    gestureEnabled = quickSwitchGestureEnabled,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        modifier = modifier,
        title = {
            Text(
                text = pluralStringResource(R.plurals.inbox_selected_count, selectedCount, selectedCount),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        navigationIcon = {
            IconButton(onClick = onClearSelection) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.inbox_cd_cancel_selection))
            }
        },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Outlined.SelectAll, contentDescription = stringResource(R.string.inbox_cd_select_all))
            }
        },
        colors =
            TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
    )
}

private data class ActiveFilterChipItem(
    val key: String,
    val label: String,
    val accountColorArgb: Long? = null,
    val onRemove: () -> Unit,
)

@Composable
internal fun ActiveFiltersBar(
    criteria: FilterCriteria,
    scope: ThreadScope,
    accounts: List<Account>,
    onUpdateCriteria: (FilterCriteria) -> Unit,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scopedCriteria = remember(criteria, scope) { criteria.scopedFor(scope) }
    val unreadLabel = stringResource(R.string.filter_unread)
    val flaggedLabel = stringResource(R.string.filter_flagged)
    val toMeLabel = stringResource(R.string.filter_to_me)
    val ccMeLabel = stringResource(R.string.filter_cc_me)
    val attachmentsLabel = stringResource(R.string.filter_attachments)
    val datePreset = remember(scopedCriteria.since) { inferDatePreset(scopedCriteria.since) }
    val dateLabel =
        if (datePreset != DateRangePreset.ANY) {
            stringResource(datePreset.labelRes)
        } else {
            null
        }
    val chips =
        remember(
            criteria,
            scopedCriteria,
            accounts,
            unreadLabel,
            flaggedLabel,
            toMeLabel,
            ccMeLabel,
            attachmentsLabel,
            dateLabel,
            onUpdateCriteria,
        ) {
            buildList {
                if (scopedCriteria.unread) {
                    add(
                        ActiveFilterChipItem(
                            key = "unread",
                            label = unreadLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(unread = false)) },
                        ),
                    )
                }
                if (scopedCriteria.flagged) {
                    add(
                        ActiveFilterChipItem(
                            key = "flagged",
                            label = flaggedLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(flagged = false)) },
                        ),
                    )
                }
                if (scopedCriteria.toMe) {
                    add(
                        ActiveFilterChipItem(
                            key = "to_me",
                            label = toMeLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(toMe = false)) },
                        ),
                    )
                }
                if (scopedCriteria.ccMe) {
                    add(
                        ActiveFilterChipItem(
                            key = "cc_me",
                            label = ccMeLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(ccMe = false)) },
                        ),
                    )
                }
                if (scopedCriteria.withAttachment) {
                    add(
                        ActiveFilterChipItem(
                            key = "attachments",
                            label = attachmentsLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(withAttachment = false)) },
                        ),
                    )
                }
                if (dateLabel != null) {
                    add(
                        ActiveFilterChipItem(
                            key = "date",
                            label = dateLabel,
                            onRemove = { onUpdateCriteria(criteria.copy(since = null)) },
                        ),
                    )
                }
                if (scopedCriteria.accountIds.isNotEmpty()) {
                    accounts
                        .filter { it.id in scopedCriteria.accountIds }
                        .forEach { account ->
                            add(
                                ActiveFilterChipItem(
                                    key = "account_${account.id}",
                                    label = account.displayName.ifBlank { account.email },
                                    accountColorArgb = account.color,
                                    onRemove = {
                                        onUpdateCriteria(
                                            criteria.copy(accountIds = criteria.accountIds.filterNot { it == account.id }),
                                        )
                                    },
                                ),
                            )
                        }
                }
            }
        }
    if (chips.isEmpty()) return

    val chipColors =
        InputChipDefaults.inputChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip ->
            key(chip.key) {
                InputChip(
                    selected = true,
                    onClick = chip.onRemove,
                    label = { Text(chip.label) },
                    leadingIcon =
                        chip.accountColorArgb?.let { colorArgb ->
                            {
                                val dotColor = remember(colorArgb) { accountColorFromArgb(colorArgb) }
                                Box(
                                    modifier =
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                )
                            }
                        },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.inbox_cd_remove_filter, chip.label),
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    shape = CircleShape,
                    border = null,
                    colors = chipColors,
                )
            }
        }
        if (chips.size > 1) {
            StationeryIconButton(
                onClick = onClearFilters,
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(R.string.inbox_clear_filters),
                iconSize = 18.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun moveUndoMessage(
    resources: Resources,
    destination: Destination,
    count: Int,
): String =
    when (destination) {
        Destination.Archive -> {
            if (count == 1) {
                resources.getString(R.string.inbox_undo_archived)
            } else {
                resources.getQuantityString(R.plurals.inbox_undo_archived_count, count, count)
            }
        }

        Destination.Trash -> {
            if (count == 1) {
                resources.getString(R.string.inbox_undo_moved_to_trash)
            } else {
                resources.getQuantityString(R.plurals.inbox_undo_moved_to_trash_count, count, count)
            }
        }

        Destination.Inbox -> {
            if (count == 1) {
                resources.getString(R.string.inbox_undo_moved_to_inbox)
            } else {
                resources.getQuantityString(R.plurals.inbox_undo_moved_to_inbox_count, count, count)
            }
        }

        Destination.Junk -> {
            if (count == 1) {
                resources.getString(R.string.inbox_undo_moved_to_junk)
            } else {
                resources.getQuantityString(R.plurals.inbox_undo_moved_to_junk_count, count, count)
            }
        }

        is Destination.Mailbox -> {
            if (count == 1) {
                resources.getString(R.string.inbox_undo_moved)
            } else {
                resources.getQuantityString(R.plurals.inbox_undo_moved_count, count, count)
            }
        }
    }

private data class RoleMoveOption(
    val key: String,
    val role: MailboxRole,
    val destination: Destination,
)

private val MULTI_ACCOUNT_ROLE_OPTIONS =
    listOf(
        RoleMoveOption("role_inbox", MailboxRole.INBOX, Destination.Inbox),
        RoleMoveOption("role_archive", MailboxRole.ARCHIVE, Destination.Archive),
        RoleMoveOption("role_junk", MailboxRole.JUNK, Destination.Junk),
        RoleMoveOption("role_trash", MailboxRole.TRASH, Destination.Trash),
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveToMailboxSheet(
    mailboxes: List<Mailbox>,
    onSelectDestination: (Destination) -> Unit,
    onDismiss: () -> Unit,
    isMultiAccount: Boolean = false,
    onCreateMailboxAndMove: (suspend (name: String, parentMailboxId: String?) -> Result<Unit>)? = null,
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = rememberStationerySheetState(skipPartiallyExpanded = false),
        animateOnDismissRequest = false,
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.inbox_move_to_folder),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier.padding(
                        horizontal = OpenMailboxSpacing.xl,
                        vertical = OpenMailboxSpacing.sm,
                    ),
            )
            if (isMultiAccount) {
                Text(
                    text = stringResource(R.string.inbox_move_multi_account_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier.padding(
                            start = OpenMailboxSpacing.xl,
                            end = OpenMailboxSpacing.xl,
                            bottom = OpenMailboxSpacing.sm,
                        ),
                )
            }
            if (!isMultiAccount && mailboxes.isEmpty() && onCreateMailboxAndMove == null) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = OpenMailboxSpacing.xl,
                                vertical = OpenMailboxSpacing.xxl,
                            ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = stringResource(R.string.inbox_move_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding =
                        PaddingValues(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            top = OpenMailboxSpacing.xs,
                            bottom = OpenMailboxSpacing.xl,
                        ),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!isMultiAccount && onCreateMailboxAndMove != null) {
                        item(key = "create_new_folder", contentType = "create_new_folder") {
                            MoveDestinationRow(
                                label = stringResource(R.string.folder_new_action),
                                icon = Icons.Outlined.Add,
                                labelColor = MaterialTheme.colorScheme.primary,
                                onClick = { showCreateDialog = true },
                            )
                        }
                    }
                    if (isMultiAccount) {
                        items(
                            items = MULTI_ACCOUNT_ROLE_OPTIONS,
                            key = { it.key },
                            contentType = { "move_role" },
                        ) { option ->
                            MoveDestinationRow(
                                label = mailboxRoleDisplayName(option.role).orEmpty(),
                                icon = mailboxIconFor(option.role),
                                onClick = { onSelectDestination(option.destination) },
                            )
                        }
                    } else {
                        items(
                            items = mailboxes,
                            key = { it.id },
                            contentType = { "move_mailbox" },
                        ) { mailbox ->
                            MoveDestinationRow(
                                label = mailboxDisplayName(mailbox),
                                icon = mailboxIconFor(mailbox.role),
                                onClick = { onSelectDestination(Destination.Mailbox(mailbox.id)) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog && !isMultiAccount && onCreateMailboxAndMove != null) {
        CreateFolderDialog(
            parentCandidates = mailboxes,
            confirmLabelRes = R.string.folder_action_create_and_move,
            onConfirm = { name, parentId ->
                onCreateMailboxAndMove(name, parentId)
            },
            onDismiss = { showCreateDialog = false },
        )
    }
}

@Composable
private fun MoveDestinationRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    labelColor: Color = Color.Unspecified,
) {
    Surface(
        onClick = onClick,
        shape = StationeryInputShape,
        color = thingsSheetItemContainerColor(),
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            leadingContent = {
                Icon(
                    imageVector = icon,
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
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThreadAttachmentsSheet(
    thread: ThreadSummary,
    onSelectAttachment: (ThreadAttachmentPreview) -> Unit,
    onDismiss: () -> Unit,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = rememberStationerySheetState(skipPartiallyExpanded = false),
        animateOnDismissRequest = false,
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
        ) {
            Column(
                modifier =
                    Modifier.padding(
                        horizontal = OpenMailboxSpacing.xl,
                        vertical = OpenMailboxSpacing.sm,
                    ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_attachments_sheet_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val subject = thread.latest.subject?.takeIf { it.isNotBlank() }
                if (subject != null) {
                    Text(
                        text = subject,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            LazyColumn(
                contentPadding =
                    PaddingValues(
                        start = OpenMailboxSpacing.lg,
                        end = OpenMailboxSpacing.lg,
                        top = OpenMailboxSpacing.xs,
                        bottom = OpenMailboxSpacing.xl,
                    ),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(
                    items = thread.attachments,
                    key = { "${it.emailId}_${it.index}_${it.filename}" },
                    contentType = { "thread_attachment" },
                ) { attachment ->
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
                    val meta =
                        remember(display.typeTag, attachment.size) {
                            listOfNotNull(
                                display.typeTag,
                                attachment.size.takeIf { it > 0.0 }?.let(::formatFileSize),
                            ).joinToString(" · ")
                        }
                    SheetPaperItem(
                        onClick = { onSelectAttachment(attachment) },
                        enabled = attachment.emailId.isNotBlank(),
                    ) {
                        ListItem(
                            supportingContent =
                                if (meta.isNotBlank()) {
                                    {
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    null
                                },
                            leadingContent = {
                                Icon(
                                    imageVector = icon,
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
                                text = attachment.filename.ifBlank { fallbackTitle },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFallbackDraftRow(
    draft: LocalFallbackDraft,
    onOpen: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recipientsSummary =
        remember(draft.to, draft.cc, draft.bcc) {
            (draft.to + draft.cc + draft.bcc).joinToString(", ") { it.name?.takeIf(String::isNotBlank) ?: it.email }
        }
    val previewLine =
        remember(draft.body, recipientsSummary) {
            draft.body
                .trim()
                .lineSequence()
                .firstOrNull()
                ?.take(80)
                ?.takeIf { it.isNotBlank() }
                ?: recipientsSummary
        }
    Surface(
        onClick = onOpen,
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.xs),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    Text(
                        text = stringResource(R.string.compose_status_saved_locally),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                    if (recipientsSummary.isNotBlank()) {
                        Text(
                            text = "· $recipientsSummary",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = draft.subject.ifBlank { stringResource(R.string.compose_local_draft_no_subject) },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (previewLine.isNotBlank()) {
                    Text(
                        text = previewLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onDiscard) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.compose_discard_draft),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SheetPaperItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = StationeryInputShape,
        color = thingsSheetItemContainerColor(),
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
        content = content,
    )
}

/**
 * Guards automatic pagination so collapsed initial pages (e.g., 50 raw threads collapsed into
 * 5 or fewer burst bundles that fit in the viewport) do not trigger immediate over-fetch loops
 * before the user scrolls or fills the viewport.
 */
internal fun shouldTriggerLoadMore(
    totalItemsCount: Int,
    lastVisibleIndex: Int?,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    canScrollForward: Boolean,
    canScrollBackward: Boolean,
    hasUserScrolled: Boolean,
    prefetchThreshold: Int = 5,
): Boolean {
    if (totalItemsCount <= 0 || lastVisibleIndex == null) return false
    val fillsViewport = canScrollForward || canScrollBackward
    val hasScrolled =
        hasUserScrolled ||
            firstVisibleIndex > 0 ||
            firstVisibleScrollOffset > 0 ||
            canScrollBackward
    if (!fillsViewport || !hasScrolled) return false
    val effectiveThreshold = prefetchThreshold.coerceAtMost((totalItemsCount - 1).coerceAtLeast(1))
    return lastVisibleIndex >= totalItemsCount - effectiveThreshold
}
