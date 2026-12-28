package top.xihale.puremail.feature.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.EmailTemplate
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationeryPillButton
import top.xihale.puremail.ui.components.StationerySheetTitle
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.icons.BookmarkAdd
import top.xihale.puremail.ui.icons.Description

/**
 * Modal bottom sheet matching the approved Stitch Compose Templates Picker design:
 * - "Templates" headline with "Manage" action on the right
 * - Pill-shaped search input
 * - Tonal "Save draft as template" action pill
 * - Scrollable list of saved templates with subject preview, 2-line body preview, and pale-blue
 *   `{{placeholder}}` chips
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TemplatesPickerSheet(
    templates: List<EmailTemplate>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectTemplate: (EmailTemplate) -> Unit,
    onSaveDraftAsTemplate: () -> Unit,
    onManageTemplates: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalizedQuery = searchQuery.trim().lowercase()
    val filteredTemplates =
        remember(templates, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                templates
            } else {
                templates.filter { template ->
                    template.title.lowercase().contains(normalizedQuery) ||
                        template.subject
                            .orEmpty()
                            .lowercase()
                            .contains(normalizedQuery) ||
                        template.body.lowercase().contains(normalizedQuery)
                }
            }
        }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
    ) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp),
        ) {
            StationerySheetTitle(
                title = stringResource(R.string.templates_sheet_title),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                trailing = {
                    TextButton(
                        onClick = {
                            dismiss(onManageTemplates)
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.templates_manage),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )

            Spacer(modifier = Modifier.height(10.dp))

            StationeryTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(stringResource(R.string.templates_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingIcon =
                    if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { onSearchQueryChange("") }) {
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
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier =
                    Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            dismiss(onSaveDraftAsTemplate)
                        },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkAdd,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.templates_save_draft_action),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (filteredTemplates.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Description,
                    title =
                        if (templates.isEmpty()) {
                            stringResource(R.string.templates_empty_title)
                        } else {
                            stringResource(R.string.templates_search_empty_title)
                        },
                    subtitle =
                        if (templates.isEmpty()) {
                            stringResource(R.string.templates_empty_subtitle)
                        } else {
                            stringResource(R.string.templates_search_empty_subtitle)
                        },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(
                        items = filteredTemplates,
                        key = { _, item -> item.id },
                    ) { index, template ->
                        TemplatePickerRow(
                            template = template,
                            onClick = { dismiss { onSelectTemplate(template) } },
                        )
                        if (index < filteredTemplates.lastIndex) {
                            HorizontalDivider(
                                color = editorialHairlineColor(),
                                thickness = 1.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplatePickerRow(
    template: EmailTemplate,
    onClick: () -> Unit,
) {
    val placeholders =
        remember(template.subject, template.body) {
            TemplatePlaceholders.extract(template.subject, template.body)
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 14.dp, horizontal = 4.dp),
    ) {
        Text(
            text = template.title,
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!template.subject.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.templates_subject_preview, template.subject.orEmpty()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (template.body.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = template.body.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (placeholders.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (token in placeholders) {
                    TemplatePlaceholderChip(token = token)
                }
            }
        }
    }
}

@Composable
internal fun TemplatePlaceholderChip(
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TemplatePlaceholderFillSheet(
    template: EmailTemplate,
    onInsert: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val placeholders =
        remember(template.id, template.subject, template.body) {
            TemplatePlaceholders.extract(template.subject, template.body)
        }
    val values = remember(template.id) { mutableStateMapOf<String, String>() }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
    ) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
        ) {
            StationerySheetTitle(
                title = stringResource(R.string.templates_fill_placeholders_title),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.templates_fill_placeholders_subtitle, template.title),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(14.dp))

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (token in placeholders) {
                    OutlinedTextField(
                        value = values[token].orEmpty(),
                        onValueChange = { values[token] = it },
                        label = { Text(TemplatePlaceholders.humanize(token)) },
                        placeholder = { Text("{{$token}}") },
                        singleLine = true,
                        shape = StationeryInputShape,
                        colors = stationeryTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { dismiss(onDismiss) }) {
                    Text(stringResource(R.string.compose_close))
                }
                Spacer(modifier = Modifier.size(OpenMailboxSpacing.sm))
                StationeryPillButton(
                    onClick = {
                        val snapshot = values.toMap()
                        dismiss { onInsert(snapshot) }
                    },
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.templates_insert_action),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnresolvedPlaceholdersSheet(
    pendingDispatch: PendingPlaceholderDispatch,
    onFillAndContinue: (Map<String, String>) -> Unit,
    onSendAnyway: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSchedule = pendingDispatch is PendingPlaceholderDispatch.Schedule
    val placeholders = pendingDispatch.placeholders
    val values = remember { mutableStateMapOf<String, String>() }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
    ) { dismiss ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
        ) {
            StationerySheetTitle(
                title = stringResource(R.string.templates_unresolved_title),
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text =
                    stringResource(
                        if (isSchedule) {
                            R.string.templates_unresolved_schedule_subtitle
                        } else {
                            R.string.templates_unresolved_send_subtitle
                        },
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (token in placeholders) {
                    OutlinedTextField(
                        value = values[token].orEmpty(),
                        onValueChange = { values[token] = it },
                        label = { Text(TemplatePlaceholders.humanize(token)) },
                        placeholder = { Text("{{$token}}") },
                        singleLine = true,
                        shape = StationeryInputShape,
                        colors = stationeryTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { dismiss(onSendAnyway) }) {
                    Text(
                        text =
                            stringResource(
                                if (isSchedule) {
                                    R.string.templates_schedule_anyway_action
                                } else {
                                    R.string.templates_send_anyway_action
                                },
                            ),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.size(OpenMailboxSpacing.sm))
                StationeryPillButton(
                    onClick = {
                        val snapshot = values.toMap()
                        val allResolved =
                            placeholders.all { token ->
                                val entered = snapshot[token]
                                !entered.isNullOrBlank() && TemplatePlaceholders.extract(entered).isEmpty()
                            }
                        if (allResolved) {
                            dismiss { onFillAndContinue(snapshot) }
                        } else {
                            onFillAndContinue(snapshot)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isSchedule) {
                                    R.string.templates_fill_and_schedule_action
                                } else {
                                    R.string.templates_fill_and_send_action
                                },
                            ),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SaveTemplateDialog(
    initialSubject: String,
    initialBody: String,
    hasActiveAccount: Boolean,
    onSave: (title: String, subject: String?, body: String, scopeToCurrentAccount: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(initialSubject.trim().take(60)) }
    var subject by rememberSaveable { mutableStateOf(initialSubject) }
    var body by rememberSaveable { mutableStateOf(initialBody) }
    var scopeToAccount by rememberSaveable { mutableStateOf(false) }

    StationeryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.templates_save_dialog_title),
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
                if (hasActiveAccount) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.templates_scope_current_account),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = scopeToAccount,
                            onCheckedChange = { scopeToAccount = it },
                        )
                    }
                }
            }
        },
        onConfirm = {
            onSave(
                title.trim(),
                subject.trim().takeIf { it.isNotEmpty() },
                body,
                scopeToAccount,
            )
        },
        confirmEnabled = title.isNotBlank(),
        confirmContent = { Text(stringResource(R.string.templates_save_action)) },
        onDismiss = onDismiss,
        dismissContent = { Text(stringResource(R.string.compose_close)) },
    )
}

@Composable
internal fun SubjectReplaceConfirmDialog(
    templateSubject: String,
    onReplaceSubject: () -> Unit,
    onKeepCurrentSubject: () -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.templates_replace_subject_title),
        text = {
            Text(
                text = stringResource(R.string.templates_replace_subject_message, templateSubject),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        onConfirm = onReplaceSubject,
        confirmContent = { Text(stringResource(R.string.templates_replace_subject_confirm)) },
        onDismiss = onKeepCurrentSubject,
        dismissContent = { Text(stringResource(R.string.templates_keep_current_subject)) },
    )
}
