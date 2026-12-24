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
import kotlinx.coroutines.launch
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.ui.haptics.PureMailHaptics

/**
 * Shared `SwipeToDismissBox` wrapper for inbox rows (`ThreadRow`, `BurstBundleRow`,
 * and `SnoozedThreadCard`) that owns the 40% positional threshold state, threshold-crossing
 * haptic feedback, selection-mode snap-to-settled guard, and dismiss-reset handling.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeableInboxRow(
    isSelectionMode: Boolean,
    swipeLeftAction: SwipeAction,
    swipeRightAction: SwipeAction,
    haptics: PureMailHaptics,
    onSwipeAction: (SwipeAction) -> Unit,
    backgroundContent: @Composable RowScope.(SwipeToDismissBoxState) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val currentOnSwipeAction by rememberUpdatedState(onSwipeAction)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentSwipeLeftAction by rememberUpdatedState(swipeLeftAction)
    val currentSwipeRightAction by rememberUpdatedState(swipeRightAction)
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

    val enableStartToEnd = !isSelectionMode && swipeRightAction != SwipeAction.NONE
    val enableEndToStart = !isSelectionMode && swipeLeftAction != SwipeAction.NONE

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
            if (action != SwipeAction.NONE) {
                if (action == SwipeAction.DELETE || action == SwipeAction.REPORT_SPAM) {
                    currentHaptics.reject()
                } else {
                    currentHaptics.confirm()
                }
                currentOnSwipeAction(action)
            }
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
        content = content,
    )
}
