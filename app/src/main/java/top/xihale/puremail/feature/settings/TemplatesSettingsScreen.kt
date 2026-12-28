package top.xihale.puremail.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.EmailTemplate
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.feature.compose.TemplatePlaceholders
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.TemplateBodyPreview
import top.xihale.puremail.ui.components.TemplateFormDialog
import top.xihale.puremail.ui.components.TemplatePlaceholderChipsRow
import top.xihale.puremail.ui.components.TemplatePreviewHeader
import top.xihale.puremail.ui.components.TemplateSearchBar
import top.xihale.puremail.ui.components.filterEmailTemplates
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

/**
 * Settings management screen for creating, editing, previewing, and deleting email templates.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesSettingsScreen(
    mailRepository: MailRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val templates by mailRepository.templates.collectAsStateWithLifecycle()
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var editingTemplate by remember { mutableStateOf<EmailTemplate?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var previewingTemplate by remember { mutableStateOf<EmailTemplate?>(null) }
    var deletingTemplate by remember { mutableStateOf<EmailTemplate?>(null) }

    LaunchedEffect(mailRepository) {
        runSuspendCatching { mailRepository.refreshTemplates() }
    }

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val filteredTemplates =
        remember(templates, searchQuery) {
            filterEmailTemplates(templates, searchQuery)
        }

    fun showToast(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        }
    }

    if (showCreateDialog) {
        TemplateEditorDialog(
            existing = null,
            accounts = accounts,
            onSave = { title, subject, body, accountId ->
                showCreateDialog = false
                scope.launch {
                    runSuspendCatching {
                        mailRepository.createTemplate(
                            title = title,
                            subject = subject,
                            body = body,
                            accountId = accountId,
                        )
                    }.onSuccess {
                        showToast(resources.getString(R.string.compose_template_saved_toast))
                    }.onFailure {
                        showToast(resources.getString(R.string.compose_template_save_failed))
                    }
                }
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    editingTemplate?.let { target ->
        TemplateEditorDialog(
            existing = target,
            accounts = accounts,
            onSave = { title, subject, body, accountId ->
                editingTemplate = null
                scope.launch {
                    runSuspendCatching {
                        mailRepository.updateTemplate(
                            id = target.id,
                            title = title,
                            subject = subject,
                            body = body,
                            accountId = accountId,
                        )
                    }.onSuccess {
                        showToast(resources.getString(R.string.templates_updated_toast))
                    }.onFailure {
                        showToast(resources.getString(R.string.compose_template_save_failed))
                    }
                }
            },
            onDismiss = { editingTemplate = null },
        )
    }

    previewingTemplate?.let { target ->
        TemplatePreviewDialog(
            template = target,
            accountEmail = target.accountId?.let { accountsById[it]?.email },
            onEdit = {
                previewingTemplate = null
                editingTemplate = target
            },
            onDismiss = { previewingTemplate = null },
        )
    }

    deletingTemplate?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.templates_delete_dialog_title),
            message = stringResource(R.string.templates_delete_dialog_message, target.title),
            confirmLabel = stringResource(R.string.templates_delete_action),
            dismissLabel = stringResource(R.string.compose_close),
            icon = Icons.Rounded.DeleteOutline,
            isDestructive = true,
            onConfirm = {
                deletingTemplate = null
                scope.launch {
                    runSuspendCatching {
                        mailRepository.deleteTemplate(target.id)
                    }.onSuccess {
                        showToast(resources.getString(R.string.templates_deleted_toast))
                    }.onFailure { err ->
                        val mapped =
                            UserFacingErrorMapper.map(
                                error = err,
                                fallbackRes = R.string.templates_delete_failed,
                            )
                        showToast(mapped.resolve(resources))
                    }
                }
            },
            onDismiss = { deletingTemplate = null },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.settings_templates_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.templates_create_fab),
                )
            }
        },
    ) { innerPadding ->
        AdaptiveCenteredBox(
            maxWidth = AdaptiveFormMaxWidth,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (templates.isEmpty()) {
                    EmptyState(
                        icon = Icons.Rounded.Description,
                        title = stringResource(R.string.templates_empty_title),
                        subtitle = stringResource(R.string.templates_empty_subtitle),
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    TemplateSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = OpenMailboxSpacing.md, vertical = OpenMailboxSpacing.sm),
                    )

                    if (filteredTemplates.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.Description,
                            title = stringResource(R.string.templates_search_empty_title),
                            subtitle = stringResource(R.string.templates_search_empty_subtitle),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding =
                                PaddingValues(
                                    start = OpenMailboxSpacing.md,
                                    end = OpenMailboxSpacing.md,
                                    top = OpenMailboxSpacing.xs,
                                    bottom = 88.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            items(
                                items = filteredTemplates,
                                key = { it.id },
                            ) { template ->
                                TemplateSettingsCard(
                                    template = template,
                                    accountEmail = template.accountId?.let { accountsById[it]?.email },
                                    onPreview = { previewingTemplate = template },
                                    onEdit = { editingTemplate = template },
                                    onDelete = { deletingTemplate = template },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplateSettingsCard(
    template: EmailTemplate,
    accountEmail: String?,
    onPreview: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val placeholders =
        remember(template.subject, template.body) {
            TemplatePlaceholders.extract(template.subject, template.body)
        }
    Surface(
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.md),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TemplatePreviewHeader(
                    title = template.title,
                    subject = template.subject,
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StationeryIconButton(
                        onClick = onPreview,
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = stringResource(R.string.templates_preview_action),
                        iconSize = 20.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    StationeryIconButton(
                        onClick = onEdit,
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.templates_edit_action),
                        iconSize = 20.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    StationeryIconButton(
                        onClick = onDelete,
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.templates_delete_action),
                        iconSize = 20.dp,
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (template.body.isNotBlank()) {
                TemplateBodyPreview(
                    body = template.body,
                    maxLines = 3,
                )
            }

            if (placeholders.isNotEmpty()) {
                TemplatePlaceholderChipsRow(placeholders = placeholders)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = accountEmail ?: stringResource(R.string.templates_scope_all_accounts),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (template.usageCount > 0L) {
                    val count = template.usageCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    Text(
                        text = pluralStringResource(R.plurals.templates_usage_count, count, count),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TemplateEditorDialog(
    existing: EmailTemplate?,
    accounts: List<Account>,
    onSave: (title: String, subject: String?, body: String, accountId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedAccountId by rememberSaveable(existing?.id) { mutableStateOf(existing?.accountId) }
    var scopeMenuExpanded by remember { mutableStateOf(false) }

    val selectedAccountLabel =
        accounts.firstOrNull { it.id == selectedAccountId }?.email
            ?: stringResource(R.string.templates_scope_all_accounts)

    TemplateFormDialog(
        dialogTitle =
            if (existing == null) {
                stringResource(R.string.templates_new_dialog_title)
            } else {
                stringResource(R.string.templates_edit_dialog_title)
            },
        initialTitle = existing?.title.orEmpty(),
        initialSubject = existing?.subject.orEmpty(),
        initialBody = existing?.body.orEmpty(),
        stateKey = existing?.id,
        onConfirm = { title, subject, body ->
            onSave(title, subject, body, selectedAccountId)
        },
        onDismiss = onDismiss,
        extraContent = { subject, body ->
            val detectedPlaceholders =
                remember(subject, body) {
                    TemplatePlaceholders.extract(subject, body)
                }
            if (detectedPlaceholders.isNotEmpty()) {
                TemplatePlaceholderChipsRow(placeholders = detectedPlaceholders)
            }
            if (accounts.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { scopeMenuExpanded = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${stringResource(R.string.templates_scope_label)}: $selectedAccountLabel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = scopeMenuExpanded,
                        onDismissRequest = { scopeMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.templates_scope_all_accounts)) },
                            onClick = {
                                selectedAccountId = null
                                scopeMenuExpanded = false
                            },
                        )
                        for (account in accounts) {
                            DropdownMenuItem(
                                text = { Text(account.email) },
                                onClick = {
                                    selectedAccountId = account.id
                                    scopeMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun TemplatePreviewDialog(
    template: EmailTemplate,
    accountEmail: String?,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val placeholders =
        remember(template.subject, template.body) {
            TemplatePlaceholders.extract(template.subject, template.body)
        }
    StationeryDialog(
        onDismissRequest = onDismiss,
        title = template.title,
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!template.subject.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.templates_subject_preview, template.subject.orEmpty()),
                        style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = template.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (placeholders.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    TemplatePlaceholderChipsRow(placeholders = placeholders)
                }
                Text(
                    text = accountEmail ?: stringResource(R.string.templates_scope_all_accounts),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        onConfirm = onEdit,
        confirmContent = { Text(stringResource(R.string.templates_edit_action)) },
        onDismiss = onDismiss,
        dismissContent = { Text(stringResource(R.string.compose_close)) },
    )
}
