package top.xihale.puremail.feature.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.UndoSnackbarEffect
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.Block
import top.xihale.puremail.util.runSuspendCatching

/**
 * Blocked senders management screen reachable from Security & Privacy settings.
 * Allows searching, reviewing, and immediately unblocking blocked sender addresses with Undo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedSendersScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel =
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = state.settings.hapticsEnabled)
    val snackbarHostState = remember { SnackbarHostState() }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    UndoSnackbarEffect(
        activeUndoFlow = mailRepository.undoManager.activeEntry,
        snackbarHostState = snackbarHostState,
        onUndo = {
            mailRepository.applicationScope.launch(Dispatchers.IO) {
                runSuspendCatching { mailRepository.undoManager.undo() }
            }
        },
        onDismiss = mailRepository.undoManager::dismiss,
    )

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    val blockedRules =
        remember(state.streamRules) {
            state.streamRules
                .filter { it.scopeKind == StreamScopeKind.SENDER && it.deliveryMode == DeliveryMode.BLOCK }
                .sortedBy { it.scopeValue.lowercase() }
        }
    val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val normalizedQuery = searchQuery.trim().lowercase()
    val filteredRules =
        remember(blockedRules, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                blockedRules
            } else {
                blockedRules.filter { it.scopeValue.lowercase().contains(normalizedQuery) }
            }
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
                title = stringResource(R.string.blocked_senders_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
        ) {
            if (blockedRules.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Block,
                    title = stringResource(R.string.blocked_senders_empty_title),
                    subtitle = stringResource(R.string.blocked_senders_empty_body),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.blocked_senders_search_placeholder)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.search_clear),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = StationeryInputShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                )

                if (filteredRules.isEmpty()) {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.blocked_senders_no_matches, searchQuery.trim()),
                        subtitle = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LazyColumn(
                        contentPadding =
                            PaddingValues(
                                horizontal = OpenMailboxSpacing.lg,
                                vertical = OpenMailboxSpacing.sm,
                            ),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items = filteredRules, key = { it.id }) { rule ->
                            val accountLabel =
                                rule.accountId?.let { id ->
                                    accountsById[id]?.let { it.displayName.ifBlank { it.email } }
                                } ?: stringResource(R.string.blocked_senders_all_accounts)

                            Surface(
                                shape = StationeryInputShape,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = thingsPaperBorder(),
                                shadowElevation = thingsPaperShadowElevation(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                start = OpenMailboxSpacing.lg,
                                                end = OpenMailboxSpacing.sm,
                                                top = OpenMailboxSpacing.md,
                                                bottom = OpenMailboxSpacing.md,
                                            ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Block,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.padding(8.dp),
                                        )
                                    }

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = rule.scopeValue,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = accountLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    TextButton(
                                        onClick = {
                                            haptics.confirm()
                                            viewModel.unblockRule(
                                                rule = rule,
                                                undoMessage =
                                                    resources.getString(
                                                        R.string.spam_undo_unblocked_sender,
                                                        rule.scopeValue,
                                                    ),
                                            )
                                        },
                                        shape = CircleShape,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.blocked_senders_action_unblock),
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
                        }
                    }
                }
            }
        }
    }
}
