package top.xihale.puremail.feature.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.cleanPreviewSnippet
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveCenteredRowContainer
import top.xihale.puremail.ui.components.AdaptiveReaderMaxWidth
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ErrorState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.InlineErrorBanner
import top.xihale.puremail.ui.components.rememberSyncedTextFieldState
import top.xihale.puremail.ui.components.resolveInboxListDensityMetrics
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.History
import top.xihale.puremail.ui.icons.SearchOff
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.ui.motion.PureMailMotion

private val SearchCardShape = RoundedCornerShape(16.dp)

/**
 * Full-screen hybrid local FTS5 + on-demand IMAP server search screen with
 * structured filter chips, match highlighting, and persisted search history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onBack: () -> Unit,
    onOpenThread: (threadId: String, mailboxId: String, queue: ThreadNavQueue) -> Unit,
    modifier: Modifier = Modifier,
    initialScope: SearchScope = SearchScope.AllMail,
    viewModel: SearchViewModel =
        viewModel(
            factory = SearchViewModel.factory(mailRepository, settingsRepository, initialScope),
        ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val contactSuggestions by viewModel.contactSuggestions.collectAsStateWithLifecycle()
    val queryFieldState = rememberSyncedTextFieldState(uiState.query, viewModel::onQueryChange)

    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var showFiltersSheet by remember { mutableStateOf(false) }

    val accountColorById =
        remember(accounts) {
            accounts.associate { it.id to accountColorFromArgb(it.color) }
        }

    LaunchedEffect(Unit) {
        if (viewModel.consumeInitialFocusRequest()) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    if (showFiltersSheet) {
        SearchFiltersBottomSheet(
            initialScope = uiState.scope,
            initialAccountId = uiState.scopeToAccountId,
            initialFilters = uiState.filters,
            accounts = accounts,
            mailboxes = mailboxes,
            contactSuggestions = contactSuggestions,
            onContactQueryChange = viewModel::onContactSuggestionQueryChange,
            onClearContactSuggestions = viewModel::clearContactSuggestions,
            onDismiss = {
                viewModel.clearContactSuggestions()
                showFiltersSheet = false
            },
            onReset = {
                viewModel.clearContactSuggestions()
                viewModel.resetSearchFilters()
                showFiltersSheet = false
            },
            onApply = { scope, accountId, from, to, hasAttachment, isUnread, isStarred, afterDate, beforeDate ->
                viewModel.clearContactSuggestions()
                viewModel.applySearchFilters(
                    scope = scope,
                    accountId = accountId,
                    from = from,
                    to = to,
                    hasAttachment = hasAttachment,
                    isUnread = isUnread,
                    isStarred = isStarred,
                    afterDate = afterDate,
                    beforeDate = beforeDate,
                )
                showFiltersSheet = false
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            AdaptiveCenteredRowContainer(maxWidth = AdaptiveReaderMaxWidth) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(top = OpenMailboxSpacing.sm, bottom = OpenMailboxSpacing.xs),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = thingsPaperBorder(),
                        shadowElevation = thingsPaperShadowElevation(),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = OpenMailboxSpacing.lg)
                                .height(56.dp),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = OpenMailboxSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = stringResource(R.string.search_back),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .padding(horizontal = OpenMailboxSpacing.xs),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (uiState.query.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.search_placeholder),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val queryKeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
                                BasicTextField(
                                    state = queryFieldState,
                                    textStyle =
                                        MaterialTheme.typography.bodyLarge.copy(
                                            color = MaterialTheme.colorScheme.onSurface,
                                        ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = queryKeyboardOptions,
                                    onKeyboardAction = { performDefaultAction ->
                                        when (queryKeyboardOptions.imeAction) {
                                            ImeAction.Search -> {
                                                focusManager.clearFocus()
                                                viewModel.submitQuery()
                                            }

                                            else -> {
                                                performDefaultAction()
                                            }
                                        }
                                    },
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .focusRequester(focusRequester),
                                )
                            }
                            if (uiState.query.isNotEmpty()) {
                                IconButton(onClick = viewModel::clearQuery) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.search_clear),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            SearchFiltersIconButton(
                                activeFilterCount = uiState.activeFilterCount,
                                onClick = {
                                    focusManager.clearFocus()
                                    showFiltersSheet = true
                                },
                            )
                        }
                    }

                    if (uiState.activeFilterCount > 0) {
                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
                        ActiveSearchFiltersStrip(
                            scope = uiState.scope,
                            scopeToAccountId = uiState.scopeToAccountId,
                            filters = uiState.filters,
                            accounts = accounts,
                            mailboxes = mailboxes,
                            onClearScope = viewModel::clearScope,
                            onClearFrom = { viewModel.setFromFilter(null) },
                            onClearTo = { viewModel.setToFilter(null) },
                            onClearDate = { viewModel.setDateRange(null, null) },
                            onToggleHasAttachment = viewModel::toggleHasAttachment,
                            onToggleUnread = viewModel::toggleUnread,
                            onToggleStarred = viewModel::toggleStarred,
                        )
                    }
                }
            }
        },
        modifier = modifier,
    ) { innerPadding ->
        AdaptiveCenteredBox(
            maxWidth = AdaptiveReaderMaxWidth,
            modifier = Modifier.padding(innerPadding),
        ) {
            val resolvedError =
                uiState.errorMessageResId?.let { stringResource(it) }
                    ?: uiState.errorMessage?.takeIf { it.isNotBlank() }

            when (uiState.phase) {
                SearchPhase.IDLE -> {
                    if (uiState.recentQueries.isEmpty()) {
                        EmptyState(
                            icon = Icons.Outlined.Search,
                            title = stringResource(R.string.search_empty_title),
                            subtitle = stringResource(R.string.search_empty_subtitle),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        val reduceMotion = LocalReduceMotion.current
                        LazyColumn(
                            contentPadding =
                                PaddingValues(
                                    start = OpenMailboxSpacing.lg,
                                    end = OpenMailboxSpacing.lg,
                                    top = OpenMailboxSpacing.sm,
                                    bottom = OpenMailboxSpacing.xl,
                                ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "recent_header", contentType = "recent_header") {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = OpenMailboxSpacing.xs),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(R.string.search_recent_header),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(
                                        onClick = viewModel::clearRecentQueries,
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.search_clear_history),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                            items(
                                items = uiState.recentQueries,
                                key = { "recent_$it" },
                                contentType = { "recent_query" },
                            ) { recent ->
                                Surface(
                                    shape = SearchCardShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = thingsPaperBorder(),
                                    shadowElevation = thingsPaperShadowElevation(),
                                    modifier =
                                        Modifier
                                            .then(if (reduceMotion) Modifier else Modifier.animateItem())
                                            .fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 52.dp)
                                                .clickable { viewModel.submitQuery(recent) }
                                                .padding(
                                                    start = OpenMailboxSpacing.lg,
                                                    end = OpenMailboxSpacing.xs,
                                                    top = OpenMailboxSpacing.xs,
                                                    bottom = OpenMailboxSpacing.xs,
                                                ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.History,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                                        Text(
                                            text = recent,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = { viewModel.removeRecentQuery(recent) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = stringResource(R.string.search_remove_recent),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                SearchPhase.DEBOUNCING -> {
                    Box(modifier = Modifier.fillMaxSize())
                }

                SearchPhase.LOADING_INITIAL -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ExpressiveLoadingIndicator(size = 44.dp, contained = true)
                    }
                }

                SearchPhase.EMPTY -> {
                    if (uiState.completedQuery == uiState.query.trim()) {
                        LazyColumn(
                            contentPadding =
                                PaddingValues(
                                    horizontal = OpenMailboxSpacing.lg,
                                    vertical = OpenMailboxSpacing.lg,
                                ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            if (!uiState.isSearchingRemote) {
                                item(key = "no_results_empty", contentType = "no_results_empty") {
                                    EmptyState(
                                        icon = Icons.Outlined.SearchOff,
                                        title = stringResource(R.string.search_no_results_title),
                                        subtitle = stringResource(R.string.search_no_results_subtitle, uiState.query),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = OpenMailboxSpacing.lg),
                                    )
                                }
                            }
                            item(key = "remote_search_empty_card", contentType = "remote_search_card") {
                                SearchOnServerCard(
                                    uiState = uiState,
                                    onSearchOnServer = viewModel::searchOnServer,
                                )
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize())
                    }
                }

                SearchPhase.REFRESHING,
                SearchPhase.RESULTS,
                SearchPhase.ERROR,
                -> {
                    if (uiState.phase == SearchPhase.ERROR && uiState.results.isEmpty() && resolvedError != null) {
                        ErrorState(
                            title = stringResource(R.string.search_error_title),
                            message = resolvedError,
                            onRetry = { viewModel.submitQuery() },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        val showAccountDot = accounts.size > 1
                        val reduceMotion = LocalReduceMotion.current
                        val resultFadeSpec = PureMailMotion.fastEffectsSpec<Float>()
                        val highlightTerms = uiState.filters.freeTerms
                        Column(modifier = Modifier.fillMaxSize()) {
                            AnimatedVisibility(
                                visible = uiState.phase == SearchPhase.REFRESHING,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            AnimatedVisibility(
                                visible = resolvedError != null,
                                enter = PureMailMotion.expandEnter(),
                                exit = PureMailMotion.shrinkExit(),
                            ) {
                                InlineErrorBanner(
                                    message = resolvedError.orEmpty(),
                                    onRetry = { viewModel.submitQuery() },
                                    onDismiss = viewModel::clearError,
                                    modifier =
                                        Modifier.padding(
                                            horizontal = OpenMailboxSpacing.lg,
                                            vertical = OpenMailboxSpacing.xs,
                                        ),
                                )
                            }
                            LazyColumn(
                                contentPadding =
                                    PaddingValues(
                                        start = OpenMailboxSpacing.lg,
                                        end = OpenMailboxSpacing.lg,
                                        top = OpenMailboxSpacing.sm,
                                        bottom = OpenMailboxSpacing.xl,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                            ) {
                                items(
                                    items = uiState.results,
                                    key = { "${it.mailboxId}:${it.email.id}" },
                                    contentType = { "search_hit" },
                                ) { hit ->
                                    val dotColor =
                                        if (showAccountDot) {
                                            accountColorById[hit.email.accountId]
                                        } else {
                                            null
                                        }
                                    SearchHitRow(
                                        hit = hit,
                                        highlightTerms = highlightTerms,
                                        accountDotColor = dotColor,
                                        showContactPicture = settings.contactPictures,
                                        timeFormat = settings.timeFormat,
                                        density = settings.inboxDensity,
                                        previewLines = settings.previewLines,
                                        onClick = {
                                            focusManager.clearFocus()
                                            viewModel.recordRecentQuery(uiState.query)
                                            val focusSingleMessage = !settings.conversationView
                                            val queue =
                                                ThreadNavQueue.fromItems(
                                                    items =
                                                        uiState.results.map {
                                                            ThreadQueueItem(
                                                                threadId = it.email.threadId,
                                                                mailboxId = it.mailboxId,
                                                                focusedEmailId = if (focusSingleMessage) it.email.id else null,
                                                            )
                                                        },
                                                    selectedThreadId = hit.email.threadId,
                                                    selectedMailboxId = hit.mailboxId,
                                                    selectedFocusedEmailId = if (focusSingleMessage) hit.email.id else null,
                                                )
                                            onOpenThread(hit.email.threadId, hit.mailboxId, queue)
                                        },
                                        modifier =
                                            if (reduceMotion) {
                                                Modifier
                                            } else {
                                                Modifier.animateItem(
                                                    fadeInSpec = resultFadeSpec,
                                                    placementSpec = null,
                                                    fadeOutSpec = resultFadeSpec,
                                                )
                                            },
                                    )
                                }
                                item(key = "remote_search_card", contentType = "remote_search_card") {
                                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                                    SearchOnServerCard(
                                        uiState = uiState,
                                        onSearchOnServer = viewModel::searchOnServer,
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

@Composable
private fun SearchFiltersIconButton(
    activeFilterCount: Int,
    onClick: () -> Unit,
) {
    val contentDesc =
        if (activeFilterCount > 0) {
            pluralStringResource(
                R.plurals.search_filters_button_active_cd,
                activeFilterCount,
                activeFilterCount,
            )
        } else {
            stringResource(R.string.search_filters_button_cd)
        }
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .size(48.dp)
                .semantics { contentDescription = contentDesc }
                .testTag("search_filters_button"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(36.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (activeFilterCount > 0) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                androidx.compose.ui.graphics.Color.Transparent
                            },
                        ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint =
                        if (activeFilterCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
            if (activeFilterCount > 0) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 4.dp)
                            .testTag("search_filters_badge"),
                ) {
                    Text(
                        text = activeFilterCount.toString(),
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = MaterialTheme.colorScheme.onPrimary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private data class ActiveFilterChipItem(
    val key: String,
    val label: String,
    val onRemove: () -> Unit,
)

@Composable
private fun ActiveSearchFiltersStrip(
    scope: SearchScope,
    scopeToAccountId: String?,
    filters: ParsedSearchFilters,
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    onClearScope: () -> Unit,
    onClearFrom: () -> Unit,
    onClearTo: () -> Unit,
    onClearDate: () -> Unit,
    onToggleHasAttachment: () -> Unit,
    onToggleUnread: () -> Unit,
    onToggleStarred: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val scopeChipLabel =
        when {
            scope != SearchScope.AllMail -> {
                resolveScopeDisplayLabel(scope, mailboxes)
            }

            scopeToAccountId != null -> {
                val account = accounts.firstOrNull { it.id == scopeToAccountId }
                account?.displayName?.takeIf { it.isNotBlank() } ?: account?.email
            }

            else -> {
                null
            }
        }
    val fromChipLabel = filters.from?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.search_filter_from_value, it) }
    val toChipLabel = filters.to?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.search_filter_to_value, it) }
    val dateChipLabel =
        if (filters.hasDateFilter) {
            formatSearchDateFilterLabel(
                afterDate = SearchQueryHelper.parseIsoDate(filters.afterDate),
                beforeDate = SearchQueryHelper.parseIsoDate(filters.beforeDate),
                locale = locale,
            )
        } else {
            null
        }
    val attachmentLabel = if (filters.hasAttachment) stringResource(R.string.search_has_attachment) else null
    val unreadLabel = if (filters.isUnread) stringResource(R.string.search_filter_unread) else null
    val starredLabel =
        if (filters.isStarred && scope != SearchScope.UnifiedStarred) {
            stringResource(R.string.search_filters_flag_starred)
        } else {
            null
        }

    val activeItems =
        buildList {
            if (scopeChipLabel != null) {
                add(ActiveFilterChipItem(key = "active_scope", label = scopeChipLabel, onRemove = onClearScope))
            }
            if (fromChipLabel != null) {
                add(ActiveFilterChipItem(key = "active_from", label = fromChipLabel, onRemove = onClearFrom))
            }
            if (toChipLabel != null) {
                add(ActiveFilterChipItem(key = "active_to", label = toChipLabel, onRemove = onClearTo))
            }
            if (dateChipLabel != null) {
                add(ActiveFilterChipItem(key = "active_date", label = dateChipLabel, onRemove = onClearDate))
            }
            if (attachmentLabel != null) {
                add(ActiveFilterChipItem(key = "active_attachment", label = attachmentLabel, onRemove = onToggleHasAttachment))
            }
            if (unreadLabel != null) {
                add(ActiveFilterChipItem(key = "active_unread", label = unreadLabel, onRemove = onToggleUnread))
            }
            if (starredLabel != null) {
                add(ActiveFilterChipItem(key = "active_starred", label = starredLabel, onRemove = onToggleStarred))
            }
        }

    if (activeItems.isEmpty()) return

    val chipColors =
        InputChipDefaults.inputChipColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            trailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )

    LazyRow(
        contentPadding = PaddingValues(horizontal = OpenMailboxSpacing.lg),
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("search_active_filters_strip"),
    ) {
        items(items = activeItems, key = { it.key }) { item ->
            val removeDescription = stringResource(R.string.search_filter_remove_cd, item.label)
            InputChip(
                selected = true,
                onClick = item.onRemove,
                label = {
                    Text(
                        text = item.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                },
                shape = CircleShape,
                border = null,
                colors = chipColors,
                modifier = Modifier.semantics { contentDescription = removeDescription },
            )
        }
    }
}

@Composable
private fun SearchOnServerCard(
    uiState: SearchUiState,
    onSearchOnServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasError =
        uiState.remoteErrorResId != null ||
            uiState.remoteFailedAccounts.isNotEmpty()

    val subtitleText =
        when {
            uiState.isSearchingRemote -> {
                stringResource(R.string.search_remote_searching)
            }

            uiState.remoteErrorResId != null -> {
                stringResource(uiState.remoteErrorResId)
            }

            uiState.remoteFailedAccounts.isNotEmpty() -> {
                stringResource(
                    R.string.search_remote_partial_failure,
                    uiState.remoteFailedAccounts.joinToString(", "),
                )
            }

            uiState.remoteSearchDone && uiState.remoteFetchedCount > 0 -> {
                pluralStringResource(
                    R.plurals.search_remote_found_count,
                    uiState.remoteFetchedCount,
                    uiState.remoteFetchedCount,
                )
            }

            uiState.remoteSearchDone -> {
                stringResource(R.string.search_remote_none_found)
            }

            else -> {
                stringResource(R.string.search_remote_subtitle)
            }
        }

    val badgeContainer =
        if (hasError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        }
    val badgeTint =
        if (hasError) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        }

    Surface(
        shape = SearchCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(badgeContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (hasError) Icons.Rounded.ErrorOutline else Icons.Rounded.CloudSync,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.search_remote_title),
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (hasError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            if (uiState.isSearchingRemote) {
                ExpressiveLoadingIndicator(size = 32.dp, contained = false)
            } else {
                Button(
                    onClick = onSearchOnServer,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (hasError) R.string.search_remote_retry else R.string.search_remote_action,
                            ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SearchHitRow(
    hit: SearchHit,
    highlightTerms: List<String>,
    accountDotColor: androidx.compose.ui.graphics.Color?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    density: InboxDensity = InboxDensity.DEFAULT,
    previewLines: Int = SettingsRepository.DEFAULT_PREVIEW_LINES,
) {
    val email = hit.email
    val isUnread = !email.isSeen
    val densityMetrics = resolveInboxListDensityMetrics(density = density, previewLines = previewLines)
    val unknownLabel = stringResource(R.string.inbox_unknown_sender)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val is24HourSystem = LocalIs24HourClock.current
    val senderName =
        remember(email.from, unknownLabel) {
            primarySenderLabel(email.from, unknownLabel = unknownLabel)
        }
    val senderEmail = remember(email.from) { primarySenderEmail(email.from) }
    val subject = email.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.search_no_subject)
    val preview = remember(email.preview) { cleanPreviewSnippet(email.preview) }
    val timestamp =
        remember(email.receivedAt, timeFormat, is24HourSystem, yesterdayLabel) {
            formatThreadTimestamp(
                epochMillis = email.receivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightedSender =
        remember(senderName, highlightTerms, highlightBg, highlightFg) {
            highlightQuery(senderName, highlightTerms, highlightBg, highlightFg)
        }
    val highlightedSubject =
        remember(subject, highlightTerms, highlightBg, highlightFg) {
            highlightQuery(subject, highlightTerms, highlightBg, highlightFg)
        }
    val highlightedPreview =
        remember(preview, highlightTerms, highlightBg, highlightFg) {
            if (preview.isNotBlank()) highlightQuery(preview, highlightTerms, highlightBg, highlightFg) else null
        }

    Surface(
        shape = SearchCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = densityMetrics.verticalPadding),
            verticalAlignment = Alignment.Top,
        ) {
            AccountAvatar(
                name = senderName,
                email = senderEmail,
                size = densityMetrics.avatarSize,
                accountDotColor = accountDotColor,
                showContactPicture = showContactPicture,
            )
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
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = highlightedSender,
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
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.80f)
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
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
                Text(
                    text = highlightedSubject,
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
                )
                val visiblePreview = highlightedPreview?.takeIf { densityMetrics.showPreview }
                if (visiblePreview != null || email.hasAttachment) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                    ) {
                        if (visiblePreview != null) {
                            Text(
                                text = visiblePreview,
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
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                                    },
                                maxLines = densityMetrics.previewLines,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        if (email.hasAttachment) {
                            Icon(
                                imageVector = Icons.Outlined.AttachFile,
                                contentDescription = stringResource(R.string.search_has_attachment),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun highlightQuery(
    text: String,
    terms: List<String>,
    background: androidx.compose.ui.graphics.Color,
    foreground: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString(text)
    val normalizedTerms =
        terms
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    if (normalizedTerms.isEmpty()) return AnnotatedString(text)

    val rawSpans = mutableListOf<IntRange>()
    for (term in normalizedTerms) {
        var cursor = 0
        while (cursor < text.length) {
            val match = text.indexOf(term, startIndex = cursor, ignoreCase = true)
            if (match < 0) break
            rawSpans += match until (match + term.length)
            cursor = match + term.length
        }
    }
    if (rawSpans.isEmpty()) return AnnotatedString(text)

    rawSpans.sortWith(compareBy<IntRange> { it.first }.thenBy { it.last })
    val mergedSpans = mutableListOf<Pair<Int, Int>>()
    var currentStart = rawSpans[0].first
    var currentEndExclusive = rawSpans[0].last + 1
    for (i in 1 until rawSpans.size) {
        val nextStart = rawSpans[i].first
        val nextEndExclusive = rawSpans[i].last + 1
        if (nextStart <= currentEndExclusive) {
            if (nextEndExclusive > currentEndExclusive) {
                currentEndExclusive = nextEndExclusive
            }
        } else {
            mergedSpans += currentStart to currentEndExclusive
            currentStart = nextStart
            currentEndExclusive = nextEndExclusive
        }
    }
    mergedSpans += currentStart to currentEndExclusive

    return buildAnnotatedString {
        var cursor = 0
        for ((start, endExclusive) in mergedSpans) {
            if (start > cursor) {
                append(text, cursor, start)
            }
            withStyle(
                SpanStyle(
                    background = background,
                    color = foreground,
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                append(text, start, endExclusive)
            }
            cursor = endExclusive
        }
        if (cursor < text.length) {
            append(text, cursor, text.length)
        }
    }
}
