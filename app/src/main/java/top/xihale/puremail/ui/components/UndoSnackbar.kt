package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoEntry
import top.xihale.puremail.feature.inbox.MailboxViewModel
import top.xihale.puremail.ui.icons.Schedule

/**
 * Custom [SnackbarVisuals] for scheduled-send confirmations rendered as a floating dark slate pill
 * with a leading schedule icon and Undo action button.
 */
data class ScheduledSendSnackbarVisuals(
    override val message: String,
    override val actionLabel: String?,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Long,
) : SnackbarVisuals

/**
 * Custom [SnackbarVisuals] carrying an optional leading spinner for timed-commit
 * actions such as Undo Send.
 */
class UndoSnackbarVisuals(
    override val message: String,
    override val actionLabel: String?,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite,
    val showProgress: Boolean = false,
) : SnackbarVisuals

/**
 * Observes [activeUndoFlow] and displays a localized undo snackbar on [snackbarHostState].
 * Isolated in its own composable so undo lifecycle updates do not recompose the hosting screen.
 */
@Composable
fun UndoSnackbarEffect(
    activeUndoFlow: StateFlow<UndoEntry?>,
    snackbarHostState: SnackbarHostState,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
) {
    if (!enabled) return
    val activeUndo by activeUndoFlow.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(activeUndo?.id) {
        val entry = activeUndo ?: return@LaunchedEffect
        val message =
            when (entry.message) {
                MailRepository.DEFAULT_SENDING_UNDO_MESSAGE -> resources.getString(R.string.inbox_undo_sending)
                MailboxViewModel.DEFAULT_UNBUNDLE_UNDO_MESSAGE -> resources.getString(R.string.burst_undo_unbundled)
                else -> entry.message
            }
        val actionLabel =
            when (entry.actionLabel) {
                null -> null
                "Undo" -> resources.getString(R.string.inbox_undo)
                else -> entry.actionLabel
            }
        val result =
            snackbarHostState.showSnackbar(
                UndoSnackbarVisuals(
                    message = message,
                    actionLabel = actionLabel,
                    duration = if (actionLabel == null) SnackbarDuration.Short else SnackbarDuration.Indefinite,
                    showProgress = entry.showProgress,
                ),
            )
        when (result) {
            SnackbarResult.ActionPerformed -> onUndo()
            SnackbarResult.Dismissed -> onDismiss()
        }
    }
}

/**
 * Shared [SnackbarHost] that renders timed-commit progress snackbars (e.g. Undo Send)
 * using the dark slate pill layout with a leading circular progress indicator and
 * Inbox Blue action button, while delegating standard snackbars to Material 3 [Snackbar].
 */
@Composable
fun PureMailSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        when (val visuals = data.visuals) {
            is UndoSnackbarVisuals if visuals.showProgress -> {
                UndoProgressSnackbar(data = data)
            }

            is ScheduledSendSnackbarVisuals -> {
                ScheduledSendPillSnackbar(data = data)
            }

            else -> {
                Snackbar(snackbarData = data)
            }
        }
    }
}

@Composable
private fun ScheduledSendPillSnackbar(
    data: SnackbarData,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = data.visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val actionLabel = data.visuals.actionLabel
            if (actionLabel != null) {
                TextButton(
                    onClick = { data.performAction() },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.inversePrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun UndoProgressSnackbar(
    data: SnackbarData,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.inversePrimary,
                )
                Text(
                    text = data.visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val actionLabel = data.visuals.actionLabel
            if (actionLabel != null) {
                TextButton(
                    onClick = { data.performAction() },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.inversePrimary,
                    )
                }
            }
        }
    }
}
