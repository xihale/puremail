package top.xihale.puremail.feature.mailboxes

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.WarningAmber

/**
 * Validates a folder leaf name locally before sending an IMAP command.
 * Returns a localized error string resource ID if invalid, or `null` when valid.
 */
@StringRes
internal fun validateFolderNameInput(rawName: String): Int? {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty()) return R.string.folder_error_blank
    if (trimmed.any { it.isISOControl() || it == '/' || it == '\\' }) {
        return R.string.folder_error_invalid_chars
    }
    return null
}

/**
 * Maps folder CRUD errors (network/offline, duplicate folder, non-empty folder,
 * invalid name, or server rejection) to an actionable localized string resource.
 */
@StringRes
internal fun mapFolderCrudError(error: Throwable): Int =
    when (error) {
        is MailCoreException.Network -> {
            R.string.folder_error_offline
        }

        is MailCoreException.Auth -> {
            R.string.folder_error_auth
        }

        is MailCoreException.InvalidInput -> {
            val detail = error.detail.lowercase()
            if (detail.contains("system")) {
                R.string.folder_error_system_protected
            } else {
                R.string.folder_error_invalid_chars
            }
        }

        is MailCoreException.Server -> {
            val detail = error.detail.lowercase()
            when {
                detail.contains("alreadyexists") ||
                    detail.contains("already exists") ||
                    detail.contains("duplicate") ||
                    detail.contains("exists") -> R.string.folder_error_duplicate

                detail.contains("nonempty") ||
                    detail.contains("not empty") ||
                    detail.contains("haschildren") ||
                    detail.contains("inferior") ||
                    detail.contains("subfolder") ||
                    detail.contains("child") -> R.string.folder_error_non_empty

                else -> R.string.folder_error_generic
            }
        }

        else -> {
            R.string.folder_error_generic
        }
    }

@Composable
fun CreateFolderDialog(
    parentCandidates: List<Mailbox>,
    onConfirm: suspend (name: String, parentMailboxId: String?) -> Result<Unit>,
    onDismiss: () -> Unit,
    @StringRes confirmLabelRes: Int = R.string.folder_action_create,
) {
    var name by remember { mutableStateOf("") }
    var selectedParentId by remember { mutableStateOf<String?>(null) }
    var parentMenuExpanded by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }

    @StringRes var errorRes by remember { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val customParents =
        remember(parentCandidates) {
            parentCandidates.filter { it.role == null }
        }
    val selectedParent =
        remember(customParents, selectedParentId) {
            customParents.firstOrNull { it.id == selectedParentId }
        }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = {
            Text(text = stringResource(R.string.folder_dialog_create_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        if (errorRes != null) errorRes = null
                    },
                    label = { Text(stringResource(R.string.folder_field_name_label)) },
                    placeholder = { Text(stringResource(R.string.folder_field_name_placeholder)) },
                    singleLine = true,
                    enabled = !isSubmitting,
                    isError = errorRes != null,
                    supportingText =
                        errorRes?.let { resId ->
                            {
                                Text(
                                    text = stringResource(resId),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                    shape = StationeryInputShape,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (customParents.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs)) {
                        Text(
                            text = stringResource(R.string.folder_field_parent_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { parentMenuExpanded = true },
                                enabled = !isSubmitting,
                                shape = StationeryInputShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text =
                                            selectedParent?.name
                                                ?: stringResource(R.string.folder_parent_top_level),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                    Icon(
                                        imageVector = Icons.Outlined.ExpandMore,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = parentMenuExpanded,
                                onDismissRequest = { parentMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.folder_parent_top_level)) },
                                    onClick = {
                                        selectedParentId = null
                                        parentMenuExpanded = false
                                    },
                                )
                                customParents.forEach { candidate ->
                                    val prefix = "  ".repeat(candidate.depth.coerceIn(0, 3))
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "$prefix${candidate.name}",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            selectedParentId = candidate.id
                                            parentMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    val localErr = validateFolderNameInput(name)
                    if (localErr != null) {
                        errorRes = localErr
                        return@Button
                    }
                    isSubmitting = true
                    errorRes = null
                    coroutineScope.launch {
                        val result = onConfirm(name.trim(), selectedParentId)
                        isSubmitting = false
                        result
                            .onSuccess { onDismiss() }
                            .onFailure { err -> errorRes = mapFolderCrudError(err) }
                    }
                },
            ) {
                if (isSubmitting) {
                    ExpressiveLoadingIndicator(
                        size = 16.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(confirmLabelRes))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismiss,
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
fun RenameFolderDialog(
    mailbox: Mailbox,
    onConfirm: suspend (newName: String) -> Result<Unit>,
    onDismiss: () -> Unit,
) {
    var name by remember(mailbox.id) { mutableStateOf(mailbox.name) }
    var isSubmitting by remember { mutableStateOf(false) }

    @StringRes var errorRes by remember { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = {
            Text(text = stringResource(R.string.folder_dialog_rename_title))
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    if (errorRes != null) errorRes = null
                },
                label = { Text(stringResource(R.string.folder_field_name_label)) },
                singleLine = true,
                enabled = !isSubmitting,
                isError = errorRes != null,
                supportingText =
                    errorRes?.let { resId ->
                        {
                            Text(
                                text = stringResource(resId),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
                shape = StationeryInputShape,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    val localErr = validateFolderNameInput(name)
                    if (localErr != null) {
                        errorRes = localErr
                        return@Button
                    }
                    val trimmed = name.trim()
                    if (trimmed == mailbox.name) {
                        onDismiss()
                        return@Button
                    }
                    isSubmitting = true
                    errorRes = null
                    coroutineScope.launch {
                        val result = onConfirm(trimmed)
                        isSubmitting = false
                        result
                            .onSuccess { onDismiss() }
                            .onFailure { err -> errorRes = mapFolderCrudError(err) }
                    }
                },
            ) {
                if (isSubmitting) {
                    ExpressiveLoadingIndicator(
                        size = 16.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.folder_rename_action))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismiss,
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
fun DeleteFolderDialog(
    mailbox: Mailbox,
    onConfirm: suspend () -> Result<Unit>,
    onDismiss: () -> Unit,
) {
    var isSubmitting by remember { mutableStateOf(false) }

    @StringRes var errorRes by remember { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = {
            Text(text = stringResource(R.string.folder_dialog_delete_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Text(
                    text = stringResource(R.string.folder_dialog_delete_message, mailbox.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                errorRes?.let { resId ->
                    Text(
                        text = stringResource(resId),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = OpenMailboxSpacing.xs),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                onClick = {
                    isSubmitting = true
                    errorRes = null
                    coroutineScope.launch {
                        val result = onConfirm()
                        isSubmitting = false
                        result
                            .onSuccess { onDismiss() }
                            .onFailure { err -> errorRes = mapFolderCrudError(err) }
                    }
                },
            ) {
                if (isSubmitting) {
                    ExpressiveLoadingIndicator(
                        size = 16.dp,
                        color = MaterialTheme.colorScheme.onError,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.folder_delete_action))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismiss,
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
