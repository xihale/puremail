package top.xihale.puremail.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.feature.compose.ComposeFormatAction
import top.xihale.puremail.feature.compose.ComposeMarkdownOutputTransformation
import top.xihale.puremail.feature.compose.ComposeRichText
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.ConnectionDiagnosticsCard
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SettingsSubpageTopBar
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.rememberSyncedTextFieldState
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.AlternateEmail
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.FormatBold
import top.xihale.puremail.ui.icons.FormatItalic
import top.xihale.puremail.ui.icons.FormatListBulleted
import top.xihale.puremail.ui.icons.Link
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.isValidEmailAddress

/**
 * Unified Identity & Signature settings screen for a specific account:
 * per-identity selector pills (Primary + send-as aliases), Sender details (Display name,
 * Email, optional Reply-To), rich-text Email signature editor (bold, italic, bullet list, link),
 * Placement & replies controls, and the "Sent from PureMail" footer toggle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentitySettingsScreen(
    accountId: String,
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
    val account = state.accounts.firstOrNull { it.id == accountId }
    val primaryIdentity =
        remember(state.settings, accountId, account?.email, account?.displayName) {
            state.settings.resolvePrimaryIdentity(
                accountId = accountId,
                accountEmail = account?.email.orEmpty(),
                accountDisplayName = account?.displayName.orEmpty(),
            )
        }
    val aliasIdentities =
        remember(state.settings, accountId, account?.email) {
            state.settings.resolveAliasIdentities(
                accountId = accountId,
                accountEmail = account?.email.orEmpty(),
            )
        }
    val allIdentities =
        remember(primaryIdentity, aliasIdentities) {
            listOf(primaryIdentity) + aliasIdentities
        }

    var selectedIdentityId by rememberSaveable(accountId) {
        mutableStateOf(primaryIdentity.id)
    }
    val selectedIdentity =
        allIdentities.firstOrNull { it.id == selectedIdentityId } ?: primaryIdentity
    LaunchedEffect(allIdentities, selectedIdentityId) {
        if (allIdentities.none { it.id == selectedIdentityId }) {
            selectedIdentityId = primaryIdentity.id
        }
    }

    var displayNameDraft by rememberSaveable(accountId, selectedIdentity.id, selectedIdentity.name) {
        mutableStateOf(selectedIdentity.name)
    }
    var emailDraft by rememberSaveable(accountId, selectedIdentity.id, selectedIdentity.email) {
        mutableStateOf(selectedIdentity.email)
    }
    var replyToDraft by rememberSaveable(accountId, selectedIdentity.id, selectedIdentity.replyTo) {
        mutableStateOf(selectedIdentity.replyTo.orEmpty())
    }
    var signatureValue by remember(accountId, selectedIdentity.id, selectedIdentity.signature) {
        mutableStateOf(TextFieldValue(selectedIdentity.signature))
    }
    var signaturePlacement by rememberSaveable(accountId, selectedIdentity.id, selectedIdentity.signaturePlacement) {
        mutableStateOf(selectedIdentity.signaturePlacement)
    }
    var includeOnReplies by rememberSaveable(
        accountId,
        selectedIdentity.id,
        selectedIdentity.includeSignatureOnReplies,
    ) {
        mutableStateOf(selectedIdentity.includeSignatureOnReplies)
    }

    var showAddAliasDialog by remember { mutableStateOf(false) }
    var pendingDeleteAlias by remember { mutableStateOf<AccountIdentity?>(null) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var linkDraftLabel by remember { mutableStateOf("") }
    var linkDraftUrl by remember { mutableStateOf("https://") }

    val trimmedEmail = emailDraft.trim()
    val trimmedReplyTo = replyToDraft.trim()
    val isEmailValid = selectedIdentity.isPrimary || isValidEmailAddress(trimmedEmail)
    val showEmailError = !selectedIdentity.isPrimary && trimmedEmail.isNotEmpty() && !isEmailValid
    val isReplyToValid = trimmedReplyTo.isEmpty() || isValidEmailAddress(trimmedReplyTo)
    val showReplyToError = trimmedReplyTo.isNotEmpty() && !isReplyToValid
    val canSave = !state.isBusy && isEmailValid && isReplyToValid

    val activeFormats =
        remember(signatureValue) {
            ComposeRichText.activeFormats(signatureValue)
        }
    val linkColor = MaterialTheme.colorScheme.primary
    val markerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val markdownTransformation =
        remember(linkColor, markerColor) {
            ComposeMarkdownOutputTransformation(
                linkColor = linkColor,
                markerColor = markerColor,
            )
        }

    if (showAddAliasDialog) {
        AddAliasDialog(
            onDismiss = { showAddAliasDialog = false },
            onAdd = { name, email, replyTo ->
                val createdId = viewModel.addIdentity(accountId, name, email, replyTo)
                if (createdId != null) {
                    selectedIdentityId = createdId
                    showAddAliasDialog = false
                }
            },
        )
    }

    if (showLinkDialog) {
        StationeryDialog(
            onDismissRequest = { showLinkDialog = false },
            title = stringResource(R.string.compose_link_dialog_title),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                    OutlinedTextField(
                        value = linkDraftLabel,
                        onValueChange = { linkDraftLabel = it },
                        label = { Text(stringResource(R.string.compose_link_text_label)) },
                        singleLine = true,
                        shape = StationeryInputShape,
                        colors = stationeryTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = linkDraftUrl,
                        onValueChange = { linkDraftUrl = it },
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
            onConfirm = {
                signatureValue =
                    ComposeRichText.insertLinkWithDetails(
                        value = signatureValue,
                        label = linkDraftLabel,
                        url = linkDraftUrl,
                    )
                showLinkDialog = false
            },
            confirmEnabled =
                linkDraftUrl.trim().length > "https://".length ||
                    (linkDraftUrl.isNotBlank() && !linkDraftUrl.trim().equals("https://", ignoreCase = true)),
            confirmContent = {
                Text(stringResource(R.string.compose_link_insert))
            },
            onDismiss = { showLinkDialog = false },
            dismissContent = {
                Text(stringResource(R.string.settings_cancel))
            },
        )
    }

    pendingDeleteAlias?.let { alias ->
        ConfirmDialog(
            title = stringResource(R.string.account_remove_alias_dialog_title),
            message = stringResource(R.string.account_remove_alias_dialog_message, alias.email),
            confirmLabel = stringResource(R.string.account_remove_confirm),
            isDestructive = true,
            icon = Icons.Rounded.DeleteOutline,
            onConfirm = {
                pendingDeleteAlias = null
                viewModel.removeIdentity(accountId, alias.id)
                if (selectedIdentityId == alias.id) {
                    selectedIdentityId = primaryIdentity.id
                }
            },
            onDismiss = { pendingDeleteAlias = null },
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.account_edit_identity_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    Button(
                        onClick = {
                            viewModel.saveIdentity(
                                accountId = accountId,
                                identity =
                                    selectedIdentity.copy(
                                        name = displayNameDraft.trim(),
                                        email = if (selectedIdentity.isPrimary) selectedIdentity.email else trimmedEmail,
                                        replyTo = trimmedReplyTo.ifEmpty { null },
                                        signature = signatureValue.text,
                                        signaturePlacement = signaturePlacement,
                                        includeSignatureOnReplies = includeOnReplies,
                                    ),
                            )
                        },
                        enabled = canSave,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        modifier = Modifier.padding(end = OpenMailboxSpacing.sm),
                    ) {
                        if (state.isBusy) {
                            ExpressiveLoadingIndicator(
                                size = 18.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(stringResource(R.string.account_identity_save))
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            // Identity selector pill strip (Primary + aliases + Add alias)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                allIdentities.forEach { identity ->
                    val isSelected = identity.id == selectedIdentity.id
                    val pillText =
                        if (identity.isPrimary) {
                            stringResource(
                                R.string.account_identity_pill_format,
                                stringResource(R.string.account_identity_primary_badge),
                                identity.email.ifBlank { accountId },
                            )
                        } else if (identity.name.isNotBlank()) {
                            stringResource(
                                R.string.account_identity_pill_format,
                                identity.name,
                                identity.email,
                            )
                        } else {
                            identity.email
                        }
                    Surface(
                        onClick = { selectedIdentityId = identity.id },
                        shape = CircleShape,
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        contentColor =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        border =
                            if (isSelected) {
                                BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
                            } else {
                                thingsPaperBorder()
                            },
                        modifier =
                            Modifier
                                .heightIn(min = 40.dp)
                                .semantics { selected = isSelected },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = pillText,
                                style =
                                    MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Surface(
                    onClick = { showAddAliasDialog = true },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.primary,
                    border = thingsPaperBorder(),
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.account_identity_add_alias_pill),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Card 1: Sender details
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_sender_details_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    StationeryTextField(
                        value = displayNameDraft,
                        onValueChange = { displayNameDraft = it },
                        label = { Text(stringResource(R.string.account_display_name_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    StationeryTextField(
                        value = emailDraft,
                        onValueChange = { emailDraft = it },
                        label = {
                            Text(
                                stringResource(
                                    if (selectedIdentity.isPrimary) {
                                        R.string.account_primary_email_label
                                    } else {
                                        R.string.account_alias_email_label
                                    },
                                ),
                            )
                        },
                        singleLine = true,
                        readOnly = selectedIdentity.isPrimary,
                        enabled = !selectedIdentity.isPrimary,
                        isError = showEmailError,
                        supportingText =
                            if (showEmailError) {
                                { Text(stringResource(R.string.settings_error_invalid_alias)) }
                            } else {
                                null
                            },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    StationeryTextField(
                        value = replyToDraft,
                        onValueChange = { replyToDraft = it },
                        label = { Text(stringResource(R.string.account_reply_to_label)) },
                        placeholder = { Text(stringResource(R.string.account_reply_to_placeholder)) },
                        singleLine = true,
                        isError = showReplyToError,
                        supportingText =
                            if (showReplyToError) {
                                { Text(stringResource(R.string.settings_error_invalid_reply_to)) }
                            } else {
                                null
                            },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!selectedIdentity.isPrimary) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { pendingDeleteAlias = selectedIdentity },
                                colors =
                                    ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.account_remove_alias_cd))
                            }
                        }
                    }
                }
            }

            // Card 2: Email signature (formatted rich-text editor)
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_section_signature),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SignatureFormatButton(
                            icon = Icons.Rounded.FormatBold,
                            contentDescription = stringResource(R.string.compose_format_bold),
                            active = activeFormats.isBold,
                            onClick = {
                                signatureValue =
                                    ComposeRichText.applyFormat(signatureValue, ComposeFormatAction.BOLD)
                            },
                        )
                        SignatureFormatButton(
                            icon = Icons.Rounded.FormatItalic,
                            contentDescription = stringResource(R.string.compose_format_italic),
                            active = activeFormats.isItalic,
                            onClick = {
                                signatureValue =
                                    ComposeRichText.applyFormat(signatureValue, ComposeFormatAction.ITALIC)
                            },
                        )
                        SignatureFormatButton(
                            icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                            contentDescription = stringResource(R.string.compose_format_bullet_list),
                            active = activeFormats.isBulletList,
                            onClick = {
                                signatureValue =
                                    ComposeRichText.applyFormat(signatureValue, ComposeFormatAction.BULLET_LIST)
                            },
                        )
                        SignatureFormatButton(
                            icon = Icons.Rounded.Link,
                            contentDescription = stringResource(R.string.compose_format_insert_link),
                            active = false,
                            onClick = {
                                val sel =
                                    signatureValue.text.substring(
                                        signatureValue.selection.min.coerceIn(0, signatureValue.text.length),
                                        signatureValue.selection.max.coerceIn(0, signatureValue.text.length),
                                    )
                                if (
                                    sel.startsWith("http://", ignoreCase = true) ||
                                    sel.startsWith("https://", ignoreCase = true)
                                ) {
                                    linkDraftLabel = ""
                                    linkDraftUrl = sel
                                } else {
                                    linkDraftLabel = sel
                                    linkDraftUrl = "https://"
                                }
                                showLinkDialog = true
                            },
                        )
                    }

                    val signatureFieldState =
                        rememberSyncedTextFieldState(signatureValue) { updated ->
                            signatureValue = ComposeRichText.handleBodyEdit(signatureValue, updated)
                        }
                    Surface(
                        shape = StationeryInputShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = thingsPaperBorder(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 132.dp)
                                    .padding(OpenMailboxSpacing.md),
                        ) {
                            if (signatureValue.text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.account_signature_placeholder),
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            lineHeight = 22.sp,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                )
                            }
                            BasicTextField(
                                state = signatureFieldState,
                                outputTransformation = markdownTransformation,
                                textStyle =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        lineHeight = 22.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 108.dp),
                            )
                        }
                    }
                }
            }

            // Card 3: Placement & replies
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_placement_replies_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    SignaturePlacementSegmentedControl(
                        selectedPlacement = signaturePlacement,
                        onSelectPlacement = { signaturePlacement = it },
                    )
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.account_signature_include_on_replies),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Switch(
                            checked = includeOnReplies,
                            onCheckedChange = { includeOnReplies = it },
                        )
                    }
                }
            }

            // Card 4: "Sent from PureMail" footer toggle
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.account_section_footer),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.account_footer_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.account_footer_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Switch(
                            checked = state.settings.sentFromFooter,
                            onCheckedChange = viewModel::setSentFromFooter,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }
}

@Composable
private fun SignatureFormatButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = StationeryIconBadgeShape,
        color =
            if (active) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        contentColor =
            if (active) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SignaturePlacementSegmentedControl(
    selectedPlacement: SignaturePlacement,
    onSelectPlacement: (SignaturePlacement) -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                SignaturePlacement.ABOVE_QUOTE to stringResource(R.string.account_signature_above_quote),
                SignaturePlacement.BELOW_QUOTE to stringResource(R.string.account_signature_below_quote),
            ).forEach { (placement, label) ->
                val isSelected = selectedPlacement == placement
                Surface(
                    shape = CircleShape,
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        } else {
                            Color.Transparent
                        },
                    shadowElevation = if (isSelected) 1.dp else 0.dp,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelectPlacement(placement) },
                            ),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = label,
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddAliasDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, email: String, replyTo: String?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var replyTo by remember { mutableStateOf("") }
    val trimmedEmail = email.trim()
    val trimmedReplyTo = replyTo.trim()
    val isEmailValid = isValidEmailAddress(trimmedEmail)
    val showEmailError = trimmedEmail.isNotEmpty() && !isEmailValid
    val isReplyToValid = trimmedReplyTo.isEmpty() || isValidEmailAddress(trimmedReplyTo)
    val showReplyToError = trimmedReplyTo.isNotEmpty() && !isReplyToValid

    StationeryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.account_add_alias_dialog_title),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.account_display_name_label)) },
                    singleLine = true,
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.account_alias_email_label)) },
                    placeholder = { Text(stringResource(R.string.account_alias_email_placeholder)) },
                    singleLine = true,
                    isError = showEmailError,
                    supportingText =
                        if (showEmailError) {
                            { Text(stringResource(R.string.settings_error_invalid_alias)) }
                        } else {
                            null
                        },
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = replyTo,
                    onValueChange = { replyTo = it },
                    label = { Text(stringResource(R.string.account_reply_to_label)) },
                    placeholder = { Text(stringResource(R.string.account_reply_to_placeholder)) },
                    singleLine = true,
                    isError = showReplyToError,
                    supportingText =
                        if (showReplyToError) {
                            { Text(stringResource(R.string.settings_error_invalid_reply_to)) }
                        } else {
                            null
                        },
                    shape = StationeryInputShape,
                    colors = stationeryTextFieldColors(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        onConfirm = {
            if (isEmailValid && isReplyToValid) {
                onAdd(name.trim(), trimmedEmail, trimmedReplyTo.ifEmpty { null })
            }
        },
        confirmEnabled = isEmailValid && isReplyToValid,
        confirmContent = {
            Text(stringResource(R.string.account_add_button_short))
        },
        onDismiss = onDismiss,
        dismissContent = {
            Text(stringResource(R.string.settings_cancel))
        },
    )
}

/**
 * IMAP & SMTP server configuration editor for an existing account.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersSettingsScreen(
    accountId: String,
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
    val account = state.accounts.firstOrNull { it.id == accountId }

    var imapHost by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.host.orEmpty()) }
    var imapPort by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.port?.toString() ?: "993") }
    var imapSecurity by rememberSaveable(account?.id) { mutableStateOf(account?.imap?.security ?: Security.TLS) }

    var smtpHost by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.host.orEmpty()) }
    var smtpPort by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.port?.toString() ?: "465") }
    var smtpSecurity by rememberSaveable(account?.id) { mutableStateOf(account?.smtp?.security ?: Security.TLS) }

    var username by rememberSaveable(account?.id) { mutableStateOf(account?.username.orEmpty()) }
    var useSeparateSmtpCredentials by rememberSaveable(account?.id) {
        mutableStateOf(!account?.smtpUsername.isNullOrBlank())
    }
    var smtpUsername by rememberSaveable(account?.id) { mutableStateOf(account?.smtpUsername.orEmpty()) }
    var newPassword by remember(account?.id) { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var newSmtpPassword by remember(account?.id) { mutableStateOf("") }
    var smtpPasswordVisible by remember { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollState = rememberScrollState()
    val snackbarHostState = remember { SnackbarHostState() }

    SettingsFeedbackHost(
        state = state,
        snackbarHostState = snackbarHostState,
        onClearFeedback = viewModel::clearStatusAndError,
    )

    DisposableEffect(accountId) {
        onDispose { viewModel.clearConnectionDiagnostics() }
    }

    LaunchedEffect(state.connectionDiagnostics) {
        if (state.connectionDiagnostics != null) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    val imapPortInt = parseValidServerPort(imapPort)
    val smtpPortInt = parseValidServerPort(smtpPort)
    val imapPortInvalid = imapPortInt == null
    val smtpPortInvalid = smtpPortInt == null
    val canSubmit =
        account != null &&
            !state.isBusy &&
            !state.isTestingConnection &&
            imapHost.isNotBlank() &&
            smtpHost.isNotBlank() &&
            !imapPortInvalid &&
            !smtpPortInvalid

    fun buildServerConfigOrNull(): ServerConfig? {
        val currentAccount = account ?: return null
        val validImapPort = imapPortInt ?: return null
        val validSmtpPort = smtpPortInt ?: return null
        return ServerConfig(
            imap = ServerEndpoint(imapHost.trim(), validImapPort, imapSecurity),
            smtp = ServerEndpoint(smtpHost.trim(), validSmtpPort, smtpSecurity),
            username = username.trim().ifEmpty { currentAccount.email },
            smtpUsername =
                if (useSeparateSmtpCredentials) {
                    smtpUsername.trim().takeIf { it.isNotEmpty() }
                } else {
                    null
                },
        )
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SettingsSubpageTopBar(
                title = stringResource(R.string.account_servers_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            if (account != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = if (thingsPaperShadowElevation() > 0.dp) 6.dp else 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .imePadding()
                                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val servers = buildServerConfigOrNull() ?: return@FilledTonalButton
                                viewModel.testExistingAccountConnection(
                                    accountId = account.id,
                                    email = account.email,
                                    servers = servers,
                                    secret = newPassword.takeIf { it.isNotEmpty() },
                                    smtpSecret =
                                        if (useSeparateSmtpCredentials) {
                                            newSmtpPassword.takeIf { it.isNotEmpty() }
                                        } else {
                                            null
                                        },
                                    useSeparateSmtpCredentials = useSeparateSmtpCredentials,
                                )
                            },
                            enabled = canSubmit,
                            shape = CircleShape,
                            colors =
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .height(52.dp),
                        ) {
                            if (state.isTestingConnection) {
                                ExpressiveLoadingIndicator(
                                    size = 20.dp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                Text(stringResource(R.string.account_test_button))
                            }
                        }

                        Button(
                            onClick = {
                                val servers = buildServerConfigOrNull() ?: return@Button
                                viewModel.updateServers(
                                    accountId = account.id,
                                    servers = servers,
                                    secret = newPassword.takeIf { it.isNotEmpty() },
                                    smtpSecret =
                                        if (useSeparateSmtpCredentials) {
                                            newSmtpPassword.takeIf { it.isNotEmpty() }
                                        } else {
                                            null
                                        },
                                )
                            },
                            enabled = canSubmit,
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .weight(1.6f)
                                    .height(52.dp),
                        ) {
                            if (state.isBusy) {
                                ExpressiveLoadingIndicator(
                                    size = 20.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Text(stringResource(R.string.account_save_servers))
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        if (account == null) {
            EmptyState(
                icon = Icons.Rounded.AlternateEmail,
                title = stringResource(R.string.account_not_found_title),
                modifier = Modifier.padding(innerPadding),
            )
            return@Scaffold
        }

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(scrollState)
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            // Card 1: Incoming (IMAP)
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_incoming_imap),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                        StationeryTextField(
                            value = imapHost,
                            onValueChange = {
                                imapHost = it
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_imap_host_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                        )
                        StationeryTextField(
                            value = imapPort,
                            onValueChange = {
                                imapPort = it.filter(Char::isDigit)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_port_label)) },
                            singleLine = true,
                            isError = imapPortInvalid,
                            textStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (imapPortInvalid) {
                        Text(
                            text = stringResource(R.string.account_error_valid_imap_port),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = imapSecurity == Security.TLS,
                            onClick = {
                                imapSecurity = Security.TLS
                                imapPort = syncDefaultImapPort(imapPort, Security.TLS)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_security_tls)) },
                        )
                        FilterChip(
                            selected = imapSecurity == Security.START_TLS,
                            onClick = {
                                imapSecurity = Security.START_TLS
                                imapPort = syncDefaultImapPort(imapPort, Security.START_TLS)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_security_starttls)) },
                        )
                    }
                }
            }

            // Card 2: Outgoing (SMTP)
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_outgoing_smtp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md)) {
                        StationeryTextField(
                            value = smtpHost,
                            onValueChange = {
                                smtpHost = it
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_smtp_host_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                        )
                        StationeryTextField(
                            value = smtpPort,
                            onValueChange = {
                                smtpPort = it.filter(Char::isDigit)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_port_label)) },
                            singleLine = true,
                            isError = smtpPortInvalid,
                            textStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (smtpPortInvalid) {
                        Text(
                            text = stringResource(R.string.account_error_valid_smtp_port),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                        FilterChip(
                            selected = smtpSecurity == Security.TLS,
                            onClick = {
                                smtpSecurity = Security.TLS
                                smtpPort = syncDefaultSmtpPort(smtpPort, Security.TLS)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_security_tls)) },
                        )
                        FilterChip(
                            selected = smtpSecurity == Security.START_TLS,
                            onClick = {
                                smtpSecurity = Security.START_TLS
                                smtpPort = syncDefaultSmtpPort(smtpPort, Security.START_TLS)
                                viewModel.clearConnectionDiagnostics()
                            },
                            label = { Text(stringResource(R.string.account_security_starttls)) },
                        )
                    }
                }
            }

            // Card 3: Credentials
            StationeryPaperCard(
                shape = StationeryTileShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.account_credentials_section_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    StationeryTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            viewModel.clearConnectionDiagnostics()
                        },
                        label = { Text(stringResource(R.string.account_username_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    StationeryTextField(
                        value = newPassword,
                        onValueChange = {
                            newPassword = it
                            viewModel.clearConnectionDiagnostics()
                        },
                        label = { Text(stringResource(R.string.account_update_password_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        obfuscationMode =
                            if (passwordVisible) {
                                TextObfuscationMode.Visible
                            } else {
                                TextObfuscationMode.Hidden
                            },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector =
                                        if (passwordVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (passwordVisible) R.string.account_hide_password_cd else R.string.account_show_password_cd,
                                        ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.account_separate_smtp_credentials),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                        Switch(
                            checked = useSeparateSmtpCredentials,
                            onCheckedChange = { enabled ->
                                useSeparateSmtpCredentials = enabled
                                viewModel.clearConnectionDiagnostics()
                            },
                        )
                    }

                    AnimatedVisibility(
                        visible = useSeparateSmtpCredentials,
                        enter = PureMailMotion.expandEnter(),
                        exit = PureMailMotion.shrinkExit(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            StationeryTextField(
                                value = smtpUsername,
                                onValueChange = {
                                    smtpUsername = it
                                    viewModel.clearConnectionDiagnostics()
                                },
                                label = { Text(stringResource(R.string.account_smtp_username_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            StationeryTextField(
                                value = newSmtpPassword,
                                onValueChange = {
                                    newSmtpPassword = it
                                    viewModel.clearConnectionDiagnostics()
                                },
                                label = { Text(stringResource(R.string.account_smtp_password_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                obfuscationMode =
                                    if (smtpPasswordVisible) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.Hidden
                                    },
                                trailingIcon = {
                                    IconButton(onClick = { smtpPasswordVisible = !smtpPasswordVisible }) {
                                        Icon(
                                            imageVector =
                                                if (smtpPasswordVisible) {
                                                    Icons.Rounded.VisibilityOff
                                                } else {
                                                    Icons.Rounded.Visibility
                                                },
                                            contentDescription =
                                                stringResource(
                                                    if (smtpPasswordVisible) {
                                                        R.string.account_hide_password_cd
                                                    } else {
                                                        R.string.account_show_password_cd
                                                    },
                                                ),
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // Card 4: Connection Diagnostics (shown after running Test)
            AnimatedVisibility(
                visible = state.connectionDiagnostics != null,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                state.connectionDiagnostics?.let { diagnostics ->
                    ConnectionDiagnosticsCard(
                        diagnostics = diagnostics,
                        title = stringResource(R.string.account_connection_check_title),
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))
        }
    }
}
