package top.xihale.puremail.feature.inbox

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.ui.haptics.PureMailHaptics

/**
 * Shared `SwipeToDismissBox` wrapper for inbox rows (`ThreadRow`, `BurstBundleRow`,
 * and `SnoozedThreadCard`) that owns the 40% positional threshold state, threshold-crossing
 * haptic feedback, selection-mode snap-to-settled guard, dismiss-reset handling, and
 * TalkBack [CustomAccessibilityAction] bindings for configured swipe actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeableInboxRow(
    isSelectionMode: Boolean,
    swipeLeftAction: SwipeAction,
    swipeRightAction: SwipeAction,
    isUnread: Boolean,
    haptics: PureMailHaptics,
    onSwipeAction: (SwipeAction) -> Unit,
    backgroundContent: @Composable RowScope.(SwipeToDismissBoxState) -> Unit,
    modifier: Modifier = Modifier,
    isPermanentDelete: Boolean = false,
    requiresConfirmation: (SwipeAction) -> Boolean = { false },
    content: @Composable RowScope.(customActionsModifier: Modifier) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val currentOnSwipeAction by rememberUpdatedState(onSwipeAction)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentSwipeLeftAction by rememberUpdatedState(swipeLeftAction)
    val currentSwipeRightAction by rememberUpdatedState(swipeRightAction)
    val currentRequiresConfirmation by rememberUpdatedState(requiresConfirmation)
    val dismissState =
        rememberSwipeToDismissBoxState(
            positionalThreshold = { totalDistance -> totalDistance * 0.40f },
        )

    val crossedThreshold by remember(dismissState) {
        derivedStateOf { dismissState.targetValue != SwipeToDismissBoxValue.Settled }
    }
    if (crossedThreshold) {
        LaunchedEffect(Unit) {
            currentHaptics.gestureStart()
        }
    }

    if (isSelectionMode) {
        LaunchedEffect(Unit) {
            val anchorsReady =
                try {
                    dismissState.requireOffset()
                    true
                } catch (_: IllegalStateException) {
                    false
                }
            if (anchorsReady) {
                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            }
        }
    }

    val triggerSwipeAction: (SwipeAction) -> Unit = { action ->
        if (action != SwipeAction.NONE) {
            if (!currentRequiresConfirmation(action)) {
                if (action == SwipeAction.DELETE || action == SwipeAction.REPORT_SPAM) {
                    currentHaptics.reject()
                } else {
                    currentHaptics.confirm()
                }
            }
            currentOnSwipeAction(action)
        }
    }

    val enableStartToEnd = !isSelectionMode && swipeRightAction != SwipeAction.NONE
    val enableEndToStart = !isSelectionMode && swipeLeftAction != SwipeAction.NONE

    val accessibilityActions =
        if (isSelectionMode) {
            emptyList()
        } else {
            listOf(swipeRightAction, swipeLeftAction)
                .filter { it != SwipeAction.NONE }
                .distinct()
                .mapNotNull { action ->
                    val label =
                        swipeActionContentDescription(
                            action = action,
                            isUnread = isUnread,
                            isPermanentDelete = isPermanentDelete,
                        ) ?: return@mapNotNull null
                    CustomAccessibilityAction(label = label) {
                        triggerSwipeAction(action)
                        true
                    }
                }
        }
    val customActionsModifier =
        if (accessibilityActions.isNotEmpty()) {
            Modifier.semantics {
                customActions = accessibilityActions
            }
        } else {
            Modifier
        }

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = enableStartToEnd,
        enableDismissFromEndToStart = enableEndToStart,
        onDismiss = { value ->
            val action =
                when (value) {
                    SwipeToDismissBoxValue.EndToStart -> currentSwipeLeftAction
                    SwipeToDismissBoxValue.StartToEnd -> currentSwipeRightAction
                    SwipeToDismissBoxValue.Settled -> SwipeAction.NONE
                }
            triggerSwipeAction(action)
            if (value != SwipeToDismissBoxValue.Settled) {
                // Reset back to Settled so the row can be restored via Undo
                // without retaining a stale dismissed state.
                coroutineScope.launch {
                    dismissState.reset()
                }
            }
        },
        backgroundContent = { backgroundContent(dismissState) },
        modifier = modifier,
        content = { content(customActionsModifier) },
    )
}
