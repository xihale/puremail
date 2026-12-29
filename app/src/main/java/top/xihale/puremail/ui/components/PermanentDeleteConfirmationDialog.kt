package top.xihale.puremail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.data.PermanentDeleteReason
import top.xihale.puremail.ui.icons.DeleteOutline

/**
 * Destructive confirmation dialog presented before permanently expunging one or more
 * conversations from Trash, Spam, or an account with no mapped Trash folder.
 */
@Composable
fun PermanentDeleteConfirmationDialog(
    count: Int,
    reason: PermanentDeleteReason,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val safeCount = count.coerceAtLeast(1)
    val message =
        when (reason) {
            PermanentDeleteReason.NO_TRASH_MAILBOX -> {
                if (safeCount == 1) {
                    stringResource(R.string.delete_forever_dialog_message_no_trash_single)
                } else {
                    pluralStringResource(
                        R.plurals.delete_forever_dialog_message_no_trash_count,
                        safeCount,
                        safeCount,
                    )
                }
            }

            PermanentDeleteReason.TRASH_OR_JUNK -> {
                if (safeCount == 1) {
                    stringResource(R.string.delete_forever_dialog_message_single)
                } else {
                    pluralStringResource(
                        R.plurals.delete_forever_dialog_message_count,
                        safeCount,
                        safeCount,
                    )
                }
            }
        }

    StationeryDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(48.dp)
                        .background(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = CircleShape,
                        ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp),
                )
            }
        },
        title = {
            Text(
                text = stringResource(R.string.delete_forever_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        },
        confirmButton = {
            StationeryDialogConfirmButton(
                onClick = onConfirm,
                isDestructive = true,
            ) {
                Text(text = stringResource(R.string.delete_forever_action))
            }
        },
        dismissButton = {
            StationeryDialogDismissButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.common_cancel))
            }
        },
    )
}
