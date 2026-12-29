package top.xihale.puremail.feature.inbox

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.core.resolveEffectiveRule
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.segmentedItemShape
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ErrorState
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.ui.components.resolveInboxListDensityMetrics
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Archive
import top.xihale.puremail.ui.icons.Compress
import top.xihale.puremail.ui.icons.MarkEmailRead
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Restore
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.util.UserFacingError
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

@Immutable
sealed interface DigestLoadState {
    data object Loading : DigestLoadState

    data class Loaded(
        val bundle: InboxListItem.BurstBundle?,
    ) : DigestLoadState

    data class Error(
        val error: UserFacingError,
    ) : DigestLoadState
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeDigestLoadState(
    mailRepository: MailRepository,
    accountId: String,
    mailboxId: String,
    streamKey: String,
    bundleId: String,
    category: Category? = null,
    memberThreadIds: List<String> = emptyList(),
    fallbackStreamLabel: String = "",
    fallbackWindowStart: Double = 0.0,
    fallbackWindowEnd: Double = 0.0,
    retryTriggers: Flow<Int> = flowOf(0),
): Flow<DigestLoadState> =
    retryTriggers.flatMapLatest {
        mailRepository
            .observeBurstBundle(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                bundleId = bundleId,
                category = category,
                memberThreadIds = memberThreadIds,
                fallbackStreamLabel = fallbackStreamLabel,
                fallbackWindowStart = fallbackWindowStart,
                fallbackWindowEnd = fallbackWindowEnd,
            ).map<InboxListItem.BurstBundle?, DigestLoadState> { DigestLoadState.Loaded(it) }
            .onStart { emit(DigestLoadState.Loading) }
            .catch { err ->
                emit(
                    DigestLoadState.Error(
                        UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                    ),
                )
            }
    }

internal fun shouldShowDigestOverflowMenu(streamKey: String): Boolean = streamKey.isNotBlank()

internal fun resolveDigestSubtitle(
    loadState: DigestLoadState,
    windowText: String,
    hasTimeWindow: Boolean,
    loadingLabel: String,
    unreadCount: Int,
    memberCount: Int,
    formatUnread: (windowText: String, unreadCount: Int) -> String,
    formatAllRead: (windowText: String, totalCount: Int) -> String,
): String =
    when (loadState) {
        DigestLoadState.Loading -> {
            if (hasTimeWindow) windowText else loadingLabel
        }

        is DigestLoadState.Error -> {
            if (hasTimeWindow) windowText else ""
        }

        is DigestLoadState.Loaded -> {
            when {
                unreadCount > 0 -> formatUnread(windowText, unreadCount)
                memberCount > 0 -> formatAllRead(windowText, memberCount)
                hasTimeWindow -> windowText
                else -> ""
            }
        }
    }

private const val DIGEST_SKELETON_ROW_COUNT = 4

/**
 * In single-pane mode ([showBackButton] = true), [BurstDigestScreen] owns undo snackbar display.
 * In two-pane mode ([showBackButton] = false), [MailboxScreen] owns the single [UndoSnackbarEffect].
 */
internal fun shouldShowDigestUndoSnackbar(showBackButton: Boolean): Boolean = showBackButton

/**
 * Dedicated Unified Digest Reader for a virtual burst bundle.
 * Adapts the Things 3 × PureMail paper-on-tray surface hierarchy:
 * calm header with TopAppBar batch actions and overflow menu,
 * and a segmented lazy card list showing every underlying thread.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BurstDigestScreen(
    accountId: String,
    mailboxId: String,
    streamKey: String,
    bundleId: String,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onOpenThread: (threadId: String, mailboxId: String, queue: ThreadNavQueue) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialStreamLabel: String = "",
    initialWindowStart: Double = 0.0,
    initialWindowEnd: Double = 0.0,
    category: Category? = null,
    showBackButton: Boolean = true,
    showCloseButton: Boolean = false,
    initialMemberThreadIds: List<String> = emptyList(),
    onBundleDissolved: () -> Unit = onBack,
    viewModel: BurstDigestViewModel =
        viewModel(
            key =
                BurstDigestViewModel.viewModelKey(
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                    bundleId = bundleId,
                    category = category,
                ),
            factory =
                BurstDigestViewModel.factory(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                    bundleId = bundleId,
                    category = category,
                    initialStreamLabel = initialStreamLabel,
                    initialWindowStart = initialWindowStart,
                    initialWindowEnd = initialWindowEnd,
                    initialMemberThreadIds = initialMemberThreadIds,
                ),
        ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val snackbarHostState = remember { SnackbarHostState() }

    val loadState = uiState.loadState
    val memberThreads = uiState.memberThreads
    val streamLabel = uiState.streamLabel
    val windowStart = uiState.windowStart
    val windowEnd = uiState.windowEnd
    val unreadCount = uiState.unreadCount
    val hasStreamControls = uiState.hasStreamControls
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showCadenceSheet by remember { mutableStateOf(false) }
    var pendingArchiveConfirmation by remember { mutableStateOf(false) }

    UndoSnackbarEffect(
        activeUndoFlow = viewModel.activeUndo,
        snackbarHostState = snackbarHostState,
        onUndo = viewModel::undoLastAction,
        onDismiss = viewModel::dismissUndo,
        enabled = shouldShowDigestUndoSnackbar(showBackButton),
    )

    val focusSingleMessage = !settings.conversationView
    val queueItems =
        remember(memberThreads, focusSingleMessage) {
            memberThreads.map {
                ThreadQueueItem(
                    threadId = it.threadId,
                    mailboxId = it.mailboxId,
                    focusedEmailId = if (focusSingleMessage) it.latest.id else null,
                )
            }
        }
    val retryLabel = stringResource(R.string.error_action_retry)

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                BurstDigestEvent.Dismiss -> {
                    onBack()
                }

                BurstDigestEvent.BundleDissolved -> {
                    onBundleDissolved()
                }

                BurstDigestEvent.HapticConfirm -> {
                    haptics.confirm()
                }

                BurstDigestEvent.HapticSegmentTick -> {
                    haptics.segmentTick()
                }

                is BurstDigestEvent.ShowSnackbarRes -> {
                    val message =
                        if (event.formatArg != null) {
                            resources.getString(event.messageRes, event.formatArg)
                        } else {
                            resources.getString(event.messageRes)
                        }
                    snackbarHostState.showSnackbar(
                        message = message,
                        duration = SnackbarDuration.Short,
                    )
                }

                is BurstDigestEvent.ShowError -> {
                    val retryAction = event.retryAction
                    val result =
                        snackbarHostState.showSnackbar(
                            message = event.error.resolve(resources),
                            actionLabel = if (retryAction != null) retryLabel else null,
                            duration = if (retryAction != null) SnackbarDuration.Long else SnackbarDuration.Short,
                        )
                    if (result == SnackbarResult.ActionPerformed && retryAction != null) {
                        viewModel.retry(retryAction)
                    }
                }
            }
        }
    }
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val loadingSubtitleLabel = stringResource(R.string.burst_digest_loading_subtitle)
    val hasTimeWindow = windowStart > 0.0 || windowEnd > 0.0
    val is24HourSystem = LocalIs24HourClock.current
    val windowText =
        remember(windowStart, windowEnd, settings.timeFormat, is24HourSystem, yesterdayLabel, hasTimeWindow) {
            if (hasTimeWindow) {
                formatTimeWindow(
                    windowStartMillis = windowStart,
                    windowEndMillis = windowEnd,
                    timeFormat = settings.timeFormat,
                    is24HourSystem = is24HourSystem,
                    yesterdayLabel = yesterdayLabel,
                )
            } else {
                ""
            }
        }
    val subtitleText =
        resolveDigestSubtitle(
            loadState = loadState,
            windowText = windowText,
            hasTimeWindow = hasTimeWindow,
            loadingLabel = loadingSubtitleLabel,
            unreadCount = unreadCount,
            memberCount = memberThreads.size,
            formatUnread = { window, count ->
                resources.getQuantityString(R.plurals.burst_digest_subtitle_unread, count, window, count)
            },
            formatAllRead = { window, count ->
                resources.getQuantityString(R.plurals.burst_digest_subtitle_all_read, count, window, count)
            },
        )
    val archiveUndoMessage = pluralStringResource(R.plurals.inbox_undo_archived_count, memberThreads.size, memberThreads.size)
    val unbundleUndoMessage = stringResource(R.string.burst_undo_unbundled)

    val onMarkAllRead: () -> Unit = {
        if (unreadCount > 0) {
            val undoMessage =
                if (unreadCount == 1) {
                    resources.getString(R.string.inbox_undo_marked_read)
                } else {
                    resources.getString(R.string.inbox_undo_marked_read_count, unreadCount)
                }
            viewModel.markAllRead(undoMessage = undoMessage)
        }
    }

    val onArchiveBundle: () -> Unit = {
        if (memberThreads.isNotEmpty()) {
            if (settings.confirmBeforeArchiving) {
                pendingArchiveConfirmation = true
            } else {
                viewModel.archiveBundle(
                    undoMessage = archiveUndoMessage,
                    showBackButton = showBackButton,
                )
            }
        }
    }

    val openCadenceSheet: () -> Unit = {
        showCadenceSheet = true
        viewModel.refreshStreamRules()
    }

    val onUnbundle: () -> Unit = {
        viewModel.unbundle(undoMessage = unbundleUndoMessage)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.settings_back),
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
                                    contentDescription = stringResource(R.string.burst_digest_cd_close),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                },
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = streamLabel,
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.3).sp,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitleText.isNotEmpty()) {
                            Text(
                                text = subtitleText,
                                style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onMarkAllRead,
                        enabled = unreadCount > 0,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MarkEmailRead,
                            contentDescription = stringResource(R.string.burst_action_mark_all_read),
                        )
                    }
                    IconButton(
                        onClick = onArchiveBundle,
                        enabled = memberThreads.isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Archive,
                            contentDescription = stringResource(R.string.burst_action_archive_bundle),
                        )
                    }
                    if (hasStreamControls) {
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.burst_cd_more_options),
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.burst_action_unbundle)) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.Restore, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onUnbundle()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.burst_action_delivery_cadence)) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.Tune, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        openCadenceSheet()
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        when (val currentState = loadState) {
            DigestLoadState.Loading -> {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    contentPadding = PaddingValues(top = OpenMailboxSpacing.sm, bottom = 32.dp),
                ) {
                    item(key = "digest_loading", contentType = "digest_loading") {
                        DigestLoadingSkeletonCard()
                    }
                }
            }

            is DigestLoadState.Error -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(
                                horizontal = OpenMailboxSpacing.lg,
                                vertical = OpenMailboxSpacing.xl,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = StationeryTileShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = thingsPaperBorder(),
                        shadowElevation = thingsPaperShadowElevation(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ErrorState(
                            title = stringResource(R.string.burst_digest_error_title),
                            message = currentState.error.resolve(resources),
                            retryLabel = retryLabel,
                            onRetry = {
                                haptics.segmentTick()
                                viewModel.retryLoad()
                            },
                            secondaryActionLabel =
                                if (showBackButton) {
                                    stringResource(R.string.thread_go_back)
                                } else {
                                    null
                                },
                            onSecondaryAction = if (showBackButton) onBack else null,
                        )
                    }
                }
            }

            is DigestLoadState.Loaded -> {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    contentPadding = PaddingValues(top = OpenMailboxSpacing.sm, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
                ) {
                    if (!uiState.isLoading && memberThreads.isEmpty()) {
                        item(key = "digest_empty", contentType = "digest_empty") {
                            EmptyState(
                                icon = Icons.Rounded.Compress,
                                title = stringResource(R.string.burst_digest_empty_title),
                                subtitle = stringResource(R.string.burst_digest_empty_subtitle),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(top = 48.dp),
                            )
                        }
                    } else if (memberThreads.isNotEmpty()) {
                        burstDigestThreadItems(
                            memberThreads = memberThreads,
                            queueItems = queueItems,
                            timeFormat = settings.timeFormat,
                            density = settings.inboxDensity,
                            previewLines = settings.previewLines,
                            onOpenThread = onOpenThread,
                            focusSingleMessage = focusSingleMessage,
                        )
                    }
                }
            }
        }
    }

    if (pendingArchiveConfirmation && memberThreads.isNotEmpty()) {
        val count = memberThreads.size
        val titleRes =
            if (settings.conversationView) {
                R.plurals.confirm_action_archive_count_title
            } else {
                R.plurals.confirm_action_archive_messages_count_title
            }
        val messageRes =
            if (settings.conversationView) {
                R.plurals.confirm_action_archive_count_message
            } else {
                R.plurals.confirm_action_archive_messages_count_message
            }
        ConfirmDialog(
            title = pluralStringResource(titleRes, count, count),
            message = pluralStringResource(messageRes, count, count),
            confirmLabel = stringResource(R.string.confirm_action_archive_button),
            icon = Icons.Outlined.Archive,
            isDestructive = false,
            onConfirm = {
                pendingArchiveConfirmation = false
                viewModel.archiveBundle(
                    undoMessage = archiveUndoMessage,
                    showBackButton = showBackButton,
                )
            },
            onDismiss = { pendingArchiveConfirmation = false },
        )
    }

    if (showCadenceSheet && hasStreamControls) {
        DeliveryCadenceSheet(
            streamLabel = streamLabel,
            currentCadence = uiState.currentCadence,
            onSelectCadence = { mode ->
                showCadenceSheet = false
                viewModel.saveCadence(mode)
            },
            onDismiss = { showCadenceSheet = false },
        )
    }
}

internal fun resolveBurstDigestCadence(
    accountId: String,
    streamKey: String,
    rules: List<StreamRule>,
): DeliveryMode =
    rules
        .resolveEffectiveRule(
            accountId = accountId,
            scopeKind = StreamScopeKind.STREAM,
            scopeValue = streamKey,
        )?.deliveryMode
        ?: DeliveryMode.BURST_COALESCED

internal sealed interface BurstDigestActionOutcome {
    data class Success(
        val confirmed: Boolean = true,
        val digestAutoEnabled: Boolean = false,
    ) : BurstDigestActionOutcome

    data class Failure(
        val error: UserFacingError,
    ) : BurstDigestActionOutcome
}

internal object BurstDigestActions {
    suspend fun archiveBundle(
        mailRepository: MailRepository,
        memberThreads: List<ThreadSummary>,
        archiveUndoMessage: String,
        showBackButton: Boolean,
        onConfirmHaptic: () -> Unit,
        onBack: () -> Unit,
        onClearThreads: () -> Unit,
        conversationView: Boolean = true,
    ): BurstDigestActionOutcome {
        if (memberThreads.isEmpty()) return BurstDigestActionOutcome.Success(confirmed = false)
        return runSuspendCatching {
            if (conversationView) {
                mailRepository.moveThreadsWithUndo(
                    threads = memberThreads,
                    destination = Destination.Archive,
                    undoMessage = archiveUndoMessage,
                )
            } else {
                val byMailbox =
                    memberThreads.groupBy(
                        keySelector = { it.mailboxId },
                        valueTransform = { it.latest.id },
                    )
                if (byMailbox.size == 1) {
                    val (fromMailboxId, emailIds) = byMailbox.entries.first()
                    mailRepository.moveEmailsWithUndo(
                        emailIds = emailIds.distinct(),
                        fromMailboxId = fromMailboxId,
                        destination = Destination.Archive,
                        undoMessage = archiveUndoMessage,
                    )
                } else {
                    mailRepository.moveEmailGroupsWithUndo(
                        emailIdsByMailbox = byMailbox.mapValues { (_, ids) -> ids.distinct() },
                        destination = Destination.Archive,
                        undoMessage = archiveUndoMessage,
                    )
                }
            }
        }.fold(
            onSuccess = {
                onConfirmHaptic()
                if (showBackButton) {
                    onBack()
                } else {
                    onClearThreads()
                }
                BurstDigestActionOutcome.Success()
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_archive),
                )
            },
        )
    }

    suspend fun saveCadence(
        mailRepository: MailRepository,
        settingsRepository: SettingsRepository,
        accountId: String,
        streamKey: String,
        deliveryMode: DeliveryMode,
        onConfirmHaptic: () -> Unit,
        onBundleDissolved: () -> Unit,
    ): BurstDigestActionOutcome =
        runSuspendCatching {
            mailRepository.setStreamRule(
                accountId = accountId.takeIf { it.isNotBlank() },
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = deliveryMode,
            )
            if (deliveryMode == DeliveryMode.SCHEDULED_DIGEST &&
                !settingsRepository.settings.value.notificationDigestEnabled
            ) {
                settingsRepository.setNotificationDigestEnabled(true)
                true
            } else {
                false
            }
        }.fold(
            onSuccess = { digestAutoEnabled ->
                onConfirmHaptic()
                if (deliveryMode == DeliveryMode.INSTANT) {
                    onBundleDissolved()
                }
                BurstDigestActionOutcome.Success(digestAutoEnabled = digestAutoEnabled)
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_update_cadence),
                )
            },
        )

    suspend fun unbundle(
        mailRepository: MailRepository,
        settingsRepository: SettingsRepository,
        accountId: String,
        mailboxId: String,
        streamKey: String,
        undoMessage: String,
        onSegmentHaptic: () -> Unit,
        onBundleDissolved: () -> Unit,
    ): BurstDigestActionOutcome =
        runSuspendCatching {
            settingsRepository.unbundleBurst(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
            )
            mailRepository.undoManager.enqueue(
                message = undoMessage,
                onUndo = {
                    settingsRepository.rebundleBurst(
                        accountId = accountId,
                        mailboxId = mailboxId,
                        streamKey = streamKey,
                    )
                },
            )
        }.fold(
            onSuccess = {
                onSegmentHaptic()
                onBundleDissolved()
                BurstDigestActionOutcome.Success()
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.burst_error_unbundle),
                )
            },
        )
}

internal fun LazyListScope.burstDigestThreadItems(
    memberThreads: List<ThreadSummary>,
    queueItems: List<ThreadQueueItem>,
    timeFormat: TimeFormatPreference,
    onOpenThread: (threadId: String, mailboxId: String, queue: ThreadNavQueue) -> Unit,
    focusSingleMessage: Boolean = false,
    density: InboxDensity = InboxDensity.DEFAULT,
    previewLines: Int = SettingsRepository.DEFAULT_PREVIEW_LINES,
) {
    itemsIndexed(
        items = memberThreads,
        key = { _, thread -> "digest_thread_${thread.key}" },
        contentType = { _, _ -> "digest_thread" },
    ) { index, thread ->
        val selectedFocusedEmailId = if (focusSingleMessage) thread.latest.id else null
        val onRowClick =
            remember(thread.threadId, thread.mailboxId, selectedFocusedEmailId, queueItems, onOpenThread) {
                {
                    val queue =
                        ThreadNavQueue.fromItems(
                            items = queueItems,
                            selectedThreadId = thread.threadId,
                            selectedMailboxId = thread.mailboxId,
                            selectedFocusedEmailId = selectedFocusedEmailId,
                        )
                    onOpenThread(thread.threadId, thread.mailboxId, queue)
                }
            }
        Surface(
            shape = segmentedItemShape(index, memberThreads.size),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg),
        ) {
            DigestThreadRow(
                thread = thread,
                timeFormat = timeFormat,
                density = density,
                previewLines = previewLines,
                onClick = onRowClick,
            )
        }
    }
}

@Composable
private fun DigestLoadingSkeletonCard() {
    val reduceMotion = LocalReduceMotion.current
    val placeholderAlpha =
        if (reduceMotion) {
            0.72f
        } else {
            val transition = rememberInfiniteTransition(label = "digestSkeleton")
            transition
                .animateFloat(
                    initialValue = 0.45f,
                    targetValue = 0.92f,
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse,
                        ),
                    label = "digestSkeletonAlpha",
                ).value
        }
    val primaryBarColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = placeholderAlpha)
    val secondaryBarColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = placeholderAlpha)

    SectionCard(itemCount = DIGEST_SKELETON_ROW_COUNT) { index ->
        DigestSkeletonRow(
            index = index,
            primaryBarColor = primaryBarColor,
            secondaryBarColor = secondaryBarColor,
        )
    }
}

@Composable
private fun DigestSkeletonRow(
    index: Int,
    primaryBarColor: Color,
    secondaryBarColor: Color,
) {
    val subjectFraction =
        when (index % 4) {
            0 -> 0.72f
            1 -> 0.62f
            2 -> 0.78f
            else -> 0.58f
        }
    val previewFraction =
        when (index % 4) {
            0 -> 0.90f
            1 -> 0.82f
            2 -> 0.86f
            else -> 0.76f
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .padding(
                    horizontal = OpenMailboxSpacing.lg,
                    vertical = OpenMailboxSpacing.md,
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(secondaryBarColor),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(subjectFraction)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(primaryBarColor),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(previewFraction)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(secondaryBarColor),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier =
                Modifier
                    .width(40.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(secondaryBarColor),
        )
    }
}

@Composable
internal fun DigestThreadRow(
    thread: ThreadSummary,
    timeFormat: TimeFormatPreference,
    onClick: () -> Unit,
    density: InboxDensity = InboxDensity.DEFAULT,
    previewLines: Int = SettingsRepository.DEFAULT_PREVIEW_LINES,
) {
    val isUnread = thread.unreadCount > 0
    val densityMetrics = resolveInboxListDensityMetrics(density = density, previewLines = previewLines)
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val is24HourSystem = LocalIs24HourClock.current
    val timestamp =
        remember(thread.lastReceivedAt, timeFormat, is24HourSystem, yesterdayLabel) {
            formatThreadTimestamp(
                epochMillis = thread.lastReceivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val subject =
        thread.latest.subject?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.inbox_no_subject)
    val preview =
        remember(thread.latest.preview) {
            cleanPreviewSnippet(thread.latest.preview)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = densityMetrics.minRowHeight)
                .clickable(onClick = onClick)
                .padding(
                    horizontal = OpenMailboxSpacing.lg,
                    vertical = densityMetrics.verticalPadding,
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (isUnread) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.Transparent
                        },
                    ),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = subject,
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (densityMetrics.showPreview && preview.isNotBlank()) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = densityMetrics.previewLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = timestamp,
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum",
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                ),
            color =
                if (isUnread) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            maxLines = 1,
        )
    }
}

@Composable
fun DeliveryCadenceSheet(
    streamLabel: String,
    currentCadence: DeliveryMode,
    onSelectCadence: (DeliveryMode) -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.burst_cadence_sheet_title),
                style =
                    MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.burst_cadence_sheet_subtitle, streamLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))

            val options =
                listOf(
                    CadenceOptionUi(
                        cadence = DeliveryMode.INSTANT,
                        title = stringResource(R.string.burst_cadence_instant_title),
                        subtitle = stringResource(R.string.burst_cadence_instant_subtitle),
                        icon = Icons.Rounded.NotificationsActive,
                    ),
                    CadenceOptionUi(
                        cadence = DeliveryMode.BURST_COALESCED,
                        title = stringResource(R.string.burst_cadence_coalesced_title),
                        subtitle = stringResource(R.string.burst_cadence_coalesced_subtitle),
                        icon = Icons.Rounded.Compress,
                    ),
                    CadenceOptionUi(
                        cadence = DeliveryMode.SCHEDULED_DIGEST,
                        title = stringResource(R.string.burst_cadence_digest_title),
                        subtitle = stringResource(R.string.burst_cadence_digest_subtitle),
                        icon = Icons.Rounded.Schedule,
                    ),
                    CadenceOptionUi(
                        cadence = DeliveryMode.SILENT_IN_INBOX,
                        title = stringResource(R.string.burst_cadence_silent_title),
                        subtitle = stringResource(R.string.burst_cadence_silent_subtitle),
                        icon = Icons.Rounded.NotificationsOff,
                    ),
                )

            options.forEach { option ->
                val selected = option.cadence == currentCadence
                Surface(
                    onClick = { dismiss { onSelectCadence(option.cadence) } },
                    shape = StationeryInputShape,
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            thingsSheetItemContainerColor()
                        },
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 64.dp)
                                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(38.dp)
                                    .clip(StationeryIconBadgeShape)
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = option.icon,
                                contentDescription = null,
                                tint =
                                    if (selected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = option.title,
                                style =
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = option.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.inbox_cd_selected),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
        }
    }
}

private data class CadenceOptionUi(
    val cadence: DeliveryMode,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
)
