package com.soluce.openmailbox.feature.inbox

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.Mailbox
import com.soluce.openmailbox.core.ThreadScope
import com.soluce.openmailbox.data.FilterCriteria
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.feature.filters.FiltersSheet
import com.soluce.openmailbox.feature.mailboxes.MailboxesDrawerContent
import com.soluce.openmailbox.feature.remind.RemindSheet
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.theme.accountColorFromArgb
import com.soluce.openmailbox.ui.components.AccountAvatar
import com.soluce.openmailbox.ui.components.EmptyState
import com.soluce.openmailbox.ui.components.ExpressiveLoadingIndicator
import com.soluce.openmailbox.ui.components.FullScreenExpressiveLoading
import com.soluce.openmailbox.ui.components.displayLabel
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
    val syncStates by viewModel.syncStates.collectAsStateWithLifecycle()
    val authRequiredIds by viewModel.authRequiredAccountIds.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val activeUndo by viewModel.activeUndo.collectAsStateWithLifecycle()
    val showCategories by viewModel.showCategories.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val pullToRefreshState = rememberPullToRefreshState()

    BackHandler(enabled = uiState.isSelectionMode) {
        viewModel.clearSelection()
    }
    BackHandler(enabled = drawerState.isOpen) {
        coroutineScope.launch { drawerState.close() }
    }

    val fabExpanded by remember {
        derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 40 }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 5
        }
    }

    LaunchedEffect(shouldLoadMore, uiState.nextCursor) {
        if (shouldLoadMore && uiState.nextCursor != null) {
            viewModel.loadMore()
        }
    }

    // Undo snackbar integration
    LaunchedEffect(activeUndo?.id) {
        val entry = activeUndo ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = entry.message,
            actionLabel = entry.actionLabel,
            duration = SnackbarDuration.Short,
        )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoLastAction()
            SnackbarResult.Dismissed -> viewModel.dismissUndo()
        }
    }

    // Error snackbar
    LaunchedEffect(uiState.errorMessage) {
        val msg = uiState.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
        viewModel.clearError()
    }

    val accountById = remember(accounts) { accounts.associateBy { it.id } }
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
        drawerContent = {
            MailboxesDrawerContent(
                accounts = accounts,
                mailboxes = mailboxes,
                selectedScope = uiState.scope,
                syncStates = syncStates,
                authRequiredAccountIds = authRequiredIds,
                collapsedAccountIds = settings.collapsedIds,
                onSelectScope = { scope ->
                    viewModel.selectScope(scope)
                    coroutineScope.launch { drawerState.close() }
                },
                onToggleAccountCollapsed = viewModel::toggleAccountCollapsed,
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
                        onSelectAll = viewModel::selectAll,
                    )
                } else {
                    DockedMailboxSearchBar(
                        placeholder = when (val scope = uiState.scope) {
                            is ThreadScope.Unified -> "Search mail"
                            is ThreadScope.Mailbox -> "Search ${currentMailbox?.name ?: "mailbox"}"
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
                    ExtendedFloatingActionButton(
                        onClick = { onOpenCompose(activeAccount?.id) },
                        expanded = fabExpanded,
                        shape = MaterialTheme.shapes.medium,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "Compose",
                            )
                        },
                        text = { Text("Compose") },
                    )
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
                        MailboxCategoryRow(
                            selected = uiState.selectedCategory,
                            onSelect = viewModel::selectCategory,
                            unreadCategories = uiState.unreadCategories,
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
                        onRefresh = viewModel::refresh,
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
                                FullScreenExpressiveLoading(message = "Loading conversations…")
                            }
                            uiState.threads.isEmpty() -> {
                                EmptyState(
                                    icon = Icons.Outlined.Inbox,
                                    title = if (settings.filterEnabled) "No matching conversations" else "All caught up",
                                    subtitle = if (settings.filterEnabled) {
                                        "Try adjusting or clearing your active filters."
                                    } else {
                                        "Pull down to check for new messages."
                                    },
                                    actionLabel = if (settings.filterEnabled) "Clear filters" else null,
                                    onAction = if (settings.filterEnabled) viewModel::clearFilter else null,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            else -> {
                                LazyColumn(
                                    state = listState,
                                    contentPadding = PaddingValues(
                                        top = OpenMailboxSpacing.xs,
                                        bottom = 96.dp,
                                    ),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    itemsIndexed(
                                        items = uiState.threads,
                                        key = { _, it -> it.key },
                                        contentType = { _, _ -> "thread" },
                                    ) { index, thread ->
                                        val isSelected = thread.key in uiState.selectedThreadKeys
                                        val dotColor = if (uiState.scope is ThreadScope.Unified && accounts.size > 1) {
                                            accountById[thread.accountId]?.let { accountColorFromArgb(it.color) }
                                        } else {
                                            null
                                        }
                                        Column(modifier = Modifier.animateItem()) {
                                            ThreadRow(
                                                thread = thread,
                                                isSelected = isSelected,
                                                isSelectionMode = uiState.isSelectionMode,
                                                accountDotColor = dotColor,
                                                showContactPicture = settings.contactPictures,
                                                timeFormat = settings.timeFormat,
                                                swipeLeftAction = settings.swipeLeft,
                                                swipeRightAction = settings.swipeRight,
                                                hapticsEnabled = settings.hapticsEnabled,
                                                onClick = {
                                                    if (uiState.isSelectionMode) {
                                                        viewModel.toggleSelection(thread.key)
                                                    } else {
                                                        onOpenThread(thread.threadId, thread.mailboxId)
                                                    }
                                                },
                                                onLongClick = { viewModel.toggleSelection(thread.key) },
                                                onToggleFlag = { viewModel.toggleFlag(thread) },
                                                onSwipeAction = { action ->
                                                    viewModel.performSwipeAction(thread, action)
                                                },
                                            )
                                            if (index < uiState.threads.lastIndex) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(start = 72.dp, end = 16.dp),
                                                    thickness = 0.5.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                                                )
                                            }
                                        }
                                    }

                                    if (uiState.isLoadingMore) {
                                        item(key = "loading_more", contentType = "loading_more") {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(OpenMailboxSpacing.lg),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                ExpressiveLoadingIndicator(size = 32.dp)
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
                        .navigationBarsPadding()
                        .padding(bottom = OpenMailboxSpacing.lg),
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
                        IconButton(onClick = viewModel::batchArchive) {
                            Icon(Icons.Outlined.Archive, contentDescription = "Archive")
                        }
                        IconButton(onClick = viewModel::batchDelete) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete")
                        }
                        IconButton(onClick = { viewModel.batchMarkRead(markRead = anyUnread) }) {
                            Icon(
                                imageVector = if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                                contentDescription = if (anyUnread) "Mark read" else "Mark unread",
                            )
                        }
                        IconButton(onClick = viewModel::batchToggleFlag) {
                            Icon(Icons.Outlined.StarOutline, contentDescription = "Toggle flag")
                        }
                        IconButton(onClick = viewModel::openMoveSheetForSelection) {
                            Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = "Move")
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
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                        contentDescription = "Open mailboxes drawer",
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
                        contentDescription = "Filter conversations",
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
) {
    TopAppBar(
        title = {
            Text(
                text = "$selectedCount selected",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        navigationIcon = {
            IconButton(onClick = onClearSelection) {
                Icon(Icons.Outlined.Close, contentDescription = "Cancel selection")
            }
        },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Outlined.SelectAll, contentDescription = "Select all")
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
    val labels = remember(criteria, accounts) {
        buildList {
            if (criteria.unread) add("Unread")
            if (criteria.flagged) add("Flagged")
            if (criteria.toMe) add("To Me")
            if (criteria.ccMe) add("CC Me")
            if (criteria.withAttachment) add("Attachments")
            if (criteria.since != null) add("Recent")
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
                    contentDescription = "Clear filters",
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onClearFilters),
                )
            },
            shape = MaterialTheme.shapes.extraSmall,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MailboxCategoryRow(
    selected: Category,
    onSelect: (Category) -> Unit,
    unreadCategories: Set<Category>,
    categories: List<Category> = Category.entries,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = OpenMailboxSpacing.lg),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(
            items = categories,
            key = { _, category -> category.name },
            contentType = { _, _ -> "category_chip" },
        ) { index, category ->
            val isSelected = category == selected
            val hasUnread = category in unreadCategories && !isSelected
            val shapes = when {
                categories.size <= 1 -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                index == categories.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }

            ToggleButton(
                checked = isSelected,
                onCheckedChange = { checked -> if (checked) onSelect(category) },
                shapes = shapes,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(
                    text = category.displayLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasUnread) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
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
                text = "Move to folder",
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
