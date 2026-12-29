package top.xihale.puremail.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxRuleMatchMode
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.feature.mailboxes.mailboxHierarchicalDisplayName
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.WarningAmber

/**
 * Full-screen editor for creating or editing a multi-condition, multi-action inbox rule,
 * supporting pre-population from an open message and running on existing Inbox messages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxRuleEditorScreen(
    mailRepository: MailRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    ruleId: String? = null,
    prefillAccountId: String? = null,
    prefillSender: String? = null,
    prefillSubject: String? = null,
    prefillHasAttachment: Boolean = false,
    onShowRunResult: ((InboxRuleRunResult) -> Unit)? = null,
    viewModel: InboxRulesViewModel =
        viewModel(factory = InboxRulesViewModel.factory(mailRepository)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val existingRule = remember(state.rules, ruleId) { ruleId?.let { id -> state.rules.find { it.id == id } } }

    var draft by remember(ruleId) {
        mutableStateOf(
            when {
                existingRule != null -> {
                    InboxRuleDraft.fromRule(existingRule)
                }

                !prefillSender.isNullOrBlank() || !prefillSubject.isNullOrBlank() || prefillHasAttachment -> {
                    InboxRuleDraft.fromMessagePrefill(
                        accountId = prefillAccountId,
                        senderEmail = prefillSender,
                        subject = prefillSubject,
                        hasAttachment = prefillHasAttachment,
                    )
                }

                else -> {
                    InboxRuleDraft(accountId = prefillAccountId)
                }
            },
        )
    }
    var initialDraft by remember(ruleId) { mutableStateOf(draft) }
    var initializedFromExisting by remember(ruleId) { mutableStateOf(existingRule != null) }
    var nextConditionId by remember(ruleId) { mutableIntStateOf(draft.conditions.size + 10) }
    var validationError by remember { mutableStateOf<InboxRuleValidationError?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val isBusy = state.isSaving || state.isRunning
    val hasUnsavedChanges = draft != initialDraft

    val handleNavigateBack: () -> Unit = {
        when {
            isBusy -> Unit
            hasUnsavedChanges -> showDiscardConfirm = true
            else -> onNavigateBack()
        }
    }

    val emitRunResult: (InboxRuleRunResult) -> Unit = { result ->
        if (onShowRunResult != null) {
            onShowRunResult(result)
        } else {
            showInboxRuleRunResultSnackbar(
                scope = scope,
                snackbarHostState = snackbarHostState,
                resources = resources,
                result = result,
                onUndo = viewModel::undoRuleRun,
                showUndoErrorSnackbar = false,
            )
        }
    }

    BackHandler(enabled = isBusy) {
        // Prevent dismissing while a save or rule run is in progress.
    }
    BackHandler(enabled = hasUnsavedChanges && !isBusy) {
        showDiscardConfirm = true
    }

    LaunchedEffect(existingRule) {
        if (ruleId != null && existingRule != null && !initializedFromExisting) {
            val loadedDraft = InboxRuleDraft.fromRule(existingRule)
            draft = loadedDraft
            initialDraft = loadedDraft
            nextConditionId = loadedDraft.conditions.size + 10
            initializedFromExisting = true
        }
    }

    val mailboxesById = remember(state.mailboxes) { state.mailboxes.associateBy { it.id } }
    val effectiveAccountId =
        draft.accountId?.trim()?.takeIf { it.isNotEmpty() }
            ?: state.accounts.singleOrNull()?.id
    val requiresSpecificAccountForMove = state.accounts.size > 1 && effectiveAccountId == null

    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.errors.collect { error ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = error.resolve(resources),
                duration = SnackbarDuration.Short,
            )
        }
    }
    val selectableFolders: List<Mailbox> =
        remember(state.mailboxes, effectiveAccountId, requiresSpecificAccountForMove) {
            if (requiresSpecificAccountForMove) {
                emptyList()
            } else {
                state.mailboxes.filter { mailbox ->
                    mailbox.isValidMoveTargetFor(effectiveAccountId)
                }
            }
        }
    val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val selectedFolder = remember(selectableFolders, draft.moveToFolderId) { selectableFolders.find { it.id == draft.moveToFolderId } }
    val hasBrokenSelectedFolder =
        draft.moveToFolderEnabled &&
            !requiresSpecificAccountForMove &&
            draft.moveToFolderId != null &&
            selectedFolder == null

    if (showDeleteConfirm && ruleId != null) {
        ConfirmDialog(
            title = stringResource(R.string.inbox_rules_editor_delete_title),
            message = stringResource(R.string.inbox_rules_editor_delete_message, draft.name.ifBlank { existingRule?.name.orEmpty() }),
            confirmLabel = stringResource(R.string.action_delete),
            isDestructive = true,
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    viewModel.deleteRule(ruleId).onSuccess {
                        onNavigateBack()
                    }
                }
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.inbox_rules_editor_discard_title),
            message = stringResource(R.string.inbox_rules_editor_discard_message),
            confirmLabel = stringResource(R.string.inbox_rules_editor_discard_confirm),
            dismissLabel = stringResource(R.string.inbox_rules_editor_discard_keep),
            isDestructive = true,
            onConfirm = {
                showDiscardConfirm = false
                onNavigateBack()
            },
            onDismiss = { showDiscardConfirm = false },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text =
                            stringResource(
                                if (ruleId == null) R.string.inbox_rules_new_rule else R.string.inbox_rules_edit_rule,
                            ),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(
                        enabled = !isBusy,
                        onClick = handleNavigateBack,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                actions = {
                    if (ruleId != null) {
                        IconButton(
                            enabled = !isBusy,
                            onClick = { showDeleteConfirm = true },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.inbox_rules_editor_delete),
                            )
                        }
                    }
                    TextButton(
                        enabled = !isBusy,
                        onClick = {
                            val resolvedDraft = draft.resolveAccountForSave(state.accounts)
                            val err =
                                resolvedDraft.validate(
                                    mailboxesById = mailboxesById,
                                    accountCount = state.accounts.size,
                                    singleAccountId = state.accounts.singleOrNull()?.id,
                                )
                            if (err != null) {
                                validationError = err
                                return@TextButton
                            }
                            validationError = null
                            scope.launch {
                                viewModel
                                    .saveRule(existingRuleId = ruleId, draft = resolvedDraft)
                                    .onSuccess { (_, runResult) ->
                                        if (runResult != null) {
                                            emitRunResult(runResult)
                                        }
                                        onNavigateBack()
                                    }
                            }
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_rules_editor_save),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
            )
        },
        snackbarHost = {
            PureMailSnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.navigationBarsPadding(),
            )
        },
    ) { innerPadding ->
        AdaptiveCenteredBox(
            maxWidth = AdaptiveFormMaxWidth,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpenMailboxSpacing.md, vertical = 12.dp)
                        .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                validationError?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text =
                                    stringResource(
                                        when (error) {
                                            InboxRuleValidationError.EMPTY_NAME -> R.string.inbox_rules_editor_validation_name
                                            InboxRuleValidationError.NO_VALID_CONDITIONS -> R.string.inbox_rules_editor_validation_conditions
                                            InboxRuleValidationError.NO_ACTIONS -> R.string.inbox_rules_editor_validation_actions
                                            InboxRuleValidationError.MISSING_MOVE_FOLDER -> R.string.inbox_rules_editor_validation_folder
                                            InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT -> R.string.inbox_rules_editor_validation_account_required
                                        },
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                // Rule name
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { value ->
                        draft = draft.copy(name = value)
                        if (validationError == InboxRuleValidationError.EMPTY_NAME) validationError = null
                    },
                    label = { Text(stringResource(R.string.inbox_rules_editor_name_label)) },
                    placeholder = { Text(stringResource(R.string.inbox_rules_editor_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Account selector
                if (state.accounts.size > 1) {
                    var accountMenuExpanded by remember { mutableStateOf(false) }
                    val selectedAccountLabel =
                        draft.accountId?.let { id -> accountsById[id]?.email }
                            ?: stringResource(R.string.inbox_rules_editor_all_accounts)
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { accountMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "${stringResource(R.string.inbox_rules_editor_account_label)}: $selectedAccountLabel",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(imageVector = Icons.Rounded.ExpandMore, contentDescription = null)
                        }
                        DropdownMenu(
                            expanded = accountMenuExpanded,
                            onDismissRequest = { accountMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.inbox_rules_editor_all_accounts)) },
                                onClick = {
                                    accountMenuExpanded = false
                                    draft = draft.withAccountId(null)
                                    if (validationError == InboxRuleValidationError.MISSING_MOVE_FOLDER) {
                                        validationError = null
                                    }
                                },
                            )
                            for (account in state.accounts) {
                                DropdownMenuItem(
                                    text = { Text(account.email) },
                                    onClick = {
                                        accountMenuExpanded = false
                                        draft = draft.withAccountId(account.id)
                                        if (validationError == InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT ||
                                            validationError == InboxRuleValidationError.MISSING_MOVE_FOLDER
                                        ) {
                                            validationError = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // Conditions section
                EditorSectionCard(title = stringResource(R.string.inbox_rules_editor_conditions_section)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = draft.matchMode == InboxRuleMatchMode.ALL,
                            onClick = { draft = draft.copy(matchMode = InboxRuleMatchMode.ALL) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        ) {
                            Text(stringResource(R.string.inbox_rules_editor_match_all))
                        }
                        SegmentedButton(
                            selected = draft.matchMode == InboxRuleMatchMode.ANY,
                            onClick = { draft = draft.copy(matchMode = InboxRuleMatchMode.ANY) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        ) {
                            Text(stringResource(R.string.inbox_rules_editor_match_any))
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    draft.conditions.forEachIndexed { index, condition ->
                        ConditionEditorRow(
                            condition = condition,
                            canRemove = draft.conditions.size > 1,
                            onTypeChange = { newType ->
                                val updated = draft.conditions.toMutableList()
                                updated[index] =
                                    condition.copy(
                                        type = newType,
                                        value = if (newType == InboxRuleConditionType.HAS_ATTACHMENT) "" else condition.value,
                                    )
                                draft = draft.copy(conditions = updated)
                            },
                            onValueChange = { newValue ->
                                val updated = draft.conditions.toMutableList()
                                updated[index] = condition.copy(value = newValue)
                                draft = draft.copy(conditions = updated)
                                if (validationError == InboxRuleValidationError.NO_VALID_CONDITIONS) validationError = null
                            },
                            onRemove = {
                                val updated = draft.conditions.toMutableList()
                                updated.removeAt(index)
                                draft = draft.copy(conditions = updated)
                            },
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val newId = nextConditionId++
                            draft =
                                draft.copy(
                                    conditions =
                                        draft.conditions +
                                            InboxRuleConditionDraft(
                                                id = newId,
                                                type = InboxRuleConditionType.SUBJECT_CONTAINS,
                                                value = "",
                                            ),
                                )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.inbox_rules_editor_add_condition))
                    }
                }

                // Actions section
                EditorSectionCard(title = stringResource(R.string.inbox_rules_editor_actions_section)) {
                    val selectedFolderLabel =
                        selectedFolder?.let { folder ->
                            mailboxHierarchicalDisplayName(folder, mailboxesById)
                        }
                    ActionToggleRow(
                        label =
                            selectedFolderLabel?.let { folderLabel ->
                                stringResource(R.string.inbox_rules_action_move_to, folderLabel)
                            } ?: stringResource(R.string.inbox_rules_editor_choose_folder),
                        checked = draft.moveToFolderEnabled,
                        onCheckedChange = { enabled ->
                            val preservedFolderId =
                                draft.moveToFolderId?.takeIf { id -> selectableFolders.any { it.id == id } }
                            draft =
                                draft.copy(
                                    moveToFolderEnabled = enabled,
                                    moveToFolderId =
                                        if (enabled) {
                                            preservedFolderId ?: selectableFolders.firstOrNull()?.id
                                        } else {
                                            draft.moveToFolderId
                                        },
                                    archiveEnabled = if (enabled) false else draft.archiveEnabled,
                                    deleteToTrashEnabled = if (enabled) false else draft.deleteToTrashEnabled,
                                )
                            if (validationError == InboxRuleValidationError.NO_ACTIONS ||
                                validationError == InboxRuleValidationError.MISSING_MOVE_FOLDER ||
                                validationError == InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT
                            ) {
                                validationError = null
                            }
                        },
                    )

                    if (draft.moveToFolderEnabled) {
                        val moveWarningText =
                            when {
                                requiresSpecificAccountForMove -> stringResource(R.string.inbox_rules_editor_move_requires_account)
                                hasBrokenSelectedFolder -> stringResource(R.string.inbox_rules_missing_folder_warning)
                                selectedFolder == null -> stringResource(R.string.inbox_rules_editor_reselect_folder_prompt)
                                else -> null
                            }
                        if (moveWarningText != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = moveWarningText,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }

                        var folderMenuExpanded by remember { mutableStateOf(false) }
                        Box(modifier = Modifier.fillMaxWidth().padding(start = 12.dp)) {
                            OutlinedButton(
                                enabled = !requiresSpecificAccountForMove && selectableFolders.isNotEmpty(),
                                onClick = { folderMenuExpanded = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text =
                                        selectedFolderLabel
                                            ?: when {
                                                requiresSpecificAccountForMove -> stringResource(R.string.inbox_rules_editor_select_account_first)
                                                selectableFolders.isEmpty() -> stringResource(R.string.inbox_rules_editor_no_folders)
                                                else -> stringResource(R.string.inbox_rules_editor_choose_folder)
                                            },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(imageVector = Icons.Rounded.ExpandMore, contentDescription = null)
                            }
                            DropdownMenu(
                                expanded = folderMenuExpanded,
                                onDismissRequest = { folderMenuExpanded = false },
                            ) {
                                for (folder in selectableFolders) {
                                    val folderLabel = mailboxHierarchicalDisplayName(folder, mailboxesById)
                                    DropdownMenuItem(
                                        text = { Text(folderLabel) },
                                        onClick = {
                                            folderMenuExpanded = false
                                            draft = draft.copy(moveToFolderId = folder.id)
                                            if (validationError == InboxRuleValidationError.MISSING_MOVE_FOLDER ||
                                                validationError == InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT
                                            ) {
                                                validationError = null
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    ActionToggleRow(
                        label = stringResource(R.string.inbox_rules_action_archive),
                        checked = draft.archiveEnabled,
                        onCheckedChange = { enabled ->
                            draft =
                                draft.copy(
                                    archiveEnabled = enabled,
                                    moveToFolderEnabled = if (enabled) false else draft.moveToFolderEnabled,
                                    deleteToTrashEnabled = if (enabled) false else draft.deleteToTrashEnabled,
                                )
                            if (validationError == InboxRuleValidationError.NO_ACTIONS) validationError = null
                        },
                    )

                    ActionToggleRow(
                        label = stringResource(R.string.inbox_rules_action_mark_read),
                        checked = draft.markAsReadEnabled,
                        onCheckedChange = { enabled ->
                            draft = draft.copy(markAsReadEnabled = enabled)
                            if (validationError == InboxRuleValidationError.NO_ACTIONS) validationError = null
                        },
                    )

                    ActionToggleRow(
                        label = stringResource(R.string.inbox_rules_action_star),
                        checked = draft.starEnabled,
                        onCheckedChange = { enabled ->
                            draft = draft.copy(starEnabled = enabled)
                            if (validationError == InboxRuleValidationError.NO_ACTIONS) validationError = null
                        },
                    )

                    ActionToggleRow(
                        label = stringResource(R.string.inbox_rules_action_delete),
                        checked = draft.deleteToTrashEnabled,
                        onCheckedChange = { enabled ->
                            draft =
                                draft.copy(
                                    deleteToTrashEnabled = enabled,
                                    moveToFolderEnabled = if (enabled) false else draft.moveToFolderEnabled,
                                    archiveEnabled = if (enabled) false else draft.archiveEnabled,
                                )
                            if (validationError == InboxRuleValidationError.NO_ACTIONS) validationError = null
                        },
                    )
                }

                // Options section
                EditorSectionCard(title = stringResource(R.string.inbox_rules_editor_options_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.inbox_rules_editor_stop_processing),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = stringResource(R.string.inbox_rules_editor_stop_processing_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = draft.stopProcessing,
                            onCheckedChange = { checked -> draft = draft.copy(stopProcessing = checked) },
                        )
                    }

                    if (ruleId == null) {
                        ActionToggleRow(
                            label = stringResource(R.string.inbox_rules_editor_run_on_save),
                            checked = draft.runOnExistingWhenSaved,
                            onCheckedChange = { checked -> draft = draft.copy(runOnExistingWhenSaved = checked) },
                        )
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = {
                                if (hasUnsavedChanges) {
                                    val resolvedDraft = draft.resolveAccountForSave(state.accounts)
                                    val err =
                                        resolvedDraft.validate(
                                            mailboxesById = mailboxesById,
                                            accountCount = state.accounts.size,
                                            singleAccountId = state.accounts.singleOrNull()?.id,
                                        )
                                    if (err != null) {
                                        validationError = err
                                        return@OutlinedButton
                                    }
                                    validationError = null
                                    scope.launch {
                                        viewModel
                                            .saveAndRunRule(existingRuleId = ruleId, draft = resolvedDraft)
                                            .onSuccess { (savedRule, result) ->
                                                val cleanDraft = InboxRuleDraft.fromRule(savedRule)
                                                draft = cleanDraft
                                                initialDraft = cleanDraft
                                                nextConditionId = cleanDraft.conditions.size + 10
                                                emitRunResult(result)
                                            }
                                    }
                                } else {
                                    scope.launch {
                                        viewModel.runRule(ruleId).onSuccess { result ->
                                            emitRunResult(result)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (hasUnsavedChanges) {
                                        R.string.inbox_rules_editor_save_and_run_existing
                                    } else {
                                        R.string.inbox_rules_editor_run_existing
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            content()
        }
    }
}

@Composable
private fun ConditionEditorRow(
    condition: InboxRuleConditionDraft,
    canRemove: Boolean,
    onTypeChange: (InboxRuleConditionType) -> Unit,
    onValueChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = conditionTypeLabel(condition.type),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(imageVector = Icons.Rounded.ExpandMore, contentDescription = null)
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    for (type in InboxRuleConditionType.entries) {
                        DropdownMenuItem(
                            text = { Text(conditionTypeLabel(type)) },
                            onClick = {
                                menuExpanded = false
                                onTypeChange(type)
                            },
                        )
                    }
                }
            }
            if (canRemove) {
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.inbox_rules_editor_remove_condition),
                    )
                }
            }
        }
        if (condition.type != InboxRuleConditionType.HAS_ATTACHMENT) {
            OutlinedTextField(
                value = condition.value,
                onValueChange = onValueChange,
                placeholder = { Text(stringResource(R.string.inbox_rules_editor_value_placeholder)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun conditionTypeLabel(type: InboxRuleConditionType): String =
    stringResource(
        when (type) {
            InboxRuleConditionType.FROM_CONTAINS -> R.string.inbox_rules_editor_predicate_from_contains
            InboxRuleConditionType.FROM_EQUALS -> R.string.inbox_rules_editor_predicate_from_equals
            InboxRuleConditionType.TO_OR_CC_CONTAINS -> R.string.inbox_rules_editor_predicate_to_or_cc
            InboxRuleConditionType.SUBJECT_CONTAINS -> R.string.inbox_rules_editor_predicate_subject
            InboxRuleConditionType.HAS_ATTACHMENT -> R.string.inbox_rules_editor_predicate_has_attachment
        },
    )

@Composable
private fun ActionToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}
