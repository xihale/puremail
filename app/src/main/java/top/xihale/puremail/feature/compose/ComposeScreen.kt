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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.inbox.attachmentIconFor
import top.xihale.puremail.feature.inbox.formatAttachmentChipDisplay
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.ProviderEmblemBadge
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.providerIconResForHostOrEmail
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import java.io.File
import java.util.UUID

private val ADDRESS_LABEL_MIN_WIDTH = 56.dp

/**
 * Things 3 × PureMail tactile paper-on-tray Compose screen:
 * - Calm chrome-free top header (`Close` + title + `Save Draft` + Inbox Blue `Send` pill)
 * - Elevated Addressing Paper Card (`From` with bespoke provider emblem + aligned `To`/`Cc`/`Bcc`)
 * - Dedicated Tactile Writing Paper Sheet (Subject + airy Body + inline type-specific attachments)
 * - Single clean IME-aware accessory pill with thumb-reachable Attach + formatting/undo actions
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
            icon = Icons.Rounded.BookmarkBorder,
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
                    scrolledContainerColor = MaterialTheme.colorScheme.surface,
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
                        onClick = viewModel::saveDraft,
                        enabled = !state.isSending && !state.isSavingDraft,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BookmarkBorder,
                            contentDescription = stringResource(R.string.compose_save_draft),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                    Button(
                        onClick = viewModel::send,
                        enabled = !state.isSending && !state.isLoading,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .padding(end = OpenMailboxSpacing.md)
                            .height(40.dp),
                    ) {
                        if (state.isSending) {
                            ExpressiveLoadingIndicator(
                                size = 16.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.compose_send),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            ComposeAccessoryBar(
                canUndo = state.canUndoBody,
                enabled = !state.isSending,
                onAttach = { documentPickerLauncher.launch(arrayOf("*/*")) },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            // Inline error banner (only when present)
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
                    modifier = Modifier.fillMaxWidth(),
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

            // 1. Elevated Addressing Paper Card (From / To / Cc / Bcc)
            val selectedAccount = state.accounts.firstOrNull { it.id == state.selectedAccountId }
            Surface(
                shape = StationeryTileShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = thingsPaperBorder(),
                shadowElevation = thingsPaperShadowElevation(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // From selector row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showFromMenu = true }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.compose_field_from),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = ADDRESS_LABEL_MIN_WIDTH),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (selectedAccount != null) {
                                    ProviderEmblemBadge(
                                        iconRes = providerIconResForHostOrEmail(
                                            selectedAccount.imap.host,
                                            selectedAccount.email,
                                        ),
                                        size = 26.dp,
                                        iconSize = 14.dp,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                }
                                Text(
                                    text = state.selectedFrom?.email
                                        ?: selectedAccount?.email
                                        ?: stringResource(R.string.compose_no_account),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = stringResource(R.string.compose_choose_sender),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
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

                    // To row + Cc/Bcc expand toggle
                    RecipientChipRow(
                        label = stringResource(R.string.compose_field_to),
                        recipients = state.to,
                        input = state.toInput,
                        onInputChange = { viewModel.updateRecipientInput(RecipientField.TO, it) },
                        onCommit = { viewModel.commitRecipientInput(RecipientField.TO) },
                        onRemove = { viewModel.removeRecipient(RecipientField.TO, it) },
                        trailingAction = {
                            Surface(
                                onClick = { viewModel.setShowCcBcc(!state.showCcBcc) },
                                shape = CircleShape,
                                color = if (state.showCcBcc) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                            ) {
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
                                    tint = if (state.showCcBcc) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier
                                        .padding(6.dp)
                                        .size(18.dp),
                                )
                            }
                        },
                    )

                    // Collapsible Cc & Bcc rows
                    AnimatedVisibility(
                        visible = state.showCcBcc,
                        enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            RecipientChipRow(
                                label = stringResource(R.string.compose_field_cc),
                                recipients = state.cc,
                                input = state.ccInput,
                                onInputChange = { viewModel.updateRecipientInput(RecipientField.CC, it) },
                                onCommit = { viewModel.commitRecipientInput(RecipientField.CC) },
                                onRemove = { viewModel.removeRecipient(RecipientField.CC, it) },
                            )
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
                }
            }

            // Autocomplete address suggestions (elevated paper dropdown)
            AnimatedVisibility(
                visible = state.suggestions.isNotEmpty(),
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Surface(
                    shape = StationeryInputShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        state.suggestions.forEach { address ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.selectSuggestion(address) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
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
                        }
                    }
                }
            }

            // 2. Dedicated Tactile Writing Paper Sheet (Subject + Body + Inline Attachments)
            Surface(
                shape = StationeryTileShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = thingsPaperBorder(),
                shadowElevation = thingsPaperShadowElevation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 360.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Editorial Subject input
                    BasicTextField(
                        value = state.subject,
                        onValueChange = viewModel::updateSubject,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { innerTextField ->
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (state.subject.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.compose_field_subject),
                                        style = MaterialTheme.typography.titleLarge.copy(
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = (-0.3).sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )

                    // Spacious Body editor
                    BasicTextField(
                        value = state.body,
                        onValueChange = viewModel::updateBody,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.5.sp,
                            lineHeight = 24.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 240.dp),
                        decorationBox = { innerTextField ->
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (state.body.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.compose_body_placeholder),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 15.5.sp,
                                            lineHeight = 24.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f),
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )

                    // Inline type-specific attachment chips inside the writing paper
                    if (state.attachments.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            state.attachments.forEach { attachment ->
                                ComposeAttachmentChip(
                                    attachment = attachment,
                                    onRemove = { viewModel.removeAttachment(attachment.path) },
                                )
                            }
                        }
                    }

                    // Muted inline signature block
                    if (state.signature.isNotBlank() || state.includeSentFromFooter) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (state.signature.isNotBlank()) {
                                Text(
                                    text = state.signature,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                )
                            }
                            if (state.includeSentFromFooter) {
                                Text(
                                    text = stringResource(R.string.compose_sent_from_footer),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                )
                            }
                        }
                    }

                    // Collapsible quoted / forwarded text pill
                    if (!state.quotedText.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showQuoted = !showQuoted },
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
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
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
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
                    ProviderEmblemBadge(
                        iconRes = providerIconResForHostOrEmail(account.imap.host, account.email),
                        size = 28.dp,
                        iconSize = 15.dp,
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = RoundedCornerShape(8.dp),
                    )
                },
                onClick = { onSelectAccount(account.id) },
            )
        }
        val extraAliases = identities.drop(1)
        if (extraAliases.isNotEmpty() && selectedAccountId != null) {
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
            .defaultMinSize(minHeight = 44.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = ADDRESS_LABEL_MIN_WIDTH),
        )
        Spacer(modifier = Modifier.width(12.dp))
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            recipients.forEach { address ->
                Surface(
                    onClick = { onRemove(address.email) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = address.name?.takeIf { it.isNotBlank() } ?: address.email,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 180.dp),
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.compose_remove_recipient, address.email),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
            BasicTextField(
                value = input,
                onValueChange = onInputChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { onCommit() },
                    onDone = { onCommit() },
                ),
                modifier = Modifier
                    .widthIn(min = 120.dp)
                    .padding(vertical = 6.dp),
                decorationBox = { innerTextField ->
                    if (input.isEmpty() && recipients.isEmpty()) {
                        Text(
                            text = stringResource(R.string.compose_add_recipient),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        )
                    }
                    innerTextField()
                },
            )
        }
        if (trailingAction != null) {
            Spacer(modifier = Modifier.width(6.dp))
            trailingAction()
        }
    }
}

@Composable
private fun ComposeAttachmentChip(
    attachment: OutgoingAttachment,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    val display = remember(attachment.filename, attachment.mimeType, fallbackTitle) {
        formatAttachmentChipDisplay(
            filename = attachment.filename,
            mimeType = attachment.mimeType,
            fallbackTitle = fallbackTitle,
        )
    }
    val icon = remember(attachment.filename, attachment.mimeType) {
        attachmentIconFor(attachment.filename, attachment.mimeType)
    }

    Surface(
        onClick = onRemove,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = display.title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 156.dp),
            )
            if (display.typeTag != null) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                ) {
                    Text(
                        text = display.typeTag,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.compose_remove_attachment),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

/**
 * Single clean IME-aware floating accessory pill (no double-boxed bar):
 * thumb-reachable Attach on the left, compact formatting & undo on the right.
 */
@Composable
private fun ComposeAccessoryBar(
    canUndo: Boolean,
    enabled: Boolean,
    onAttach: () -> Unit,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onBulletList: () -> Unit,
    onLink: () -> Unit,
    onUndo: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            shadowElevation = thingsPaperShadowElevation(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    onClick = onAttach,
                    enabled = enabled,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = stringResource(R.string.compose_attach_file),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.inbox_attachment_badge),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(onClick = onBold, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Rounded.FormatBold,
                            contentDescription = stringResource(R.string.compose_format_bold),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onItalic, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Rounded.FormatItalic,
                            contentDescription = stringResource(R.string.compose_format_italic),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onBulletList, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.FormatListBulleted,
                            contentDescription = stringResource(R.string.compose_format_bullet_list),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onLink, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Rounded.Link,
                            contentDescription = stringResource(R.string.compose_format_insert_link),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = stringResource(R.string.compose_format_undo),
                            modifier = Modifier.size(20.dp),
                        )
                    }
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
