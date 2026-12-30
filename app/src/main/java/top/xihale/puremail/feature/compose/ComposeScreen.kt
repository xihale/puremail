package top.xihale.puremail.feature.compose

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.AndroidDeviceContactsRepository
import top.xihale.puremail.data.DeviceContactsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.feature.inbox.attachmentIconFor
import top.xihale.puremail.feature.inbox.formatAttachmentChipDisplay
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.resolveUse24HourClock
import top.xihale.puremail.feature.remind.RemindSheet
import top.xihale.puremail.feature.remind.RemindSheetMode
import top.xihale.puremail.feature.thread.ReplyToMismatchLevel
import top.xihale.puremail.feature.thread.rememberFormattedMismatchedReplyToTarget
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveReaderMaxWidth
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.InsertLinkDialog
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.StationeryCompactTonalIconButton
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.components.StationeryPillButton
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.rememberSyncedTextFieldState
import top.xihale.puremail.ui.components.thingsOnTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowTextColor
import top.xihale.puremail.ui.components.toggleButtonSemantics
import top.xihale.puremail.ui.icons.Alarm
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.BookmarkAdd
import top.xihale.puremail.ui.icons.Contacts
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.ExpandLess
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.FormatBold
import top.xihale.puremail.ui.icons.FormatColorText
import top.xihale.puremail.ui.icons.FormatItalic
import top.xihale.puremail.ui.icons.FormatListBulleted
import top.xihale.puremail.ui.icons.FormatListNumbered
import top.xihale.puremail.ui.icons.FormatUnderlined
import top.xihale.puremail.ui.icons.Image
import top.xihale.puremail.ui.icons.Link
import top.xihale.puremail.ui.icons.NotificationsActive
import top.xihale.puremail.ui.icons.PersonAdd
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.StrikethroughS
import top.xihale.puremail.ui.icons.Undo
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.ClipboardUtils
import top.xihale.puremail.util.LocalizedDateFormatters
import top.xihale.puremail.util.isContactsPermissionPermanentlyDenied
import top.xihale.puremail.util.openAppDetailsSettings
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@Composable
private fun composeViewModelExtras(): CreationExtras {
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val savedStateRegistryOwner = LocalSavedStateRegistryOwner.current
    return remember(viewModelStoreOwner, savedStateRegistryOwner) {
        MutableCreationExtras().apply {
            set(SAVED_STATE_REGISTRY_OWNER_KEY, savedStateRegistryOwner)
            if (viewModelStoreOwner != null) {
                set(VIEW_MODEL_STORE_OWNER_KEY, viewModelStoreOwner)
            }
        }
    }
}

private val ADDRESS_LABEL_MIN_WIDTH = 56.dp

/**
 * Zero-permission contact picker contract targeting email entries directly so the system
 * Contacts Picker grants temporary read access to the chosen email URI without requiring
 * `READ_CONTACTS`.
 */
private class PickEmailContactContract : ActivityResultContract<Void?, Uri?>() {
    override fun createIntent(
        context: Context,
        input: Void?,
    ): Intent = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Email.CONTENT_TYPE)

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

@Composable
private fun rememberDeviceContactsRepository(): DeviceContactsRepository {
    val context = LocalContext.current
    return remember(context) {
        (context.applicationContext as? PureMailApp)?.container?.deviceContactsRepository
            ?: AndroidDeviceContactsRepository(context)
    }
}

/**
 * Open, full-bleed unboxed Compose writing canvas:
 * - Calm chrome-free top header (`Close` + title + `Save Draft` + Inbox Blue `Send` pill)
 * - Unboxed edge-to-edge Addressing block (`From` with bespoke provider emblem + aligned `To`/`Cc`/`Bcc`)
 * - Airy `20.dp` vertical separation (zero card boxes, zero `<hr>` lines) into bold `22.sp` Subject
 *   and unconstrained `16.sp` Body editor with inline type-specific attachment chips
 * - Flush edge-to-edge IME-aware accessory strip (`Attach` + formatting/undo)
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
    onManageTemplates: () -> Unit = {},
    initialParams: ComposeInitialParams = ComposeInitialParams(),
    deviceContactsRepository: DeviceContactsRepository = rememberDeviceContactsRepository(),
    viewModel: ComposeViewModel =
        viewModel(
            factory =
                ComposeViewModel.factory(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    initialParams = initialParams,
                    attachmentCacheDir = ComposeAttachmentStaging.rootDir(LocalContext.current),
                    deviceContactsRepository = deviceContactsRepository,
                    is24HourSystem = LocalIs24HourClock.current,
                    attachmentUriReader = AndroidComposeAttachmentUriReader(LocalContext.current.applicationContext),
                    quoteStrings = ComposeQuoteStrings.fromResources(LocalResources.current),
                ),
            extras = composeViewModelExtras(),
        ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val accountAvatars by viewModel.accountAvatars.collectAsStateWithLifecycle()
    val localFallbackDrafts by viewModel.localFallbackDrafts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showDiscardDialog by remember { mutableStateOf(false) }
    var showScheduleSheet by remember { mutableStateOf(false) }
    var showFollowUpSheet by remember { mutableStateOf(false) }
    var inspectedRecipient by remember { mutableStateOf<InspectedRecipient?>(null) }
    var inspectedAttachment by remember { mutableStateOf<InspectedAttachment?>(null) }
    var closeBlockReason by remember { mutableStateOf<ComposeCloseBlockReason?>(null) }
    var invalidRecipientsForDialog by remember { mutableStateOf<List<String>>(emptyList()) }
    var isClosing by remember { mutableStateOf(false) }
    var dismissedRecoveryBanner by remember { mutableStateOf(false) }
    var pendingLinkDraft by remember { mutableStateOf<LinkDraft?>(null) }
    var showFromMenu by remember { mutableStateOf(false) }
    var showQuoted by remember { mutableStateOf(false) }
    var pendingContactPickField by remember { mutableStateOf(RecipientField.TO) }
    var permissionCheckVersion by remember { mutableIntStateOf(0) }

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            permissionCheckVersion++
            viewModel.onContactsPermissionResult(granted)
        }

    val isContactsPermanentlyDenied =
        remember(
            context,
            state.hasContactsPermission,
            state.contactsPermissionRequested,
            permissionCheckVersion,
        ) {
            isContactsPermissionPermanentlyDenied(
                context = context,
                hasPermission = state.hasContactsPermission,
                permissionRequested = state.contactsPermissionRequested,
            )
        }

    val contactPickerLauncher =
        rememberLauncherForActivityResult(
            contract = PickEmailContactContract(),
        ) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            val targetField = pendingContactPickField
            scope.launch {
                val picked = deviceContactsRepository.resolvePickedContact(uri)
                viewModel.addPickedContact(targetField, picked)
            }
        }

    val launchContactPicker: (RecipientField) -> Unit = { field ->
        pendingContactPickField = field
        runCatching { contactPickerLauncher.launch(null) }
    }

    val requestContactsPermission: () -> Unit = {
        val permanentlyDenied =
            isContactsPermissionPermanentlyDenied(
                context = context,
                hasPermission = state.hasContactsPermission,
                permissionRequested = state.contactsPermissionRequested,
            )
        if (permanentlyDenied) {
            openAppDetailsSettings(context)
        } else {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    val documentPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris: List<Uri> ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            viewModel.stagePickedUris(uris)
        }

    val photoPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickMultipleVisualMedia(),
        ) { uris: List<Uri> ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            viewModel.insertInlinePhotoUris(uris)
        }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionCheckVersion++
        viewModel.refreshContactsPermission()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onScreenStop()
    }

    LaunchedEffect(state.status) {
        if (
            state.status is ComposeStatus.Queued ||
            state.status is ComposeStatus.Sent ||
            state.status is ComposeStatus.DraftSaved ||
            state.status is ComposeStatus.Discarded
        ) {
            onNavigateBack()
        }
    }

    val handleClose: () -> Unit = {
        if (!state.isSending && !isClosing) {
            isClosing = true
            scope.launch {
                val result = viewModel.prepareToClose()
                isClosing = false
                when (result) {
                    ComposeCloseResult.ReadyToClose -> {
                        onNavigateBack()
                    }

                    is ComposeCloseResult.Blocked -> {
                        closeBlockReason = result.reason
                        invalidRecipientsForDialog = result.invalidRecipients
                    }
                }
            }
        }
    }

    LaunchedEffect(state.pendingUndo?.id) {
        val undo = state.pendingUndo
        if (undo == null) {
            snackbarHostState.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        val message =
            when (undo) {
                is ComposeUndoAction.RemovedRecipient -> {
                    val label = undo.address.name?.takeIf { it.isNotBlank() } ?: undo.address.email
                    resources.getString(R.string.compose_recipient_removed_snackbar, label)
                }

                is ComposeUndoAction.RemovedAttachment -> {
                    val label =
                        undo.attachment.filename.ifBlank {
                            resources.getString(R.string.inbox_attachment_badge)
                        }
                    resources.getString(R.string.compose_attachment_removed_snackbar, label)
                }
            }
        val result =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = resources.getString(R.string.inbox_undo),
                duration = SnackbarDuration.Long,
            )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoPendingRemoval()
            SnackbarResult.Dismissed -> viewModel.dismissPendingUndo(undo.id)
        }
    }

    LaunchedEffect(state.isStagingAttachments, closeBlockReason) {
        if (closeBlockReason == ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS && !state.isStagingAttachments) {
            closeBlockReason = null
        }
    }

    // Preserve native predictive back gestures whenever there are no unsaved edits,
    // pending recipient inputs, or active send/save/attachment-staging operations.
    BackHandler(
        enabled =
            !showDiscardDialog &&
                !showScheduleSheet &&
                !showFollowUpSheet &&
                pendingLinkDraft == null &&
                state.pendingPlaceholderDispatch == null &&
                state.pendingForgottenAttachmentAction == null &&
                !state.pendingSendConfirmation &&
                inspectedRecipient == null &&
                inspectedAttachment == null &&
                closeBlockReason == null &&
                (state.isSending || isClosing || state.isSavingDraft || state.shouldConfirmDiscard || state.isStagingAttachments),
    ) {
        handleClose()
    }

    inspectedRecipient?.let { target ->
        RecipientDetailSheet(
            recipient = target,
            onCopyAddress = { email ->
                ClipboardUtils.copyPlainText(
                    context = context,
                    label = email,
                    text = email,
                )
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = resources.getString(R.string.compose_recipient_address_copied),
                        duration = SnackbarDuration.Short,
                    )
                }
            },
            onMoveToField = { destinationField ->
                viewModel.moveRecipient(
                    from = target.field,
                    to = destinationField,
                    email = target.address.email,
                )
            },
            onRemove = {
                viewModel.removeRecipient(target.field, target.address.email)
            },
            onDismiss = { inspectedRecipient = null },
        )
    }

    inspectedAttachment?.let { target ->
        val isCompressiblePhoto =
            !target.attachment.isInline &&
                ComposeImageCompressor.isCompressibleImageAttachment(
                    filename = target.attachment.filename,
                    mimeType = target.attachment.mimeType,
                )
        AttachmentDetailSheet(
            inspected = target,
            imageSizePreset = if (isCompressiblePhoto) state.imageSizePreset else null,
            onOpenImageSize =
                if (isCompressiblePhoto) {
                    { viewModel.openImageSizeSheet() }
                } else {
                    null
                },
            onPreview = {
                val opened =
                    openStagedAttachmentExternally(
                        context = context,
                        filePath = target.attachment.path,
                        mimeType = target.attachment.mimeType,
                        chooserTitle = resources.getString(R.string.attach_chooser_open),
                    )
                if (!opened) {
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(
                            message = resources.getString(R.string.compose_attachment_preview_unavailable),
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            },
            onRemove = {
                viewModel.removeAttachment(target.attachment.path)
            },
            onDismiss = { inspectedAttachment = null },
        )
    }

    state.imageSizeSheetState?.let { imageSizeSheet ->
        ComposeImageSizeSheet(
            sheetState = imageSizeSheet,
            onSelectPreset = viewModel::selectImageSizePreset,
            onDismiss = viewModel::dismissImageSizeSheet,
        )
    }

    LaunchedEffect(state.pendingScheduleSheetOpen) {
        if (state.pendingScheduleSheetOpen) {
            showScheduleSheet = true
            viewModel.consumePendingScheduleSheetOpen()
        }
    }

    if (showScheduleSheet) {
        ScheduleSendSheet(
            timeFormat = settings.timeFormat,
            onSelectScheduledAt = { scheduledAtMillis ->
                showScheduleSheet = false
                viewModel.scheduleSend(scheduledAtMillis)
            },
            onDismiss = {
                showScheduleSheet = false
                viewModel.clearSchedulePlaceholderBypass()
            },
        )
    }

    LaunchedEffect(state.templateFeedbackResId) {
        val resId = state.templateFeedbackResId ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            message = resources.getString(resId),
            duration = SnackbarDuration.Short,
        )
        viewModel.clearTemplateFeedback()
    }

    if (state.showTemplatePicker) {
        TemplatesPickerSheet(
            templates = state.templates,
            searchQuery = state.templateSearchQuery,
            onSearchQueryChange = viewModel::updateTemplateSearchQuery,
            onSelectTemplate = viewModel::selectTemplate,
            onSaveDraftAsTemplate = viewModel::openSaveTemplateDialog,
            onManageTemplates = {
                viewModel.dismissTemplatePicker()
                onManageTemplates()
            },
            onDismiss = viewModel::dismissTemplatePicker,
        )
    }

    state.pendingPlaceholderTemplate?.let { template ->
        TemplatePlaceholderFillSheet(
            template = template,
            onInsert = viewModel::confirmPlaceholderValues,
            onDismiss = viewModel::dismissPlaceholderPrompt,
        )
    }

    state.pendingPlaceholderDispatch?.let { pendingDispatch ->
        UnresolvedPlaceholdersSheet(
            pendingDispatch = pendingDispatch,
            onFillAndContinue = viewModel::confirmUnresolvedPlaceholders,
            onSendAnyway = viewModel::dispatchIgnoringUnresolvedPlaceholders,
            onDismiss = viewModel::dismissUnresolvedPlaceholdersPrompt,
        )
    }

    state.pendingForgottenAttachmentAction?.let { pendingAction ->
        val titleResId =
            when (pendingAction) {
                PendingForgottenAttachmentAction.SEND -> R.string.compose_forgotten_attachment_send_title
                PendingForgottenAttachmentAction.SCHEDULE_SEND -> R.string.compose_forgotten_attachment_schedule_title
            }
        val secondaryActionResId =
            when (pendingAction) {
                PendingForgottenAttachmentAction.SEND -> R.string.compose_forgotten_attachment_send_anyway
                PendingForgottenAttachmentAction.SCHEDULE_SEND -> R.string.compose_forgotten_attachment_schedule_anyway
            }
        ConfirmDialog(
            title = stringResource(titleResId),
            message = stringResource(R.string.compose_forgotten_attachment_message),
            confirmLabel = stringResource(R.string.compose_attach_file),
            dismissLabel = stringResource(secondaryActionResId),
            icon = Icons.Rounded.AttachFile,
            isDestructive = false,
            onConfirm = {
                viewModel.dismissForgottenAttachmentPrompt()
                documentPickerLauncher.launch(arrayOf("*/*"))
            },
            onDismiss = viewModel::confirmForgottenAttachmentPrompt,
            onDismissRequest = viewModel::dismissForgottenAttachmentPrompt,
        )
    }

    if (state.pendingSendConfirmation) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_action_send_title),
            message = formatSendConfirmationMessage(state = state, resources = resources),
            confirmLabel = stringResource(R.string.confirm_action_send_button),
            icon = Icons.AutoMirrored.Rounded.Send,
            isDestructive = false,
            onConfirm = viewModel::confirmSendPrompt,
            onDismiss = viewModel::dismissSendPrompt,
        )
    }

    state.pendingSubjectReplaceConfirmation?.let { pending ->
        SubjectReplaceConfirmDialog(
            templateSubject = pending.resolvedSubject.orEmpty(),
            onReplaceSubject = { viewModel.confirmSubjectReplacement(replaceSubject = true) },
            onKeepCurrentSubject = { viewModel.confirmSubjectReplacement(replaceSubject = false) },
            onDismiss = viewModel::dismissSubjectReplaceConfirmation,
        )
    }

    if (state.showSaveTemplateDialog) {
        SaveTemplateDialog(
            initialSubject = state.subject,
            initialBody = state.body,
            hasActiveAccount = state.selectedAccountId != null,
            onSave = viewModel::saveAsTemplate,
            onDismiss = viewModel::dismissSaveTemplateDialog,
        )
    }

    if (showFollowUpSheet) {
        RemindSheet(
            mode = RemindSheetMode.FOLLOW_UP,
            hasExistingReminder = state.followUpAtMillis != null,
            selectedRemindAtMillis = state.followUpAtMillis,
            timeFormat = settings.timeFormat,
            is24HourSystem = LocalIs24HourClock.current,
            onSelectRemindAt = { remindAtMillis ->
                showFollowUpSheet = false
                viewModel.setFollowUpReminder(remindAtMillis.toLong())
            },
            onClearReminder = {
                showFollowUpSheet = false
                viewModel.clearFollowUpReminder()
            },
            onDismiss = { showFollowUpSheet = false },
        )
    }

    pendingLinkDraft?.let { draft ->
        InsertLinkDialog(
            initialDraft = draft,
            dismissLabel = stringResource(R.string.compose_close),
            onConfirm = { label, url ->
                viewModel.insertLink(label, url)
                pendingLinkDraft = null
            },
            onDismiss = { pendingLinkDraft = null },
        )
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            title = stringResource(R.string.compose_discard_draft_dialog_title),
            message = stringResource(R.string.compose_discard_draft_dialog_message),
            confirmLabel = stringResource(R.string.compose_discard),
            dismissLabel = stringResource(R.string.compose_keep_editing),
            icon = Icons.Rounded.DeleteOutline,
            isDestructive = true,
            onConfirm = {
                showDiscardDialog = false
                viewModel.discardDraft()
            },
            onDismiss = {
                showDiscardDialog = false
            },
        )
    }

    when (closeBlockReason) {
        ComposeCloseBlockReason.INVALID_PENDING_RECIPIENT -> {
            val message =
                if (invalidRecipientsForDialog.size == 1) {
                    stringResource(
                        R.string.compose_invalid_recipient_close_message,
                        invalidRecipientsForDialog.first(),
                    )
                } else {
                    stringResource(R.string.compose_invalid_recipients_close_message)
                }
            StationeryDialog(
                onDismissRequest = { closeBlockReason = null },
                title = stringResource(R.string.compose_invalid_recipient_close_title),
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    closeBlockReason = null
                                    if (!isClosing) {
                                        isClosing = true
                                        scope.launch {
                                            val result =
                                                viewModel.prepareToClose(
                                                    discardInvalidPendingRecipients = true,
                                                )
                                            isClosing = false
                                            when (result) {
                                                ComposeCloseResult.ReadyToClose -> {
                                                    onNavigateBack()
                                                }

                                                is ComposeCloseResult.Blocked -> {
                                                    closeBlockReason = result.reason
                                                    invalidRecipientsForDialog = result.invalidRecipients
                                                }
                                            }
                                        }
                                    }
                                },
                                shape = CircleShape,
                            ) {
                                Text(stringResource(R.string.compose_save_without_invalid))
                            }
                            TextButton(
                                onClick = {
                                    closeBlockReason = null
                                    viewModel.discardDraft()
                                },
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = stringResource(R.string.compose_discard_draft),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                },
                onConfirm = { closeBlockReason = null },
                confirmContent = {
                    Text(stringResource(R.string.compose_fix_address))
                },
            )
        }

        ComposeCloseBlockReason.PERSISTENCE_FAILED -> {
            ConfirmDialog(
                title = stringResource(R.string.compose_save_failed_close_title),
                message = stringResource(R.string.compose_save_failed_close_message),
                confirmLabel = stringResource(R.string.compose_discard_draft),
                dismissLabel = stringResource(R.string.compose_keep_editing),
                icon = Icons.Rounded.ErrorOutline,
                isDestructive = true,
                onConfirm = {
                    closeBlockReason = null
                    viewModel.discardDraft()
                },
                onDismiss = {
                    closeBlockReason = null
                },
            )
        }

        ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS -> {
            ConfirmDialog(
                title = stringResource(R.string.compose_staging_close_title),
                message = stringResource(R.string.compose_staging_close_message),
                confirmLabel = stringResource(R.string.compose_staging_close_cancel_and_leave),
                dismissLabel = stringResource(R.string.compose_staging_close_keep_waiting),
                icon = Icons.Rounded.ErrorOutline,
                isDestructive = true,
                onConfirm = {
                    closeBlockReason = null
                    if (!isClosing) {
                        isClosing = true
                        scope.launch {
                            val result = viewModel.prepareToClose(cancelStagingAttachments = true)
                            isClosing = false
                            when (result) {
                                ComposeCloseResult.ReadyToClose -> {
                                    onNavigateBack()
                                }

                                is ComposeCloseResult.Blocked -> {
                                    closeBlockReason = result.reason
                                    invalidRecipientsForDialog = result.invalidRecipients
                                }
                            }
                        }
                    }
                },
                onDismiss = {
                    closeBlockReason = null
                },
            )
        }

        null -> {
            Unit
        }
    }

    val topTitle =
        when (state.mode) {
            ComposeMode.NEW -> stringResource(R.string.compose_title_new)
            ComposeMode.REPLY -> stringResource(R.string.compose_title_reply)
            ComposeMode.REPLY_ALL -> stringResource(R.string.compose_title_reply_all)
            ComposeMode.FORWARD -> stringResource(R.string.compose_title_forward)
            ComposeMode.FORWARD_AS_ATTACHMENT -> stringResource(R.string.compose_title_forward_as_attachment)
            ComposeMode.EDIT_DRAFT -> stringResource(R.string.compose_title_draft)
        }

    val activeFormats =
        remember(state.activeTextValue) {
            ComposeRichText.activeFormats(state.activeTextValue)
        }
    val linkColor = MaterialTheme.colorScheme.primary
    val markerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val markdownTransformation =
        remember(linkColor, markerColor, isDarkTheme) {
            ComposeMarkdownOutputTransformation(
                linkColor = linkColor,
                markerColor = markerColor,
                isDarkTheme = isDarkTheme,
            )
        }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                navigationIcon = {
                    StationeryIconButton(
                        onClick = handleClose,
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.compose_close),
                        enabled = !state.isSubmitting && !isClosing,
                        iconSize = 24.dp,
                    )
                },
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = topTitle,
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.5).sp,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.isStagingAttachments) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.75.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                    strokeCap = StrokeCap.Round,
                                )
                                Text(
                                    text =
                                        pluralStringResource(
                                            id = R.plurals.compose_status_attaching,
                                            count = state.stagingAttachments.size,
                                            state.stagingAttachments.size,
                                        ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else if (state.isApplyingImageSizePreset) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.75.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                    strokeCap = StrokeCap.Round,
                                )
                                Text(
                                    text = stringResource(R.string.compose_status_resizing_photos),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else if (state.draftSaveStatus != DraftSaveStatus.IDLE) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (state.draftSaveStatus == DraftSaveStatus.SAVED) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                                val statusText =
                                    when (state.draftSaveStatus) {
                                        DraftSaveStatus.SAVING -> stringResource(R.string.compose_status_saving)
                                        DraftSaveStatus.SAVED -> stringResource(R.string.compose_status_saved)
                                        DraftSaveStatus.SAVED_LOCALLY -> stringResource(R.string.compose_status_saved_locally)
                                        DraftSaveStatus.IDLE -> ""
                                    }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
                actions = {
                    ComposeTopBarActions(
                        discardEnabled = !state.isSending && !state.isLoading && state.hasContentOrDraft,
                        sendControlsEnabled = !state.isSubmitting && !state.isLoading && !state.isProcessingAttachments,
                        isSending = state.isSending,
                        hasFollowUpReminder = state.followUpAtMillis != null,
                        onDiscard = { showDiscardDialog = true },
                        onScheduleSend = {
                            if (viewModel.prepareScheduleSend()) {
                                showScheduleSheet = true
                            }
                        },
                        onFollowUpReminder = { showFollowUpSheet = true },
                        onSend = viewModel::send,
                        saveAsTemplateEnabled = !state.isSending && !state.isLoading,
                        onSaveAsTemplate = viewModel::openSaveTemplateDialog,
                    )
                },
            )
        },
        bottomBar = {
            ComposeAccessoryBar(
                activeFormats = activeFormats,
                canUndo = state.canUndoBody,
                enabled = !state.isSending,
                templatesActive = state.showTemplatePicker,
                isDarkTheme = isDarkTheme,
                onAttach = { documentPickerLauncher.launch(arrayOf("*/*")) },
                onInsertPhoto = {
                    runCatching {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    }
                },
                onTemplates = viewModel::openTemplatePicker,
                onBold = { viewModel.applyFormat(ComposeFormatAction.BOLD) },
                onItalic = { viewModel.applyFormat(ComposeFormatAction.ITALIC) },
                onUnderline = { viewModel.applyFormat(ComposeFormatAction.UNDERLINE) },
                onStrikethrough = { viewModel.applyFormat(ComposeFormatAction.STRIKETHROUGH) },
                onBulletList = { viewModel.applyFormat(ComposeFormatAction.BULLET_LIST) },
                onNumberedList = { viewModel.applyFormat(ComposeFormatAction.NUMBERED_LIST) },
                onSelectTextColor = viewModel::applyTextColor,
                onLink = {
                    pendingLinkDraft = ComposeRichText.prefillLinkDraft(state.activeTextValue)
                },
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

        AdaptiveCenteredBox(
            maxWidth = AdaptiveReaderMaxWidth,
            modifier = Modifier.padding(innerPadding),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = OpenMailboxSpacing.sm),
            ) {
                // Local fallback draft recovery banner when opening a blank new compose
                val recoverableLocalDraft =
                    remember(
                        localFallbackDrafts,
                        state.mode,
                        state.selectedAccountId,
                        state.hasContentOrDraft,
                        dismissedRecoveryBanner,
                    ) {
                        if (dismissedRecoveryBanner || state.mode != ComposeMode.NEW || state.hasContentOrDraft) {
                            null
                        } else {
                            localFallbackDrafts.firstOrNull { draft ->
                                state.selectedAccountId == null || draft.accountId == state.selectedAccountId
                            } ?: localFallbackDrafts.firstOrNull()
                        }
                    }
                AnimatedVisibility(
                    visible = recoverableLocalDraft != null,
                    enter = PureMailMotion.expandEnter(),
                    exit = PureMailMotion.shrinkExit(),
                ) {
                    val draft = recoverableLocalDraft
                    if (draft != null) {
                        ComposeLocalDraftRecoveryBanner(
                            draftSubject = draft.subject,
                            draftBody = draft.body,
                            onResume = { viewModel.resumeLocalFallbackDraft(draft.id) },
                            onDiscard = { viewModel.discardLocalFallbackDraft(draft.id) },
                            onDismiss = { dismissedRecoveryBanner = true },
                            modifier = Modifier.padding(bottom = OpenMailboxSpacing.sm),
                        )
                    }
                }

                // Inline error banner (only when present)
                val resolvedError =
                    when {
                        state.errorResId != null && state.errorArg != null -> {
                            stringResource(state.errorResId!!, state.errorArg!!)
                        }

                        state.errorResId != null -> {
                            stringResource(state.errorResId!!)
                        }

                        else -> {
                            state.error
                        }
                    }
                AnimatedVisibility(
                    visible = resolvedError != null,
                    enter = PureMailMotion.expandEnter(),
                    exit = PureMailMotion.shrinkExit(),
                ) {
                    ComposeInlineErrorBanner(
                        errorText = resolvedError.orEmpty(),
                        isAutosaveBlockedByMissingAttachments = state.isAutosaveBlockedByMissingAttachments,
                        canRetryDraftAttachments = state.canRetryDraftAttachments,
                        canRetryForwardSource = state.canRetryForwardSource,
                        isRetryingAttachments = state.isRetryingAttachments,
                        onDismiss = viewModel::clearError,
                        onRetryAttachments = viewModel::retryDraftAttachmentExtraction,
                        onRetryForwardSource = viewModel::retryForwardSourceAttachment,
                        onContinueWithoutAttachments = viewModel::dismissMissingAttachmentsGuard,
                        modifier = Modifier.padding(bottom = OpenMailboxSpacing.sm),
                    )
                }

                // 1. Open, unboxed Addressing block (From / To / Cc / Bcc) directly on `surface`
                val selectedAccount = state.accounts.firstOrNull { it.id == state.selectedAccountId }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // From selector row
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(StationeryIconBadgeShape)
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
                                    AccountAvatar(
                                        name = selectedAccount.displayName,
                                        email = selectedAccount.email,
                                        size = 26.dp,
                                        avatarUrl = accountAvatars[selectedAccount.id],
                                        showContactPicture = true,
                                    )
                                }
                                Text(
                                    text =
                                        state.selectedFrom?.email
                                            ?: selectedAccount?.email
                                            ?: stringResource(R.string.compose_no_account),
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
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
                                accountAvatars = accountAvatars,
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

                    // Subtle Reply-To chip when the active identity defines a Reply-To address
                    state.replyTo?.let { replyToAddress ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = ADDRESS_LABEL_MIN_WIDTH + 12.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Text(
                                    text = stringResource(R.string.compose_reply_to_chip, replyToAddress.email),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    // To row + contact picker + Cc/Bcc expand toggle
                    RecipientChipRow(
                        label = stringResource(R.string.compose_field_to),
                        recipients = state.to,
                        input = state.toInput,
                        onInputChange = { viewModel.updateRecipientInput(RecipientField.TO, it) },
                        onCommit = { viewModel.commitRecipientInput(RecipientField.TO) },
                        onRemove = { viewModel.removeRecipient(RecipientField.TO, it) },
                        onInspect = { inspectedRecipient = InspectedRecipient(RecipientField.TO, it) },
                        onFocusChanged = { focused ->
                            viewModel.onRecipientFieldFocusChanged(RecipientField.TO, focused)
                        },
                        onPickContact = { launchContactPicker(RecipientField.TO) },
                        trailingAction = {
                            StationeryCompactTonalIconButton(
                                onClick = { viewModel.setShowCcBcc(!state.showCcBcc) },
                                imageVector =
                                    if (state.showCcBcc) {
                                        Icons.Rounded.ExpandLess
                                    } else {
                                        Icons.Rounded.ExpandMore
                                    },
                                contentDescription =
                                    if (state.showCcBcc) {
                                        stringResource(R.string.compose_hide_cc_bcc)
                                    } else {
                                        stringResource(R.string.compose_show_cc_bcc)
                                    },
                                containerColor =
                                    if (state.showCcBcc) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                contentColor =
                                    if (state.showCcBcc) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        },
                    )

                    // Non-blocking Reply-To redirect notice when REPLY/REPLY_ALL prefills a different Reply-To address
                    AnimatedVisibility(
                        visible = state.replyToRedirectNotice != null,
                        enter = PureMailMotion.expandEnter(),
                        exit = PureMailMotion.shrinkExit(),
                    ) {
                        state.replyToRedirectNotice?.let { notice ->
                            val replyToLabel =
                                rememberFormattedMismatchedReplyToTarget(
                                    primaryAddress = notice.primaryMismatchedAddress ?: notice.replyToAddresses.firstOrNull(),
                                    additionalMismatchCount = notice.additionalMismatchCount,
                                )
                            val fromLabel =
                                notice.originalFromAddresses
                                    .firstOrNull()
                                    ?.email
                                    ?.trim()
                                    .orEmpty()
                            if (replyToLabel.isNotEmpty() && fromLabel.isNotEmpty()) {
                                val isCrossDomain = notice.mismatchLevel == ReplyToMismatchLevel.CROSS_DOMAIN
                                val containerColor =
                                    if (isCrossDomain) {
                                        thingsTodayYellowContainerColor()
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    }
                                val contentColor =
                                    if (isCrossDomain) {
                                        thingsOnTodayYellowContainerColor()
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                val iconTint =
                                    if (isCrossDomain) {
                                        thingsTodayYellowTextColor()
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                val actionColor =
                                    if (isCrossDomain) {
                                        thingsTodayYellowTextColor()
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                Surface(
                                    shape = StationeryIconBadgeShape,
                                    color = containerColor,
                                    contentColor = contentColor,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (isCrossDomain) Icons.Rounded.Warning else Icons.Outlined.Info,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text =
                                                stringResource(
                                                    R.string.compose_reply_to_redirect_notice,
                                                    replyToLabel,
                                                    fromLabel,
                                                ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = contentColor,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = { viewModel.switchReplyRecipientsToOriginalFrom() },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.heightIn(min = 32.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.compose_reply_to_use_from),
                                                style =
                                                    MaterialTheme.typography.labelMedium.copy(
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                color = actionColor,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Collapsible Cc & Bcc rows
                    AnimatedVisibility(
                        visible = state.showCcBcc,
                        enter = PureMailMotion.expandEnter(),
                        exit = PureMailMotion.shrinkExit(),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            RecipientChipRow(
                                label = stringResource(R.string.compose_field_cc),
                                recipients = state.cc,
                                input = state.ccInput,
                                onInputChange = { viewModel.updateRecipientInput(RecipientField.CC, it) },
                                onCommit = { viewModel.commitRecipientInput(RecipientField.CC) },
                                onRemove = { viewModel.removeRecipient(RecipientField.CC, it) },
                                onInspect = { inspectedRecipient = InspectedRecipient(RecipientField.CC, it) },
                                onFocusChanged = { focused ->
                                    viewModel.onRecipientFieldFocusChanged(RecipientField.CC, focused)
                                },
                                onPickContact = { launchContactPicker(RecipientField.CC) },
                            )
                            RecipientChipRow(
                                label = stringResource(R.string.compose_field_bcc),
                                recipients = state.bcc,
                                input = state.bccInput,
                                onInputChange = { viewModel.updateRecipientInput(RecipientField.BCC, it) },
                                onCommit = { viewModel.commitRecipientInput(RecipientField.BCC) },
                                onRemove = { viewModel.removeRecipient(RecipientField.BCC, it) },
                                onInspect = { inspectedRecipient = InspectedRecipient(RecipientField.BCC, it) },
                                onFocusChanged = { focused ->
                                    viewModel.onRecipientFieldFocusChanged(RecipientField.BCC, focused)
                                },
                                onPickContact = { launchContactPicker(RecipientField.BCC) },
                            )
                        }
                    }
                }

                // Compact one-tap device contacts permission banner
                AnimatedVisibility(
                    visible = state.showContactsPermissionBanner,
                    enter = PureMailMotion.fadeEnter(),
                    exit = PureMailMotion.fadeExit(),
                ) {
                    ContactsPermissionBanner(
                        permanentlyDenied = isContactsPermanentlyDenied,
                        onAllow = requestContactsPermission,
                        onDismiss = viewModel::dismissContactsPermissionBanner,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                // Autocomplete address suggestions (merged Recent + Android Contacts)
                AnimatedVisibility(
                    visible = state.suggestions.isNotEmpty(),
                    enter = PureMailMotion.fadeEnter(),
                    exit = PureMailMotion.fadeExit(),
                ) {
                    StationeryPaperCard(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            state.suggestions.forEach { suggestion ->
                                RecipientSuggestionRow(
                                    suggestion = suggestion,
                                    onClick = { viewModel.selectSuggestion(suggestion.address) },
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // 2. Open, unconstrained Subject + Body writing canvas directly on `surface`
                val subjectFieldState = rememberSyncedTextFieldState(state.subject, viewModel::updateSubject)
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (state.subject.isEmpty()) {
                        Text(
                            text = stringResource(R.string.compose_field_subject),
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.3).sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        )
                    }
                    BasicTextField(
                        state = subjectFieldState,
                        textStyle =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.3).sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                val followUpAtMillis = state.followUpAtMillis
                if (followUpAtMillis != null) {
                    val is24HourSystem = LocalIs24HourClock.current
                    val formattedFollowUpTime =
                        remember(followUpAtMillis, settings.timeFormat, is24HourSystem) {
                            val use24h = resolveUse24HourClock(settings.timeFormat, is24HourSystem)
                            val zoned = Instant.ofEpochMilli(followUpAtMillis).atZone(ZoneId.systemDefault())
                            LocalizedDateFormatters.formatWeekdayTime(
                                temporal = zoned,
                                use24h = use24h,
                                locale = Locale.getDefault(),
                            )
                        }
                    Spacer(modifier = Modifier.height(10.dp))
                    ComposeFollowUpChip(
                        formattedTime = formattedFollowUpTime,
                        onClick = { showFollowUpSheet = true },
                        onRemove = viewModel::clearFollowUpReminder,
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                state.blocks.forEachIndexed { index, block ->
                    key(block.id) {
                        when (block) {
                            is ComposeBlock.Text -> {
                                val blockFieldState =
                                    rememberSyncedTextFieldState(block.value) { updatedValue ->
                                        viewModel.updateTextBlockValue(block.id, updatedValue)
                                    }
                                val minHeight =
                                    when {
                                        state.blocks.size == 1 -> 300.dp
                                        index == state.blocks.lastIndex -> 140.dp
                                        else -> 48.dp
                                    }
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (state.blocks.size == 1 && block.value.text.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.compose_body_placeholder),
                                            style =
                                                MaterialTheme.typography.bodyLarge.copy(
                                                    fontSize = 16.sp,
                                                    lineHeight = 25.sp,
                                                ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f),
                                        )
                                    }
                                    BasicTextField(
                                        state = blockFieldState,
                                        outputTransformation = markdownTransformation,
                                        textStyle =
                                            MaterialTheme.typography.bodyLarge.copy(
                                                fontSize = 16.sp,
                                                lineHeight = 25.sp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = minHeight)
                                                .onFocusChanged { focusState ->
                                                    if (focusState.isFocused) {
                                                        viewModel.setActiveTextBlock(block.id)
                                                    }
                                                },
                                    )
                                }
                            }

                            is ComposeBlock.InlineImage -> {
                                InlineImageBlockCard(
                                    block = block,
                                    onCycleSize = { viewModel.cycleInlineImageSize(block.id) },
                                    onSelectSize = { size -> viewModel.resizeInlineImage(block.id, size) },
                                    onRemove = { viewModel.removeInlineImage(block.id) },
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }

                            is ComposeBlock.PendingInlineImage -> {
                                PendingInlineImageBlockCard(
                                    block = block,
                                    onCancel = { viewModel.cancelPendingInlineImage(block.id) },
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                // Inline attachment summary & type-specific / live staging attachment chips (regular file attachments)
                if (state.regularAttachments.isNotEmpty() || state.stagingAttachments.isNotEmpty()) {
                    ComposeAttachmentSection(
                        attachments = state.regularAttachments,
                        attachmentSizes = state.attachmentSizes,
                        totalAttachmentBytes = state.totalAttachmentBytes,
                        isAttachmentsOverLimit = state.isAttachmentsOverLimit,
                        stagingAttachments = state.stagingAttachments,
                        stagingProgressBytesFlow = viewModel.stagingProgressBytes,
                        onInspectAttachment = { attachment, sizeBytes ->
                            inspectedAttachment =
                                InspectedAttachment(
                                    attachment = attachment,
                                    sizeBytes = sizeBytes,
                                )
                        },
                        onRemoveAttachment = viewModel::removeAttachment,
                        onCancelStagingAttachment = viewModel::cancelStagingAttachment,
                        imageSizePreset = state.imageSizePreset,
                        showImageSizePill = state.hasCompressibleImageAttachments,
                        isApplyingImageSizePreset = state.isApplyingImageSizePreset,
                        onOpenImageSizePicker = viewModel::openImageSizeSheet,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                    )
                }

                val hasSignatureBlock = state.signature.isNotBlank() || state.includeSentFromFooter
                val hasQuotedBlock = !state.quotedText.isNullOrBlank()

                val renderSignatureBlock: @Composable () -> Unit = {
                    if (hasSignatureBlock) {
                        val signaturePreview =
                            remember(state.signature, linkColor) {
                                ComposeRichText.toPreviewAnnotatedString(
                                    markdown = state.signature,
                                    linkColor = linkColor,
                                )
                            }
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (state.signature.isNotBlank()) {
                                Text(
                                    text = signaturePreview,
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
                }

                val renderQuotedBlock: @Composable () -> Unit = {
                    if (hasQuotedBlock) {
                        val quotedFieldState =
                            rememberSyncedTextFieldState(
                                value = state.quotedText.orEmpty(),
                                onValueChange = viewModel::updateQuotedText,
                            )
                        ComposeQuotedTextCard(
                            quotedFieldState = quotedFieldState,
                            showQuoted = showQuoted,
                            onToggleShowQuoted = { showQuoted = !showQuoted },
                            onRemoveQuoted = {
                                showQuoted = false
                                viewModel.clearQuotedText()
                            },
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }

                // Muted inline signature & collapsible quoted text blocks (positioned per identity preference)
                if (state.signaturePlacement == SignaturePlacement.BELOW_QUOTE && hasQuotedBlock) {
                    renderQuotedBlock()
                    renderSignatureBlock()
                } else {
                    renderSignatureBlock()
                    renderQuotedBlock()
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))
            }
        }
    }
}

@Composable
private fun FromIdentityDropdownMenu(
    expanded: Boolean,
    accounts: List<Account>,
    accountAvatars: Map<String, String>,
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
                    AccountAvatar(
                        name = account.displayName,
                        email = account.email,
                        size = 28.dp,
                        avatarUrl = accountAvatars[account.id],
                        showContactPicture = true,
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
internal fun RecipientChipRow(
    label: String,
    recipients: List<Address>,
    input: String,
    onInputChange: (String) -> Unit,
    onCommit: () -> Unit,
    onRemove: (String) -> Unit,
    onInspect: (Address) -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    onPickContact: (() -> Unit)? = null,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val focusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }
    val keyboardController = LocalSoftwareKeyboardController.current
    Row(
        modifier =
            Modifier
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
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                    ) {
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            recipients.forEach { address ->
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.heightIn(min = StationeryMinTouchTarget),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .sizeIn(
                                        minWidth = StationeryMinTouchTarget,
                                        minHeight = StationeryMinTouchTarget,
                                    ).clickable(role = Role.Button) { onInspect(address) }
                                    .padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = address.name?.takeIf { it.isNotBlank() } ?: address.email,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(14.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .sizeIn(
                                        minWidth = StationeryMinTouchTarget,
                                        minHeight = StationeryMinTouchTarget,
                                    ).clip(CircleShape)
                                    .clickable(role = Role.Button) { onRemove(address.email) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.compose_remove_recipient, address.email),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
            val inputFieldState = rememberSyncedTextFieldState(input, onInputChange)
            val inputKeyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                )
            Box(
                modifier =
                    Modifier
                        .then(if (recipients.isEmpty()) Modifier.weight(1f) else Modifier)
                        .widthIn(min = 120.dp)
                        .padding(vertical = 6.dp),
            ) {
                if (input.isEmpty() && recipients.isEmpty()) {
                    Text(
                        text = stringResource(R.string.compose_add_recipient),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    )
                }
                BasicTextField(
                    state = inputFieldState,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = inputKeyboardOptions,
                    onKeyboardAction = { performDefaultAction ->
                        when (inputKeyboardOptions.imeAction) {
                            ImeAction.Next, ImeAction.Done -> onCommit()
                            else -> performDefaultAction()
                        }
                    },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier =
                        Modifier
                            .then(if (recipients.isEmpty()) Modifier.fillMaxWidth() else Modifier)
                            .focusRequester(focusRequester)
                            .onFocusChanged { focusState -> onFocusChanged(focusState.isFocused) },
                )
            }
        }
        if (onPickContact != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
            StationeryCompactTonalIconButton(
                onClick = onPickContact,
                imageVector = Icons.Outlined.PersonAdd,
                contentDescription = stringResource(R.string.compose_pick_contact),
            )
        }
        if (trailingAction != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
            trailingAction()
        }
    }
}

@Composable
internal fun ComposeTopBarActions(
    discardEnabled: Boolean,
    sendControlsEnabled: Boolean,
    isSending: Boolean,
    onDiscard: () -> Unit,
    onScheduleSend: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    saveAsTemplateEnabled: Boolean = discardEnabled,
    onSaveAsTemplate: (() -> Unit)? = null,
    hasFollowUpReminder: Boolean = false,
    onFollowUpReminder: () -> Unit = {},
) {
    var overflowExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            StationeryIconButton(
                onClick = { overflowExpanded = true },
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = stringResource(R.string.compose_more_options),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DropdownMenu(
                expanded = overflowExpanded,
                onDismissRequest = { overflowExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.compose_schedule_send_options)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                        )
                    },
                    enabled = sendControlsEnabled,
                    onClick = {
                        overflowExpanded = false
                        onScheduleSend()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.compose_follow_up_reminder)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                        )
                    },
                    trailingIcon =
                        if (hasFollowUpReminder) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                )
                            }
                        } else {
                            null
                        },
                    colors =
                        if (hasFollowUpReminder) {
                            MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.primary,
                                leadingIconColor = MaterialTheme.colorScheme.primary,
                                trailingIconColor = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            MenuDefaults.itemColors()
                        },
                    enabled = sendControlsEnabled,
                    onClick = {
                        overflowExpanded = false
                        onFollowUpReminder()
                    },
                    modifier = Modifier.semantics { selected = hasFollowUpReminder },
                )
                if (onSaveAsTemplate != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.compose_save_as_template)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.BookmarkAdd,
                                contentDescription = null,
                            )
                        },
                        enabled = saveAsTemplateEnabled,
                        onClick = {
                            overflowExpanded = false
                            onSaveAsTemplate()
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.compose_discard_draft)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                        )
                    },
                    colors =
                        MenuDefaults.itemColors(
                            textColor = MaterialTheme.colorScheme.error,
                            leadingIconColor = MaterialTheme.colorScheme.error,
                        ),
                    enabled = discardEnabled,
                    onClick = {
                        overflowExpanded = false
                        onDiscard()
                    },
                )
            }
        }
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
        StationeryPillButton(
            onClick = onSend,
            enabled = sendControlsEnabled,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            modifier = Modifier.padding(end = OpenMailboxSpacing.md),
        ) {
            if (isSending) {
                ExpressiveLoadingIndicator(
                    size = 16.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(
                    text = stringResource(R.string.compose_send),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
            }
        }
    }
}

@Composable
internal fun ComposeFollowUpChip(
    formattedTime: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.heightIn(min = StationeryMinTouchTarget),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Row(
                modifier =
                    Modifier.padding(
                        start = 12.dp,
                        end = 4.dp,
                        top = 6.dp,
                        bottom = 6.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Alarm,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.compose_follow_up_chip, formattedTime),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(StationeryMinTouchTarget - 4.dp))
            }
        }
        Box(
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .sizeIn(
                        minWidth = StationeryMinTouchTarget,
                        minHeight = StationeryMinTouchTarget,
                    ).clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.compose_follow_up_remove),
                        onClick = onRemove,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.compose_follow_up_remove),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
internal fun ComposeLocalDraftRecoveryBanner(
    draftSubject: String,
    draftBody: String,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier.padding(
                    start = OpenMailboxSpacing.md,
                    end = OpenMailboxSpacing.xs,
                    top = OpenMailboxSpacing.xs,
                    bottom = OpenMailboxSpacing.xs,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.compose_local_draft_recovery_title),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        draftSubject.ifBlank {
                            draftBody
                                .trim()
                                .lineSequence()
                                .firstOrNull()
                                ?.take(60)
                                ?: stringResource(R.string.compose_local_draft_no_subject)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onResume) {
                Text(stringResource(R.string.compose_local_draft_resume))
            }
            TextButton(onClick = onDiscard) {
                Text(
                    text = stringResource(R.string.compose_discard),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            StationeryIconButton(
                onClick = onDismiss,
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.compose_close),
                iconSize = 16.dp,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
internal fun ComposeInlineErrorBanner(
    errorText: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isAutosaveBlockedByMissingAttachments: Boolean = false,
    canRetryDraftAttachments: Boolean = false,
    canRetryForwardSource: Boolean = false,
    isRetryingAttachments: Boolean = false,
    onRetryAttachments: () -> Unit = {},
    onRetryForwardSource: () -> Unit = {},
    onContinueWithoutAttachments: () -> Unit = {},
) {
    val showActionRow = isAutosaveBlockedByMissingAttachments || canRetryForwardSource
    Surface(
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier.padding(
                    start = OpenMailboxSpacing.md,
                    end = OpenMailboxSpacing.xs,
                    top = OpenMailboxSpacing.xs,
                    bottom =
                        if (showActionRow) {
                            OpenMailboxSpacing.sm
                        } else {
                            OpenMailboxSpacing.xs
                        },
                ),
        ) {
            Row(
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
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                StationeryIconButton(
                    onClick = onDismiss,
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.compose_dismiss_error),
                    iconSize = 16.dp,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (showActionRow) {
                Row(
                    modifier = Modifier.padding(top = OpenMailboxSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    if (canRetryDraftAttachments || canRetryForwardSource) {
                        TextButton(
                            onClick =
                                if (canRetryForwardSource) {
                                    onRetryForwardSource
                                } else {
                                    onRetryAttachments
                                },
                            enabled = !isRetryingAttachments,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                        ) {
                            Text(
                                text = stringResource(R.string.compose_action_retry_attachments),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (isAutosaveBlockedByMissingAttachments) {
                        TextButton(
                            onClick = onContinueWithoutAttachments,
                            enabled = !isRetryingAttachments,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                        ) {
                            Text(
                                text = stringResource(R.string.compose_action_continue_without_attachments),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComposeQuotedTextCard(
    quotedFieldState: TextFieldState,
    showQuoted: Boolean,
    onToggleShowQuoted: () -> Unit,
    onRemoveQuoted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier.padding(
                    start = 12.dp,
                    end = if (showQuoted) 4.dp else 12.dp,
                    top = 4.dp,
                    bottom = if (showQuoted) 12.dp else 4.dp,
                ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier =
                        Modifier
                            .weight(1f)
                            .sizeIn(
                                minWidth = StationeryMinTouchTarget,
                                minHeight = StationeryMinTouchTarget,
                            ).clip(StationeryIconBadgeShape)
                            .clickable(role = Role.Button, onClick = onToggleShowQuoted)
                            .padding(vertical = 2.dp),
                ) {
                    Icon(
                        imageVector = if (showQuoted) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text =
                            if (showQuoted) {
                                stringResource(R.string.compose_hide_quoted)
                            } else {
                                stringResource(R.string.compose_show_quoted)
                            },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (showQuoted) {
                    StationeryIconButton(
                        onClick = onRemoveQuoted,
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.compose_remove_quoted),
                        iconSize = 18.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(
                visible = showQuoted,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                BasicTextField(
                    state = quotedFieldState,
                    textStyle =
                        MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    lineLimits = TextFieldLineLimits.MultiLine(),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = OpenMailboxSpacing.xs, end = 8.dp),
                )
            }
        }
    }
}

@Composable
internal fun ContactsPermissionBanner(
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bannerMessage =
        if (permanentlyDenied) {
            stringResource(R.string.compose_contacts_banner_settings_message)
        } else {
            stringResource(R.string.compose_contacts_banner_message)
        }
    val actionLabel =
        if (permanentlyDenied) {
            stringResource(R.string.compose_contacts_banner_open_settings)
        } else {
            stringResource(R.string.compose_contacts_banner_allow)
        }
    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        border =
            BorderStroke(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Contacts,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = bannerMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StationeryPillButton(
                    onClick = onAllow,
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.primary,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                StationeryIconButton(
                    onClick = onDismiss,
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.compose_contacts_banner_dismiss),
                    iconSize = 18.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecipientSuggestionRow(
    suggestion: RecipientSuggestion,
    onClick: () -> Unit,
) {
    val address = suggestion.address
    val displayName = address.name?.takeIf { it.isNotBlank() }
    val initials =
        remember(displayName, address.email) {
            suggestionInitials(displayName, address.email)
        }
    val avatarContainerColor =
        when (suggestion.source) {
            RecipientSuggestionSource.RECENT -> MaterialTheme.colorScheme.primaryContainer
            RecipientSuggestionSource.CONTACTS -> MaterialTheme.colorScheme.secondaryContainer
        }
    val avatarContentColor =
        when (suggestion.source) {
            RecipientSuggestionSource.RECENT -> MaterialTheme.colorScheme.onPrimaryContainer
            RecipientSuggestionSource.CONTACTS -> MaterialTheme.colorScheme.onSecondaryContainer
        }
    val sourceLabel =
        when (suggestion.source) {
            RecipientSuggestionSource.RECENT -> stringResource(R.string.compose_suggestion_source_recent)
            RecipientSuggestionSource.CONTACTS -> stringResource(R.string.compose_suggestion_source_contacts)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(avatarContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = avatarContentColor,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            if (displayName != null) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = address.email,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = sourceLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
        )
    }
}

private fun suggestionInitials(
    name: String?,
    email: String,
): String {
    val parts =
        name
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    return when {
        parts.size >= 2 -> {
            "${parts.first().first().uppercaseChar()}${parts.last().first().uppercaseChar()}"
        }

        parts.size == 1 -> {
            parts.first().take(2).uppercase()
        }

        else -> {
            email
                .substringBefore('@')
                .take(2)
                .uppercase()
                .ifEmpty { "?" }
        }
    }
}

@Composable
internal fun ComposeAttachmentChip(
    attachment: OutgoingAttachment,
    sizeBytes: Long?,
    onInspect: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    val display =
        remember(attachment.filename, attachment.mimeType, fallbackTitle) {
            formatAttachmentChipDisplay(
                filename = attachment.filename,
                mimeType = attachment.mimeType,
                fallbackTitle = fallbackTitle,
            )
        }
    val icon =
        remember(attachment.filename, attachment.mimeType) {
            attachmentIconFor(attachment.filename, attachment.mimeType)
        }
    val formattedSize =
        remember(sizeBytes) {
            sizeBytes?.takeIf { it >= 0L }?.let { formatFileSize(it.toDouble()) }
        }
    val removeContentDescription =
        if (attachment.filename.isNotBlank()) {
            stringResource(R.string.compose_remove_attachment_named, attachment.filename)
        } else {
            stringResource(R.string.compose_remove_attachment)
        }

    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.heightIn(min = StationeryMinTouchTarget),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .sizeIn(
                            minWidth = StationeryMinTouchTarget,
                            minHeight = StationeryMinTouchTarget,
                        ).clickable(role = Role.Button, onClick = onInspect)
                        .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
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
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    ) {
                        Text(
                            text = display.typeTag,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.4.sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                if (formattedSize != null) {
                    Text(
                        text = formattedSize,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier =
                    Modifier
                        .width(1.dp)
                        .height(16.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)),
            )
            Box(
                modifier =
                    Modifier
                        .sizeIn(
                            minWidth = StationeryMinTouchTarget,
                            minHeight = StationeryMinTouchTarget,
                        ).clip(StationeryIconBadgeShape)
                        .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = removeContentDescription,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

private fun openStagedAttachmentExternally(
    context: Context,
    filePath: String,
    mimeType: String,
    chooserTitle: String,
): Boolean =
    runCatching {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return false
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        val intent =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
        true
    }.getOrDefault(false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposeAttachmentSection(
    attachments: List<OutgoingAttachment>,
    attachmentSizes: Map<String, Long>,
    totalAttachmentBytes: Long,
    isAttachmentsOverLimit: Boolean,
    stagingAttachments: List<StagingAttachment>,
    stagingProgressBytesFlow: StateFlow<Map<String, Long>>,
    onInspectAttachment: (OutgoingAttachment, Long?) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onCancelStagingAttachment: (String) -> Unit,
    modifier: Modifier = Modifier,
    imageSizePreset: ComposeImageSizePreset = ComposeImageSizePreset.ACTUAL,
    showImageSizePill: Boolean = false,
    isApplyingImageSizePreset: Boolean = false,
    onOpenImageSizePicker: () -> Unit = {},
) {
    val stagingProgressBytes by stagingProgressBytesFlow.collectAsStateWithLifecycle()
    val stagingBytes =
        stagingAttachments.sumOf { staging ->
            (stagingProgressBytes[staging.id] ?: staging.bytesCopied).coerceAtLeast(0L)
        }
    val totalDisplayedAttachmentBytes = totalAttachmentBytes + stagingBytes
    val formattedTotal =
        remember(totalDisplayedAttachmentBytes) {
            formatFileSize(totalDisplayedAttachmentBytes.toDouble())
        }
    val summaryText =
        when {
            attachments.isNotEmpty() && stagingAttachments.isNotEmpty() -> {
                stringResource(
                    R.string.compose_attachments_mixed_summary,
                    attachments.size,
                    stagingAttachments.size,
                    formattedTotal,
                )
            }

            stagingAttachments.isNotEmpty() -> {
                pluralStringResource(
                    id = R.plurals.compose_attachments_staging_only_summary,
                    count = stagingAttachments.size,
                    stagingAttachments.size,
                    formattedTotal,
                )
            }

            else -> {
                pluralStringResource(
                    id = R.plurals.compose_attachments_summary,
                    count = attachments.size,
                    attachments.size,
                    formattedTotal,
                )
            }
        }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color =
                    if (isAttachmentsOverLimit) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier = Modifier.weight(1f),
            )
            if (showImageSizePill) {
                val presetLabel = composeImageSizePresetLabel(imageSizePreset)
                Surface(
                    onClick = onOpenImageSizePicker,
                    enabled = !isApplyingImageSizePreset,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.compose_image_size_pill, presetLabel),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        if (isApplyingImageSizePreset) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.75.dp,
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                strokeCap = StrokeCap.Round,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            attachments.forEach { attachment ->
                val sizeBytes = attachmentSizes[attachment.path]
                ComposeAttachmentChip(
                    attachment = attachment,
                    sizeBytes = sizeBytes,
                    onInspect = { onInspectAttachment(attachment, sizeBytes) },
                    onRemove = { onRemoveAttachment(attachment.path) },
                )
            }
            stagingAttachments.forEach { staging ->
                val liveBytesCopied = stagingProgressBytes[staging.id] ?: staging.bytesCopied
                val displayStaging =
                    if (liveBytesCopied != staging.bytesCopied) {
                        staging.copy(bytesCopied = liveBytesCopied)
                    } else {
                        staging
                    }
                ComposeStagingAttachmentChip(
                    staging = displayStaging,
                    onCancel = { onCancelStagingAttachment(staging.id) },
                )
            }
        }
    }
}

@Composable
internal fun ComposeStagingAttachmentChip(
    staging: StagingAttachment,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackTitle = stringResource(R.string.inbox_attachment_badge)
    val displayName = staging.filename.ifBlank { fallbackTitle }
    val progressLabel =
        when {
            staging.totalBytes != null && staging.totalBytes > 0L -> {
                "${formatFileSize(staging.bytesCopied.toDouble())} / ${formatFileSize(staging.totalBytes.toDouble())}"
            }

            staging.bytesCopied > 0L -> {
                formatFileSize(staging.bytesCopied.toDouble())
            }

            else -> {
                stringResource(R.string.compose_attachment_staging_starting)
            }
        }
    val determinateProgress = staging.progress

    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (determinateProgress != null) {
                CircularProgressIndicator(
                    progress = { determinateProgress },
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                    strokeCap = StrokeCap.Round,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                    strokeCap = StrokeCap.Round,
                )
            }
            Text(
                text = displayName,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 156.dp),
            )
            Text(
                text = progressLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Box(
                modifier =
                    Modifier
                        .sizeIn(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.compose_cancel_staging_attachment, displayName),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun InlineImageBlockCard(
    block: ComposeBlock.InlineImage,
    onCycleSize: () -> Unit,
    onSelectSize: (InlineImageDisplaySize) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSizeMenu by remember { mutableStateOf(false) }
    val sizeLabel =
        when (block.displaySize) {
            InlineImageDisplaySize.SMALL -> stringResource(R.string.compose_inline_image_size_small)
            InlineImageDisplaySize.MEDIUM -> stringResource(R.string.compose_inline_image_size_medium)
            InlineImageDisplaySize.FULL -> stringResource(R.string.compose_inline_image_size_full)
        }
    val removeLabel = stringResource(R.string.compose_remove_inline_photo)
    val resizeLabel = stringResource(R.string.compose_resize_inline_photo)

    Column(modifier = modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            modifier = Modifier.fillMaxWidth(block.displaySize.widthFraction),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                AsyncImage(
                    model = File(block.path),
                    contentDescription = block.filename.ifBlank { stringResource(R.string.compose_insert_photo) },
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 300.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = resizeLabel,
                                onClick = onCycleSize,
                            ),
                )

                // Top-right circular remove (X) button with 48dp touch target
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .sizeIn(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = removeLabel,
                                onClick = onRemove,
                            ).semantics { contentDescription = removeLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.62f),
                        contentColor = Color.White,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Bottom-left resize pill with 48dp touch target and explicit preset menu
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 6.dp, bottom = 2.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                                .clip(CircleShape)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = resizeLabel,
                                    onClick = { showSizeMenu = true },
                                ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.62f),
                            contentColor = Color.White,
                        ) {
                            Text(
                                text = sizeLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = showSizeMenu,
                        onDismissRequest = { showSizeMenu = false },
                    ) {
                        InlineImageDisplaySize.entries.forEach { preset ->
                            val presetLabel =
                                when (preset) {
                                    InlineImageDisplaySize.SMALL -> stringResource(R.string.compose_inline_image_size_small)
                                    InlineImageDisplaySize.MEDIUM -> stringResource(R.string.compose_inline_image_size_medium)
                                    InlineImageDisplaySize.FULL -> stringResource(R.string.compose_inline_image_size_full)
                                }
                            DropdownMenuItem(
                                text = { Text(presetLabel) },
                                trailingIcon =
                                    if (preset == block.displaySize) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                onClick = {
                                    showSizeMenu = false
                                    onSelectSize(preset)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PendingInlineImageBlockCard(
    block: ComposeBlock.PendingInlineImage,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val processingLabel = stringResource(R.string.compose_inline_photo_processing)
    val cancelLabel = stringResource(R.string.compose_cancel_inline_photo)

    Column(modifier = modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = thingsPaperBorder(),
            modifier = Modifier.fillMaxWidth(block.displaySize.widthFraction),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp),
            ) {
                Column(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                    )
                    Text(
                        text = processingLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (block.filename.isNotBlank()) {
                        Text(
                            text = block.filename,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Top-right circular cancel (X) button with 48dp touch target
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .sizeIn(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = cancelLabel,
                                onClick = onCancel,
                            ).semantics { contentDescription = cancelLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Flush edge-to-edge IME-aware accessory strip (zero rounded capsule):
 * thumb-reachable Attach / Insert Photo / Templates on the left,
 * expandable text-color swatch shelf above, and scrollable rich formatting + undo on the right.
 */
@Composable
internal fun ComposeAccessoryBar(
    activeFormats: ActiveFormatState,
    canUndo: Boolean,
    enabled: Boolean,
    templatesActive: Boolean,
    isDarkTheme: Boolean,
    onAttach: () -> Unit,
    onInsertPhoto: () -> Unit,
    onTemplates: () -> Unit,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onUnderline: () -> Unit,
    onStrikethrough: () -> Unit,
    onBulletList: () -> Unit,
    onNumberedList: () -> Unit,
    onSelectTextColor: (ComposeTextColor) -> Unit,
    onLink: () -> Unit,
    onUndo: () -> Unit,
) {
    var showColorShelf by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            AnimatedVisibility(
                visible = showColorShelf,
                enter = PureMailMotion.expandEnter(),
                exit = PureMailMotion.shrinkExit(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ComposeTextColorShelf(
                        selectedColor = activeFormats.textColor,
                        isDarkTheme = isDarkTheme,
                        onSelectColor = { color ->
                            onSelectTextColor(color)
                            showColorShelf = false
                        },
                    )
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = editorialHairlineColor(subtle = true),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StationeryIconButton(
                        onClick = onAttach,
                        enabled = enabled,
                        imageVector = Icons.Rounded.AttachFile,
                        contentDescription = stringResource(R.string.compose_attach_file),
                        tint = MaterialTheme.colorScheme.primary,
                        iconSize = 20.dp,
                    )
                    StationeryIconButton(
                        onClick = onInsertPhoto,
                        enabled = enabled,
                        imageVector = Icons.Rounded.Image,
                        contentDescription = stringResource(R.string.compose_insert_photo),
                        tint = MaterialTheme.colorScheme.primary,
                        iconSize = 20.dp,
                    )
                    FormatToggleButton(
                        active = templatesActive,
                        onClick = { if (enabled) onTemplates() },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Description,
                            contentDescription = stringResource(R.string.compose_templates),
                            tint =
                                if (templatesActive) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .padding(horizontal = 4.dp)
                            .width(1.dp)
                            .height(22.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                )

                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FormatToggleButton(
                        active = activeFormats.isBold,
                        onClick = onBold,
                    ) {
                        Icon(
                            Icons.Rounded.FormatBold,
                            contentDescription = stringResource(R.string.compose_format_bold),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = activeFormats.isItalic,
                        onClick = onItalic,
                    ) {
                        Icon(
                            Icons.Rounded.FormatItalic,
                            contentDescription = stringResource(R.string.compose_format_italic),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = activeFormats.isUnderline,
                        onClick = onUnderline,
                    ) {
                        Icon(
                            Icons.Rounded.FormatUnderlined,
                            contentDescription = stringResource(R.string.compose_format_underline),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = activeFormats.isStrikethrough,
                        onClick = onStrikethrough,
                    ) {
                        Icon(
                            Icons.Rounded.StrikethroughS,
                            contentDescription = stringResource(R.string.compose_format_strikethrough),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = activeFormats.isBulletList,
                        onClick = onBulletList,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.FormatListBulleted,
                            contentDescription = stringResource(R.string.compose_format_bullet_list),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = activeFormats.isNumberedList,
                        onClick = onNumberedList,
                    ) {
                        Icon(
                            Icons.Rounded.FormatListNumbered,
                            contentDescription = stringResource(R.string.compose_format_numbered_list),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FormatToggleButton(
                        active = showColorShelf || activeFormats.textColor != ComposeTextColor.DEFAULT,
                        onClick = { showColorShelf = !showColorShelf },
                    ) {
                        val iconTint =
                            if (activeFormats.textColor != ComposeTextColor.DEFAULT) {
                                activeFormats.textColor.swatchColor(isDarkTheme)
                            } else if (showColorShelf) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        Icon(
                            Icons.Rounded.FormatColorText,
                            contentDescription = stringResource(R.string.compose_format_text_color),
                            tint = iconTint,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    StationeryIconButton(
                        onClick = onLink,
                        imageVector = Icons.Rounded.Link,
                        contentDescription = stringResource(R.string.compose_format_insert_link),
                        iconSize = 20.dp,
                    )
                    StationeryIconButton(
                        onClick = onUndo,
                        enabled = canUndo,
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = stringResource(R.string.compose_format_undo),
                        iconSize = 20.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposeTextColorShelf(
    selectedColor: ComposeTextColor,
    isDarkTheme: Boolean,
    onSelectColor: (ComposeTextColor) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ComposeTextColor.entries.forEach { preset ->
            val label =
                when (preset) {
                    ComposeTextColor.DEFAULT -> stringResource(R.string.compose_text_color_default)
                    ComposeTextColor.BLUE -> stringResource(R.string.compose_text_color_blue)
                    ComposeTextColor.TEAL -> stringResource(R.string.compose_text_color_teal)
                    ComposeTextColor.AMBER -> stringResource(R.string.compose_text_color_amber)
                    ComposeTextColor.CORAL -> stringResource(R.string.compose_text_color_coral)
                }
            val isSelected = preset == selectedColor
            val swatchFill = preset.swatchColor(isDarkTheme)
            Box(
                modifier =
                    Modifier
                        .sizeIn(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = label,
                            onClick = { onSelectColor(preset) },
                        ).semantics {
                            contentDescription = label
                            selected = isSelected
                        },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .then(
                                if (isSelected) {
                                    Modifier.border(
                                        width = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = CircleShape,
                                    )
                                } else {
                                    Modifier
                                },
                            ).padding(3.dp)
                            .clip(CircleShape)
                            .background(swatchFill)
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                shape = CircleShape,
                            ),
                )
            }
        }
    }
}

@Composable
internal fun FormatToggleButton(
    active: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .sizeIn(minWidth = StationeryMinTouchTarget, minHeight = StationeryMinTouchTarget)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .toggleButtonSemantics(active),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(38.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                content()
            }
        }
    }
}

private const val MAX_SEND_CONFIRM_TO_RECIPIENTS = 2

internal fun formatSendConfirmationMessage(
    state: ComposeUiState,
    resources: Resources,
): String {
    val lines = mutableListOf<String>()
    if (state.to.isNotEmpty()) {
        val visibleRecipients = state.to.take(MAX_SEND_CONFIRM_TO_RECIPIENTS).joinToString(", ") { it.email }
        val remainingCount = state.to.size - MAX_SEND_CONFIRM_TO_RECIPIENTS
        val toSummary =
            if (remainingCount > 0) {
                resources.getString(
                    R.string.confirm_action_send_recipients_more,
                    visibleRecipients,
                    remainingCount,
                )
            } else {
                visibleRecipients
            }
        lines += resources.getString(R.string.confirm_action_send_to, toSummary)
    }
    if (state.cc.isNotEmpty()) {
        lines +=
            resources.getQuantityString(
                R.plurals.confirm_action_send_cc_count,
                state.cc.size,
                state.cc.size,
            )
    }
    if (state.bcc.isNotEmpty()) {
        lines +=
            resources.getQuantityString(
                R.plurals.confirm_action_send_bcc_count,
                state.bcc.size,
                state.bcc.size,
            )
    }
    val resolvedSubject = state.subject.trim().ifEmpty { resources.getString(R.string.no_subject) }
    lines += resources.getString(R.string.confirm_action_send_subject, resolvedSubject)
    val attachmentCount = state.regularAttachments.size
    if (attachmentCount > 0) {
        lines +=
            resources.getQuantityString(
                R.plurals.confirm_action_send_attachments_count,
                attachmentCount,
                attachmentCount,
            )
    }
    return lines.joinToString("\n").ifBlank {
        resources.getString(R.string.confirm_action_send_message)
    }
}
