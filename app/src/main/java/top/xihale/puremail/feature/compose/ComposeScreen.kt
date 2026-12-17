package top.xihale.puremail.feature.compose

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Drafts
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EditorialHairline
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.StationeryInputShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Material 3 Expressive Compose Email screen matching `stitch_design_spec.md` §5.4.
 * Supports New, Reply, ReplyAll, Forward, Draft, and `mailto:` prefill, with
 * From identity selector, To/Cc/Bcc chip inputs, attachment picker, signature preview,
 * and floating tonal formatting dock above the IME.
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalLayoutApi::class,
)
@Composable
fun ComposeScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialParams: ComposeInitialParams = ComposeInitialParams(),
    viewModel: ComposeViewModel = viewModel(
        factory = ComposeViewModel.factory(mailRepository, settingsRepository, initialParams),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showDiscardDialog by remember { mutableStateOf(false) }
    var showFromMenu by remember { mutableStateOf(false) }
    var showQuoted by remember { mutableStateOf(false) }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> copyUriToAttachmentCache(context, uri) }
            }
            viewModel.addAttachments(copied)
        }
    }

    LaunchedEffect(state.sentSuccess, state.draftSaved) {
        if (state.sentSuccess || state.draftSaved) {
            onNavigateBack()
        }
    }

    val handleClose: () -> Unit = {
        if (state.hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            onNavigateBack()
        }
    }

    BackHandler(enabled = state.hasUnsavedChanges) {
        showDiscardDialog = true
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            title = stringResource(R.string.compose_discard_dialog_title),
            message = stringResource(R.string.compose_discard_dialog_message),
            confirmLabel = stringResource(R.string.compose_save_draft),
            dismissLabel = stringResource(R.string.compose_discard),
            icon = Icons.Rounded.Drafts,
            onConfirm = {
                showDiscardDialog = false
                viewModel.saveDraft()
            },
            onDismiss = {
                showDiscardDialog = false
                onNavigateBack()
            },
        )
    }

    val topTitle = when (state.mode) {
        ComposeMode.NEW -> stringResource(R.string.compose_title_new)
        ComposeMode.REPLY -> stringResource(R.string.compose_title_reply)
        ComposeMode.REPLY_ALL -> stringResource(R.string.compose_title_reply_all)
        ComposeMode.FORWARD -> stringResource(R.string.compose_title_forward)
        ComposeMode.DRAFT -> stringResource(R.string.compose_title_draft)
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                navigationIcon = {
                    IconButton(onClick = handleClose) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.compose_close),
                        )
                    }
                },
                title = {
                    Text(
                        text = topTitle,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp,
                        ),
                    )
                },
                actions = {
                    IconButton(
                        onClick = { documentPickerLauncher.launch(arrayOf("*/*")) },
                        enabled = !state.isSending,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = stringResource(R.string.compose_attach_file),
                        )
                    }
                    IconButton(
                        onClick = viewModel::saveDraft,
                        enabled = !state.isSending && !state.isSavingDraft,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Drafts,
                            contentDescription = stringResource(R.string.compose_save_draft),
                        )
                    }
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                    Button(
                        onClick = viewModel::send,
                        enabled = !state.isSending && !state.isLoading,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.padding(end = OpenMailboxSpacing.sm),
                    ) {
                        if (state.isSending) {
                            ExpressiveLoadingIndicator(
                                size = 16.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.compose_send),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            ComposeBottomDock(
                attachments = state.attachments,
                canUndo = state.canUndoBody,
                onRemoveAttachment = viewModel::removeAttachment,
                onBold = { viewModel.applyBodySnippet(context.getString(R.string.compose_snippet_bold)) },
                onItalic = { viewModel.applyBodySnippet(context.getString(R.string.compose_snippet_italic)) },
                onBulletList = { viewModel.applyBodySnippet("\n- ") },
                onLink = { viewModel.applyBodySnippet(context.getString(R.string.compose_snippet_link)) },
                onUndo = viewModel::undoBody,
            )
        },
    ) { innerPadding ->
        if (state.isLoading) {
            FullScreenExpressiveLoading(
                message = stringResource(R.string.compose_preparing_message),
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            // Inline error banner
            val resolvedError = when {
                state.errorResId != null && state.errorArg != null ->
                    stringResource(state.errorResId!!, state.errorArg!!)
                state.errorResId != null ->
                    stringResource(state.errorResId!!)
                else -> state.error
            }
            AnimatedVisibility(
                visible = resolvedError != null,
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Surface(
                    shape = StationeryInputShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                ) {
                    Row(
                        modifier = Modifier.padding(OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Text(
                            text = resolvedError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = viewModel::clearError,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.compose_dismiss_error),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // From selector row
            val selectedAccount = state.accounts.firstOrNull { it.id == state.selectedAccountId }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.compose_field_from),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(48.dp),
                )
                Box {
                    InputChip(
                        selected = true,
                        onClick = { showFromMenu = true },
                        label = {
                            Text(
                                text = state.selectedFrom?.email
                                    ?: selectedAccount?.email
                                    ?: stringResource(R.string.compose_no_account),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = selectedAccount?.let { account ->
                            {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(accountColorFromArgb(account.color)),
                                )
                            }
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = stringResource(R.string.compose_choose_sender),
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                    FromIdentityDropdownMenu(
                        expanded = showFromMenu,
                        accounts = state.accounts,
                        selectedAccountId = state.selectedAccountId,
                        identities = state.availableFromIdentities,
                        onDismiss = { showFromMenu = false },
                        onSelectAccount = { id ->
                            viewModel.selectAccount(id)
                            showFromMenu = false
                        },
                        onSelectIdentity = { addr ->
                            viewModel.selectFromIdentity(addr)
                            showFromMenu = false
                        },
                    )
                }
            }

            EditorialHairline()

            // To field
            RecipientChipRow(
                label = stringResource(R.string.compose_field_to),
                recipients = state.to,
                input = state.toInput,
                onInputChange = { viewModel.updateRecipientInput(RecipientField.TO, it) },
                onCommit = { viewModel.commitRecipientInput(RecipientField.TO) },
                onRemove = { viewModel.removeRecipient(RecipientField.TO, it) },
                trailingAction = {
                    IconButton(onClick = { viewModel.setShowCcBcc(!state.showCcBcc) }) {
                        Icon(
                            imageVector = if (state.showCcBcc) {
                                Icons.Rounded.ExpandLess
                            } else {
                                Icons.Rounded.ExpandMore
                            },
                            contentDescription = if (state.showCcBcc) {
                                stringResource(R.string.compose_hide_cc_bcc)
                            } else {
                                stringResource(R.string.compose_show_cc_bcc)
                            },
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )

            // Cc & Bcc fields
            AnimatedVisibility(
                visible = state.showCcBcc,
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Column {
                    EditorialHairline()
                    RecipientChipRow(
                        label = stringResource(R.string.compose_field_cc),
                        recipients = state.cc,
                        input = state.ccInput,
                        onInputChange = { viewModel.updateRecipientInput(RecipientField.CC, it) },
                        onCommit = { viewModel.commitRecipientInput(RecipientField.CC) },
                        onRemove = { viewModel.removeRecipient(RecipientField.CC, it) },
                    )
                    EditorialHairline()
                    RecipientChipRow(
                        label = stringResource(R.string.compose_field_bcc),
                        recipients = state.bcc,
                        input = state.bccInput,
                        onInputChange = { viewModel.updateRecipientInput(RecipientField.BCC, it) },
                        onCommit = { viewModel.commitRecipientInput(RecipientField.BCC) },
                        onRemove = { viewModel.removeRecipient(RecipientField.BCC, it) },
                    )
                }
            }

            // Autocomplete address suggestions
            AnimatedVisibility(
                visible = state.suggestions.isNotEmpty(),
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
                ) {
                    Column {
                        state.suggestions.forEachIndexed { idx, address ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.selectSuggestion(address) }
                                    .padding(horizontal = OpenMailboxSpacing.md, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    if (!address.name.isNullOrBlank()) {
                                        Text(
                                            text = address.name.orEmpty(),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Text(
                                        text = address.email,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (idx < state.suggestions.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    }
                }
            }

            EditorialHairline()

            // Subject input
            BasicTextField(
                value = state.subject,
                onValueChange = viewModel::updateSubject,
                singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
                    ) {
                        if (state.subject.isEmpty()) {
                            Text(
                                text = stringResource(R.string.compose_field_subject),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            )
                        }
                        innerTextField()
                    }
                },
            )

            EditorialHairline()

            // Body editor
            BasicTextField(
                value = state.body,
                onValueChange = viewModel::updateBody,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 200.dp)
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.lg),
                    ) {
                        if (state.body.isEmpty()) {
                            Text(
                                text = stringResource(R.string.compose_body_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        }
                        innerTextField()
                    }
                },
            )

            // Muted auto-appended signature preview block
            if (state.signature.isNotBlank() || state.includeSentFromFooter) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                ) {
                    Column(modifier = Modifier.padding(OpenMailboxSpacing.md)) {
                        Text(
                            text = stringResource(R.string.compose_signature_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                        if (state.signature.isNotBlank()) {
                            Text(
                                text = state.signature,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.includeSentFromFooter) {
                            Text(
                                text = stringResource(R.string.compose_sent_from_footer),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
            }

            // Collapsible quoted / forwarded text preview
            if (!state.quotedText.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm)
                        .clickable { showQuoted = !showQuoted },
                ) {
                    Column(modifier = Modifier.padding(OpenMailboxSpacing.md)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (showQuoted) {
                                    stringResource(R.string.compose_hide_quoted)
                                } else {
                                    stringResource(R.string.compose_show_quoted)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Icon(
                                imageVector = if (showQuoted) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        AnimatedVisibility(
                            visible = showQuoted,
                            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                                fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                                fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                        ) {
                            Text(
                                text = state.quotedText.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = OpenMailboxSpacing.sm),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
        }
    }
}

@Composable
private fun FromIdentityDropdownMenu(
    expanded: Boolean,
    accounts: List<Account>,
    selectedAccountId: String?,
    identities: List<Address>,
    onDismiss: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onSelectIdentity: (Address) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        accounts.forEach { account ->
            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            text = account.displayName.ifBlank { account.email },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = account.email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(accountColorFromArgb(account.color)),
                    )
                },
                onClick = { onSelectAccount(account.id) },
            )
        }
        val extraAliases = identities.drop(1)
        if (extraAliases.isNotEmpty() && selectedAccountId != null) {
            HorizontalDivider()
            extraAliases.forEach { alias ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = alias.name?.takeIf { it.isNotBlank() } ?: alias.email,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.compose_alias_format, alias.email),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { onSelectIdentity(alias) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecipientChipRow(
    label: String,
    recipients: List<Address>,
    input: String,
    onInputChange: (String) -> Unit,
    onCommit: () -> Unit,
    onRemove: (String) -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .padding(start = OpenMailboxSpacing.lg, end = OpenMailboxSpacing.sm, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(48.dp),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            recipients.forEach { address ->
                InputChip(
                    selected = false,
                    onClick = { onRemove(address.email) },
                    shape = MaterialTheme.shapes.extraSmall,
                    label = {
                        Text(
                            text = address.name?.takeIf { it.isNotBlank() } ?: address.email,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.compose_remove_recipient, address.email),
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
            BasicTextField(
                value = input,
                onValueChange = onInputChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onCommit() }),
                modifier = Modifier
                    .widthIn(min = 120.dp)
                    .padding(vertical = 8.dp),
                decorationBox = { innerTextField ->
                    if (input.isEmpty() && recipients.isEmpty()) {
                        Text(
                            text = stringResource(R.string.compose_add_recipient),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                    innerTextField()
                },
            )
        }
        trailingAction?.invoke()
    }
}

@Composable
private fun ComposeBottomDock(
    attachments: List<OutgoingAttachment>,
    canUndo: Boolean,
    onRemoveAttachment: (String) -> Unit,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onBulletList: () -> Unit,
    onLink: () -> Unit,
    onUndo: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = OpenMailboxSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        if (attachments.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = OpenMailboxSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                items(
                    items = attachments,
                    key = { it.path },
                    contentType = { "attachment" },
                ) { attachment ->
                    InputChip(
                        selected = true,
                        onClick = { onRemoveAttachment(attachment.path) },
                        shape = MaterialTheme.shapes.small,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = {
                            Text(
                                text = attachment.filename,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.compose_remove_attachment),
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
            }
        }

        // M3 Expressive tonal pill formatting toolbar
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = OpenMailboxSpacing.lg),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = OpenMailboxSpacing.sm, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
            ) {
                IconButton(onClick = onBold) {
                    Icon(Icons.Rounded.FormatBold, contentDescription = stringResource(R.string.compose_format_bold))
                }
                IconButton(onClick = onItalic) {
                    Icon(Icons.Rounded.FormatItalic, contentDescription = stringResource(R.string.compose_format_italic))
                }
                IconButton(onClick = onBulletList) {
                    Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, contentDescription = stringResource(R.string.compose_format_bullet_list))
                }
                IconButton(onClick = onLink) {
                    Icon(Icons.Rounded.Link, contentDescription = stringResource(R.string.compose_format_insert_link))
                }
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = stringResource(R.string.compose_format_undo))
                }
            }
        }
    }
}

private fun copyUriToAttachmentCache(context: Context, uri: Uri): OutgoingAttachment? {
    val resolver = context.contentResolver
    val mimeType = resolver.getType(uri) ?: "application/octet-stream"
    var filename = "attachment"
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { filename = it }
            }
        }
    }
    val dir = File(context.cacheDir, "compose_attachments").apply { mkdirs() }
    val dest = File(dir, "${UUID.randomUUID()}_$filename")
    return runCatching {
        resolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        OutgoingAttachment(
            path = dest.absolutePath,
            filename = filename,
            mimeType = mimeType,
        )
    }.getOrNull()
}
