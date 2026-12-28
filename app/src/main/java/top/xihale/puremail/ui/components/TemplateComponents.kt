package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.EmailTemplate

/**
 * Filters [templates] case-insensitively across `title`, `subject`, and `body` using a trimmed
 * [query]. Returns [templates] unchanged when [query] is blank.
 */
fun filterEmailTemplates(
    templates: List<EmailTemplate>,
    query: String,
): List<EmailTemplate> {
    val normalizedQuery = query.trim().lowercase()
    if (normalizedQuery.isEmpty()) {
        return templates
    }
    return templates.filter { template ->
        template.title.lowercase().contains(normalizedQuery) ||
            template.subject
                .orEmpty()
                .lowercase()
                .contains(normalizedQuery) ||
            template.body.lowercase().contains(normalizedQuery)
    }
}

/**
 * Pill-shaped template search field with search leading icon and conditional clear button.
 */
@Composable
fun TemplateSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    StationeryTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(stringResource(R.string.templates_search_placeholder)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingIcon =
            if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.templates_search_clear),
                        )
                    }
                }
            } else {
                null
            },
        singleLine = true,
        shape = CircleShape,
        modifier = modifier,
    )
}

/**
 * Compact pill chip displaying a `{{token}}` template placeholder.
 */
@Composable
fun TemplatePlaceholderChip(
    token: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier,
    ) {
        Text(
            text = "{{$token}}",
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Medium,
                ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/**
 * Wrapping row of [TemplatePlaceholderChip] items with 6.dp horizontal and vertical spacing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplatePlaceholderChipsRow(
    placeholders: List<String>,
    modifier: Modifier = Modifier,
) {
    if (placeholders.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier,
    ) {
        for (token in placeholders) {
            TemplatePlaceholderChip(token = token)
        }
    }
}

/**
 * Shared template preview header rendering the single-line title and optional subject preview.
 */
@Composable
fun TemplatePreviewHeader(
    title: String,
    subject: String?,
    modifier: Modifier = Modifier,
    subjectTopSpacing: Dp = 0.dp,
) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subject.isNullOrBlank()) {
            if (subjectTopSpacing > 0.dp) {
                Spacer(modifier = Modifier.height(subjectTopSpacing))
            }
            Text(
                text = stringResource(R.string.templates_subject_preview, subject),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Shared template body preview displaying trimmed body text clamped to [maxLines].
 */
@Composable
fun TemplateBodyPreview(
    body: String,
    maxLines: Int,
    modifier: Modifier = Modifier,
) {
    if (body.isBlank()) return
    Text(
        text = body.trim(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Shared three-field (`title`, `subject`, `body`) template form dialog built on [StationeryDialog].
 *
 * Keeps the confirm button disabled while `title` is blank, trims `title` and `subject` (mapping a
 * blank `subject` to `null`) on confirm while preserving `body` verbatim, and resets its saved
 * field state whenever [stateKey] changes.
 */
@Composable
fun TemplateFormDialog(
    dialogTitle: String,
    initialTitle: String,
    initialSubject: String,
    initialBody: String,
    onConfirm: (title: String, subject: String?, body: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    stateKey: Any? = Unit,
    confirmLabel: String = stringResource(R.string.templates_save_action),
    dismissLabel: String = stringResource(R.string.compose_close),
    extraContent: @Composable ColumnScope.(subject: String, body: String) -> Unit = { _, _ -> },
) {
    var title by rememberSaveable(stateKey) { mutableStateOf(initialTitle) }
    var subject by rememberSaveable(stateKey) { mutableStateOf(initialSubject) }
    var body by rememberSaveable(stateKey) { mutableStateOf(initialBody) }

    StationeryDialog(
        onDismissRequest = onDismiss,
        title = dialogTitle,
        modifier = modifier,
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.templates_field_title)) },
                    placeholder = { Text(stringResource(R.string.templates_field_title_placeholder)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subject,
                    onValueChange = { subject = it },
                    label = { Text(stringResource(R.string.templates_field_subject)) },
                    placeholder = { Text(stringResource(R.string.templates_field_subject_placeholder)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text(stringResource(R.string.templates_field_body)) },
                    placeholder = { Text(stringResource(R.string.templates_field_body_placeholder)) },
                    minLines = 4,
                    maxLines = 8,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                extraContent(subject, body)
            }
        },
        onConfirm = {
            onConfirm(
                title.trim(),
                subject.trim().takeIf { it.isNotEmpty() },
                body,
            )
        },
        confirmEnabled = title.isNotBlank(),
        confirmContent = { Text(confirmLabel) },
        onDismiss = onDismiss,
        dismissContent = { Text(dismissLabel) },
    )
}
