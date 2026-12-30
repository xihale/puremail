package top.xihale.puremail.feature.thread

import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.attachment.AttachmentNavQueue
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.util.runSuspendCatching

/**
 * Hosts [ThreadScreen] pages inside a Compose [HorizontalPager] backed by a route-scoped
 * [ThreadPagerViewModel], supporting horizontal swipe navigation, configurable post-action
 * auto-advance, and a hoisted Undo snackbar that restores removed threads across rotations.
 */
@Composable
fun ThreadPagerScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    pagerViewModel: ThreadPagerViewModel,
    onBack: () -> Unit,
    onReply: (threadId: String, mailboxId: String, emailId: String, replyAll: Boolean) -> Unit,
    onForward: (threadId: String, mailboxId: String, emailId: String) -> Unit,
    onOpenAttachment: (emailId: String, attachment: Attachment, queue: AttachmentNavQueue) -> Unit,
    modifier: Modifier = Modifier,
    onForwardAsAttachment: (threadId: String, mailboxId: String, emailId: String) -> Unit = { _, _, _ -> },
    onEditDraft: ((draftEmailId: String, accountId: String, threadId: String, mailboxId: String) -> Unit)? = null,
    onCreateRule: ((accountId: String, senderEmail: String?, subject: String, hasAttachment: Boolean) -> Unit)? = null,
    isTwoPaneDetail: Boolean = false,
    onTwoPaneTriageCompleted: ((ThreadQueueItem, ThreadTriageAction) -> Unit)? = null,
    bulkAttachmentExporter: BulkAttachmentExporter? = null,
) {
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val pagerUiState by pagerViewModel.uiState.collectAsStateWithLifecycle()
    val queueItems = pagerUiState.queueItems
    val reduceMotion = LocalReduceMotion.current || settings.reduceMotion
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var isAdvancing by remember(pagerViewModel) { mutableStateOf(false) }

    if (queueItems.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val safeInitialPage = remember(pagerViewModel) { pagerUiState.currentPageIndex }
    val pagerState =
        rememberPagerState(
            initialPage = safeInitialPage,
            pageCount = { queueItems.size },
        )

    LaunchedEffect(pagerViewModel) {
        val targetPage = pagerViewModel.uiState.value.currentPageIndex
        if (pagerState.currentPage != targetPage && targetPage in pagerViewModel.uiState.value.queueItems.indices) {
            pagerState.scrollToPage(targetPage)
        }
        snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { (settledPage, scrolling) ->
                if (!scrolling && !isAdvancing) {
                    val currentItem =
                        pagerViewModel.uiState.value.queueItems
                            .getOrNull(settledPage)
                    if (currentItem != null) {
                        pagerViewModel.onCurrentThreadChanged(currentItem)
                    }
                }
            }
    }

    val flingBehavior =
        if (reduceMotion) {
            PagerDefaults.flingBehavior(
                state = pagerState,
                snapAnimationSpec = snap(),
            )
        } else {
            PagerDefaults.flingBehavior(state = pagerState)
        }

    UndoSnackbarEffect(
        activeUndoFlow = mailRepository.undoManager.activeEntry,
        snackbarHostState = snackbarHostState,
        onUndo = {
            val activeUndoId =
                mailRepository.undoManager.activeEntry.value
                    ?.id
            mailRepository.applicationScope.launch(Dispatchers.IO) {
                runSuspendCatching { mailRepository.undoManager.undo() }
            }
            val restoredIndex = pagerViewModel.restoreLastRemoved(activeUndoId)
            if (restoredIndex != null) {
                coroutineScope.launch {
                    if (reduceMotion) {
                        pagerState.scrollToPage(restoredIndex)
                    } else {
                        pagerState.animateScrollToPage(restoredIndex)
                    }
                }
            }
        },
        onDismiss = {
            pagerViewModel.clearLastRemovedForUndo()
            mailRepository.undoManager.dismiss()
        },
        enabled = !isTwoPaneDetail,
    )

    val handleTriageAction: (ThreadQueueItem, ThreadTriageAction) -> Unit = { item, action ->
        if (isTwoPaneDetail && onTwoPaneTriageCompleted != null) {
            onTwoPaneTriageCompleted(item, action)
        } else if (!isAdvancing) {
            val currentQueue = pagerViewModel.uiState.value.queueItems
            val removedIndex = currentQueue.indexOfFirst { it.key == item.key }
            val resolution =
                resolveAutoAdvance(
                    items = currentQueue,
                    removedIndex = removedIndex,
                    behavior = settings.autoAdvance,
                )
            when (resolution) {
                AutoAdvanceResolution.NavigateBack -> {
                    pagerViewModel.clearLastRemovedForUndo()
                    onBack()
                }

                is AutoAdvanceResolution.Advance -> {
                    isAdvancing = true
                    val undoEntryId =
                        mailRepository.undoManager.activeEntry.value
                            ?.id
                    coroutineScope.launch {
                        var committed = false
                        try {
                            if (!reduceMotion && resolution.animateToIndexBeforeRemoval in currentQueue.indices) {
                                pagerState.animateScrollToPage(resolution.animateToIndexBeforeRemoval)
                            }
                            pagerViewModel.commitAutoAdvance(
                                removedItem = item,
                                removedIndex = removedIndex,
                                resolution = resolution,
                                undoEntryId = undoEntryId,
                            )
                            committed = true
                            pagerState.scrollToPage(resolution.targetIndex)
                        } finally {
                            if (!committed) {
                                pagerViewModel.commitAutoAdvance(
                                    removedItem = item,
                                    removedIndex = removedIndex,
                                    resolution = resolution,
                                    undoEntryId = undoEntryId,
                                )
                            }
                            isAdvancing = false
                        }
                    }
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            flingBehavior = flingBehavior,
            userScrollEnabled = !isTwoPaneDetail,
            key = { index -> queueItems[index].key },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = queueItems[page]
            val isActivePage = page == pagerState.settledPage && !pagerState.isScrollInProgress
            ThreadScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                threadId = item.threadId,
                mailboxId = item.mailboxId,
                focusedEmailId = item.focusedEmailId,
                onBack = onBack,
                onReply = { emailId, replyAll ->
                    onReply(item.threadId, item.mailboxId, emailId, replyAll)
                },
                onForward = { emailId ->
                    onForward(item.threadId, item.mailboxId, emailId)
                },
                onForwardAsAttachment = { emailId ->
                    onForwardAsAttachment(item.threadId, item.mailboxId, emailId)
                },
                onEditDraft =
                    onEditDraft?.let { editDraft ->
                        { draftEmailId, accountId ->
                            editDraft(draftEmailId, accountId, item.threadId, item.mailboxId)
                        }
                    },
                onOpenAttachment = onOpenAttachment,
                onCreateRule = onCreateRule,
                showBackButton = !isTwoPaneDetail,
                showCloseButton = isTwoPaneDetail,
                showUndoSnackbar = false,
                isActivePage = isActivePage,
                onTriageActionCompleted = { action -> handleTriageAction(item, action) },
                bulkAttachmentExporter = bulkAttachmentExporter,
            )
        }

        PureMailSnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 84.dp),
        )
    }
}
