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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.util.runSuspendCatching

private data class RemovedThreadSnapshot(
    val item: ThreadQueueItem,
    val index: Int,
    val undoEntryId: Long?,
)

/**
 * Hosts [ThreadScreen] pages inside a Compose [HorizontalPager] backed by an ordered
 * [ThreadNavQueue] snapshot, supporting horizontal swipe navigation, configurable
 * post-action auto-advance, and a hoisted Undo snackbar that restores removed threads.
 */
@Composable
fun ThreadPagerScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    initialQueue: ThreadNavQueue,
    onBack: () -> Unit,
    onReply: (threadId: String, mailboxId: String, emailId: String, replyAll: Boolean) -> Unit,
    onForward: (threadId: String, mailboxId: String, emailId: String) -> Unit,
    onOpenAttachment: (emailId: String, attachment: Attachment) -> Unit,
    modifier: Modifier = Modifier,
    onEditDraft: ((draftEmailId: String, accountId: String, threadId: String, mailboxId: String) -> Unit)? = null,
) {
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val reduceMotion = LocalReduceMotion.current || settings.reduceMotion
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var queueItems by remember(initialQueue) { mutableStateOf(initialQueue.items) }
    var lastRemovedForUndo by remember(initialQueue) { mutableStateOf<RemovedThreadSnapshot?>(null) }
    var isAdvancing by remember(initialQueue) { mutableStateOf(false) }

    if (queueItems.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val safeInitialPage =
        remember(initialQueue) {
            initialQueue.initialIndex.coerceIn(0, (initialQueue.items.size - 1).coerceAtLeast(0))
        }
    val pagerState =
        rememberPagerState(
            initialPage = safeInitialPage,
            pageCount = { queueItems.size },
        )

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
            val removed = lastRemovedForUndo
            if (
                removed != null &&
                (removed.undoEntryId == null || activeUndoId == null || removed.undoEntryId == activeUndoId)
            ) {
                lastRemovedForUndo = null
                val (restoredItems, restoredIndex) =
                    restoreRemovedItem(
                        items = queueItems,
                        item = removed.item,
                        originalIndex = removed.index,
                    )
                queueItems = restoredItems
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
            lastRemovedForUndo = null
            mailRepository.undoManager.dismiss()
        },
        enabled = true,
    )

    val handleTriageAction: (ThreadQueueItem, ThreadTriageAction) -> Unit = { item, _ ->
        if (!isAdvancing) {
            val removedIndex = queueItems.indexOfFirst { it.key == item.key }
            val resolution =
                resolveAutoAdvance(
                    items = queueItems,
                    removedIndex = removedIndex,
                    behavior = settings.autoAdvance,
                )
            when (resolution) {
                AutoAdvanceResolution.NavigateBack -> {
                    lastRemovedForUndo = null
                    onBack()
                }

                is AutoAdvanceResolution.Advance -> {
                    isAdvancing = true
                    lastRemovedForUndo =
                        RemovedThreadSnapshot(
                            item = item,
                            index = removedIndex,
                            undoEntryId =
                                mailRepository.undoManager.activeEntry.value
                                    ?.id,
                        )
                    coroutineScope.launch {
                        try {
                            if (!reduceMotion && resolution.animateToIndexBeforeRemoval in queueItems.indices) {
                                pagerState.animateScrollToPage(resolution.animateToIndexBeforeRemoval)
                            }
                            queueItems = resolution.remainingItems
                            pagerState.scrollToPage(resolution.targetIndex)
                        } finally {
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
                onBack = onBack,
                onReply = { emailId, replyAll ->
                    onReply(item.threadId, item.mailboxId, emailId, replyAll)
                },
                onForward = { emailId ->
                    onForward(item.threadId, item.mailboxId, emailId)
                },
                onEditDraft =
                    onEditDraft?.let { editDraft ->
                        { draftEmailId, accountId ->
                            editDraft(draftEmailId, accountId, item.threadId, item.mailboxId)
                        }
                    },
                onOpenAttachment = onOpenAttachment,
                showBackButton = true,
                showUndoSnackbar = false,
                isActivePage = isActivePage,
                onTriageActionCompleted = { action -> handleTriageAction(item, action) },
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
