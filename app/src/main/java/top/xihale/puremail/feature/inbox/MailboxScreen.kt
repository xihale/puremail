package top.xihale.puremail.feature.inbox

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.filters.FiltersSheet
import top.xihale.puremail.feature.mailboxes.MailboxesDrawerContent
import top.xihale.puremail.feature.remind.RemindSheet
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.CategoryButtonGroup
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.displayLabel
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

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
    initialScope: ThreadScope = ThreadScope.Unified,
    onOpenThread: (threadId: String, mailboxId: String) -> Unit,
    onOpenSearch: (mailboxId: String?) -> Unit,
    onOpenCompose: (accountId: String?) -> Unit,
    onAddAccount: () -> Unit,
    onReconnectAccount: (accountId: String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MailboxViewModel = viewModel(
        factory = MailboxViewModel.Factory(mailRepository, settingsRepository, initialScope),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val showCategories by viewModel.showCategories.collectAsStateWithLifecycle()

    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val pullToRefreshState = rememberPullToRefreshState()
    var selectionBackProgress by remember { mutableFloatStateOf(0f) }
    var drawerBackProgress by remember { mutableFloatStateOf(0f) }

    PredictiveBackHandler(enabled = uiState.isSelectionMode) { progress ->
        try {
            progress.collect { backEvent ->
                selectionBackProgress = backEvent.progress
            }
            haptics.segmentTick()
            viewModel.clearSelection()
        } catch (_: CancellationException) {
            // Back gesture cancelled; restore selection chrome cleanly.
        } finally {
            selectionBackProgress = 0f
        }
    }
    PredictiveBackHandler(enabled = drawerState.isOpen) { progress ->
        try {
            progress.collect { backEvent ->
                drawerBackProgress = backEvent.progress
            }
            drawerState.close()
        } catch (_: CancellationException) {
            // Back gesture cancelled; keep drawer open.
        } finally {
            drawerBackProgress = 0f
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 5
        }
    }

    LaunchedEffect(
        shouldLoadMore,
        uiState.nextCursor,
        uiState.isLoadingMore,
        uiState.isLoadingOlderFromServer,
        uiState.hasReachedServerEnd,
    ) {
        if (shouldLoadMore && !uiState.isLoadingMore && !uiState.isLoadingOlderFromServer) {
            if (uiState.nextCursor != null || !uiState.hasReachedServerEnd) {
                viewModel.loadMore()
            }
        }
    }

    UndoSnackbarEffect(
        viewModel = viewModel,
        snackbarHostState = snackbarHostState,
    )

    // Error snackbar
    LaunchedEffect(uiState.errorMessage, uiState.errorMessageRes) {
        val msg = uiState.errorMessage
            ?: uiState.errorMessageRes?.let { resources.getString(it) }
            ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
        viewModel.clearError()
    }

    val accountById = remember(accounts) { accounts.associateBy { it.id } }
    val accountColorById = remember(accounts) {
        accounts.associate { it.id to accountColorFromArgb(it.color) }
    }
    val currentMailbox = remember(uiState.scope, mailboxes) {
        (uiState.scope as? ThreadScope.Mailbox)?.let { scope ->
            mailboxes.firstOrNull { it.id == scope.mailboxId }
        }
    }
    val activeAccount = remember(currentMailbox, accounts, settings.defaultAccountId) {
        currentMailbox?.let { accountById[it.accountId] }
            ?: settings.defaultAccountId?.let { accountById[it] }
            ?: accounts.firstOrNull()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !uiState.isSelectionMode,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(
            alpha = 0.6f * (1f - drawerBackProgress * 0.45f),
        ),
        drawerContent = {
            Box(
                modifier = Modifier.graphicsLayer {
                    val p = drawerBackProgress
                    if (p > 0f) {
                        val s = 1f - p * 0.05f
                        scaleX = s
                        scaleY = s
                        translationX = -p * 48.dp.toPx()
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                },
            ) {
                MailboxDrawerHost(
                    viewModel = viewModel,
                    accounts = accounts,
                    mailboxes = mailboxes,
                    selectedScope = uiState.scope,
                    collapsedAccountIds = settings.collapsedIds,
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
                )
            }
        },
        modifier = modifier,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                if (uiState.isSelectionMode) {
                    SelectionTopBar(
                        selectedCount = uiState.selectedThreadKeys.size,
                        onClearSelection = viewModel::clearSelection,
                        onSelectAll = {
                            haptics.segmentTick()
                            viewModel.selectAll()
                        },
                        modifier = Modifier.graphicsLayer {
                            val p = selectionBackProgress
                            if (p > 0f) {
                                alpha = 1f - p * 0.45f
                                translationY = -p * 12.dp.toPx()
                            }
                        },
                    )
                } else {
                    DockedMailboxSearchBar(
                        placeholder = when (uiState.scope) {
                            is ThreadScope.Unified -> stringResource(R.string.inbox_search_mail)
                            is ThreadScope.Mailbox -> stringResource(
                                R.string.inbox_search_mailbox,
                                currentMailbox?.name ?: stringResource(R.string.inbox_mailbox_fallback),
                            )
                        },
                        filterActive = settings.filterEnabled,
                        activeAccount = activeAccount,
                        showContactPicture = settings.contactPictures,
                        onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                        onOpenSearch = {
                            val mbId = (uiState.scope as? ThreadScope.Mailbox)?.mailboxId
                            onOpenSearch(mbId)
                        },
                        onOpenFilters = viewModel::openFiltersSheet,
                        onOpenAccountMenu = onOpenSettings,
                    )
                }
            },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = !uiState.isSelectionMode,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideInVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it / 2 },
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it / 2 },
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
                        elevation = FloatingActionButtonDefaults.elevation(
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
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showCategories) {
                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                        CategoryButtonGroup(
                            selected = uiState.selectedCategory,
                            onSelect = viewModel::selectCategory,
                            unreadCategories = uiState.unreadCategories,
                            hapticsEnabled = settings.hapticsEnabled,
                        )
                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                    }

                    AnimatedVisibility(
                        visible = settings.filterEnabled,
                        enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        ActiveFiltersBar(
                            criteria = settings.filterCriteria,
                            accounts = accounts,
                            onEditFilters = viewModel::openFiltersSheet,
                            onClearFilters = viewModel::clearFilter,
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
                            PullToRefreshDefaults.LoadingIndicator(
                                state = pullToRefreshState,
                                isRefreshing = uiState.isRefreshing,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        when {
                            uiState.isLoading && uiState.threads.isEmpty() -> {
                                FullScreenExpressiveLoading(message = stringResource(R.string.inbox_loading_conversations))
                            }
                            uiState.threads.isEmpty() -> {
                                EmptyState(
                                    icon = Icons.Outlined.Inbox,
                                    title = stringResource(
                                        if (settings.filterEnabled) {
                                            R.string.inbox_empty_filtered_title
                                        } else {
                                            R.string.inbox_empty_title
                                        },
                                    ),
                                    subtitle = stringResource(
                                        if (settings.filterEnabled) {
                                            R.string.inbox_empty_filtered_subtitle
                                        } else {
                                            R.string.inbox_empty_subtitle
                                        },
                                    ),
                                    actionLabel = if (settings.filterEnabled) {
                                        stringResource(R.string.inbox_clear_filters)
                                    } else {
                                        null
                                    },
                                    onAction = if (settings.filterEnabled) viewModel::clearFilter else null,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            else -> {
                                val showAccountDot = uiState.scope is ThreadScope.Unified && accounts.size > 1
                                val isSelectionMode = uiState.isSelectionMode
                                val archiveUndoMsg = stringResource(R.string.inbox_undo_archived)
                                val deleteUndoMsg = stringResource(R.string.inbox_undo_moved_to_trash)
                                val rowFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                val rowPlacementSpec = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntOffset>()

                                LazyColumn(
                                    state = listState,
                                    contentPadding = PaddingValues(
                                        top = OpenMailboxSpacing.xs,
                                        bottom = 96.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    items(
                                        items = uiState.threads,
                                        key = { it.key },
                                        contentType = { "thread" },
                                    ) { thread ->
                                        val isSelected = thread.key in uiState.selectedThreadKeys
                                        val dotColor = if (showAccountDot) {
                                            accountColorById[thread.accountId]
                                        } else {
                                            null
                                        }
                                        val onRowClick = remember(thread.key, thread.threadId, thread.mailboxId, isSelectionMode) {
                                            {
                                                if (isSelectionMode) {
                                                    viewModel.toggleSelection(thread.key)
                                                } else {
                                                    onOpenThread(thread.threadId, thread.mailboxId)
                                                }
                                            }
                                        }
                                        val onRowLongClick = remember(thread.key) {
                                            { viewModel.toggleSelection(thread.key) }
                                        }
                                        val onRowToggleFlag = remember(thread) {
                                            { viewModel.toggleFlag(thread) }
                                        }
                                        val onRowSwipeAction = remember(thread, archiveUndoMsg, deleteUndoMsg) {
                                            { action: top.xihale.puremail.data.SwipeAction ->
                                                viewModel.performSwipeAction(
                                                    thread = thread,
                                                    action = action,
                                                    archiveUndoMessage = archiveUndoMsg,
                                                    deleteUndoMessage = deleteUndoMsg,
                                                )
                                            }
                                        }
                                        ThreadRow(
                                            thread = thread,
                                            isSelected = isSelected,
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
                                            modifier = Modifier.animateItem(
                                                fadeInSpec = rowFadeSpec,
                                                placementSpec = rowPlacementSpec,
                                                fadeOutSpec = rowFadeSpec,
                                            ),
                                        )
                                    }

                                    if (uiState.isLoadingMore || uiState.isLoadingOlderFromServer) {
                                        item(key = "loading_more", contentType = "loading_more") {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(OpenMailboxSpacing.lg),
                                                horizontalArrangement = Arrangement.spacedBy(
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
                                    } else if (uiState.hasReachedServerEnd && uiState.threads.isNotEmpty()) {
                                        item(key = "load_older_manual", contentType = "load_older_manual") {
                                            Box(
                                                modifier = Modifier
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
                            }
                        }
                    }
                }

                // Multi-select bottom HorizontalFloatingToolbar
                AnimatedVisibility(
                    visible = uiState.isSelectionMode,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideInVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it },
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = OpenMailboxSpacing.lg)
                        .graphicsLayer {
                            val p = selectionBackProgress
                            if (p > 0f) {
                                val s = 1f - p * 0.06f
                                scaleX = s
                                scaleY = s
                                translationY = p * 28.dp.toPx()
                                alpha = 1f - p * 0.5f
                            }
                        },
                ) {
                    val anyUnread = remember(uiState.threads, uiState.selectedThreadKeys) {
                        uiState.threads.any { it.key in uiState.selectedThreadKeys && it.unreadCount > 0 }
                    }
                    HorizontalFloatingToolbar(
                        expanded = true,
                        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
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
                                        resources.getString(R.string.inbox_undo_archived_count, count)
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
                                        resources.getString(R.string.inbox_undo_moved_to_trash_count, count)
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.inbox_action_delete))
                        }
                        IconButton(
                            onClick = {
                                haptics.segmentTick()
                                viewModel.batchMarkRead(markRead = anyUnread)
                            },
                        ) {
                            Icon(
                                imageVector = if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                                contentDescription = stringResource(
                                    if (anyUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread,
                                ),
                            )
                        }
                        IconButton(
                            onClick = {
                                haptics.segmentTick()
                                viewModel.batchToggleFlag()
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
                            Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = stringResource(R.string.inbox_action_move))
                        }
                    }
                }
            }
        }
    }

    if (uiState.showFiltersSheet) {
        FiltersSheet(
            initialCriteria = settings.filterCriteria,
            accounts = accounts,
            onApply = viewModel::applyFilter,
            onReset = viewModel::clearFilter,
            onDismiss = viewModel::dismissFiltersSheet,
        )
    }

    uiState.remindTargetThread?.let { target ->
        RemindSheet(
            hasExistingReminder = target.remindAt != null || target.reminded,
            onSelectRemindAt = viewModel::setReminder,
            onClearReminder = viewModel::clearReminder,
            onDismiss = viewModel::dismissRemindSheet,
        )
    }

    uiState.moveTargetThreads?.let { targets ->
        val targetAccountId = targets.firstOrNull()?.accountId
        val destinationMailboxes = remember(mailboxes, targetAccountId) {
            mailboxes.filter { mb ->
                mb.selectable && (targetAccountId == null || mb.accountId == targetAccountId)
            }
        }
        MoveToMailboxSheet(
            mailboxes = destinationMailboxes,
            onSelectDestination = viewModel::moveTargetsTo,
            onDismiss = viewModel::dismissMoveSheet,
        )
    }
}

/**
 * Isolates [MailboxViewModel.syncStates] and [MailboxViewModel.authRequiredAccountIds]
 * collection inside the drawer scope so background sync ticks never recompose the
 * inbox list or scaffold.
 */
@Composable
private fun MailboxDrawerHost(
    viewModel: MailboxViewModel,
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    selectedScope: ThreadScope,
    collapsedAccountIds: Set<String>,
    onSelectScope: (ThreadScope) -> Unit,
    onReconnectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val syncStates by viewModel.syncStates.collectAsStateWithLifecycle()
    val authRequiredIds by viewModel.authRequiredAccountIds.collectAsStateWithLifecycle()
    MailboxesDrawerContent(
        accounts = accounts,
        mailboxes = mailboxes,
        selectedScope = selectedScope,
        syncStates = syncStates,
        authRequiredAccountIds = authRequiredIds,
        collapsedAccountIds = collapsedAccountIds,
        onSelectScope = onSelectScope,
        onToggleAccountCollapsed = viewModel::toggleAccountCollapsed,
        onReconnectAccount = onReconnectAccount,
        onAddAccount = onAddAccount,
        onOpenSettings = onOpenSettings,
    )
}

/**
 * Isolates [MailboxViewModel.activeUndo] collection so undo snackbar lifecycle changes
 * never recompose [MailboxScreen].
 */
@Composable
private fun UndoSnackbarEffect(
    viewModel: MailboxViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val activeUndo by viewModel.activeUndo.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(activeUndo?.id) {
        val entry = activeUndo ?: return@LaunchedEffect
        val actionLabel = if (entry.actionLabel == "Undo") {
            resources.getString(R.string.inbox_undo)
        } else {
            entry.actionLabel
        }
        val result = snackbarHostState.showSnackbar(
            message = entry.message,
            actionLabel = actionLabel,
            duration = SnackbarDuration.Short,
        )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoLastAction()
            SnackbarResult.Dismissed -> viewModel.dismissUndo()
        }
    }
}

@Composable
private fun DockedMailboxSearchBar(
    placeholder: String,
    filterActive: Boolean,
    activeAccount: Account?,
    showContactPicture: Boolean,
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenFilters: () -> Unit,
    onOpenAccountMenu: () -> Unit,
) {
    Box(
        modifier = Modifier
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
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = OpenMailboxSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = stringResource(R.string.inbox_cd_open_drawer),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = OpenMailboxSpacing.xs),
                )

                IconButton(
                    onClick = onOpenFilters,
                    colors = if (filterActive) {
                        IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FilterList,
                        contentDescription = stringResource(R.string.inbox_cd_filter_conversations),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onOpenAccountMenu),
                    contentAlignment = Alignment.Center,
                ) {
                    AccountAvatar(
                        name = activeAccount?.displayName,
                        email = activeAccount?.email.orEmpty(),
                        size = 32.dp,
                        showContactPicture = showContactPicture,
                    )
                }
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
                text = stringResource(R.string.inbox_selected_count, selectedCount),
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
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    )
}

@Composable
private fun ActiveFiltersBar(
    criteria: FilterCriteria,
    accounts: List<Account>,
    onEditFilters: () -> Unit,
    onClearFilters: () -> Unit,
) {
    val unreadLabel = stringResource(R.string.filter_unread)
    val flaggedLabel = stringResource(R.string.filter_flagged)
    val toMeLabel = stringResource(R.string.filter_to_me)
    val ccMeLabel = stringResource(R.string.filter_cc_me)
    val attachmentsLabel = stringResource(R.string.filter_attachments)
    val recentLabel = stringResource(R.string.inbox_filter_recent)
    val labels = remember(
        criteria,
        accounts,
        unreadLabel,
        flaggedLabel,
        toMeLabel,
        ccMeLabel,
        attachmentsLabel,
        recentLabel,
    ) {
        buildList {
            if (criteria.unread) add(unreadLabel)
            if (criteria.flagged) add(flaggedLabel)
            if (criteria.toMe) add(toMeLabel)
            if (criteria.ccMe) add(ccMeLabel)
            if (criteria.withAttachment) add(attachmentsLabel)
            if (criteria.since != null) add(recentLabel)
            if (criteria.accountIds.isNotEmpty()) {
                val names = accounts
                    .filter { it.id in criteria.accountIds }
                    .map { it.displayName.ifBlank { it.email } }
                if (names.isNotEmpty()) add(names.joinToString(", "))
            }
        }
    }
    if (labels.isEmpty()) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = true,
            onClick = onEditFilters,
            label = { Text(labels.joinToString(" · ")) },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.inbox_clear_filters),
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onClearFilters),
                )
            },
            shape = MaterialTheme.shapes.extraSmall,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveToMailboxSheet(
    mailboxes: List<Mailbox>,
    onSelectDestination: (Destination) -> Unit,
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
                .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.inbox_move_to_folder),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(
                    horizontal = OpenMailboxSpacing.xl,
                    vertical = OpenMailboxSpacing.sm,
                ),
            )
            LazyColumn(
                contentPadding = PaddingValues(
                    start = OpenMailboxSpacing.lg,
                    end = OpenMailboxSpacing.lg,
                    top = OpenMailboxSpacing.xs,
                    bottom = OpenMailboxSpacing.xl,
                ),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(
                    items = mailboxes,
                    key = { it.id },
                    contentType = { "move_mailbox" },
                ) { mailbox ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = mailbox.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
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
                            .clickable { onSelectDestination(Destination.Mailbox(mailbox.id)) },
                    )
                }
            }
        }
    }
}
