package top.xihale.puremail.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.InboxRuleAction
import top.xihale.puremail.core.InboxRuleCondition
import top.xihale.puremail.core.InboxRuleMatchMode
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.feature.mailboxes.mailboxHierarchicalDisplayName
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveFormMaxWidth
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.DragIndicator
import top.xihale.puremail.ui.icons.Tune
import top.xihale.puremail.ui.icons.WarningAmber

/**
 * Material 3 Expressive Inbox rules screen showing a top "Run all" action, helper caption,
 * drag-reorderable stack of rule cards with condition/action summaries, missing-folder warning
 * badges, enable switches, and a bottom-right "New rule" Extended FAB.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxRulesSettingsScreen(
    mailRepository: MailRepository,
    onNavigateBack: () -> Unit,
    onCreateRule: () -> Unit,
    onEditRule: (ruleId: String) -> Unit,
    modifier: Modifier = Modifier,
    onShowRunResult: ((InboxRuleRunResult) -> Unit)? = null,
    viewModel: InboxRulesViewModel =
        viewModel(factory = InboxRulesViewModel.factory(mailRepository)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var localRules by remember { mutableStateOf(state.rules) }
    var draggingRuleId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(state.rules, draggingRuleId) {
        if (draggingRuleId == null) {
            localRules = state.rules
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.reorderFailedEvents.collect {
            if (draggingRuleId == null) {
                localRules = viewModel.uiState.value.rules
            }
        }
    }

    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.errors.collect { error ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = error.resolve(resources),
                duration = SnackbarDuration.Short,
            )
        }
    }

    val mailboxesById = remember(state.mailboxes) { state.mailboxes.associateBy { it.id } }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_inbox_rules_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                actions = {
                    TextButton(
                        enabled = state.hasEnabledRules && !state.isRunning,
                        onClick = {
                            scope.launch {
                                viewModel.runAllRules().onSuccess { result ->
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
                            }
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_rules_run_all),
                            fontWeight = FontWeight.Medium,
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
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onCreateRule,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(16.dp),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.inbox_rules_new_rule),
                        fontWeight = FontWeight.Medium,
                    )
                },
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
            if (localRules.isEmpty()) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_rules_caption),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyState(
                            icon = Icons.Rounded.Tune,
                            title = stringResource(R.string.inbox_rules_empty_title),
                            subtitle = stringResource(R.string.inbox_rules_empty_subtitle),
                        )
                    }
                }
            } else {
                val swapThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
                val moveUpLabel = stringResource(R.string.inbox_rules_move_up)
                val moveDownLabel = stringResource(R.string.inbox_rules_move_down)

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding =
                        PaddingValues(
                            start = OpenMailboxSpacing.md,
                            end = OpenMailboxSpacing.md,
                            top = 8.dp,
                            bottom = 112.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "inbox_rules_caption") {
                        Text(
                            text = stringResource(R.string.inbox_rules_caption),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items = localRules,
                        key = { _, rule -> rule.id },
                    ) { index, rule ->
                        val isDragging = draggingRuleId == rule.id
                        val hasMissingFolder =
                            rule.hasMissingTargetFolder(
                                mailboxesById = mailboxesById,
                                accountCount = state.accounts.size,
                            )
                        val conditionSummary = formatRuleConditionsSummary(rule, resources)
                        val actionSummary = formatRuleActionsSummary(rule, mailboxesById, resources)

                        val accessibilityActions =
                            buildList {
                                if (index > 0) {
                                    add(
                                        CustomAccessibilityAction(moveUpLabel) {
                                            viewModel.moveRule(index, index - 1)
                                            true
                                        },
                                    )
                                }
                                if (index < localRules.lastIndex) {
                                    add(
                                        CustomAccessibilityAction(moveDownLabel) {
                                            viewModel.moveRule(index, index + 1)
                                            true
                                        },
                                    )
                                }
                            }

                        InboxRuleCard(
                            rule = rule,
                            conditionSummary = conditionSummary,
                            actionSummary = actionSummary,
                            hasMissingFolder = hasMissingFolder,
                            isDragging = isDragging,
                            dragOffsetY = if (isDragging) dragOffsetY else 0f,
                            accessibilityActions = accessibilityActions,
                            onClick = { onEditRule(rule.id) },
                            onToggleEnabled = { enabled -> viewModel.toggleRule(rule.id, enabled) },
                            onDragStart = {
                                draggingRuleId = rule.id
                                dragOffsetY = 0f
                            },
                            onDragDelta = { deltaY ->
                                dragOffsetY += deltaY
                                val currentIndex = localRules.indexOfFirst { it.id == rule.id }
                                if (currentIndex >= 0) {
                                    if (dragOffsetY > swapThresholdPx && currentIndex < localRules.lastIndex) {
                                        val mutable = localRules.toMutableList()
                                        val item = mutable.removeAt(currentIndex)
                                        mutable.add(currentIndex + 1, item)
                                        localRules = mutable
                                        dragOffsetY -= swapThresholdPx
                                    } else if (dragOffsetY < -swapThresholdPx && currentIndex > 0) {
                                        val mutable = localRules.toMutableList()
                                        val item = mutable.removeAt(currentIndex)
                                        mutable.add(currentIndex - 1, item)
                                        localRules = mutable
                                        dragOffsetY += swapThresholdPx
                                    }
                                }
                            },
                            onDragEnd = {
                                val orderedIds = localRules.map { it.id }
                                draggingRuleId = null
                                dragOffsetY = 0f
                                viewModel.reorderRules(orderedIds)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InboxRuleCard(
    rule: InboxRule,
    conditionSummary: String,
    actionSummary: String,
    hasMissingFolder: Boolean,
    isDragging: Boolean,
    dragOffsetY: Float,
    accessibilityActions: List<CustomAccessibilityAction>,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val toggleDescription = stringResource(R.string.inbox_rules_toggle_description, rule.name)
    val reorderDescription = stringResource(R.string.inbox_rules_reorder_handle)

    StationeryPaperCard(
        onClick = onClick,
        shadowElevation = if (isDragging) 6.dp else thingsPaperShadowElevation(),
        modifier =
            Modifier
                .fillMaxWidth()
                .zIndex(if (isDragging) 1f else 0f)
                .graphicsLayer {
                    translationY = dragOffsetY
                    alpha = if (rule.enabled) 1f else 0.78f
                }.semantics {
                    if (accessibilityActions.isNotEmpty()) {
                        customActions = accessibilityActions
                    }
                },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .sizeIn(
                            minWidth = StationeryMinTouchTarget,
                            minHeight = StationeryMinTouchTarget,
                        ).semantics { contentDescription = reorderDescription }
                        .pointerInput(rule.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { onDragStart() },
                                onDragCancel = { onDragEnd() },
                                onDragEnd = { onDragEnd() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    onDragDelta(dragAmount.y)
                                },
                            )
                        },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = rule.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasMissingFolder) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(R.string.inbox_rules_missing_folder_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Text(
                    text = conditionSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = actionSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Switch(
                checked = rule.enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.semantics { contentDescription = toggleDescription },
            )
        }
    }
}

internal fun formatRuleConditionsSummary(
    rule: InboxRule,
    resources: Resources,
): String {
    val parts =
        rule.conditions.map { condition ->
            when (condition) {
                is InboxRuleCondition.FromContains -> {
                    resources.getString(R.string.inbox_rules_cond_from_contains, condition.value)
                }

                is InboxRuleCondition.FromEquals -> {
                    resources.getString(R.string.inbox_rules_cond_from_equals, condition.value)
                }

                is InboxRuleCondition.ToOrCcContains -> {
                    resources.getString(R.string.inbox_rules_cond_to_or_cc, condition.value)
                }

                is InboxRuleCondition.SubjectContains -> {
                    resources.getString(R.string.inbox_rules_cond_subject, condition.value)
                }

                InboxRuleCondition.HasAttachment -> {
                    resources.getString(R.string.inbox_rules_cond_has_attachment)
                }
            }
        }
    val joined = parts.joinToString(separator = " · ")
    return when (rule.matchMode) {
        InboxRuleMatchMode.ALL -> resources.getString(R.string.inbox_rules_match_all_prefix, joined)
        InboxRuleMatchMode.ANY -> resources.getString(R.string.inbox_rules_match_any_prefix, joined)
    }
}

internal fun formatRuleActionsSummary(
    rule: InboxRule,
    mailboxesById: Map<String, Mailbox>,
    resources: Resources,
): String {
    val parts =
        buildList {
            for (action in rule.actions) {
                when (action) {
                    is InboxRuleAction.MoveToFolder -> {
                        val mailbox = mailboxesById[action.mailboxId]
                        if (mailbox != null) {
                            val folderName = mailboxHierarchicalDisplayName(mailbox, mailboxesById, resources)
                            add(resources.getString(R.string.inbox_rules_action_move_to, folderName))
                        } else {
                            add(resources.getString(R.string.inbox_rules_action_move_to_missing))
                        }
                    }

                    InboxRuleAction.Archive -> {
                        add(resources.getString(R.string.inbox_rules_action_archive))
                    }

                    InboxRuleAction.MarkAsRead -> {
                        add(resources.getString(R.string.inbox_rules_action_mark_read))
                    }

                    InboxRuleAction.Star -> {
                        add(resources.getString(R.string.inbox_rules_action_star))
                    }

                    InboxRuleAction.DeleteToTrash -> {
                        add(resources.getString(R.string.inbox_rules_action_delete))
                    }
                }
            }
            if (rule.stopProcessing) {
                add(resources.getString(R.string.inbox_rules_action_stop))
            }
        }
    return parts.joinToString(separator = " · ")
}
