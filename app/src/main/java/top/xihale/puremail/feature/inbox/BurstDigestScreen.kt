package top.xihale.puremail.feature.inbox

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.segmentedItemShape
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.UndoSnackbarEffect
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

private sealed interface DigestLoadState {
    data object Loading : DigestLoadState

    data class Loaded(
        val bundle: InboxListItem.BurstBundle?,
    ) : DigestLoadState
}

/**
 * In single-pane mode ([showBackButton] = true), [BurstDigestScreen] owns undo snackbar display.
 * In two-pane mode ([showBackButton] = false), [MailboxScreen] owns the single [UndoSnackbarEffect].
 */
internal fun shouldShowDigestUndoSnackbar(showBackButton: Boolean): Boolean = showBackButton

internal const val BURST_DIGEST_RELOAD_DEBOUNCE_MS = 80L

@OptIn(FlowPreview::class)
internal suspend fun collectBurstDigestMemberChanges(
    mailRepository: MailRepository,
    mailboxId: String,
    memberThreadIds: Set<String>,
    debounceMs: Long = BURST_DIGEST_RELOAD_DEBOUNCE_MS,
    onMembersUpdated: (List<ThreadSummary>) -> Unit,
) {
    mailRepository.mailboxChanges
        .filter { changed -> changed.isEmpty() || mailboxId in changed }
        .debounce(debounceMs)
        .collectLatest {
            if (memberThreadIds.isEmpty()) return@collectLatest
            val page =
                runSuspendCatching {
                    mailRepository.listThreads(
                        scope = ThreadScope.Mailbox(mailboxId),
                        limit = maxOf(100, memberThreadIds.size * 4),
                    )
                }.getOrNull() ?: return@collectLatest
            onMembersUpdated(page.threads.filter { it.threadId in memberThreadIds })
        }
}

internal suspend fun markBurstDigestAllRead(
    mailRepository: MailRepository,
    memberThreads: List<ThreadSummary>,
): Result<List<ThreadSummary>> {
    val targets = memberThreads.filter { it.unreadCount > 0 }.ifEmpty { memberThreads }
    return runSuspendCatching {
        mailRepository.setThreadsKeywords(
            threads = targets,
            add = listOf(Keyword.SEEN),
        )
        memberThreads.map { it.copy(unreadCount = 0) }
    }
}

/**
 * Dedicated Unified Digest Reader for a virtual burst bundle.
 * Adapts the Things 3 × PureMail paper-on-tray surface hierarchy:
 * calm header with TopAppBar batch actions and overflow menu,
 * and a segmented lazy card list showing every underlying thread.
 */
@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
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
    showBackButton: Boolean = true,
    initialMemberThreadIds: List<String> = emptyList(),
) {
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val streamRules by mailRepository.streamRules.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(bundleId) {
        runSuspendCatching { mailRepository.refreshStreamRules() }
    }

    val loadState by remember(mailRepository, accountId, mailboxId, streamKey, bundleId) {
        mailRepository
            .observeBurstBundle(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                bundleId = bundleId,
            ).map<InboxListItem.BurstBundle?, DigestLoadState> { DigestLoadState.Loaded(it) }
    }.collectAsStateWithLifecycle(initialValue = DigestLoadState.Loading)

    val liveBundle = (loadState as? DigestLoadState.Loaded)?.bundle
    val memberThreads = liveBundle?.threads.orEmpty()
    val streamLabel =
        liveBundle?.streamLabel?.takeIf { it.isNotBlank() }
            ?: initialStreamLabel.ifBlank { streamKey }
    val windowStart = liveBundle?.windowStart ?: initialWindowStart
    val windowEnd = liveBundle?.windowEnd ?: initialWindowEnd
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showCadenceSheet by remember { mutableStateOf(false) }
    val hasStreamControls = streamKey.isNotBlank()

    UndoSnackbarEffect(
        activeUndoFlow = mailRepository.undoManager.activeEntry,
        snackbarHostState = snackbarHostState,
        onUndo = {
            coroutineScope.launch {
                runSuspendCatching { mailRepository.undoManager.undo() }
            }
        },
        onDismiss = { mailRepository.undoManager.dismiss() },
        enabled = shouldShowDigestUndoSnackbar(showBackButton),
    )

    val unreadCount = remember(memberThreads) { memberThreads.count { it.unreadCount > 0 } }
    val queueItems =
        remember(memberThreads) {
            memberThreads.map { ThreadQueueItem(threadId = it.threadId, mailboxId = it.mailboxId) }
        }
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val windowText =
        remember(windowStart, windowEnd, settings.timeFormat, yesterdayLabel) {
            formatTimeWindow(
                windowStartMillis = windowStart,
                windowEndMillis = windowEnd,
                timeFormat = settings.timeFormat,
                yesterdayLabel = yesterdayLabel,
            )
        }
    val subtitleText =
        if (unreadCount > 0) {
            pluralStringResource(R.plurals.burst_digest_subtitle_unread, unreadCount, windowText, unreadCount)
        } else {
            pluralStringResource(R.plurals.burst_digest_subtitle_all_read, memberThreads.size, windowText, memberThreads.size)
        }
    val archiveUndoMessage = pluralStringResource(R.plurals.inbox_undo_archived_count, memberThreads.size, memberThreads.size)
    val undoLabel = stringResource(R.string.inbox_undo)
    val retryLabel = stringResource(R.string.error_action_retry)
    val cadenceSavedLabel = stringResource(R.string.burst_cadence_updated)

    suspend fun showErrorSnackbar(
        error: UserFacingError,
        onRetry: (() -> Unit)? = null,
    ) {
        val result =
            snackbarHostState.showSnackbar(
                message = error.resolve(resources),
                actionLabel = if (onRetry != null) retryLabel else null,
                duration = if (onRetry != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        if (result == SnackbarResult.ActionPerformed) {
            onRetry?.invoke()
        }
    }

    lateinit var onMarkAllRead: () -> Unit
    onMarkAllRead = {
        haptics.confirm()
        val targets = memberThreads.filter { it.unreadCount > 0 }.ifEmpty { memberThreads }
        if (targets.isNotEmpty()) {
            val undoMessage =
                if (targets.size == 1) {
                    resources.getString(R.string.inbox_undo_marked_read)
                } else {
                    resources.getString(R.string.inbox_undo_marked_read_count, targets.size)
                }
            coroutineScope.launch {
                runSuspendCatching {
                    mailRepository.setThreadsKeywordsWithUndo(
                        threads = targets,
                        add = listOf(Keyword.SEEN),
                        undoMessage = undoMessage,
                    )
                }.onFailure { err ->
                    showErrorSnackbar(
                        UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                        onRetry = onMarkAllRead,
                    )
                }
            }
        }
    }

    lateinit var onArchiveBundle: () -> Unit
    onArchiveBundle = {
        val targets = memberThreads
        if (targets.isNotEmpty()) {
            coroutineScope.launch {
                val outcome =
                    BurstDigestActions.archiveBundle(
                        mailRepository = mailRepository,
                        memberThreads = targets,
                        archiveUndoMessage = archiveUndoMessage,
                        showBackButton = showBackButton,
                        onConfirmHaptic = { haptics.confirm() },
                        onBack = onBack,
                        onClearThreads = {},
                    )
                if (outcome is BurstDigestActionOutcome.Failure) {
                    showErrorSnackbar(outcome.error, onRetry = onArchiveBundle)
                }
            }
        }
    }

    lateinit var saveCadence: (DeliveryMode) -> Unit
    saveCadence = { mode ->
        coroutineScope.launch {
            val outcome =
                BurstDigestActions.saveCadence(
                    mailRepository = mailRepository,
                    accountId = accountId,
                    streamKey = streamKey,
                    deliveryMode = mode,
                    showBackButton = showBackButton,
                    onConfirmHaptic = { haptics.confirm() },
                    onBack = onBack,
                )
            when (outcome) {
                is BurstDigestActionOutcome.Success -> {
                    if (!(mode == DeliveryMode.INSTANT && showBackButton)) {
                        snackbarHostState.showSnackbar(
                            message = cadenceSavedLabel,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }

                is BurstDigestActionOutcome.Failure -> {
                    showErrorSnackbar(outcome.error, onRetry = { saveCadence(mode) })
                }
            }
        }
    }

    val openCadenceSheet: () -> Unit = {
        showCadenceSheet = true
        coroutineScope.launch {
            runSuspendCatching { mailRepository.refreshStreamRules() }
        }
    }

    val onUnbundle: () -> Unit = {
        haptics.segmentTick()
        coroutineScope.launch {
            settingsRepository.unbundleBurst(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
            )
            onBack()
        }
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
                },
                actions = {
                    IconButton(
                        onClick = onMarkAllRead,
                        enabled = memberThreads.isNotEmpty(),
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
                                text = { Text(stringResource(R.string.burst_action_mark_all_read)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.MarkEmailRead, contentDescription = null)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onMarkAllRead()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.burst_action_archive_bundle)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Archive, contentDescription = null)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onArchiveBundle()
                                },
                            )
                            if (hasStreamControls) {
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
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentPadding = PaddingValues(top = OpenMailboxSpacing.sm, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
        ) {
            if (loadState is DigestLoadState.Loaded && memberThreads.isEmpty()) {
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
                    onOpenThread = onOpenThread,
                )
            }
        }
    }

    if (showCadenceSheet && hasStreamControls) {
        val currentCadence =
            remember(accountId, streamKey, streamRules) {
                resolveBurstDigestCadence(
                    accountId = accountId,
                    streamKey = streamKey,
                    rules = streamRules,
                )
            }
        DeliveryCadenceSheet(
            streamLabel = streamLabel,
            currentCadence = currentCadence,
            onSelectCadence = { mode ->
                showCadenceSheet = false
                saveCadence(mode)
            },
            onDismiss = { showCadenceSheet = false },
        )
    }
}

internal fun resolveBurstDigestCadence(
    accountId: String,
    streamKey: String,
    rules: List<StreamRule>,
): DeliveryMode {
    val normalizedStream = streamKey.trim().lowercase()
    if (normalizedStream.isEmpty()) return DeliveryMode.BURST_COALESCED
    val normalizedAccountId = accountId.trim().takeIf { it.isNotEmpty() }
    var globalMatch: DeliveryMode? = null
    for (rule in rules) {
        if (rule.scopeKind != StreamScopeKind.STREAM) continue
        if (rule.scopeValue.trim().lowercase() != normalizedStream) continue
        when {
            normalizedAccountId != null && rule.accountId == normalizedAccountId -> return rule.deliveryMode
            rule.accountId == null -> globalMatch = rule.deliveryMode
        }
    }
    return globalMatch ?: DeliveryMode.BURST_COALESCED
}

internal sealed interface BurstDigestActionOutcome {
    data class Success(
        val confirmed: Boolean = true,
    ) : BurstDigestActionOutcome

    data class Failure(
        val error: UserFacingError,
    ) : BurstDigestActionOutcome
}

internal object BurstDigestActions {
    suspend fun markAllRead(
        mailRepository: MailRepository,
        memberThreads: List<ThreadSummary>,
        onConfirmHaptic: () -> Unit,
        onUpdateThreads: (List<ThreadSummary>) -> Unit,
    ): BurstDigestActionOutcome {
        if (memberThreads.isEmpty()) return BurstDigestActionOutcome.Success(confirmed = false)
        return markBurstDigestAllRead(mailRepository, memberThreads).fold(
            onSuccess = { updated ->
                onConfirmHaptic()
                onUpdateThreads(updated)
                BurstDigestActionOutcome.Success()
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                )
            },
        )
    }

    suspend fun archiveBundle(
        mailRepository: MailRepository,
        memberThreads: List<ThreadSummary>,
        archiveUndoMessage: String,
        showBackButton: Boolean,
        onConfirmHaptic: () -> Unit,
        onBack: () -> Unit,
        onClearThreads: () -> Unit,
    ): BurstDigestActionOutcome {
        if (memberThreads.isEmpty()) return BurstDigestActionOutcome.Success(confirmed = false)
        return runSuspendCatching {
            mailRepository.moveThreadsWithUndo(
                threads = memberThreads,
                destination = Destination.Archive,
                undoMessage = archiveUndoMessage,
            )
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

    suspend fun undoArchive(
        mailRepository: MailRepository,
        previousThreads: List<ThreadSummary>,
        onConfirmHaptic: () -> Unit,
        onRestoreThreads: (List<ThreadSummary>) -> Unit,
    ): BurstDigestActionOutcome =
        runSuspendCatching {
            mailRepository.undoManager.undo()
        }.fold(
            onSuccess = { undone ->
                if (undone) {
                    onConfirmHaptic()
                    onRestoreThreads(previousThreads)
                }
                BurstDigestActionOutcome.Success(confirmed = undone)
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                )
            },
        )

    suspend fun saveCadence(
        mailRepository: MailRepository,
        accountId: String,
        streamKey: String,
        deliveryMode: DeliveryMode,
        showBackButton: Boolean,
        onConfirmHaptic: () -> Unit,
        onBack: () -> Unit,
    ): BurstDigestActionOutcome =
        runSuspendCatching {
            mailRepository.setStreamRule(
                accountId = accountId.takeIf { it.isNotBlank() },
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = deliveryMode,
            )
        }.fold(
            onSuccess = {
                onConfirmHaptic()
                if (deliveryMode == DeliveryMode.INSTANT && showBackButton) {
                    onBack()
                }
                BurstDigestActionOutcome.Success()
            },
            onFailure = { err ->
                BurstDigestActionOutcome.Failure(
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_update_cadence),
                )
            },
        )
}

internal fun LazyListScope.burstDigestThreadItems(
    memberThreads: List<ThreadSummary>,
    queueItems: List<ThreadQueueItem>,
    timeFormat: TimeFormatPreference,
    onOpenThread: (threadId: String, mailboxId: String, queue: ThreadNavQueue) -> Unit,
) {
    itemsIndexed(
        items = memberThreads,
        key = { _, thread -> "digest_thread_${thread.key}" },
        contentType = { _, _ -> "digest_thread" },
    ) { index, thread ->
        val onRowClick =
            remember(thread.threadId, thread.mailboxId, queueItems, onOpenThread) {
                {
                    val queue =
                        ThreadNavQueue.fromItems(
                            items = queueItems,
                            selectedThreadId = thread.threadId,
                            selectedMailboxId = thread.mailboxId,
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
                onClick = onRowClick,
            )
        }
    }
}

@Composable
private fun DigestThreadRow(
    thread: ThreadSummary,
    timeFormat: TimeFormatPreference,
    onClick: () -> Unit,
) {
    val isUnread = thread.unreadCount > 0
    val yesterdayLabel = stringResource(R.string.inbox_yesterday)
    val timestamp =
        remember(thread.lastReceivedAt, timeFormat, yesterdayLabel) {
            formatThreadTimestamp(
                epochMillis = thread.lastReceivedAt,
                timeFormat = timeFormat,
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
                .defaultMinSize(minHeight = 64.dp)
                .clickable(onClick = onClick)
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
            if (preview.isNotBlank()) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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

internal suspend fun hydrateDigestMemberThreads(
    mailRepository: MailRepository,
    accountId: String,
    mailboxId: String,
    memberThreadIds: Set<String>,
): List<ThreadSummary> {
    if (memberThreadIds.isEmpty()) return emptyList()
    val limit = maxOf(100, memberThreadIds.size * 4)
    val byThreadId = LinkedHashMap<String, ThreadSummary>()

    if (mailboxId.isNotBlank()) {
        val page =
            runSuspendCatching {
                mailRepository.listThreads(
                    scope = ThreadScope.Mailbox(mailboxId),
                    limit = limit,
                )
            }.getOrNull()
        page?.threads?.forEach { thread ->
            if (thread.threadId in memberThreadIds && (accountId.isBlank() || thread.accountId == accountId)) {
                byThreadId.putIfAbsent(thread.threadId, thread)
            }
        }
    }

    if (byThreadId.size < memberThreadIds.size) {
        val unifiedPage =
            runSuspendCatching {
                mailRepository.listThreads(
                    scope = ThreadScope.Unified,
                    limit = limit,
                )
            }.getOrNull()
        unifiedPage?.threads?.forEach { thread ->
            if (thread.threadId in memberThreadIds && (accountId.isBlank() || thread.accountId == accountId)) {
                byThreadId.putIfAbsent(thread.threadId, thread)
            }
        }
    }

    if (byThreadId.size < memberThreadIds.size && accountId.isNotBlank()) {
        val extraMailboxes =
            mailRepository.mailboxes.value
                .asSequence()
                .filter { it.accountId == accountId && it.id != mailboxId }
                .map { it.id }
                .toList()
        for (otherMailboxId in extraMailboxes) {
            if (byThreadId.size >= memberThreadIds.size) break
            val page =
                runSuspendCatching {
                    mailRepository.listThreads(
                        scope = ThreadScope.Mailbox(otherMailboxId),
                        limit = limit,
                    )
                }.getOrNull() ?: continue
            page.threads.forEach { thread ->
                if (thread.threadId in memberThreadIds && thread.accountId == accountId) {
                    byThreadId.putIfAbsent(thread.threadId, thread)
                }
            }
        }
    }

    return byThreadId.values.sortedByDescending { it.lastReceivedAt }
}

private data class CadenceOptionUi(
    val cadence: DeliveryMode,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
)
