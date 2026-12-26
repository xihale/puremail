package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing

/**
 * Shared single-choice radio picker dialog built on [StationeryDialog] with accessible
 * `selectableGroup` / `Role.RadioButton` single-stop row semantics and >= 48dp touch targets.
 */
@Composable
fun <T> SingleChoicePickerDialog(
    title: String,
    options: List<T>,
    selected: T?,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    optionSubtitle: (@Composable (T) -> String?)? = null,
    dismissLabel: String = stringResource(R.string.settings_close),
    optionTextStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    maxListHeight: Dp = 360.dp,
) {
    StationeryDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = {
            if (subtitle.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(
                modifier =
                    Modifier
                        .heightIn(max = maxListHeight)
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
            ) {
                options.forEach { option ->
                    val isSelected = option == selected
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = StationeryMinTouchTarget)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(option) },
                                ).padding(vertical = OpenMailboxSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        val itemSubtitle = optionSubtitle?.invoke(option)
                        if (itemSubtitle.isNullOrBlank()) {
                            Text(
                                text = optionLabel(option),
                                style = optionTextStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = optionLabel(option),
                                    style = optionTextStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = itemSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            StationeryDialogDismissButton(onClick = onDismiss) {
                Text(dismissLabel)
            }
        },
    )
}
