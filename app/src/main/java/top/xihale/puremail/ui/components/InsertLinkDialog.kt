package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import top.xihale.puremail.R
import top.xihale.puremail.feature.compose.ComposeRichText
import top.xihale.puremail.feature.compose.LinkDraft
import top.xihale.puremail.theme.OpenMailboxSpacing

@Composable
fun InsertLinkDialog(
    initialDraft: LinkDraft,
    dismissLabel: String,
    onConfirm: (label: String, url: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by remember(initialDraft) { mutableStateOf(initialDraft.label) }
    var url by remember(initialDraft) { mutableStateOf(initialDraft.url) }

    StationeryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.compose_link_dialog_title),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.compose_link_text_label)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.compose_link_url_label)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        onConfirm = { onConfirm(label, url) },
        confirmEnabled = ComposeRichText.isValidLinkDraftUrl(url),
        confirmContent = {
            Text(stringResource(R.string.compose_link_insert))
        },
        onDismiss = onDismiss,
        dismissContent = {
            Text(dismissLabel)
        },
    )
}
